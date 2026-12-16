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
import contracts.ScoredChunk
import guard.InputGuard
import guard.InputGuardResult
import guard.OutputGuard
import guard.OutputGuardResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import preprocess.Preprocessor
import route.Route
import route.Router

/**
 * Full Day 1-10 AnswerService (C4):
 *   preprocess -> input guard -> router/calculator -> retriever -> confidence gate
 *   -> generate -> output guard (retry once, then fallback) -> Done.
 *
 * Guarantees:
 * - CancellationException is never swallowed into Fallback.
 * - GeneratorOutOfMemoryException, OutOfMemoryError, and generator/retriever failures emit Fallback(reason, passages).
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
    private val maxGenTokens: Int = 200,
    private val temperature: Float = 0.2f,
    private val maxOutputRetries: Int = 1,
    private val maxPromptTokens: Int = 780,
    private val maxContinuationTailTokens: Int = 150,
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> = flow {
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

        val replyInTamil = isPredominantlyTamil(pre.text)
        val isCrossLingual = isTamilPack(packId) && !pre.hasNonEnglishScript
        if (!confidenceGate.isConfident(chunks, isCrossLingual = isCrossLingual)) {
            emit(AnswerEvent.Fallback("low_confidence", chunks))
            return@flow
        }

        emit(AnswerEvent.Passages(chunks))

        val used = ContextBuilder.fit(chunks, contextTokenBudget, generator::countTokens)
        if (used.isEmpty()) {
            emit(AnswerEvent.Fallback("context_budget_exceeded", chunks))
            return@flow
        }

        generateWithGuard(
            chunks = chunks,
            used = used,
            replyInTamil = replyInTamil,
            buildPrompt = { attempt ->
                if (attempt == 0) {
                    PromptBuilder.build(pre.text, used, replyInTamil = replyInTamil)
                } else {
                    PromptBuilder.buildRetry(pre.text, used, replyInTamil = replyInTamil)
                }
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
        val replyInTamil = isPredominantlyTamil(pre.text)
        emit(AnswerEvent.Passages(passages))

        val trimmedPartial = trimTailToTokens(partialAnswer.trim(), maxContinuationTailTokens)
        val overheadTokens = generator.countTokens(
            PromptBuilder.buildContinuation(pre.text, emptyList(), trimmedPartial, replyInTamil = replyInTamil),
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
            replyInTamil = replyInTamil,
            buildPrompt = { attempt ->
                if (attempt == 0) {
                    PromptBuilder.buildContinuation(pre.text, used, trimmedPartial, replyInTamil = replyInTamil)
                } else {
                    PromptBuilder.buildContinuationRetry(pre.text, used, trimmedPartial, replyInTamil = replyInTamil)
                }
            },
            guardText = { generated ->
                if (trimmedPartial.isEmpty()) generated else "$trimmedPartial $generated"
            },
        )
    }

    private suspend fun FlowCollector<AnswerEvent>.generateWithGuard(
        chunks: List<ScoredChunk>,
        used: List<ScoredChunk>,
        replyInTamil: Boolean,
        buildPrompt: (attempt: Int) -> String,
        guardText: (generated: String) -> String,
    ) {
        var lastGuardReason = "output_guard_failed"
        for (attempt in 0..maxOutputRetries) {
            val prompt = buildPrompt(attempt)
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
                return
            } catch (e: OutOfMemoryError) {
                emit(AnswerEvent.Fallback("out_of_memory", chunks))
                return
            } catch (e: Exception) {
                emit(AnswerEvent.Fallback("generator_failed", chunks))
                return
            }

            if (emittedTokens == 0) {
                lastGuardReason = "empty_generation"
                continue
            }

            when (val outCheck = outputGuard.check(guardText(generated.toString()), used, requireTamil = replyInTamil)) {
                is OutputGuardResult.Passed -> {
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
        emit(AnswerEvent.Fallback(fallbackReason, chunks))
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
