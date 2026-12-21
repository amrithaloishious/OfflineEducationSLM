package answer

import calc.CalcErrorKind
import calc.CalcResult
import calc.Calculator
import calc.ParserCalculator
import contracts.AnswerEvent
import contracts.AnswerService
import contracts.GenParams
import contracts.Generator
import contracts.GeneratorOutOfMemoryException
import contracts.GeneratorUnavailableException
import contracts.Retriever
import contracts.ScoredChunk
import guard.InputGuard
import guard.InputGuardResult
import guard.OutputGuard
import guard.OutputGuardResult
import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.RetrievalDebugTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessed
import preprocess.Preprocessor
import route.Route
import route.Router
import kotlin.math.roundToLong

/**
 * Full AnswerService (C4):
 *   preprocess -> input guard -> router/calculator -> retriever -> confidence gate
 *   -> generate (Qwen3 0.6B: temp=0.7, topP=0.8, topK=20, maxTokens=180, /no_think)
 *   -> OutputGuard (buffered per attempt so failed outputs are never emitted/concatenated; retry once, then fallback) -> Done.
 *
 * Guarantees:
 * - CancellationException is never swallowed into Fallback.
 * - GeneratorOutOfMemoryException, OutOfMemoryError, GeneratorUnavailableException, and generator/retriever failures emit Fallback(reason, passages).
 * - OutputGuard checks citation presence, non-refusal, and grounding overlap; retries once on failure, then falls back.
 * - Citations in Done always come from the chunks supplied to the Generator, never from model text.
 */
