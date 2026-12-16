import answer.ConversationContext
import contracts.ScoredChunk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ConversationContextTest {
    private val sampleChunk = ScoredChunk(
        chunkId = "math10_c02_s04",
        text = "A linear equation in two variables has infinitely many solutions.",
        headingPath = "Chapter 2 > Linear Equations",
        page = 13,
        keywordScore = 0.9,
        vectorScore = 0.85,
    )

    private val lastTurn = ConversationContext.Turn(
        question = "Solve the equation: x+2y=12",
        answer = "We can rearrange it to x = 12 - 2y.",
        passages = listOf(sampleChunk),
    )

    @Test
    fun `continuation phrases resolve to Continue when previous turn exists`() {
        val r1 = ConversationContext.resolve("Continue", lastTurn)
        assertIs<ConversationContext.Resolution.Continue>(r1)

        val r2 = ConversationContext.resolve("continue, complete the solution", lastTurn)
        assertIs<ConversationContext.Resolution.Continue>(r2)
        assertEquals(lastTurn.question, r2.turn.question)
    }

    @Test
    fun `continuation phrase without previous turn resolves to MissingPreviousTurn`() {
        val r = ConversationContext.resolve("continue", null)
        assertIs<ConversationContext.Resolution.MissingPreviousTurn>(r)
    }

    @Test
    fun `short follow-ups rewrite query with previous question topic`() {
        val r1 = ConversationContext.resolve("explain more", lastTurn)
        val rewritten1 = assertIs<ConversationContext.Resolution.RewrittenQuery>(r1)
        assertTrue(rewritten1.query.contains("Solve the equation: x+2y=12"))
        assertTrue(rewritten1.query.contains("explain more"))

        val r2 = ConversationContext.resolve("why?", lastTurn)
        val rewritten2 = assertIs<ConversationContext.Resolution.RewrittenQuery>(r2)
        assertTrue(rewritten2.query.contains("Solve the equation: x+2y=12"))
    }

    @Test
    fun `standalone questions resolve to DirectQuery`() {
        val r = ConversationContext.resolve("What is a prime number?", lastTurn)
        val direct = assertIs<ConversationContext.Resolution.DirectQuery>(r)
        assertEquals("What is a prime number?", direct.query)
    }
}
