package com.education.offlineslm.adapters.embedder

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.education.offlineslm.contracts.Embedder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * ONNX Runtime embedder for Granite 97M R2 (int8 ONNX).
 * Settings: CLS pooling, L2-normalised 384-dim vectors, no query prefix.
 * Includes a 50-entry LRU cache for recent query vectors.
 */
class OnnxEmbedder(
    private val onnxModelPath: String,
    private val tokenizerJsonPath: String,
    override val embedderId: String = "granite-97m-r2-onnx",
    override val dimension: Int = 384
) : Embedder, Closeable {

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val session: OrtSession by lazy {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        env.createSession(onnxModelPath, opts)
    }
    private val tokenizer: TokenizerHelper by lazy {
        TokenizerHelper(tokenizerJsonPath)
    }

    private val cacheLock = Any()
    private val queryCache = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean {
            return size > 50
        }
    }

    override suspend fun embed(texts: List<String>): List<FloatArray> = withContext(Dispatchers.Default) {
        texts.map { text ->
            synchronized(cacheLock) {
                queryCache[text]?.let { return@map it.copyOf() }
            }
            val vector = embedSingle(text)
            synchronized(cacheLock) {
                queryCache[text] = vector.copyOf()
            }
            vector
        }
    }

    private fun embedSingle(text: String): FloatArray {
        val tokenized = tokenizer.encode(text)
        val seqLen = tokenized.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        val inputNames = session.inputNames
        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            inputs["input_ids"] = OnnxTensor.createTensor(
                env, LongBuffer.wrap(tokenized.inputIds), shape
            )
            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(tokenized.attentionMask), shape
                )
            }
            if ("token_type_ids" in inputNames) {
                val zeros = LongArray(tokenized.inputIds.size)
                inputs["token_type_ids"] = OnnxTensor.createTensor(
                    env, LongBuffer.wrap(zeros), shape
                )
            }

            session.run(inputs).use { result ->
                // First output is last_hidden_state: [1, seqLen, 384] or sentence_embedding: [1, 384]
                val rawValue = result[0].value
                val cls = when (rawValue) {
                    is Array<*> -> {
                        val batch0 = rawValue[0]
                        when (batch0) {
                            is Array<*> -> (batch0[0] as FloatArray).copyOf(dimension)
                            is FloatArray -> batch0.copyOf(dimension)
                            else -> FloatArray(dimension)
                        }
                    }
                    else -> FloatArray(dimension)
                }
                return l2Normalize(cls)
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    override fun close() {
        try { session.close() } catch (_: Exception) {}
        try { tokenizer.close() } catch (_: Exception) {}
    }

    companion object {
        fun l2Normalize(vec: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vec) sumSq += (v * v).toDouble()
            val norm = sqrt(sumSq).toFloat()
            if (norm > 1e-12f) {
                for (i in vec.indices) vec[i] /= norm
            }
            return vec
        }
    }
}
