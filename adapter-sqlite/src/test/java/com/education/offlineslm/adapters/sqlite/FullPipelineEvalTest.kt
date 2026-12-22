package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.math.MathEngine
import com.education.offlineslm.math.WordProblemStageImpl
import com.education.offlineslm.pack.KeywordSimilarExamplesProvider
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.GoldenSetLoader
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.QueryAnalyzer
import com.education.offlineslm.retrieval.ConceptKeywordLane
import com.education.offlineslm.retrieval.ConceptQueryBuilder
import com.education.offlineslm.retrieval.ConceptRetrievalStageImpl
import com.education.offlineslm.retrieval.ConceptRrfFusion
import com.education.offlineslm.retrieval.ConceptSlm
import com.education.offlineslm.retrieval.ConceptVectorLane
import com.education.offlineslm.retrieval.RealPackEvidenceProvider
import com.education.offlineslm.retrieval.SlmGenerationRequest
import com.education.offlineslm.retrieval.SlmGenerationResult
import com.education.offlineslm.retrieval.TextEmbedder
import com.education.offlineslm.tamil.TamilLookupStageImpl
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.Locale

/**
 * Full end-to-end v3 pipeline evaluation against real Granite 97M-R2 ONNX embeddings
 * (HTTP sidecar on :18082) and real Qwen3-0.6B-Q5_K_M GGUF (llama-server on :18081).
 *
 * Gated by `-DrunFullEval=true` so normal unit test runs skip it cleanly.
 */
class FullPipelineEvalTest {

    @Test
    fun runFullPipelineEval_writesJsonlReport() {
        assumeTrue(
            "Set RUN_FULL_EVAL=true to run full pipeline eval",
            System.getenv("RUN_FULL_EVAL") == "true",
        )

        val repoRoot = findRepoRoot()
        val packsDir = repoRoot.resolve("pack-builder/packs")
        val tamilV3 = packsDir.resolve("tamil_pack_v3.sqlite").toFile()
        val mathV3 = packsDir.resolve("math_pack_v3.sqlite").toFile()
        assumeTrue("v3 packs not found in $packsDir", tamilV3.exists() && mathV3.exists())

        val tamilRepo = openRepo(tamilV3)
        val mathRepo = openRepo(mathV3)
        val tamilPack = tamilRepo.meta.toPackInfo()
        val mathPack = mathRepo.meta.toPackInfo()
        val installedPacks = listOf(mathPack, tamilPack)

        val repos = mapOf(
            tamilPack.id to tamilRepo,
            mathPack.id to mathRepo,
            PipelineConfig.DEFAULT_TAMIL_PACK.id to tamilRepo,
            PipelineConfig.DEFAULT_MATH_PACK.id to mathRepo,
        )
        val repoProvider: (PackInfo) -> PackRepository? = { repos[it.id] }

        val http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build()

        val embedder = GraniteHttpEmbedder(http, "http://127.0.0.1:18082/embed")
        val slm = LlamaServerConceptSlm(http, "http://127.0.0.1:18081/v1/chat/completions")

        val config = PipelineConfig.DEFAULT
        val evidenceProvider = RealPackEvidenceProvider(
            repositoryProvider = repoProvider,
            embedder = embedder,
            config = config,
        )
        val similarExamples = KeywordSimilarExamplesProvider(
            mathRepositoryProvider = { mathRepo },
            config = config.tamilLookup,
        )
        val pipeline = Pipeline(
            config = config,
            evidenceProvider = evidenceProvider,
            similarExamplesProvider = similarExamples,
            wordProblemStage = WordProblemStageImpl(
                slm = slm,
                engine = MathEngine(config.mathLimits),
                similarExamplesProvider = similarExamples,
                config = config,
            ),
            tamilLookup = TamilLookupStageImpl(
                repositoryProvider = repoProvider,
                config = config.tamilLookup,
            ),
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = repoProvider,
                embedder = embedder,
                slm = slm,
                evidenceProvider = evidenceProvider,
                config = config,
            ),
            repositoryProvider = repoProvider,
        )

        val goldenDir = repoRoot.resolve("golden_set")
        val entries = GoldenSetLoader.loadAll(goldenDir)
        val labels = GoldenSetLoader.loadRouteLabels(goldenDir.resolve("golden_route_labels.json"))
        val analyzer = QueryAnalyzer(config)

        val jsonlLines = mutableListOf<String>()

