package com.education.offlineslm.adapters.embedder

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.education.offlineslm.contracts.Embedder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * On-device [Embedder] powered by ONNX Runtime Mobile (`model.onnx`) and [TokenizerHelper]
 * for **Granite Embedding 97M-R2** (384 dimensions, CLS pooling, L2-normalized, no query prefix).
 *
 * Lazily loads and caches both the ONNX session and HuggingFace tokenizer so repeated queries
 * do not re-initialize native resources.
 */
class OnnxEmbedder(
    private val modelFile: File,
    tokenizerFile: File,
    override val embedderId: String = DEFAULT_EMBEDDER_ID,
    override val dimensions: Int = DEFAULT_DIMENSIONS
) : Embedder, AutoCloseable {

    private val tokenizerHelper = TokenizerHelper(tokenizerFile)
    private val mutex = Mutex()

    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null

    private fun ensureSession(): Pair<OrtEnvironment, OrtSession> {
        val currentEnv = environment
        val currentSession = session
        if (currentEnv != null && currentSession != null) {
            return currentEnv to currentSession
        }

        require(modelFile.exists() && modelFile.length() > 0L) {
            "ONNX model file missing or empty: ${modelFile.absolutePath}"
        }

        val env = OrtEnvironment.getEnvironment()
        val createdSession = try {
            env.createSession(modelFile.absolutePath)
        } catch (t: Throwable) {
            throw IllegalStateException(
                "Failed to load Granite ONNX model '${modelFile.absolutePath}': ${t.message}",
                t
            )
        }
        environment = env
        session = createdSession
        return env to createdSession
    }

    override suspend fun embed(texts: List<String>): List<FloatArray> = withContext(Dispatchers.Default) {
        if (texts.isEmpty()) return@withContext emptyList()

        mutex.withLock {
            val (env, activeSession) = withContext(Dispatchers.IO) {
                ensureSession()
            }

            texts.map { text ->
                val encoded = tokenizerHelper.encode(text)
                val inputShape = longArrayOf(1L, encoded.inputIds.size.toLong())

                val idsTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(encoded.inputIds),
                    inputShape
                )
                val maskTensor = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(encoded.attentionMask),
                    inputShape
                )

                try {
                    val inputs = mapOf(
                        "input_ids" to idsTensor,
                        "attention_mask" to maskTensor
                    )
                    val results = activeSession.run(inputs)
                    try {
                        val outputTensor = results[0] as OnnxTensor
                        @Suppress("UNCHECKED_CAST")
                        val output = outputTensor.value as Array<Array<FloatArray>>
                        // CLS pooling: first token embedding [batch=0][token=0]
                        val clsEmbedding = output[0][0]
                        require(clsEmbedding.size == dimensions) {
                            "Expected $dimensions embedding dims, got ${clsEmbedding.size}"
                        }
                        l2Normalize(clsEmbedding)
                    } finally {
                        results.close()
                    }
                } finally {
                    idsTensor.close()
                    maskTensor.close()
                }
            }
        }
    }

    override fun close() {
        session?.close()
        session = null
        environment = null
        tokenizerHelper.close()
    }

    companion object {
        const val DEFAULT_EMBEDDER_ID = "granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)"
        const val DEFAULT_DIMENSIONS = 384

        /**
         * L2-normalizes [vector] so cosine similarity equals dot product.
         */
        fun l2Normalize(vector: FloatArray): FloatArray {
            var normSq = 0.0
            for (v in vector) {
                normSq += v.toDouble() * v.toDouble()
            }
            if (normSq == 0.0) return vector.copyOf()
            val invNorm = 1.0 / sqrt(normSq)
            return FloatArray(vector.size) { i -> (vector[i] * invNorm).toFloat() }
        }

        /**
         * Copies `model.onnx` and `tokenizer.json` from Android assets to [targetDir] if not
         * already present, then returns an [OnnxEmbedder] pointing to those files.
         */
        suspend fun fromAssets(
            context: Context,
            modelAssetName: String = "model.onnx",
            tokenizerAssetName: String = "tokenizer.json",
            targetDir: File = context.filesDir,
            embedderId: String = DEFAULT_EMBEDDER_ID
        ): OnnxEmbedder = withContext(Dispatchers.IO) {
            val modelFile = copyAssetIfMissing(context, modelAssetName, File(targetDir, modelAssetName))
            val tokenizerFile = copyAssetIfMissing(context, tokenizerAssetName, File(targetDir, tokenizerAssetName))
            OnnxEmbedder(
                modelFile = modelFile,
                tokenizerFile = tokenizerFile,
                embedderId = embedderId
            )
        }

        fun ensureTokenizerFromAssets(
            context: Context,
            tokenizerAssetName: String = "tokenizer.json",
            targetDir: File = context.filesDir
        ): File = copyAssetIfMissing(context, tokenizerAssetName, File(targetDir, tokenizerAssetName))

        private fun copyAssetIfMissing(
            context: Context,
            assetName: String,
            destination: File
        ): File {
            if (destination.exists() && destination.length() > 0L) return destination
            destination.parentFile?.mkdirs()
            val tempFile = File(destination.parentFile, "${destination.name}.tmp")
            context.assets.open(assetName).use { input ->
                tempFile.outputStream().buffered().use { output ->
                    input.copyTo(output, bufferSize = 1024 * 1024)
                }
            }
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
            return destination
        }
    }
}
