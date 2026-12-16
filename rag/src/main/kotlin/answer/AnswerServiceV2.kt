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
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessed
import preprocess.Preprocessor
import route.Route
import route.Router

/**
 * Full AnswerService (C4):
 *   preprocess -> input guard -> router/calculator -> retriever -> confidence gate
 *   -> Lite mode / Tamil Lite-mode -> generate (Qwen3 0.6B: temp=0.7, topP=0.8, topK=20, maxTokens=180, /no_think)
 *   -> OutputGuard (buffered per attempt so failed outputs are never emitted/concatenated; retry once, then fallback) -> Done.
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
    private val defaultLiteMode: Boolean = false,
    private val tamilLiteModeOnly: Boolean = false,
    private val explainCalculatorResult: Boolean = false,
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> =
        answer(question, packId, defaultLiteMode, responseLanguage = null, calculationContext = null)

    override fun answer(question: String, packId: String, liteMode: Boolean): Flow<AnswerEvent> =
        answer(question, packId, liteMode, responseLanguage = null, calculationContext = null)

    fun answer(
        question: String,
        packId: String,
        liteMode: Boolean = defaultLiteMode,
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
                        if (!explainCalculatorResult || liteMode) {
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
        val replyInTamil = resolvedLanguage == ResponseLanguage.TAMIL
        val isTamilContext = replyInTamil || pre.hasNonEnglishScript || isTamilPack(packId)

        if (chunks.isNotEmpty()) {
            emit(AnswerEvent.Passages(chunks))
        }

        if (liteMode) {
            if (activeCalculation != null && chunks.isEmpty()) {
                emit(AnswerEvent.CalculatorResult(activeCalculation.expression, activeCalculation.result))
            } else {
                emit(AnswerEvent.Fallback("lite_mode", chunks))
            }
            return@flow
        }

        if (tamilLiteModeOnly && isTamilContext && activeCalculation == null) {
            emit(AnswerEvent.Fallback("tamil_lite_mode", chunks))
            return@flow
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

        var lastGuardReason = "output_guard_failed"
        for (attempt in 0..maxOutputRetries) {
            val isRetry = attempt > 0
            val builtPrompt = PromptBuilder.buildStructured(
                question = pre.text,
                context = used,
                responseLanguage = resolvedLanguage,
                calculation = activeCalculation,
                isRetry = isRetry,
            )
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
                return@flow
            } catch (e: GeneratorUnavailableException) {
                emit(AnswerEvent.Fallback("model_unavailable", chunks))
                return@flow
            } catch (e: OutOfMemoryError) {
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return@flow
            } catch (e: Exception) {
                emit(AnswerEvent.Fallback("generator_failed", chunks))
                return@flow
            }

            if (generatedPieces.isEmpty()) {
                lastGuardReason = "empty_generation"
                continue
            }

            when (
                val outCheck = outputGuard.check(
                    answerText = generatedText.toString(),
                    citedChunks = used,
                    requireTamil = replyInTamil,
                    calculation = activeCalculation,
                )
            ) {
                is OutputGuardResult.Passed -> {
                    for (piece in generatedPieces) {
                        emit(AnswerEvent.Token(piece))
                    }
                    emit(AnswerEvent.Done(outCheck.citations))
                    return@flow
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
        if (activeCalculation != null && chunks.isEmpty()) {
            emit(AnswerEvent.CalculatorResult(activeCalculation.expression, activeCalculation.result))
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
        if (pre.isTamil) return ResponseLanguage.TAMIL
        if (upstreamLanguage != null) return upstreamLanguage
        return ResponseLanguage.ENGLISH
    }

    private fun isTamilPack(packId: String): Boolean =
        packId.contains("tamil", ignoreCase = true)
}
