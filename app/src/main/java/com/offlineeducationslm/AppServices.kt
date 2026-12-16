package com.offlineeducationslm

import android.content.Context
import answer.AnswerServiceV2
import com.education.offlineslm.adapters.embedder.OnnxEmbedder
import com.education.offlineslm.adapters.llm.LlamaCppGenerator
import com.education.offlineslm.adapters.sqlite.SqlitePackProvider
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.Token
import com.education.offlineslm.rag.ConfidenceGate
import com.education.offlineslm.rag.ConfidenceGateConfig
import com.education.offlineslm.rag.ContractGeneratorBridge
import com.education.offlineslm.rag.ContractRetrieverBridge
import com.education.offlineslm.rag.HybridRetriever
import com.education.offlineslm.rag.StubRetriever
import com.offlineeducationslm.pack.PackLoader
import contracts.AnswerService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

/**
 * Holds and wires the app's offline RAG + Inference components.
 *
 * Gracefully degrades to passage fallback / stub retrieval if model files (`model.onnx`,
 * `tokenizer.json`, `Qwen3-0.6B-Q5_K_M.gguf`) or `.sqlite` packs haven't been
 * pushed to the device yet.
 */
class AppServices(context: Context) {

    private val appContext = context.applicationContext
    val packLoader = PackLoader(appContext)

    private var packProvider: SqlitePackProvider? = null
    private var onnxEmbedder: OnnxEmbedder? = null
    private var llamaGenerator: LlamaCppGenerator? = null

    val hasOnnxEmbedderFiles: Boolean
        get() = File(appContext.filesDir, "model.onnx").exists() &&
            File(appContext.filesDir, "tokenizer.json").exists()

    val hasSlmModelFile: Boolean
        get() = File(appContext.filesDir, LlamaCppGenerator.DEFAULT_MODEL_FILENAME).exists()

    fun createAnswerService(): AnswerService {
        val availablePacks = packLoader.getAvailablePacks()
        availablePacks.forEach { packLoader.ensurePackCopied(it) }

        val embedder: Embedder = if (hasOnnxEmbedderFiles) {
            OnnxEmbedder(
                modelFile = File(appContext.filesDir, "model.onnx"),
                tokenizerFile = File(appContext.filesDir, "tokenizer.json")
            ).also { onnxEmbedder = it }
        } else {
            ZeroFallbackEmbedder()
        }

        val retriever = if (availablePacks.isNotEmpty()) {
            val provider = SqlitePackProvider(packLoader.getPacksDirectory()).also {
                packProvider = it
            }
            val gateConfig = if (hasOnnxEmbedderFiles) {
                ConfidenceGateConfig()
            } else {
                // Allow FTS5-only retrieval when ONNX embedder isn't on device yet.
                ConfidenceGateConfig(minVectorScoreSameLang = 0f, minVectorScoreCrossLang = 0f)
            }
            HybridRetriever(
                embedder = embedder,
                packProvider = provider,
                confidenceGate = ConfidenceGate(gateConfig)
            )
        } else {
            StubRetriever(packLoader.getPacksDirectory())
        }

        val generator: Generator = if (hasSlmModelFile) {
            LlamaCppGenerator(
                modelFile = File(appContext.filesDir, LlamaCppGenerator.DEFAULT_MODEL_FILENAME)
            ).also { llamaGenerator = it }
        } else {
            MissingModelGenerator()
        }

        return AnswerServiceV2(
            retriever = ContractRetrieverBridge(retriever),
            generator = ContractGeneratorBridge(generator)
        )
    }

    fun release() {
        llamaGenerator?.unload()
        onnxEmbedder?.close()
        onnxEmbedder = null
        packProvider?.close()
        packProvider = null
    }

    private class ZeroFallbackEmbedder : Embedder {
        override val embedderId: String = OnnxEmbedder.DEFAULT_EMBEDDER_ID
        override val dimensions: Int = OnnxEmbedder.DEFAULT_DIMENSIONS
        override suspend fun embed(texts: List<String>): List<FloatArray> =
            texts.map { FloatArray(dimensions) }
    }

    private class MissingModelGenerator : Generator {
        override val maxContext: Int = 2048
        override fun countTokens(text: String): Int = maxOf(1, (text.length + 3) / 4)
        override fun generate(prompt: String, params: GenerationParams): Flow<Token> = flow {
            throw GenerationOutOfMemoryException(
                "SLM model (${LlamaCppGenerator.DEFAULT_MODEL_FILENAME}) not found on device; showing retrieved passages."
            )
        }
    }
}
