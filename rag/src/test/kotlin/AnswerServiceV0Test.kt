import answer.AnswerServiceV0
import contracts.AnswerEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import stubs.FakeGenerator
import stubs.FakeRetriever
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AnswerServiceV0Test {
    private val service = AnswerServiceV0(FakeRetriever(), FakeGenerator(delayMs = 0))

    @Test
    fun `happy path emits events in order`() = runBlocking<Unit> {
        val events = service.answer("What is the HCF of 12 and 18?", "math10").toList()
        assertIs<AnswerEvent.Retrieving>(events.first())
        assertIs<AnswerEvent.Passages>(events[1])
        assertTrue(events.subList(2, events.size - 1).isNotEmpty())
        assertTrue(events.subList(2, events.size - 1).all { it is AnswerEvent.Token })
        assertIs<AnswerEvent.Done>(events.last())
    }

    @Test
    fun `citations come from supplied chunks`() = runBlocking<Unit> {
        val done = service.answer("What is the HCF of 12 and 18?", "math10").toList().last() as AnswerEvent.Done
        assertTrue("math10_c01_s03" in done.citations)
    }

    @Test
    fun `no match gives Fallback and no tokens`() = runBlocking<Unit> {
        val events = service.answer("zzzz qqqq", "math10").toList()
        assertEquals(2, events.size)
        assertIs<AnswerEvent.Retrieving>(events[0])
        assertIs<AnswerEvent.Fallback>(events[1])
    }
}
