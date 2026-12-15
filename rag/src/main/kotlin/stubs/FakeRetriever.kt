package stubs

import contracts.Retriever
import contracts.ScoredChunk

/** Tiny hand-made "pack". Returns chunks sharing words with the question, or an empty list. */
class FakeRetriever(private val chunks: List<ScoredChunk> = defaultChunks) : Retriever {
    override fun search(question: String, packId: String, k: Int): List<ScoredChunk> {
        val words = tokenize(question)
        if (words.isEmpty()) return emptyList()
        return chunks
            .map { chunk ->
                val chunkWords = tokenize(chunk.text)
                chunk to words.count { it in chunkWords }
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(k)
            .map { it.first }
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(WORD_SPLIT)
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()

    companion object {
        private val WORD_SPLIT = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val STOP_WORDS = setOf(
            "the", "and", "for", "are", "was", "were", "who", "what", "how", "why",
            "when", "where", "which", "does", "did", "can", "you", "your", "from",
            "with", "that", "this", "have", "has", "not", "into", "is", "in", "of",
            "to", "a", "an", "on", "at", "by", "or", "be", "it", "as",
        )

        val defaultChunks = listOf(
            ScoredChunk("math10_c01_s03", "The HCF of two numbers is the largest number that divides both exactly. The HCF of 12 and 18 is 6.", "Real Numbers > Euclid's Division Lemma", 12, 1.0, 0.8),
            ScoredChunk("math10_c01_s05", "A square root of a number x is a number y such that y times y equals x.", "Real Numbers > Square Roots", 15, 1.0, 0.8),
            ScoredChunk("math10_c02_s01", "A prime number has exactly two factors: 1 and itself.", "Polynomials > Prime Numbers", 22, 1.0, 0.8),
        )
    }
}
