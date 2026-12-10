package com.education.offlineslm.contracts

/**
 * Produces L2-normalised 384-dim embeddings (CLS pooling, no query prefix).
 */
interface Embedder {
    val embedderId: String
    val dimension: Int get() = 384
    suspend fun embed(texts: List<String>): List<FloatArray>
}
