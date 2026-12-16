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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessed
import preprocess.Preprocessor
import route.Route
import route.Router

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
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> =
        answer(question, packId, responseLanguage = null, calculationContext = null)

    fun answer(
        question: String,
        packId: String,
        responseLanguage: ResponseLanguage? = null,
        calculationContext: CalculationContext? = null,
    ): Flow<AnswerEvent> = flow {
        val pre = preprocessor.process(question)

        when (val guard = inputGuard.check(pre)) {
            is InputGuardResult.Refused -> {
                emit(AnswerEvent.Refused(guard.reason))
                return@flow
            }
            InputGuardResult.Allowed -> Unit
        }

        var activeCalculation = calculationContext
        if (activeCalculation == null) {
            val route = router.route(pre.text)
            if (route is Route.UseCalculator) {
                when (val calc = calculator.evaluate(route.expression)) {
                    is CalcResult.Success -> {
                        if (!explainCalculatorResult) {
                            emit(AnswerEvent.CalculatorResult(calc.expression, calc.result))
                            return@flow
                        }
                        val trace = calc.trace
                        activeCalculation = CalculationContext(
                            expression = calc.expression,
                            result = calc.result,
                            formula = trace?.formula.orEmpty(),
                            steps = trace?.steps.orEmpty(),
                            intermediateResults = trace?.intermediateResults.orEmpty(),
                        )
                    }
                    is CalcResult.Failure -> if (calc.kind == CalcErrorKind.MATH) {
                        emit(AnswerEvent.CalculatorResult(route.expression, calc.message))
                        return@flow
                    }
                    // SYNTAX failure falls through to retrieval
                }
            }
        }

        var chunks: List<ScoredChunk> = emptyList()
        var upstreamLanguage: ResponseLanguage? = null

        if (activeCalculation == null || packId.isNotBlank()) {
            emit(AnswerEvent.Retrieving)
            val retrievalMeta = try {
                retriever.searchWithMeta(pre.text, packId, k)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeCalculation == null) {
                    emit(AnswerEvent.Fallback("retrieval_failed", emptyList()))
                    return@flow
                }
                null
            }

            if (retrievalMeta != null) {
                chunks = retrievalMeta.chunks
                upstreamLanguage = ResponseLanguage.fromCode(retrievalMeta.queryLanguage)
            }

            if (activeCalculation == null) {
                if (chunks.isEmpty()) {
                    emit(AnswerEvent.Fallback("no_confident_match", emptyList()))
                    return@flow
                }

                val isCrossLingual = isTamilPack(packId) && !pre.hasNonEnglishScript
                if (!confidenceGate.isConfident(chunks, isCrossLingual = isCrossLingual)) {
                    emit(AnswerEvent.Fallback("low_confidence", chunks))
                    return@flow
                }
            }
        }

        val resolvedLanguage = resolveResponseLanguage(
            explicitLanguage = responseLanguage,
            upstreamLanguage = upstreamLanguage,
            pre = pre,
        )

        if (chunks.isNotEmpty()) {
            emit(AnswerEvent.Passages(chunks))
        }

        val used = if (chunks.isNotEmpty()) {
            ContextBuilder.fit(chunks, contextTokenBudget, generator::countTokens)
        } else {
            emptyList()
        }
        if (chunks.isNotEmpty() && used.isEmpty()) {
            emit(AnswerEvent.Fallback("context_budget_exceeded", chunks))
            return@flow
        }

        generateWithGuard(
            chunks = chunks,
            used = used,
            responseLanguage = resolvedLanguage,
            calculationContext = activeCalculation,
            buildPrompt = { isRetry ->
                PromptBuilder.buildStructured(
                    question = pre.text,
                    context = used,
                    responseLanguage = resolvedLanguage,
                    calculation = activeCalculation,
                    isRetry = isRetry,
                )
            },
            guardText = { it },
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

    private suspend fun FlowCollector<AnswerEvent>.generateWithGuard(
        chunks: List<ScoredChunk>,
        used: List<ScoredChunk>,
        responseLanguage: ResponseLanguage,
        calculationContext: CalculationContext?,
        buildPrompt: (isRetry: Boolean) -> BuiltPrompt,
        guardText: (generated: String) -> String,
    ) {
        val replyInTamil = responseLanguage == ResponseLanguage.TAMIL
        var lastGuardReason = "output_guard_failed"
        for (attempt in 0..maxOutputRetries) {
            val isRetry = attempt > 0
            val builtPrompt = buildPrompt(isRetry)
            val params = GenParams(
                maxTokens = maxGenTokens,
                temperature = if (isRetry) retryTemperature else temperature,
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
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return
            } catch (e: GeneratorUnavailableException) {
                emit(AnswerEvent.Fallback("model_unavailable", chunks))
                return
            } catch (e: OutOfMemoryError) {
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return
            } catch (e: Exception) {
                emit(AnswerEvent.Fallback("generator_failed", chunks))
                return
            }

            if (generatedPieces.isEmpty()) {
                lastGuardReason = "empty_generation"
                continue
            }

            when (
                val outCheck = outputGuard.check(
                    answerText = guardText(generatedText.toString()),
                    citedChunks = used,
                    requireTamil = replyInTamil,
                    calculation = calculationContext,
                )
            ) {
                is OutputGuardResult.Passed -> {
                    for (piece in generatedPieces) {
                        emit(AnswerEvent.Token(piece))
                    }
                    emit(AnswerEvent.Done(outCheck.citations))
                    return
                }
                is OutputGuardResult.Failed -> {
                    lastGuardReason = outCheck.reason
                }
            }
        }

        val fallbackReason = if (lastGuardReason == "empty_generation") {
            "empty_generation"
        } else {
            "output_guard_$lastGuardReason"
        }
        if (calculationContext != null && chunks.isEmpty()) {
            emit(AnswerEvent.CalculatorResult(calculationContext.expression, calculationContext.result))
        } else {
            emit(AnswerEvent.Fallback(fallbackReason, chunks))
        }
    }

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