class AnswerServiceV2(
    private val retriever: Retriever,
    private val generator: Generator,
    private val preprocessor: Preprocessor = Preprocessor(),
    private val inputGuard: InputGuard = InputGuard(),
    private val outputGuard: OutputGuard = OutputGuard(),
    private val router: Router = Router(),
    private val calculator: Calculator = ParserCalculator(),
    private val confidenceGate: ConfidenceGate = ConfidenceGate(),
    private val k: Int = confidenceGate.config.topK,
    private val contextTokenBudget: Int = 600,
    private val maxGenTokens: Int = 180,
    private val temperature: Float = 0.7f,
    private val topP: Float = 0.8f,
    private val topK: Int = 20,
    private val retryTemperature: Float = temperature,
    private val retryTopP: Float = topP,
    private val retryTopK: Int = topK,
    private val maxOutputRetries: Int = 1,
    private val maxPromptTokens: Int = 780,
    private val maxContinuationTailTokens: Int = 150,
    private val explainCalculatorResult: Boolean = false,
    private val onDebugTrace: ((QuestionDebugTrace) -> Unit)? = null,
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> =
        answer(question, packId, responseLanguage = null, calculationContext = null)

    fun answer(
        question: String,
        packId: String,
        responseLanguage: ResponseLanguage? = null,
        calculationContext: CalculationContext? = null,
    ): Flow<AnswerEvent> = answerWithTrace(
        question = question,
        packId = packId,
        responseLanguage = responseLanguage,
        calculationContext = calculationContext,
        onTrace = null,
    )

    fun answerWithTrace(
        question: String,
        packId: String,
        responseLanguage: ResponseLanguage? = null,
        calculationContext: CalculationContext? = null,
        onTrace: ((QuestionDebugTrace) -> Unit)? = null,
    ): Flow<AnswerEvent> = flow {
        val totalStartNs = System.nanoTime()
        fun emitTrace(trace: QuestionDebugTrace) {
            onDebugTrace?.invoke(trace)
            onTrace?.invoke(trace)
        }

        val preStartNs = System.nanoTime()
        val pre = preprocessor.process(question)
        val preprocessMs = elapsedMs(preStartNs)

        val inputGuardStartNs = System.nanoTime()
        val guard = inputGuard.check(pre)
        val inputGuardMs = elapsedMs(inputGuardStartNs)
        val initialLang = if (pre.isTamil) "ta" else "en"

        when (guard) {
            is InputGuardResult.Refused -> {
                emitTrace(
                    QuestionDebugTrace(
                        question = question,
                        packId = packId,
                        detectedLanguage = initialLang,
                        detectedScripts = pre.scripts,
                        intent = "refused",
                        guardResult = "InputGuard: Refused(${guard.reason})",
                        outcome = "Refused(${guard.reason})",
                        timingsMs = QuestionTimings(
                            preprocessMs = preprocessMs,
                            inputGuardMs = inputGuardMs,
                            totalMs = elapsedMs(totalStartNs),
                        ),
                    )
                )
                emit(AnswerEvent.Refused(guard.reason))
                return@flow
            }
            InputGuardResult.Allowed -> Unit
        }

        var routeMs = 0L
        var calculatorMs = 0L
        var intent = "retrieval"
        var isDirectSlm = false
        var activeCalculation = calculationContext
        if (activeCalculation == null) {
            val routeStartNs = System.nanoTime()
            val route = router.route(pre.text)
            routeMs = elapsedMs(routeStartNs)
            when (route) {
                is Route.Greeting -> {
                    val greetingText = if (pre.isTamil) {
                        "வணக்கம்! உங்கள் பாடப்புத்தகம் அல்லது கணிதக் கேள்விகளைக் கேளுங்கள்."
                    } else {
                        "Hello! Ask me a question from your textbook or a math problem to solve."
                    }
                    emitTrace(
                        QuestionDebugTrace(
                            question = question,
                            packId = packId,
                            detectedLanguage = initialLang,
                            detectedScripts = pre.scripts,
                            intent = "greeting",
                            guardResult = "InputGuard: Allowed",
                            outcome = "Greeting",
                            timingsMs = QuestionTimings(
                                preprocessMs = preprocessMs,
                                inputGuardMs = inputGuardMs,
                                routeMs = routeMs,
                                totalMs = elapsedMs(totalStartNs),
                            ),
                        )
                    )
                    emit(AnswerEvent.Token(greetingText))
                    emit(AnswerEvent.Done(emptyList()))
                    return@flow
                }
                is Route.UseCalculator -> {
                    intent = if (explainCalculatorResult && packId.isNotBlank()) {
                        "calculator+retrieval(${route.expression})"
                    } else {
                        "calculator(${route.expression})"
                    }
                    val calcStartNs = System.nanoTime()
                    val calc = calculator.evaluate(route.expression)
                    calculatorMs = elapsedMs(calcStartNs)
                    when (calc) {
                        is CalcResult.Success -> {
                            val steps = calc.trace?.steps.orEmpty()
                            if (!explainCalculatorResult) {
                                emitTrace(
                                    QuestionDebugTrace(
                                        question = question,
                                        packId = packId,
                                        detectedLanguage = initialLang,
                                        detectedScripts = pre.scripts,
                                        intent = intent,
                                        guardResult = "InputGuard: Allowed",
                                        outcome = "CalculatorResult(${calc.expression} = ${calc.result})",
                                        timingsMs = QuestionTimings(
                                            preprocessMs = preprocessMs,
                                            inputGuardMs = inputGuardMs,
                                            routeMs = routeMs,
                                            calculatorMs = calculatorMs,
                                            totalMs = elapsedMs(totalStartNs),
                                        ),
                                    )
                                )
                                emit(AnswerEvent.CalculatorResult(calc.expression, calc.result, steps))
                                return@flow
                            }
                            val trace = calc.trace
                            activeCalculation = CalculationContext(
                                expression = calc.expression,
                                result = calc.result,
                                formula = trace?.formula.orEmpty(),
                                steps = steps,
                                intermediateResults = trace?.intermediateResults.orEmpty(),
                            )
                        }
                        is CalcResult.Failure -> if (calc.kind == CalcErrorKind.MATH || route.strictMath) {
                            val msg = if (calc.kind == CalcErrorKind.SYNTAX) {
                                "I can't solve this type yet."
                            } else {
                                calc.message
                            }
                            emitTrace(
                                QuestionDebugTrace(
                                    question = question,
                                    packId = packId,
                                    detectedLanguage = initialLang,
                                    detectedScripts = pre.scripts,
                                    intent = intent,
                                    guardResult = "InputGuard: Allowed",
                                    outcome = "CalculatorResult(${route.expression} = $msg)",
                                    timingsMs = QuestionTimings(
                                        preprocessMs = preprocessMs,
                                        inputGuardMs = inputGuardMs,
                                        routeMs = routeMs,
                                        calculatorMs = calculatorMs,
                                        totalMs = elapsedMs(totalStartNs),
                                    ),
                                )
                            )
                            emit(AnswerEvent.CalculatorResult(route.expression, msg))
                            return@flow
                        }
                        // Non-strict SYNTAX failure falls through to retrieval
                    }
                }
                is Route.DirectSlm -> {
                    intent = "direct_slm"
                    isDirectSlm = true
                }
                is Route.Retrieval -> Unit
            }
        } else {
            intent = if (packId.isNotBlank()) "calculator+retrieval" else "calculator"
        }

        var chunks: List<ScoredChunk> = emptyList()
        var glossary: List<GlossaryEntry> = emptyList()
        var upstreamLanguage: ResponseLanguage? = null
        var retrievalTrace: RetrievalDebugTrace? = null
        var retrievalMs = 0L
        var ragBGatePassed: Boolean? = null
        var ragBGateReason: String? = null

        if (!isDirectSlm && (activeCalculation == null || packId.isNotBlank())) {
            emit(AnswerEvent.Retrieving)
            val retStartNs = System.nanoTime()
            val retrievalMeta = try {
                retriever.searchWithMeta(pre.text, packId, k)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retrievalMs = elapsedMs(retStartNs)
                if (activeCalculation == null) {
                    emitTrace(
                        QuestionDebugTrace(
                            question = question,
                            packId = packId,
                            detectedLanguage = initialLang,
                            detectedScripts = pre.scripts,
                            intent = intent,
                            guardResult = "InputGuard: Allowed",
                            outcome = "Fallback(retrieval_failed)",
                            timingsMs = QuestionTimings(
                                preprocessMs = preprocessMs,
                                inputGuardMs = inputGuardMs,
                                routeMs = routeMs,
                                calculatorMs = calculatorMs,
                                retrievalMs = retrievalMs,
                                totalMs = elapsedMs(totalStartNs),
                            ),
                        )
                    )
                    emit(AnswerEvent.Fallback("retrieval_failed", emptyList()))
                    return@flow
                }
                null
            }
            retrievalMs = elapsedMs(retStartNs)

            if (retrievalMeta != null) {
                chunks = retrievalMeta.chunks
                glossary = retrievalMeta.glossary
                upstreamLanguage = ResponseLanguage.fromCode(retrievalMeta.queryLanguage)
                retrievalTrace = retrievalMeta.debugTrace
            }

            if (activeCalculation == null) {
                if (chunks.isEmpty() && glossary.isEmpty()) {
                    ragBGatePassed = false
                    ragBGateReason = retrievalMeta?.failureReason ?: "no_confident_match"
                    emitTrace(
                        QuestionDebugTrace(
                            question = question,
                            packId = packId,
                            detectedLanguage = retrievalMeta?.queryLanguage ?: initialLang,
                            detectedScripts = pre.scripts,
                            intent = intent,
                            retrievalTrace = retrievalTrace,
                            ragBGatePassed = ragBGatePassed,
                            ragBGateReason = ragBGateReason,
                            guardResult = "InputGuard: Allowed",
                            outcome = "Fallback(no_confident_match)",
                            timingsMs = QuestionTimings(
                                preprocessMs = preprocessMs,
                                inputGuardMs = inputGuardMs,
                                routeMs = routeMs,
                                calculatorMs = calculatorMs,
                                retrievalMs = retrievalMs,
                                totalMs = elapsedMs(totalStartNs),
                            ),
                        )
                    )
                    emit(AnswerEvent.Fallback("no_confident_match", emptyList()))
                    return@flow
                }

                val isCrossLingual = isTamilPack(packId) && !pre.hasNonEnglishScript
                if (chunks.isNotEmpty() && !confidenceGate.isConfident(chunks, isCrossLingual = isCrossLingual) && glossary.isEmpty()) {
                    ragBGatePassed = false
                    ragBGateReason = "low_confidence"
                    emitTrace(
                        QuestionDebugTrace(
                            question = question,
                            packId = packId,
                            detectedLanguage = retrievalMeta?.queryLanguage ?: initialLang,
                            detectedScripts = pre.scripts,
                            intent = intent,
                            retrievalTrace = retrievalTrace,
                            ragBGatePassed = ragBGatePassed,
                            ragBGateReason = ragBGateReason,
                            guardResult = "InputGuard: Allowed",
                            outcome = "Fallback(low_confidence)",
                            timingsMs = QuestionTimings(
                                preprocessMs = preprocessMs,
                                inputGuardMs = inputGuardMs,
                                routeMs = routeMs,
                                calculatorMs = calculatorMs,
                                retrievalMs = retrievalMs,
                                totalMs = elapsedMs(totalStartNs),
                            ),
                        )
                    )
                    emit(AnswerEvent.Fallback("low_confidence", chunks))
                    return@flow
                }
                ragBGatePassed = true
                ragBGateReason = "ok"
            }
        }

        val resolvedLanguage = resolveResponseLanguage(
            explicitLanguage = responseLanguage,
            upstreamLanguage = upstreamLanguage,
            pre = pre,
        )
        val detectedLang = retrievalTrace?.detectedLanguage ?: upstreamLanguage?.code ?: resolvedLanguage.code

        if (chunks.isNotEmpty()) {
            emit(AnswerEvent.Passages(chunks))
        }

        val ctxStartNs = System.nanoTime()
        val used = if (chunks.isNotEmpty()) {
            ContextBuilder.fit(chunks, contextTokenBudget, generator::countTokens)
        } else {
            emptyList()
        }
        val contextBuildMs = elapsedMs(ctxStartNs)
        if (chunks.isNotEmpty() && used.isEmpty()) {
            emitTrace(
                QuestionDebugTrace(
                    question = question,
                    packId = packId,
                    detectedLanguage = detectedLang,
                    detectedScripts = pre.scripts,
                    intent = intent,
                    retrievalTrace = retrievalTrace,
                    ragBGatePassed = ragBGatePassed,
                    ragBGateReason = ragBGateReason,
                    guardResult = "InputGuard: Allowed",
                    outcome = "Fallback(context_budget_exceeded)",
                    timingsMs = QuestionTimings(
                        preprocessMs = preprocessMs,
                        inputGuardMs = inputGuardMs,
                        routeMs = routeMs,
                        calculatorMs = calculatorMs,
                        retrievalMs = retrievalMs,
                        contextBuildMs = contextBuildMs,
                        totalMs = elapsedMs(totalStartNs),
                    ),
                )
            )
            emit(AnswerEvent.Fallback("context_budget_exceeded", chunks))
            return@flow
        }

        val directMaxTokens = if (isDirectSlm) {
            if (resolvedLanguage == ResponseLanguage.TAMIL) maxGenTokens else minOf(maxGenTokens, 120)
        } else {
            maxGenTokens
        }
        val directTemp = if (isDirectSlm) minOf(temperature, 0.3f) else temperature
        val directRetryTemp = if (isDirectSlm) minOf(retryTemperature, 0.1f) else retryTemperature

        val genTrace = generateWithGuard(
            chunks = chunks,
            used = used,
            glossary = glossary,
            responseLanguage = resolvedLanguage,
            calculationContext = activeCalculation,
            allowUncitedDirectAnswer = isDirectSlm,
            initialTemperature = directTemp,
            retryTemp = directRetryTemp,
            effectiveMaxTokens = directMaxTokens,
            buildPrompt = { isRetry ->
                PromptBuilder.buildStructured(
                    question = pre.text,
                    context = used,
                    responseLanguage = resolvedLanguage,
                    calculation = activeCalculation,
                    isRetry = isRetry,
                    glossary = glossary,
                    isDirectOperationalMath = isDirectSlm,
                )
            },
            guardText = { it },
        )
        val lastAttempt = genTrace.attempts.lastOrNull()
        emitTrace(
            QuestionDebugTrace(
                question = question,
                packId = packId,
                detectedLanguage = detectedLang,
                detectedScripts = pre.scripts,
                intent = intent,
                retrievalTrace = retrievalTrace,
                ragBGatePassed = ragBGatePassed,
                ragBGateReason = ragBGateReason,
                finalPrompt = lastAttempt?.finalPrompt,
                rawModelOutput = lastAttempt?.rawModelOutput,
                guardResult = lastAttempt?.guardResult ?: genTrace.outcome,
                outcome = genTrace.outcome,
                attempts = genTrace.attempts,
                timingsMs = QuestionTimings(
                    preprocessMs = preprocessMs,
                    inputGuardMs = inputGuardMs,
                    routeMs = routeMs,
                    calculatorMs = calculatorMs,
                    retrievalMs = retrievalMs,
                    contextBuildMs = contextBuildMs,
                    promptBuildMs = genTrace.attempts.sumOf { it.promptBuildMs },
                    generationMs = genTrace.attempts.sumOf { it.generationMs },
                    outputGuardMs = genTrace.attempts.sumOf { it.outputGuardMs },
                    totalMs = elapsedMs(totalStartNs),
                ),
            )
        )
    }

    override fun continueAnswer(
        previousQuestion: String,
        partialAnswer: String,
        passages: List<ScoredChunk>,
        packId: String,
    ): Flow<AnswerEvent> = flow {
        if (passages.isEmpty()) {
            emit(AnswerEvent.Fallback("no_previous_context", emptyList()))
            return@flow
        }

        val pre = preprocessor.process(previousQuestion)
        val resolvedLanguage = resolveResponseLanguage(
            explicitLanguage = null,
            upstreamLanguage = null,
            pre = pre,
        )
        emit(AnswerEvent.Passages(passages))

        val trimmedPartial = trimTailToTokens(partialAnswer.trim(), maxContinuationTailTokens)
        val overheadTokens = generator.countTokens(
            PromptBuilder.buildContinuationStructured(
                question = pre.text,
                context = emptyList(),
                partialAnswer = trimmedPartial,
                responseLanguage = resolvedLanguage,
            ).fallbackPrompt,
        )
        val chunkBudget = minOf(contextTokenBudget, (maxPromptTokens - overheadTokens).coerceAtLeast(120))
        val used = ContextBuilder.fit(passages, chunkBudget, generator::countTokens)
        if (used.isEmpty()) {
            emit(AnswerEvent.Fallback("context_budget_exceeded", passages))
            return@flow
        }

        generateWithGuard(
            chunks = passages,
            used = used,
            responseLanguage = resolvedLanguage,
            calculationContext = null,
            buildPrompt = { isRetry ->
                PromptBuilder.buildContinuationStructured(
                    question = pre.text,
                    context = used,
                    partialAnswer = trimmedPartial,
                    responseLanguage = resolvedLanguage,
                    isRetry = isRetry,
                )
            },
            guardText = { it },
        )
    }

    private data class GenerationTraceResult(
        val attempts: List<GenerationAttemptTrace>,
        val outcome: String,
    )

    private suspend fun FlowCollector<AnswerEvent>.generateWithGuard(
        chunks: List<ScoredChunk>,
        used: List<ScoredChunk>,
        glossary: List<GlossaryEntry> = emptyList(),
        responseLanguage: ResponseLanguage,
        calculationContext: CalculationContext?,
        allowUncitedDirectAnswer: Boolean = false,
        initialTemperature: Float = temperature,
        retryTemp: Float = retryTemperature,
        effectiveMaxTokens: Int = maxGenTokens,
        buildPrompt: (isRetry: Boolean) -> BuiltPrompt,
        guardText: (generated: String) -> String,
    ): GenerationTraceResult {
        val replyInTamil = responseLanguage == ResponseLanguage.TAMIL
        var lastGuardReason = "output_guard_failed"
        val attempts = mutableListOf<GenerationAttemptTrace>()
        for (attempt in 0..maxOutputRetries) {
            val isRetry = attempt > 0
            val promptStartNs = System.nanoTime()
            val builtPrompt = buildPrompt(isRetry)
            val promptBuildMs = elapsedMs(promptStartNs)
            val params = GenParams(
                maxTokens = effectiveMaxTokens,
                temperature = if (isRetry) retryTemp else initialTemperature,
                topP = if (isRetry) retryTopP else topP,
                topK = if (isRetry) retryTopK else topK,
                stop = PromptBuilder.STOP_TOKENS,
                messages = builtPrompt.messages,
                enableThinking = builtPrompt.enableThinking,
            )

            // Buffer tokens per attempt so an unvalidated failed attempt is never displayed
            // or concatenated onto a subsequent retry response.
            val generatedPieces = mutableListOf<String>()
            val generatedText = StringBuilder()
            val genStartNs = System.nanoTime()
            try {
                generator.generate(builtPrompt.fallbackPrompt, params).collect { token ->
                    if (token.isNotEmpty()) {
                        generatedPieces += token
                        generatedText.append(token)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeneratorOutOfMemoryException) {
                val genMs = elapsedMs(genStartNs)
                attempts += GenerationAttemptTrace(
                    attempt = attempt + 1,
                    isRetry = isRetry,
                    finalPrompt = builtPrompt.fallbackPrompt,
                    rawModelOutput = generatedText.toString(),
                    guardResult = "GeneratorOutOfMemoryException(${e.message})",
                    promptBuildMs = promptBuildMs,
                    generationMs = genMs,
                )
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return GenerationTraceResult(attempts, "Fallback(out_of_memory)")
            } catch (e: GeneratorUnavailableException) {
                val genMs = elapsedMs(genStartNs)
                attempts += GenerationAttemptTrace(
                    attempt = attempt + 1,
                    isRetry = isRetry,
                    finalPrompt = builtPrompt.fallbackPrompt,
                    rawModelOutput = generatedText.toString(),
                    guardResult = "GeneratorUnavailableException(${e.message})",
                    promptBuildMs = promptBuildMs,
                    generationMs = genMs,
                )
                emit(AnswerEvent.Fallback("model_unavailable", chunks))
                return GenerationTraceResult(attempts, "Fallback(model_unavailable)")
            } catch (e: OutOfMemoryError) {
                val genMs = elapsedMs(genStartNs)
                attempts += GenerationAttemptTrace(
                    attempt = attempt + 1,
                    isRetry = isRetry,
                    finalPrompt = builtPrompt.fallbackPrompt,
                    rawModelOutput = generatedText.toString(),
                    guardResult = "OutOfMemoryError(${e.message})",
                    promptBuildMs = promptBuildMs,
                    generationMs = genMs,
                )
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return GenerationTraceResult(attempts, "Fallback(out_of_memory)")
            } catch (e: Exception) {
                val genMs = elapsedMs(genStartNs)
                attempts += GenerationAttemptTrace(
                    attempt = attempt + 1,
                    isRetry = isRetry,
                    finalPrompt = builtPrompt.fallbackPrompt,
                    rawModelOutput = generatedText.toString(),
                    guardResult = "GeneratorException(${e::class.simpleName}: ${e.message})",
                    promptBuildMs = promptBuildMs,
                    generationMs = genMs,
                )
                emit(AnswerEvent.Fallback("generator_failed", chunks))
                return GenerationTraceResult(attempts, "Fallback(generator_failed)")
            }
            val generationMs = elapsedMs(genStartNs)
            val rawOutput = generatedText.toString()

            if (generatedPieces.isEmpty()) {
                lastGuardReason = "empty_generation"
                attempts += GenerationAttemptTrace(
                    attempt = attempt + 1,
                    isRetry = isRetry,
                    finalPrompt = builtPrompt.fallbackPrompt,
                    rawModelOutput = rawOutput,
                    guardResult = "OutputGuard: Failed(empty_generation)",
                    promptBuildMs = promptBuildMs,
                    generationMs = generationMs,
                )
                continue
            }

            val guardStartNs = System.nanoTime()
            val outCheck = outputGuard.check(
                answerText = guardText(rawOutput),
                citedChunks = used,
                requireTamil = replyInTamil,
                calculation = calculationContext,
                glossary = glossary,
                allowUncitedDirectAnswer = allowUncitedDirectAnswer,
            )
            val outputGuardMs = elapsedMs(guardStartNs)

            when (outCheck) {
                is OutputGuardResult.Passed -> {
                    attempts += GenerationAttemptTrace(
                        attempt = attempt + 1,
                        isRetry = isRetry,
                        finalPrompt = builtPrompt.fallbackPrompt,
                        rawModelOutput = rawOutput,
                        guardResult = "OutputGuard: Passed(citations=${outCheck.citations})",
                        promptBuildMs = promptBuildMs,
                        generationMs = generationMs,
                        outputGuardMs = outputGuardMs,
                    )
                    for (piece in generatedPieces) {
                        emit(AnswerEvent.Token(piece))
                    }
                    emit(AnswerEvent.Done(outCheck.citations))
                    return GenerationTraceResult(attempts, "Done(citations=${outCheck.citations.size})")
                }
                is OutputGuardResult.Failed -> {
                    lastGuardReason = outCheck.reason
                    attempts += GenerationAttemptTrace(
                        attempt = attempt + 1,
                        isRetry = isRetry,
                        finalPrompt = builtPrompt.fallbackPrompt,
                        rawModelOutput = rawOutput,
                        guardResult = "OutputGuard: Failed(${outCheck.reason})",
                        promptBuildMs = promptBuildMs,
                        generationMs = generationMs,
                        outputGuardMs = outputGuardMs,
                    )
                }
            }
        }

        val fallbackReason = if (lastGuardReason == "empty_generation") {
            "empty_generation"
        } else {
            "output_guard_$lastGuardReason"
        }
        return if (calculationContext != null && chunks.isEmpty()) {
            emit(AnswerEvent.CalculatorResult(calculationContext.expression, calculationContext.result))
            GenerationTraceResult(attempts, "CalculatorResult(${calculationContext.expression} = ${calculationContext.result})")
        } else {
            emit(AnswerEvent.Fallback(fallbackReason, chunks))
            GenerationTraceResult(attempts, "Fallback($fallbackReason)")
        }
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(0L)

    private fun resolveResponseLanguage(
        explicitLanguage: ResponseLanguage?,
        upstreamLanguage: ResponseLanguage?,
        pre: Preprocessed,
    ): ResponseLanguage {
        if (explicitLanguage != null) return explicitLanguage
        if (isPredominantlyTamil(pre.text)) return ResponseLanguage.TAMIL
        if (upstreamLanguage != null && !pre.hasNonEnglishScript && pre.text.none { it.isLetter() }) {
            return upstreamLanguage
        }
        // If query has no Tamil dominance and upstream specified a language (e.g. "ta" only on pure Tamil),
        // respect explicit English queries on Tamil packs ("What is meant by கழனி?").
        if (upstreamLanguage != null && !pre.hasNonEnglishScript) {
            return upstreamLanguage
        }
        return ResponseLanguage.ENGLISH
    }

    private fun trimTailToTokens(text: String, maxTokens: Int): String {
        if (text.isEmpty() || generator.countTokens(text) <= maxTokens) return text
        val words = text.split(Regex("\\s+"))
        val kept = ArrayDeque<String>()
        for (i in words.indices.reversed()) {
            kept.addFirst(words[i])
            val candidate = kept.joinToString(" ")
            if (generator.countTokens(candidate) > maxTokens) {
                kept.removeFirst()
                break
            }
        }
        return kept.joinToString(" ")
    }

    private fun isTamilPack(packId: String): Boolean =
        packId.contains("tamil", ignoreCase = true)

    private fun isPredominantlyTamil(text: String): Boolean {
        var tamilLetters = 0
        var latinLetters = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetter(cp)) {
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.TAMIL -> tamilLetters++
                    Character.UnicodeScript.LATIN -> latinLetters++
                    else -> Unit
                }
            }
        }
        return tamilLetters > 0 && tamilLetters >= latinLetters
    }
}
