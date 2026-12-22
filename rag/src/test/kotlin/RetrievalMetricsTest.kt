import eval.RetrievalMetrics
import org.junit.Assert.assertEquals
import org.junit.Test

class RetrievalMetricsTest {

    @Test
    fun `recall precision hitRate and ndcg match standard IR formulas`() {
        val gold = setOf("c1", "c3")
        val retrieved = listOf("c1", "c2", "c3", "c4", "c5")

        val m = RetrievalMetrics.scoreQuery(retrieved, gold)
        assertEquals(1.0, m.recallAt4, 1e-6)
        assertEquals(1.0, m.recallAt10, 1e-6)
        assertEquals(0.5, m.precisionAt4, 1e-6)
        assertEquals(0.2, m.precisionAt10, 1e-6)
        assertEquals(1.0, m.hitRateAt4, 1e-6)
        // DCG@4 = 1/log2(2) + 1/log2(4) = 1.0 + 0.5 = 1.5
        // IDCG@4 = 1/log2(2) + 1/log2(3) = 1.0 + 0.63092975 = 1.63092975
        assertEquals(1.5 / 1.6309297535714575, m.ndcgAt4, 1e-6)
        assertEquals(m.ndcgAt4, m.ndcgAt10, 1e-6)
    }

    @Test
    fun `abstention accuracy counts true abstentions and true answers`() {
        val summary = RetrievalMetrics.scoreAbstention(
            listOf(
                true to false,  // in-scope answered
                true to true,   // in-scope falsely refused
                false to true,  // OOS abstained
                false to false, // OOS leaked
            )
        )
        assertEquals(4, summary.total)
        assertEquals(0.5, summary.abstentionAccuracy, 1e-6)
        assertEquals(0.5, summary.oosRecall, 1e-6)
        assertEquals(0.5, summary.falseRefusalRate, 1e-6)
    }
}
