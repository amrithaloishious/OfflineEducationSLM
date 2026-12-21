import answer.AnswerServiceV2
import answer.CalculationContext
import answer.ConfidenceConfig
import answer.ConfidenceGate
import contracts.AnswerEvent
import contracts.GenParams
import contracts.Generator
import contracts.ScoredChunk
import guard.OutputGuard
import guard.OutputGuardResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import stubs.FakeRetriever
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OutputGuardTest {
    private val chunk = FakeRetriever.defaultChunks.first()

    @Test
    fun `grounded answer passes output guard with chunk citations`() {
        val guard = OutputGuard()
        val result = guard.check("The HCF of 12 and 18 is 6 because 6 divides both exactly.", listOf(chunk))
        assertEquals(OutputGuardResult.Passed(listOf("math10_c01_s03")), result)
    }

    @Test
    fun `ungrounded, empty, or declined answers fail output guard`() {
        val guard = OutputGuard()
        assertIs<OutputGuardResult.Failed>(guard.check("", listOf(chunk)))
        assertIs<OutputGuardResult.Failed>(guard.check("I cannot find it in the textbook.", listOf(chunk)))
        assertIs<OutputGuardResult.Failed>(guard.check("Bananas are yellow tropical fruits.", listOf(chunk)))
        assertIs<OutputGuardResult.Failed>(guard.check("The HCF is 6.", emptyList()))
    }

    @Test
    fun `AnswerServiceV2 retries once on output guard failure and succeeds when retry is grounded`() = runBlocking<Unit> {
        var calls = 0
        val retrySucceedsGen = object : Generator {
            override fun generate(prompt: String, params: GenParams): Flow<String> = flow {
                calls++
                if (calls == 1) {
                    emit("Bananas are yellow tropical fruits.")
                } else {
                    emit("The HCF of 12 and 18 is 6.")
                }
            }

            override fun countTokens(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }
        }

        val service = AnswerServiceV2(FakeRetriever(), retrySucceedsGen)
        val events = service.answer("Explain Euclid's division lemma for 12 and 18", "math10").toList()

        assertEquals(2, calls)
        val done = assertIs<AnswerEvent.Done>(events.last())
        assertEquals(listOf("math10_c01_s03"), done.citations)
    }

    @Test
    fun `AnswerServiceV2 falls back after retry-once still fails output guard`() = runBlocking<Unit> {
        var calls = 0
        val alwaysHallucinatesGen = object : Generator {
            override fun generate(prompt: String, params: GenParams): Flow<String> = flow {
                calls++
                emit("Completely unrelated hallucination about astronomy and galaxies.")
            }

            override fun countTokens(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }
        }

        val service = AnswerServiceV2(FakeRetriever(), alwaysHallucinatesGen)
        val events = service.answer("Explain Euclid's division lemma for 12 and 18", "math10").toList()

        assertEquals(2, calls)
        val fallback = assertIs<AnswerEvent.Fallback>(events.last())
        assertTrue(fallback.reason.startsWith("output_guard_"))
        assertEquals(listOf(chunk), fallback.passages)
    }

    @Test
    fun `confidence gate applies separate same-language and cross-lingual thresholds`() {
        val gate = ConfidenceGate(
            ConfidenceConfig(
                topK = 4,
                sameLanguageMinVectorScore = 0.25,
                sameLanguageMinKeywordScore = 0.10,
                crossLingualMinVectorScore = 0.20,
            ),
        )
        val borderlineChunk = ScoredChunk(
            chunkId = "c1",
            text = "Sample passage",
            headingPath = "Unit 1",
            page = 1,
            keywordScore = 0.0,
            vectorScore = 0.22,
        )

        assertFalse(gate.isConfident(listOf(borderlineChunk), isCrossLingual = false))
        assertTrue(gate.isConfident(listOf(borderlineChunk), isCrossLingual = true))
    }

    @Test
    fun `AnswerServiceV2 falls back with low_confidence when retriever scores are below threshold`() = runBlocking<Unit> {
        val weakChunk = ScoredChunk("math10_c99", "Weak match for Euclid", "Misc", 1, keywordScore = 0.0, vectorScore = 0.05)
        val service = AnswerServiceV2(FakeRetriever(listOf(weakChunk)), stubs.FakeGenerator(delayMs = 0))
        val events = service.answer("Explain Euclid's division lemma for 12 and 18", "math10").toList()

        assertIs<AnswerEvent.Retrieving>(events[0])
        val fallback = assertIs<AnswerEvent.Fallback>(events[1])
        assertEquals("low_confidence", fallback.reason)
        assertEquals(listOf(weakChunk), fallback.passages)
    }

    @Test
    fun `output guard enforces Tamil reply when requireTamil is true and handles cross-lingual chunks`() {
        val guard = OutputGuard()
        val tamilChunk = ScoredChunk(
            chunkId = "tam10_c01_s01",
            text = "ஒளிச்சேர்க்கை மூலம் தாவரங்கள் உணவு தயாரிக்கின்றன.",
            headingPath = "அறிவியல்",
            page = 12,
            keywordScore = 0.8,
            vectorScore = 0.9,
        )

        assertEquals(
            OutputGuardResult.Failed("not_in_tamil"),
            guard.check("The HCF of 12 and 18 is 6.", listOf(chunk), requireTamil = true),
        )
        assertEquals(
            OutputGuardResult.Failed("model_declined"),
            guard.check("பாடப்புத்தகத்தில் இதற்கான விடை கிடைக்கவில்லை.", listOf(tamilChunk), requireTamil = true),
        )
        assertEquals(
            OutputGuardResult.Passed(listOf(tamilChunk.chunkId)),
            guard.check("ஒளிச்சேர்க்கை மூலம் தாவரங்கள் தமக்கான உணவைத் தயாரிக்கின்றன.", listOf(tamilChunk), requireTamil = true),
        )
        // Cross-lingual: English chunk explained in Tamil preserving grounded numbers
        assertEquals(
            OutputGuardResult.Passed(listOf(chunk.chunkId)),
            guard.check("12 மற்றும் 18 ஆகியவற்றின் மீப்பெரு பொது வகுத்தி 6 ஆகும்.", listOf(chunk), requireTamil = true),
        )
        // Cross-lingual: Tamil chunk answered in English (e.g. "What is meant by கழனி?")
        assertEquals(
            OutputGuardResult.Passed(listOf(tamilChunk.chunkId)),
            guard.check("Photosynthesis is the process by which plants make food.", listOf(tamilChunk), requireTamil = false),
        )
        // Cross-lingual hallucination with fabricated numbers or ungrounded claims must fail
        assertEquals(
            OutputGuardResult.Failed("ungrounded_numbers"),
            guard.check("பூமியின் விட்டம் 12742 கிலோமீட்டர் ஆகும்.", listOf(chunk), requireTamil = true),
        )
        assertEquals(
            OutputGuardResult.Failed("low_cross_script_grounding"),
            guard.check("சூரிய ஒளி மூலம் தாவரங்கள் வளர்கின்றன.", listOf(chunk), requireTamil = true),
        )
    }

    @Test
    fun `output guard requires both minimum overlap count and ratio, blocks ID leaks, and validates calculation tool results`() {
        val guard = OutputGuard(minOverlapTokens = 2, minOverlapRatio = 0.15)
        // 2 overlapping words ("HCF", "numbers") out of 25 content words -> ratio 0.08 < 0.15 -> fails
        val bloated = "HCF numbers appear here alongside astronomy planets rockets galaxies oceans rivers mountains forests deserts volcanos clouds rainbows comets meteors asteroids satellites orbits moons stars"
        assertEquals(
            OutputGuardResult.Failed("low_grounding_overlap"),
            guard.check(bloated, listOf(chunk)),
        )

        // Internal chunk ID leakage must be rejected
        assertEquals(
            OutputGuardResult.Failed("internal_id_leaked"),
            guard.check("According to math10_c01_s03, the HCF of 12 and 18 is 6.", listOf(chunk)),
        )

        // Calculation tool grounding: altering or omitting result fails; preserving passes
        val calc = CalculationContext(expression = "15% of 240", result = "36", steps = listOf("0.15 * 240 = 36"))
        assertEquals(
            OutputGuardResult.Failed("missing_calculation_result"),
            guard.check("15% of 240 equals 42.", emptyList(), calculation = calc),
        )
        assertEquals(
            OutputGuardResult.Passed(emptyList()),
            guard.check("15% of 240 is 36.", emptyList(), calculation = calc),
        )
    }

    @Test
    fun `output guard allows uncited direct math answers when enabled while still blocking leaks and refusals`() {
        val guard = OutputGuard()
        assertEquals(
            OutputGuardResult.Passed(emptyList()),
            guard.check(
                "Multiples of 6 are 6, 12, 18, 24, and 30.",
                emptyList(),
                allowUncitedDirectAnswer = true,
            ),
        )
        assertEquals(
            OutputGuardResult.Failed("model_declined"),
            guard.check(
                "I cannot find enough information in the textbook.",
                emptyList(),
                allowUncitedDirectAnswer = true,
            ),
        )
        assertEquals(
            OutputGuardResult.Failed("internal_id_leaked"),
            guard.check(
                "See math10_c01_s03 for multiples of 6.",
                emptyList(),
                allowUncitedDirectAnswer = true,
            ),
        )
    }
}
