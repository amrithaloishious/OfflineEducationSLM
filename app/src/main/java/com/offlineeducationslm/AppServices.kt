package com.offlineeducationslm

import android.content.Context
import android.util.Log
import com.education.offlineslm.adapters.embedder.OnnxEmbedder
import com.education.offlineslm.adapters.llm.LlamaCppGenerator
import com.education.offlineslm.math.MathEngine
import com.education.offlineslm.math.WordProblemStageImpl
import com.education.offlineslm.contracts.ChatMessage
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.ModelInitializationException
import com.education.offlineslm.pack.KeywordSimilarExamplesProvider
import com.education.offlineslm.pack.PackLoadResult
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.retrieval.ConceptRetrievalStageImpl
import com.education.offlineslm.retrieval.ConceptSlm
import com.education.offlineslm.retrieval.RealPackEvidenceProvider
import com.education.offlineslm.retrieval.SlmGenerationRequest
import com.education.offlineslm.retrieval.SlmGenerationResult
import com.education.offlineslm.retrieval.TextEmbedder
import com.education.offlineslm.tamil.TamilLookupStageImpl
import com.offlineeducationslm.pack.PackLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class ModelRuntimeConfig(
    val id: String = "qwen3-0.6b",
    val file: String = LlamaCppGenerator.DEFAULT_MODEL_FILENAME,
    val contextSize: Int = LlamaCppGenerator.DEFAULT_CONTEXT_SIZE,
    val temperature: Float = 0.7f,
    val topP: Float = 0.8f,
    val topK: Int = 20,
    val maxOutputTokens: Int = 180,
) {
    companion object {
        private val MODELS_BLOCK_REGEX = Regex("\"models\"\\s*:\\s*\\[\\s*\\{(.*?)\\}\\s*\\]", RegexOption.DOT_MATCHES_ALL)

        private fun extractString(block: String, key: String): String? =
            Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(block)?.groupValues?.get(1)

        private fun extractNumber(block: String, key: String): Double? =
            Regex("\"$key\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(block)?.groupValues?.get(1)?.toDoubleOrNull()

        fun parse(jsonText: String): ModelRuntimeConfig {
            val match = MODELS_BLOCK_REGEX.find(jsonText)
                ?: throw IllegalArgumentException("models.json contains no model entries")
            val block = match.groupValues[1]
            val file = extractString(block, "file") ?: LlamaCppGenerator.DEFAULT_MODEL_FILENAME
            require(file == LlamaCppGenerator.DEFAULT_MODEL_FILENAME) {
                "Unexpected SLM model file '$file' in models.json; expected '${LlamaCppGenerator.DEFAULT_MODEL_FILENAME}'"
            }
            return ModelRuntimeConfig(
                id = extractString(block, "id") ?: "qwen3-0.6b",
                file = file,
                contextSize = extractNumber(block, "context_size")?.toInt()
                    ?: LlamaCppGenerator.DEFAULT_CONTEXT_SIZE,
                temperature = extractNumber(block, "temperature")?.toFloat() ?: 0.7f,
                topP = extractNumber(block, "top_p")?.toFloat() ?: 0.8f,
                topK = extractNumber(block, "top_k")?.toInt() ?: 20,
                maxOutputTokens = extractNumber(block, "max_output_tokens")?.toInt() ?: 180,
            )
        }
    }
}

/**
 * Holds and wires the app's offline RAG + Inference components.
 *
 * - Copies bundled Granite `tokenizer.json` from `:adapter-embedder` assets to `filesDir` automatically.
 * - Reads Qwen3 runtime configuration from `assets/models.json` (`Qwen3-0.6B-Q5_K_M.gguf`, `n_ctx=2048`,
 *   `temp=0.7`, `top_p=0.8`, `top_k=20`, `max_output_tokens=180`).
 * - Surfaces explicit initialization errors instead of silently falling back to zero embeddings,
 *   while degrading to passage fallback / stub retrieval if model files aren't on device yet.
 */
class AppServices(context: Context) {

    private val appContext = context.applicationContext
    val packLoader = PackLoader(appContext)

    private var onnxEmbedder: OnnxEmbedder? = null
    private var llamaGenerator: LlamaCppGenerator? = null

    @Volatile
    var embedderInitError: String? = null
        private set

    @Volatile
    var slmInitError: String? = null
        private set

    private val modelConfig: ModelRuntimeConfig by lazy { loadModelConfig() }

    val hasOnnxEmbedderFiles: Boolean
        get() = File(appContext.filesDir, ONNX_MODEL_FILENAME).exists() &&
            File(appContext.filesDir, TOKENIZER_FILENAME).exists()

    val hasSlmModelFile: Boolean
        get() = File(appContext.filesDir, modelConfig.file).let { it.exists() && it.length() > 0L }

    private fun loadModelConfig(): ModelRuntimeConfig {
        return try {
            val text = appContext.assets.open("models.json").bufferedReader().use { it.readText() }
            ModelRuntimeConfig.parse(text)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse models.json: ${t.message}", t)
            slmInitError = "Invalid models.json configuration: ${t.message}"
            ModelRuntimeConfig()
        }
    }

    private val loadedRepositories = linkedMapOf<String, PackRepository>()
    private val packLoadResults = mutableListOf<PackLoadResult>()
    @Volatile
    private var packsInitialized = false

    val hasInvalidPack: Boolean
        get() {
            ensurePacksLoaded()
            return packLoadResults.any { !it.isUsable }
        }

    val packDiagnostics: List<String>
        get() {
            ensurePacksLoaded()
            return packLoadResults.flatMap { res ->
                buildList {
                    add("${res.sourceFileName}: ${res.status}")
                    res.validation.errors.forEach { add("  ERROR: $it") }
                    res.validation.warnings.forEach { add("  WARN: $it") }
                }
            }
        }

    @Synchronized
    private fun ensurePacksLoaded() {
        if (packsInitialized) return
        loadedRepositories.clear()
        packLoadResults.clear()
        val preferred = packLoader.getPreferredAvailablePacks()
        for (packId in preferred) {
            val result = packLoader.openRepository(packId)
            packLoadResults += result
            if (result.isUsable) {
                val meta = result.meta!!
                loadedRepositories[meta.packId] = result.repository!!
                result.validation.warnings.forEach { Log.w(TAG, "${result.sourceFileName}: $it") }
            } else {
                Log.e(TAG, "Pack rejected (${result.sourceFileName}): ${result.validation.errors}")
            }
        }
        packsInitialized = true
    }

    /**
     * Returns [PackInfo] for all valid/adapted installed packs with `subjectKeywords` read directly
     * from pack `meta` (no hardcoded keyword lists).
     */
    fun getInstalledPackInfos(): List<PackInfo> {
        ensurePacksLoaded()
        return loadedRepositories.values.map { it.meta.toPackInfo() }
    }

    /**
     * Warms up the Granite ONNX embedder on a background thread at app launch so concept
     * queries avoid cold-start ONNX session latency. Safely no-ops if model files aren't on device.
     */
    suspend fun warmUpEmbedder() = withContext(Dispatchers.IO) {
        try {
            val embedder = getOrCreateOnnxEmbedder() ?: return@withContext
            embedder.embedQuery("warmup")
        } catch (t: Throwable) {
            val msg = "Granite embedder warmup failed: ${t.message}"
            Log.w(TAG, msg, t)
            embedderInitError = msg
        }
    }

    suspend fun measureEmbedderWarmupMs(): Double = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        warmUpEmbedder()
        (System.nanoTime() - start) / 1_000_000.0
    }

    suspend fun measureSlmLoadMs(): Double? = withContext(Dispatchers.IO) {
        val gen = getOrCreateLlamaGenerator() ?: return@withContext null
        val start = System.nanoTime()
        gen.ensureLoaded()
        (System.nanoTime() - start) / 1_000_000.0
    }

    @Synchronized
    private fun getOrCreateOnnxEmbedder(): OnnxEmbedder? {
        onnxEmbedder?.let { return it }
        val tokenizerFile = try {
            OnnxEmbedder.ensureTokenizerFromAssets(
                context = appContext,
                tokenizerAssetName = TOKENIZER_FILENAME,
                targetDir = appContext.filesDir,
            )
        } catch (t: Throwable) {
            embedderInitError = "Failed to copy Granite tokenizer.json: ${t.message}"
            Log.w(TAG, embedderInitError, t)
            return null
        }
        val modelOnnxFile = File(appContext.filesDir, ONNX_MODEL_FILENAME)
        if (!modelOnnxFile.exists() || modelOnnxFile.length() == 0L) {
            embedderInitError = "Granite ONNX model missing at ${modelOnnxFile.absolutePath}"
            return null
        }
        embedderInitError = null
        return OnnxEmbedder(
            modelFile = modelOnnxFile,
            tokenizerFile = tokenizerFile,
        ).also { onnxEmbedder = it }
    }

    @Synchronized
    private fun getOrCreateLlamaGenerator(): LlamaCppGenerator? {
        llamaGenerator?.let { return it }
        val slmFile = File(appContext.filesDir, modelConfig.file)
        if (!slmFile.exists() || slmFile.length() == 0L) {
            slmInitError = "SLM model (${modelConfig.file}) not found at ${slmFile.absolutePath}"
            return null
        }
        slmInitError = null
        return LlamaCppGenerator(
            modelFile = slmFile,
            maxContext = modelConfig.contextSize,
        ).also { llamaGenerator = it }
    }

    private fun createTextEmbedderAdapter(): TextEmbedder = object : TextEmbedder {
        override val embedderId: String = OnnxEmbedder.DEFAULT_EMBEDDER_ID
        override val dimensions: Int = OnnxEmbedder.DEFAULT_DIMENSIONS
        override val isReady: Boolean
            get() = onnxEmbedder != null || hasOnnxEmbedderFiles

        override suspend fun embedQuery(text: String): FloatArray = withContext(Dispatchers.Default) {
            val embedder = withContext(Dispatchers.IO) { getOrCreateOnnxEmbedder() }
                ?: return@withContext FloatArray(0)
            embedder.embedQuery(text)
        }
    }

    private fun createConceptSlmAdapter(): ConceptSlm = object : ConceptSlm {
        private val genMutex = Mutex()

        override val isAvailable: Boolean
            get() = hasSlmModelFile

        override val isLoaded: Boolean
            get() = llamaGenerator?.isLoaded == true

        override fun countTokens(text: String): Int {
            val gen = llamaGenerator
            if (gen != null) return gen.countTokens(text)
            if (text.isEmpty()) return 0
            var ascii = 0
            var nonAscii = 0
            for (ch in text) {
                if (ch.code < 128) ascii++ else nonAscii++
            }
            return maxOf(1, (ascii + 3) / 4 + nonAscii * 2)
        }

        override suspend fun generate(
            request: SlmGenerationRequest,
            onLoadingChanged: (Boolean) -> Unit,
            onToken: (String) -> Unit,
        ): SlmGenerationResult = genMutex.withLock {
            val generator = withContext(Dispatchers.IO) { getOrCreateLlamaGenerator() }
                ?: throw ModelInitializationException(
                    slmInitError ?: "SLM model (${modelConfig.file}) not found"
                )

            val needsLoad = !generator.isLoaded
            if (needsLoad) {
                onLoadingChanged(true)
            }
            try {
                if (needsLoad) {
                    withContext(Dispatchers.IO) {
                        generator.ensureLoaded()
                    }
                }
                val startNanos = System.nanoTime()
                var firstTokenMs: Double? = null
                val outBuilder = StringBuilder()

                val params = GenerationParams(
                    maxNewTokens = minOf(request.maxNewTokens, modelConfig.maxOutputTokens),
                    temperature = request.temperature,
                    topP = request.topP,
                    topK = request.topK,
                    stopTokens = request.stopTokens,
                    chatMessages = listOf(
                        ChatMessage(role = "system", content = request.systemPrompt),
                        ChatMessage(role = "user", content = request.userPrompt),
                    ),
                    enableThinking = request.enableThinking,
                    grammar = request.grammar,
                )

                onLoadingChanged(false)
                generator.generate(prompt = "", params = params).collect { token ->
                    if (token.text.isNotEmpty()) {
                        if (firstTokenMs == null) {
                            firstTokenMs = (System.nanoTime() - startNanos) / 1_000_000.0
                        }
                        outBuilder.append(token.text)
                        onToken(token.text)
                    }
                }
                val totalMs = (System.nanoTime() - startNanos) / 1_000_000.0
                val promptTokens = generator.countTokens(request.systemPrompt) +
                    generator.countTokens(request.userPrompt)

                SlmGenerationResult(
                    rawText = outBuilder.toString(),
                    firstTokenMs = firstTokenMs ?: totalMs,
                    totalMs = totalMs,
                    promptTokens = promptTokens,
                    generatedTokens = generator.lastGeneratedTokens,
                    stopReason = generator.lastStopReason.name,
                )
            } finally {
                onLoadingChanged(false)
            }
        }
    }

    /**
     * Creates the v3 pipeline with deterministic MathEngine, TamilLookupStageImpl,
     * KeywordSimilarExamplesProvider, RealPackEvidenceProvider, and ConceptRetrievalStageImpl
     * (SLM stays lazy-loaded until PASS or "Try anyway" tap).
     */
    fun createPipeline(
        config: PipelineConfig = PipelineConfig.DEFAULT,
        includeSlm: Boolean = true,
    ): Pipeline {
        ensurePacksLoaded()
        val textEmbedder = createTextEmbedderAdapter()
        val conceptSlm = if (includeSlm) {
            createConceptSlmAdapter()
        } else {
            com.education.offlineslm.retrieval.UnavailableConceptSlm
        }
        val repoProvider: (PackInfo) -> PackRepository? = { pack -> loadedRepositories[pack.id] }
        val evidenceProvider = RealPackEvidenceProvider(
            repositoryProvider = repoProvider,
            embedder = textEmbedder,
            config = config,
        )
        val similarProvider = KeywordSimilarExamplesProvider(
            mathRepositoryProvider = {
                loadedRepositories.values.firstOrNull { it.meta.toPackInfo().isMathPack }
            },
            config = config.tamilLookup,
        )
        val wordProblemStage = WordProblemStageImpl(
            slm = conceptSlm,
            engine = MathEngine(config.mathLimits),
            similarExamplesProvider = similarProvider,
            config = config,
        )
        val tamilLookup = TamilLookupStageImpl(
            repositoryProvider = repoProvider,
            config = config.tamilLookup,
        )
        val conceptRetrieval = ConceptRetrievalStageImpl(
            repositoryProvider = repoProvider,
            embedder = textEmbedder,
            slm = conceptSlm,
            evidenceProvider = evidenceProvider,
            config = config,
        )
        return Pipeline(
            config = config,
            evidenceProvider = evidenceProvider,
            similarExamplesProvider = similarProvider,
            wordProblemStage = wordProblemStage,
            tamilLookup = tamilLookup,
            conceptRetrieval = conceptRetrieval,
            repositoryProvider = repoProvider,
        )
    }

    fun release() {
        llamaGenerator?.unload()
        onnxEmbedder?.close()
        onnxEmbedder = null
    }

    private companion object {
        const val TAG = "AppServices"
        const val ONNX_MODEL_FILENAME = "model.onnx"
        const val TOKENIZER_FILENAME = "tokenizer.json"
    }
}