        for ((idx, entry) in entries.withIndex()) {
            val activePack = if (entry.packId == PipelineConfig.DEFAULT_TAMIL_PACK.id || entry.language == "ta") {
                tamilPack
            } else {
                mathPack
            }
            val activeRepo = repos[activePack.id]!!
            val label = labels[entry.id]

            slm.clearLastCallMetrics()
            val res = pipeline.run(entry.question, activePack, installedPacks)
            val trace = res.debugTrace
            val concept = trace.conceptTrace

            // Also compute top-10 RRF hits for Retrieval@4 and Retrieval@10 evaluation
            val analysis = analyzer.analyze(entry.question)
            val builtQuery = ConceptQueryBuilder.build(
                question = entry.question,
                analysis = analysis,
                repository = activeRepo,
                config = config.tamilLookup,
            )
            val bm25Hits10 = ConceptKeywordLane.search(builtQuery, activeRepo, config)
            val vecOut10 = kotlinx.coroutines.runBlocking {
                ConceptVectorLane.search(builtQuery.wholeQuery, activeRepo, embedder, config)
            }
            val fused10 = ConceptRrfFusion.fuse(
                bm25Hits = bm25Hits10,
                vectorHits = vecOut10.candidates,
                rrfK = config.retrieval.rrfK,
                limit = 10,
            )

            val chosenIds = concept?.chosenContextChunkIds.orEmpty()
            val chosenTexts = chosenIds.mapNotNull { cid -> activeRepo.getChunkById(cid)?.text }
            val contextTokensUsed = concept?.chosenContextTokens ?: chosenTexts.sumOf { slm.countTokens(it) }

            val slmMetrics = slm.lastCallMetrics
            val ttftMs = slmMetrics?.firstTokenMs ?: concept?.timings?.slmFirstTokenMs
            val slmTotalMs = slmMetrics?.totalMs ?: concept?.timings?.slmTotalMs ?: trace.wordProblemTrace?.slmMs
            val completionTokens = slmMetrics?.completionTokens
            val tokensPerSec = slmMetrics?.tokensPerSec

            val jsonObj = buildString {
                append("{")
                append("\"id\":").append(jstr(entry.id)).append(",")
                append("\"source_file\":").append(jstr(entry.sourceFile)).append(",")
                append("\"language\":").append(jstr(entry.language)).append(",")
                append("\"raw_type\":").append(jstr(entry.rawType)).append(",")
                append("\"question\":").append(jstr(entry.question)).append(",")
                append("\"reference\":").append(jstr(entry.reference)).append(",")
                append("\"expected_route\":").append(jstr(label?.route ?: "UNLABELED")).append(",")
                append("\"actual_route\":").append(jstr(trace.route?.name ?: "NONE")).append(",")
                append("\"expected_outcome\":").append(jstr(label?.expectedOutcome ?: "UNLABELED")).append(",")
                append("\"actual_outcome\":").append(jstr(res.outcome.name)).append(",")
                append("\"fallback_reason\":").append(jstr(res.answerCard.fallbackReason?.name ?: "")).append(",")
                append("\"answer_body\":").append(jstr(res.answerCard.body)).append(",")
                append("\"answer_steps\":").append(jarr(res.answerCard.steps)).append(",")
                append("\"citations\":").append(jarr(res.answerCard.citations.map { it.text })).append(",")
                append("\"top10_chunk_ids\":").append(jarr(fused10.map { it.chunk.chunkId })).append(",")
                append("\"top4_chunk_ids\":").append(jarr(fused10.take(4).map { it.chunk.chunkId })).append(",")
                append("\"chosen_chunk_ids\":").append(jarr(chosenIds)).append(",")
                append("\"chosen_texts\":").append(jarr(chosenTexts)).append(",")
                append("\"context_tokens_used\":").append(contextTokensUsed).append(",")
                append("\"context_budget_tokens\":").append(config.tokenBudgets.contextBudgetTokens).append(",")
                append("\"gate_verdict\":").append(jstr(concept?.gateVerdict ?: "")).append(",")
                append("\"gate_reason\":").append(jstr(concept?.gateReason ?: "")).append(",")
                append("\"answer_mode\":").append(jstr(concept?.answerMode ?: "")).append(",")
                append("\"output_checks\":").append(jarr(concept?.outputCheckResults.orEmpty())).append(",")
                append("\"top_rrf\":").append(concept?.gateInputs?.topRrfScore ?: 0f).append(",")
                append("\"best_vec\":").append(concept?.gateInputs?.bestVectorScore ?: 0f).append(",")
                append("\"top_bm25\":").append(concept?.gateInputs?.topBm25Score ?: 0.0).append(",")
                append("\"ttft_ms\":").append(ttftMs?.let { fmt(it, 3) } ?: "null").append(",")
                append("\"slm_total_ms\":").append(slmTotalMs?.let { fmt(it, 3) } ?: "null").append(",")
                append("\"completion_tokens\":").append(completionTokens?.toString() ?: "null").append(",")
                append("\"tokens_per_sec\":").append(tokensPerSec?.let { fmt(it, 3) } ?: "null").append(",")
                append("\"slm_call_count\":").append(slm.totalCallCount).append(",")
                append("\"total_pipeline_ms\":").append(fmt(trace.timings.totalMs, 3))
                append("}")
            }
            jsonlLines += jsonObj

            if ((idx + 1) % 30 == 0 || idx == entries.lastIndex) {
                println("Evaluated ${idx + 1}/${entries.size} (${entry.id}) - SLM calls so far: ${slm.totalCallCount}")
            }
        }

