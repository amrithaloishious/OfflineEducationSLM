import answer.AnswerServiceV1
import contracts.AnswerEvent
import contracts.Retriever
import contracts.ScoredChunk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import stubs.FakeGenerator
import stubs.FakeRetriever
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AnswerServiceV1Test {
    private val neverRetrieve = object : Retriever {
        override fun search(question: String, packId: String, k: Int): List<ScoredChunk> =
            error("retrieval must not be called for calculator questions")
    }
    private val generator = FakeGenerator(delayMs = 0)

    @Test fun `calculator question never touches retrieval or the model`() = runBlocking<Unit> {
        val events = AnswerServiceV1(neverRetrieve, generator).answer("What is 15% of 240?", "math10").toList()
        assertEquals(listOf<AnswerEvent>(AnswerEvent.CalculatorResult("15% of 240", "36")), events)
    }

    @Test fun `math error is shown as a calculator result`() = runBlocking<Unit> {
        val events = AnswerServiceV1(neverRetrieve, generator).answer("What is 5/0?", "math10").toList()
        assertEquals(1, events.size)
        val e = events.single() as AnswerEvent.CalculatorResult
        assertTrue(e.result.contains("zero", ignoreCase = true))
    }

    @Test fun `concept question takes the retrieval path`() = runBlocking<Unit> {
        val events = AnswerServiceV1(FakeRetriever(), generator).answer("What is the HCF of 12 and 18?", "math10").toList()
        assertIs<AnswerEvent.Retrieving>(events.first())
        assertIs<AnswerEvent.Passages>(events[1])
        assertIs<AnswerEvent.Done>(events.last())
    }

    @Test fun `broken expression falls back to retrieval`() = runBlocking<Unit> {
        val events = AnswerServiceV1(FakeRetriever(), generator).answer("5 +", "math10").toList()
        assertIs<AnswerEvent.Retrieving>(events.first())
    }

    @Test fun `blank question is refused`() = runBlocking<Unit> {
        val events = AnswerServiceV1(neverRetrieve, generator).answer("   ", "math10").toList()
        assertEquals(listOf<AnswerEvent>(AnswerEvent.Refused("empty_question")), events)
    }
}
