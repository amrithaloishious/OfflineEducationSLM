package com.vector

import com.education.offlineslm.contracts.VectorIndex
import com.education.offlineslm.contracts.VectorSearchResult
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.math.sqrt

/**
 * One stored chunk embedding in memory.
 */
data class VectorEntry(
    val chunkId: String,
    val text: String = "",
    val embedding: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VectorEntry) return false
        return chunkId == other.chunkId &&
            text == other.text &&
            embedding.contentEquals(other.embedding)
    }

    override fun hashCode(): Int {
        var result = chunkId.hashCode()
        result = 31 * result + text.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}

/**
 * In-memory brute-force vector index implementing [VectorIndex].
 *
 * Assumes L2-normalized embeddings (per C2 Embedder contract), so cosine similarity
 * simplifies to a fast dot product. For packs of a few thousand chunks, this runs in
 * milliseconds on mobile without needing native SQLite extensions.
 */
class BruteforceIndex(
    initialEntries: List<VectorEntry> = emptyList(),
    private val normalizeOnInsert: Boolean = false
) : VectorIndex {

    private val entries = mutableListOf<VectorEntry>()
    private var dimensions: Int? = null

    init {
        if (initialEntries.isNotEmpty()) {
            addAll(initialEntries)
        }
    }

    val size: Int
        get() = entries.size

    fun add(entry: VectorEntry) {
        val vector = if (normalizeOnInsert) normalizeL2(entry.embedding) else entry.embedding
        val expectedDims = dimensions ?: vector.size.also {
            require(it > 0) { "Embedding must not be empty" }
            dimensions = it
        }
        require(vector.size == expectedDims) {
            "Expected $expectedDims dimensions, got ${vector.size} for chunk '${entry.chunkId}'"
        }
        entries.add(entry.copy(embedding = vector))
    }

    fun addAll(newEntries: Iterable<VectorEntry>) {
        for (entry in newEntries) {
            add(entry)
        }
    }

    fun clear() {
        entries.clear()
        dimensions = null
    }

    override suspend fun search(
        embedding: FloatArray,
        limit: Int
    ): List<VectorSearchResult> {
        if (limit <= 0 || entries.isEmpty()) return emptyList()

        val expectedDims = dimensions ?: return emptyList()
        require(embedding.size == expectedDims) {
            "Query embedding has ${embedding.size} dimensions, index expects $expectedDims"
        }

        // Min-heap ordered by lowest score first so we keep only the top `limit` results.
        val topK = PriorityQueue<VectorSearchResult>(limit, compareBy { it.score })

        for (entry in entries) {
            val score = dotProduct(embedding, entry.embedding)
            if (topK.size < limit) {
                topK.add(VectorSearchResult(entry.chunkId, entry.text, score))
            } else if (score > topK.peek().score) {
                topK.poll()
                topK.add(VectorSearchResult(entry.chunkId, entry.text, score))
            }
        }

        return topK.sortedByDescending { it.score }
    }

    companion object {

        fun dotProduct(a: FloatArray, b: FloatArray): Float {
            var sum = 0f
            for (i in a.indices) {
                sum += a[i] * b[i]
            }
            return sum
        }

        fun normalizeL2(vector: FloatArray): FloatArray {
            var normSq = 0f
            for (v in vector) {
                normSq += v * v
            }
            if (normSq == 0f) return vector.copyOf()
            val invNorm = 1f / sqrt(normSq)
            return FloatArray(vector.size) { i -> vector[i] * invNorm }
        }

        /**
         * Decodes a little-endian IEEE-754 float BLOB (as written by Python/NumPy `<f4`)
         * from SQLite `chunk_vec.embedding` into a [FloatArray].
         */
        fun floatArrayFromLittleEndianBytes(bytes: ByteArray): FloatArray {
            require(bytes.size % 4 == 0) {
                "Embedding BLOB byte length (${bytes.size}) must be a multiple of 4"
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 4) { buffer.float }
        }
    }
}