        val reportsDir = repoRoot.resolve("adapter-sqlite/build/reports")
        Files.createDirectories(reportsDir)
        val outPath = reportsDir.resolve("full-pipeline-eval.jsonl")
        Files.write(outPath, jsonlLines, StandardCharsets.UTF_8)
        println("Wrote ${jsonlLines.size} records to $outPath")
    }

    private fun openRepo(file: java.io.File): PackRepository {
        val conn = JdbcSqliteDriver().open(file.absolutePath)
        val res = try {
            SqlitePackRepository.openAndValidate(conn, file.name)
        } finally {
            conn.close()
        }
        assertTrue("Expected valid pack ${file.name}: ${res.validation.errors}", res.isUsable)
        return res.repository!!
    }

    private fun findRepoRoot(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing golden_set/")
    }

    private fun jstr(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append("\"")
        return sb.toString()
    }

    private fun jarr(items: List<String>): String =
        items.joinToString(",", "[", "]") { jstr(it) }

    private fun fmt(v: Double, digits: Int): String = String.format(Locale.US, "%.${digits}f", v)
}

class GraniteHttpEmbedder(
    private val http: HttpClient,
    private val endpoint: String,
) : TextEmbedder {
    override val embedderId: String = "granite-97m-r2"
    override val dimensions: Int = 384
    override val isReady: Boolean = true

    private val cache = HashMap<String, FloatArray>()

    override suspend fun embedQuery(text: String): FloatArray {
        cache[text]?.let { return it }
        val payload = "{\"text\":${jsonString(text)}}"
        val req = HttpRequest.newBuilder()
            .uri(URI.create(endpoint))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        check(resp.statusCode() == 200) { "Embedder HTTP ${resp.statusCode()}: ${resp.body()}" }
        val body = resp.body()
        val arrMatch = Regex("\"embedding\"\\s*:\\s*\\[([^\\]]+)]").find(body)
            ?: error("Missing embedding in response: $body")
        val parts = arrMatch.groupValues[1].split(",")
        val vec = FloatArray(parts.size) { parts[it].trim().toFloat() }
        cache[text] = vec
        return vec
    }

    private fun jsonString(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
}

data class SlmCallMetrics(
    val firstTokenMs: Double,
    val totalMs: Double,
    val completionTokens: Int,
    val tokensPerSec: Double,
)

class LlamaServerConceptSlm(
    private val http: HttpClient,
    private val endpoint: String,
) : ConceptSlm {
    override val isAvailable: Boolean = true
    override val isLoaded: Boolean = true

    var totalCallCount: Int = 0
        private set
    var lastCallMetrics: SlmCallMetrics? = null
        private set

    fun clearLastCallMetrics() {
        lastCallMetrics = null
    }

    private val tokenizeEndpoint = endpoint.replace("/v1/chat/completions", "/tokenize")
    private val tokCache = HashMap<String, Int>()

    override fun countTokens(text: String): Int {
        if (text.isEmpty()) return 0
        tokCache[text]?.let { return it }
        return try {
            val payload = "{\"content\":${jstr(text)}}"
            val req = HttpRequest.newBuilder()
                .uri(URI.create(tokenizeEndpoint))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build()
            val resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (resp.statusCode() == 200) {
                val m = Regex("\"tokens\"\\s*:\\s*\\[([^\\]]*)]").find(resp.body())
                val cnt = if (m == null || m.groupValues[1].isBlank()) 0 else m.groupValues[1].split(',').size
                tokCache[text] = cnt
                cnt
            } else {
                fallbackCount(text)
            }
        } catch (_: Throwable) {
            fallbackCount(text)
        }
    }

    private fun fallbackCount(text: String): Int {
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
    ): SlmGenerationResult {
        totalCallCount++
        val userContent = if (!request.enableThinking && !request.userPrompt.contains("/no_think")) {
            "${request.userPrompt.trim()}\n/no_think"
        } else {
            request.userPrompt
        }

        val stopJson = request.stopTokens.joinToString(",", "[", "]") { jstr(it) }
        val grammarField = request.grammar?.let { ",\"grammar\":${jstr(it)}" } ?: ""
        val body = """
            {
              "model": "qwen3-0.6b",
              "messages": [
                {"role": "system", "content": ${jstr(request.systemPrompt)}},
                {"role": "user", "content": ${jstr(userContent)}}
              ],
              "max_tokens": ${request.maxNewTokens},
              "temperature": ${request.temperature},
              "top_p": ${request.topP},
              "top_k": ${request.topK},
              "stop": $stopJson,
              "stream": true,
              "chat_template_kwargs": {"enable_thinking": ${request.enableThinking}}$grammarField
            }
        """.trimIndent()

        val req = HttpRequest.newBuilder()
            .uri(URI.create(endpoint))
            .timeout(Duration.ofSeconds(120))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()

        val tStart = System.nanoTime()
        var firstTokMs: Double? = null
        val fullText = StringBuilder()
        var chunkCount = 0
        var promptTokens = countTokens(request.systemPrompt) + countTokens(userContent)
        var predictedN: Int? = null
        var predictedPerSec: Double? = null

        val resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream())
        check(resp.statusCode() == 200) {
            val err = resp.body().bufferedReader(StandardCharsets.UTF_8).readText()
            "llama-server HTTP ${resp.statusCode()}: $err"
        }

        BufferedReader(InputStreamReader(resp.body(), StandardCharsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line!!.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                val deltaContent = extractJsonString(payload, "content")
                if (!deltaContent.isNullOrEmpty()) {
                    if (firstTokMs == null) {
                        firstTokMs = (System.nanoTime() - tStart) / 1_000_000.0
                    }
                    chunkCount++
                    fullText.append(deltaContent)
                    onToken(deltaContent)
                }
                extractInt(payload, "prompt_tokens")?.let { promptTokens = it }
                extractInt(payload, "predicted_n")?.let { predictedN = it }
                extractDouble(payload, "predicted_per_second")?.let { predictedPerSec = it }
            }
        }

        val totalMs = (System.nanoTime() - tStart) / 1_000_000.0
        val ttft = firstTokMs ?: totalMs
        val compTokens = predictedN ?: chunkCount
        val decodeSec = maxOf(0.001, (totalMs - ttft) / 1000.0)
        val tps = predictedPerSec ?: (compTokens / decodeSec)

        lastCallMetrics = SlmCallMetrics(
            firstTokenMs = ttft,
            totalMs = totalMs,
            completionTokens = compTokens,
            tokensPerSec = tps,
        )

        return SlmGenerationResult(
            rawText = fullText.toString(),
            firstTokenMs = ttft,
            totalMs = totalMs,
            promptTokens = promptTokens,
        )
    }

    private fun extractJsonString(json: String, key: String): String? {
        val needle = "\"$key\":\""
        val idx = json.indexOf(needle)
        if (idx < 0) return null
        var i = idx + needle.length
        val sb = StringBuilder()
        while (i < json.length) {
            val c = json[i++]
            if (c == '"') return sb.toString()
            if (c == '\\' && i < json.length) {
                when (val esc = json[i++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> if (i + 4 <= json.length) {
                        sb.append(json.substring(i, i + 4).toInt(16).toChar())
                        i += 4
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(c)
            }
        }
        return null
    }

    private fun extractInt(json: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractDouble(json: String, key: String): Double? =
        Regex("\"$key\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()

    private fun jstr(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append("\"")
        return sb.toString()
    }
}
