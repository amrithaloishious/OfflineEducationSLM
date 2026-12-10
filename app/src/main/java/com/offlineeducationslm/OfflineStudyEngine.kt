package com.offlineeducationslm

import android.content.Context
import com.education.offlineslm.adapters.embedder.OnnxEmbedder
import com.education.offlineslm.adapters.llm.LlamaCppGenerator
import com.education.offlineslm.adapters.sqlite.SqlitePackStore
import com.education.offlineslm.contracts.AnswerEvent
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.rag.HybridRetriever
import com.education.offlineslm.rag.OfflineOrchestrator
import com.education.offlineslm.rag.PromptBuilder
import com.offlineeducationslm.pack.PackLoader
import com.vector.BruteforceIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.Closeable

data class EngineStatus(
    val ready: Boolean = false,
    val packName: String = "No pack found",
    val slmLoaded: Boolean = false,
    val embedderLoaded: Boolean = false,
    val vectorCount: Int = 0,
    val statusMessage: String = "Initializing offline models..."
)

class OfflineStudyEngine(context: Context) : Closeable {

    private val loader = PackLoader(context.applicationContext)

    private var packStore: SqlitePackStore? = null
    private var vectorIndex: BruteforceIndex? = null
    private var embedder: OnnxEmbedder? = null
    private var generator: LlamaCppGenerator? = null
    private var orchestrator: OfflineOrchestrator? = null

    @Volatile
    var status: EngineStatus = EngineStatus()
        private set

    suspend fun initialize(): EngineStatus = withContext(Dispatchers.IO) {
        val packs = loader.getAvailablePacks()
        val packFile = packs.firstOrNull()
        if (packFile == null) {
            status = EngineStatus(
                ready = false,
                packName = "None",
                statusMessage = "No .sqlite pack found in files/packs/"
            )
            return@withContext status
        }

        val store = SqlitePackStore(packFile.absolutePath)
        packStore = store
        val meta = store.getMeta()
        val packId = meta["pack_id"] ?: packFile.nameWithoutExtension
        val packVersion = meta["version"] ?: "1.0.0"

        val vecIndex = BruteforceIndex()
        vectorIndex = vecIndex
        val vectors = store.loadAllVectors()
        if (vectors.isNotEmpty()) {
            vecIndex.load(vectors)
        }

        var onnxEmbedder: Embedder? = null
        val embedderFiles = loader.findEmbedderFiles()
        if (embedderFiles != null && vectors.isNotEmpty()) {
            try {
                onnxEmbedder = OnnxEmbedder(
                    onnxModelPath = embedderFiles.first.absolutePath,
                    tokenizerJsonPath = embedderFiles.second.absolutePath
                ).also { embedder = it }
            } catch (_: Throwable) {
                onnxEmbedder = null
            }
        }

        var slmGen: Generator? = null
        val modelCfg = loader.readModelsJson().firstOrNull()
        val llmFile = loader.findLlmModelFile(modelCfg?.file ?: "qwen3-0.6b-q5.gguf")
        if (llmFile != null) {
            try {
                val promptBuilder = PromptBuilder()
                slmGen = LlamaCppGenerator(
                    modelPath = llmFile.absolutePath,
                    staticPrefix = promptBuilder.staticSystemPrefix(strict = false),
                    maxContext = 2048,
                    threads = 6
                ).also { generator = it }
            } catch (_: Throwable) {
                slmGen = null
            }
        }

        val retriever = HybridRetriever(
            packStore = store,
            keywordIndex = store,
            vectorIndex = vecIndex,
            embedder = onnxEmbedder
        )

        orchestrator = OfflineOrchestrator(
            packStore = store,
            retriever = retriever,
            generator = slmGen,
            packVersion = packVersion,
            modelId = modelCfg?.id ?: "qwen3-0.6b-q5",
            hasVectors = { vecIndex.size() > 0 && onnxEmbedder != null }
        )

        status = EngineStatus(
            ready = true,
            packName = packId,
            slmLoaded = slmGen != null,
            embedderLoaded = onnxEmbedder != null,
            vectorCount = vecIndex.size(),
            statusMessage = buildString {
                append("Pack: $packId")
                append(if (slmGen != null) " · Qwen3-0.6B Ready" else " · Lite Mode (BM25)")
            }
        )
        status
    }

    fun ask(question: String, liteMode: Boolean): Flow<AnswerEvent> {
        val orch = orchestrator
            ?: return flow { emit(AnswerEvent.Refused(status.statusMessage)) }
        return orch.answer(question, status.packName, liteMode = liteMode)
    }

    fun releaseLlm() {
        try { generator?.close() } catch (_: Exception) {}
        generator = null
    }

    override fun close() {
        releaseLlm()
        try { embedder?.close() } catch (_: Exception) {}
        try { packStore?.close() } catch (_: Exception) {}
        embedder = null
        packStore = null
        orchestrator = null
    }
}
