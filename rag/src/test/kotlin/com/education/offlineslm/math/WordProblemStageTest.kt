package com.education.offlineslm.math

import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.Route
import com.education.offlineslm.pipeline.SimilarExamplesProvider
import com.education.offlineslm.retrieval.ConceptSlm
import com.education.offlineslm.retrieval.SlmGenerationRequest
import com.education.offlineslm.retrieval.SlmGenerationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordProblemStageTest {

    private class FakeWordProblemSlm(
        private val responses: ArrayDeque<String> = ArrayDeque(),
        private val delayMs: Long = 0L,
        override val isAvailable: Boolean = true,
    ) : ConceptSlm {
        var callCount = 0
        var lastRequest: SlmGenerationRequest? = null
        override val isLoaded: Boolean = true

        override fun countTokens(text: String): Int = (text.length + 3) / 4

        override suspend fun generate(
            request: SlmGenerationRequest,
            onLoadingChanged: (Boolean) -> Unit,
            onToken: (String) -> Unit,
        ): SlmGenerationResult {
            callCount++
            lastRequest = request
            onLoadingChanged(true)
            if (delayMs > 0) delay(delayMs)
            onLoadingChanged(false)
            val text = if (responses.isNotEmpty()) responses.removeFirst() else ""
            return SlmGenerationResult(
                rawText = text,
                firstTokenMs = 1.0,
                totalMs = 5.0,
                promptTokens = countTokens(request.systemPrompt + request.userPrompt),
            )
        }
    }

    private val fakeExamples = object : SimilarExamplesProvider {
        override fun findSimilar(question: String, limit: Int): List<Citation> =
            listOf(Citation("Class 10 Math › Chapter 3 › p.88"))
    }

    private val mathPack = PipelineConfig.DEFAULT_MATH_PACK
    private val allPacks = listOf(mathPack, PipelineConfig.DEFAULT_TAMIL_PACK)

    private fun runWithSlm(
        question: String,
        slm: ConceptSlm,
        config: PipelineConfig = PipelineConfig.DEFAULT,
        engine: MathEngine = MathEngine(config.mathLimits),
    ) = Pipeline(
        config = config,
        similarExamplesProvider = fakeExamples,
        wordProblemStage = WordProblemStageImpl(
            slm = slm,
            engine = engine,
            similarExamplesProvider = fakeExamples,
            config = config,
        ),
    ).run(question, mathPack, allPacks)

    @Test
    fun `correct setup gives verified answer with My setup line first`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    2x + 3 = 11
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm)
        assertEquals(PipelineOutcome.ROUTED, res.outcome)
        assertEquals(Route.WORD_PROBLEM, res.debugTrace.route)
        assertNull(res.answerCard.fallbackReason)
        assertTrue(res.answerCard.body.startsWith("My setup: 2x + 3 = 11"))
        assertTrue(res.answerCard.body.contains("check that this setup matches"))
        assertTrue(res.answerCard.body.contains("x = 4"))
        assertTrue(res.answerCard.steps.first().startsWith("My setup: 2x + 3 = 11"))
        assertEquals("SOLVED", res.debugTrace.wordProblemTrace?.verdict)
        assertNull(res.debugTrace.wordProblemTrace?.internalSubcode)
    }

    @Test
    fun `garbage output retries once then rejects with similar examples`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(listOf("blablabla not a setup", "still garbage"))
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm)
        assertEquals(2, slm.callCount)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, res.answerCard.fallbackReason)
        assertTrue(res.answerCard.body.contains("couldn't set this problem up reliably"))
        assertTrue(res.answerCard.citations.isNotEmpty())
        assertEquals("WP_FORMAT_ERROR", res.debugTrace.wordProblemTrace?.internalSubcode)
        assertEquals(true, res.debugTrace.wordProblemTrace?.retried)
    }

    @Test
    fun `unparsable equations reject without retry`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    sin(x) = 1
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Find x when sin of x is 1.", slm)
        assertEquals(1, slm.callCount)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, res.answerCard.fallbackReason)
        assertEquals("WP_PARSE_FAILED", res.debugTrace.wordProblemTrace?.internalSubcode)
        assertTrue(res.answerCard.citations.isNotEmpty())
    }

    @Test
    fun `hallucinated number not in question is rejected`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    2x + 99 = 11
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, res.answerCard.fallbackReason)
        assertEquals("WP_SANITY_NUMBERS", res.debugTrace.wordProblemTrace?.internalSubcode)
        assertEquals(false, res.debugTrace.wordProblemTrace?.sanityChecks?.get("numbers_in_question"))
    }

    @Test
    fun `undeclared unknown is rejected`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: y
                    equations:
                    2x + 3 = 11
                    ask: y
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, res.answerCard.fallbackReason)
        assertEquals("WP_SANITY_UNKNOWNS", res.debugTrace.wordProblemTrace?.internalSubcode)
    }

    @Test
    fun `how many with negative or fractional result is rejected`() {
        val slmNegative = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    x + 10 = 3
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val resNeg = runWithSlm("There are 10 apples and 3 left. How many apples were added?", slmNegative)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, resNeg.answerCard.fallbackReason)
        assertEquals("WP_SANITY_HOW_MANY", resNeg.debugTrace.wordProblemTrace?.internalSubcode)

        val slmFrac = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    2x = 5
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val resFrac = runWithSlm("Twice the pens is 5. How many pens are there?", slmFrac)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, resFrac.answerCard.fallbackReason)
        assertEquals("WP_SANITY_HOW_MANY", resFrac.debugTrace.wordProblemTrace?.internalSubcode)
    }

    @Test
    fun `engine verification failure is rejected`() {
        val failingVerifier = object : MathVerifier() {
            override fun verify(task: Task, value: SolvedValue): VerificationResult =
                VerificationResult(method = "forced_fail", passed = false, detail = "forced")
        }
        val engine = MathEngine(verifier = failingVerifier)
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    2x + 3 = 11
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm, engine = engine)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, res.answerCard.fallbackReason)
        assertEquals("WP_VERIFY_FAILED", res.debugTrace.wordProblemTrace?.internalSubcode)
    }

    @Test
    fun `wrong but valid setup always shows My setup line on card`() {
        // Question says "plus 3", SLM writes "2x - 3 = 11" (valid, numbers 2, 3, 11 all in question).
        val slm = FakeWordProblemSlm(
            ArrayDeque(
                listOf(
                    """
                    unknowns: x
                    equations:
                    2x - 3 = 11
                    ask: x
                    """.trimIndent()
                )
            )
        )
        val res = runWithSlm("Twice a number plus 3 is 11. Find the number.", slm)
        assertNull(res.answerCard.fallbackReason)
        assertTrue(res.answerCard.body.startsWith("My setup: 2x - 3 = 11"))
        assertTrue(res.answerCard.body.contains("check that this setup matches"))
        assertTrue(res.answerCard.body.contains("x = 7"))
    }

    @Test
    fun `tamil word problem with allowTamilWordProblems false makes no SLM call`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(listOf("unknowns: x\nequations:\nx = 5\nask: x"))
        )
        val cfg = PipelineConfig(wordProblem = PipelineConfig.WordProblemConfig(allowTamilWordProblems = false))
        val stage = WordProblemStageImpl(slm, MathEngine(), fakeExamples, cfg)
        val q = "ஒரு பேனாவின் விலை 15 ரூபாய் எனில் 7 பேனாக்களின் விலை எவ்வளவு?"
        val analysis = com.education.offlineslm.pipeline.QueryAnalyzer(cfg).analyze(q)
        val out = stage.solveWithTrace(
            com.education.offlineslm.pipeline.RouteRequest(
                question = q,
                activePack = mathPack,
                installedPacks = allPacks,
                analysis = analysis,
            )
        )
        assertEquals(0, slm.callCount)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, out.answerCard.fallbackReason)
        assertEquals("WP_TAMIL_DISABLED", out.trace?.internalSubcode)
    }

    @Test
    fun `timeout and cancel are handled properly`() = runBlocking {
        val slowSlm = FakeWordProblemSlm(
            ArrayDeque(listOf("unknowns: x\nequations:\n2x + 3 = 11\nask: x")),
            delayMs = 500L,
        )
        val shortTimeoutCfg = PipelineConfig(
            wordProblem = PipelineConfig.WordProblemConfig(timeoutMs = 30L)
        )
        val timedOut = Pipeline(
            config = shortTimeoutCfg,
            similarExamplesProvider = fakeExamples,
            wordProblemStage = WordProblemStageImpl(slowSlm, MathEngine(), fakeExamples, shortTimeoutCfg),
        ).runSuspend("Twice a number plus 3 is 11. Find the number.", mathPack, allPacks)
        assertEquals(FallbackReason.UNSUPPORTED_MATH, timedOut.answerCard.fallbackReason)
        assertEquals("WP_TIMEOUT", timedOut.debugTrace.wordProblemTrace?.internalSubcode)

        // Cancellation propagates CancellationException
        val cancelSlm = FakeWordProblemSlm(
            ArrayDeque(listOf("unknowns: x\nequations:\n2x + 3 = 11\nask: x")),
            delayMs = 1_000L,
        )
        val pipeline = Pipeline(
            similarExamplesProvider = fakeExamples,
            wordProblemStage = WordProblemStageImpl(cancelSlm, MathEngine(), fakeExamples),
        )
        val job = async {
            pipeline.runSuspend("Twice a number plus 3 is 11. Find the number.", mathPack, allPacks)
        }
        delay(20L)
        job.cancel()
        var cancelled = false
        try {
            job.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun `golden word-problem questions route to WORD_PROBLEM and reach stage`() {
        val slm = FakeWordProblemSlm(
            ArrayDeque(listOf("unknowns: x\nequations:\n3x = 75\nask: x"))
        )
        val goldenWordProblems = listOf(
            "3 pens cost 15 rupees. How much do 7 pens cost?",
            "5 notebooks cost 75 rupees. How much do 9 notebooks cost?",
            "A train travels 240 km in 4 hours at constant speed. How many km does it travel in 7 hours?",
        )
        for (q in goldenWordProblems) {
            val res = runWithSlm(q, FakeWordProblemSlm(ArrayDeque(listOf("bad"))))
            assertEquals(Route.WORD_PROBLEM, res.debugTrace.route)
            assertNotNull("Expected wordProblemTrace for: $q", res.debugTrace.wordProblemTrace)
        }
    }
}
