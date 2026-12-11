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
import contracts.Retriever
import guard.InputGuard
import guard.InputGuardResult
import guard.OutputGuard
import guard.OutputGuardResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessor
import route.Route
import route.Router

/**
 * Full Day 1-10 AnswerService (C4):
 *   preprocess -> input guard -> router/calculator -> retriever -> confidence gate
 *   -> Lite mode / Tamil Lite-mode -> generate -> output guard (retry once, then fallback) -> Done.
 *
 * Guarantees:
 * - CancellationException is never swallowed into Fallback.
 * - GeneratorOutOfMemoryException, OutOfMemoryError, and generator/retriever failures emit Fallback(reason, passages).
 * - OutputGuard checks citation presence, non-refusal, and grounding overlap; retries once on failure, then falls back.
 * - Tamil questions (or explicit liteMode) emit Passages followed by Fallback without invoking the Generator.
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
    private val maxGenTokens: Int = 200,
    private val temperature: Float = 0.2f,
    private val maxOutputRetries: Int = 1,
    private val defaultLiteMode: Boolean = false,
    private val tamilLiteModeOnly: Boolean = false,
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> =
        answer(question, packId, defaultLiteMode)

    override fun answer(question: String, packId: String, liteMode: Boolean): Flow<AnswerEvent> = flow {
        val pre = preprocessor.process(question)

        when (val guard = inputGuard.check(pre)) {
            is InputGuardResult.Refused -> {
                emit(AnswerEvent.Refused(guard.reason))
                return@flow
            }
            InputGuardResult.Allowed -> Unit
        }

        val route = router.route(pre.text)
        if (route is Route.UseCalculator) {
            when (val calc = calculator.evaluate(route.expression)) {
                is CalcResult.Success -> {
                    emit(AnswerEvent.CalculatorResult(calc.expression, calc.result))
                    return@flow
                }
                is CalcResult.Failure -> if (calc.kind == CalcErrorKind.MATH) {
                    emit(AnswerEvent.CalculatorResult(route.expression, calc.message))
                    return@flow
                }
                // SYNTAX failure falls through to retrieval
            }
        }

        emit(AnswerEvent.Retrieving)
        val chunks = try {
            retriever.search(pre.text, packId, k)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(AnswerEvent.Fallback("retrieval_failed", emptyList()))
            return@flow
        }

        if (chunks.isEmpty()) {
            emit(AnswerEvent.Fallback("no_confident_match", emptyList()))
            return@flow
        }

        val replyInTamil = pre.isTamil
        val isTamil = pre.hasNonEnglishScript || isTamilPack(packId)
        val isCrossLingual = isTamilPack(packId) && !pre.hasNonEnglishScript
        if (!confidenceGate.isConfident(chunks, isCrossLingual = isCrossLingual)) {
            emit(AnswerEvent.Fallback("low_confidence", chunks))
            return@flow
        }

        emit(AnswerEvent.Passages(chunks))

        if (liteMode) {
            emit(AnswerEvent.Fallback("lite_mode", chunks))
            return@flow
        }

        if (tamilLiteModeOnly && isTamil) {
            emit(AnswerEvent.Fallback("tamil_lite_mode", chunks))
            return@flow
        }

        val used = ContextBuilder.fit(chunks, contextTokenBudget, generator::countTokens)
        if (used.isEmpty()) {
            emit(AnswerEvent.Fallback("context_budget_exceeded", chunks))
            return@flow
        }

        var lastGuardReason = "output_guard_failed"
        for (attempt in 0..maxOutputRetries) {
            val prompt = if (attempt == 0) {
                PromptBuilder.build(pre.text, used, replyInTamil = replyInTamil)
            } else {
                PromptBuilder.buildRetry(pre.text, used, replyInTamil = replyInTamil)
            }
            val params = GenParams(
                maxTokens = maxGenTokens,
                temperature = if (attempt == 0) temperature else 0.0f,
                stop = PromptBuilder.STOP_TOKENS,
            )

            val generated = StringBuilder()
            var emittedTokens = 0
            try {
                generator.generate(prompt, params).collect { token ->
                    if (token.isNotEmpty()) {
                        emittedTokens++
                        generated.append(token)
                        emit(AnswerEvent.Token(token))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeneratorOutOfMemoryException) {
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return@flow
            } catch (e: OutOfMemoryError) {
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return@flow
            } catch (e: Exception) {
                emit(AnswerEvent.Fallback("generator_failed", chunks))
                return@flow
            }

            if (emittedTokens == 0) {
                lastGuardReason = "empty_generation"
                continue
            }

            when (val outCheck = outputGuard.check(generated.toString(), used, requireTamil = replyInTamil)) {
                is OutputGuardResult.Passed -> {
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
        emit(AnswerEvent.Fallback(fallbackReason, chunks))
    }

    private fun isTamilPack(packId: String): Boolean =
        packId.contains("tamil", ignoreCase = true)
}
