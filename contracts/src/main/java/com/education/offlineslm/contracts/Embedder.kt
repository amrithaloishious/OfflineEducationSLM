package com.education.offlineslm.contracts

/**
 * Contract for text embedding models (e.g., Granite Embedding 97M-R2).
 *
 * Implementations (ONNX Runtime on Android, ONNX Runtime Java on desktop)
 * must produce L2-normalized vectors with matching [embedderId] and [dimensions]
 * so pack embeddings built in Python match on-device query embeddings.
 */
interface Embedder {

    /**
     * Compatibility identifier (e.g. `"granite-97m-r2-int8-cls-384"`).
     * Packs store this in `meta.embedder_id`; mismatched packs must be rejected.
     */
    val embedderId: String

    /**
     * Output vector length (384 for Granite 97M-R2).
     */
    val dimensions: Int

    /**
     * Embeds a batch of [texts] into normalized float vectors of size [dimensions].
     */
    suspend fun embed(texts: List<String>): List<FloatArray>

    /**
     * Convenience helper to embed a single query string.
     */
    suspend fun embedQuery(text: String): FloatArray {
        return embed(listOf(text)).first()
    }
}
