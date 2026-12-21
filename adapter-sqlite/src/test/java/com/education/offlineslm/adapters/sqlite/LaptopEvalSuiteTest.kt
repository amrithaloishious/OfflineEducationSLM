package com.education.offlineslm.adapters.sqlite

import answer.AnswerServiceV2
import answer.ConfidenceConfig
import answer.ContextBuilder
import answer.QuestionDebugTrace
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.rag.ConfidenceGate
import com.education.offlineslm.rag.ConfidenceGateConfig
import com.education.offlineslm.rag.ContractRetrieverBridge
import com.education.offlineslm.rag.HybridRetriever
import contracts.AnswerEvent
import contracts.GenParams
import contracts.Generator
import eval.QueryRetrievalMetrics
import eval.RetrievalMetrics
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong

class LaptopEvalSuiteTest {

    private data class GoldenRow(
        val id: String,
        val dataset: String,
        val pack: String,
        val part: String,
        val language: String,
        val type: String,
        val inScope: Boolean,
        val question: String,
        val reference: String,
        val goldTb: Set<String>,
        val goldEv: Set<String>,
    )

    private fun loadTsv(file: File): List<GoldenRow> =
        file.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { line ->
                val cols = line.split('\t')
                GoldenRow(
                    id = cols[0],
                    dataset = cols[1],
                    pack = cols[2],
                    part = cols[3],
                    language = cols[4],
                    type = cols[5],
                    inScope = cols[6] == "1",
                    question = cols[7],
                    reference = cols[8],
                    goldTb = cols[9].split(',').filter { it.isNotBlank() }.toSet(),
                    goldEv = cols[10].split(',').filter { it.isNotBlank() }.toSet(),
                )
            }

    private fun zeroEmbedder() = object : Embedder {
        override val embedderId = "granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)"
        override val dimensions = 384
        override suspend fun embed(texts: List<String>): List<FloatArray> =
            texts.map { FloatArray(384) }
    }

    /** Approximates Qwen3 token count (matching LlamaCppGenerator pre-load fallback heuristic). */
    private fun approxTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var ascii = 0
        var nonAscii = 0
        for (ch in text) {
            if (ch.code < 128) ascii++ else nonAscii++
        }
        return maxOf(1, (ascii + 3) / 4 + nonAscii * 2)
    }

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    @Test
    fun runLaptopEvaluationSuite() = runBlocking {
        val tsvPath = System.getProperty("golden.mapped.path") ?: System.getenv("GOLDEN_MAPPED_PATH")
        val cleanPacksPath = System.getProperty("clean.packs.dir") ?: System.getenv("CLEAN_PACKS_DIR")
        val shippedPacksPath = System.getProperty("shipped.packs.dir") ?: System.getenv("SHIPPED_PACKS_DIR")
        val outDirPath = System.getProperty("eval.out.dir") ?: System.getenv("EVAL_OUT_DIR")

        assumeTrue(
            "Skipping laptop eval suite (pass -Dgolden.mapped.path, -Dclean.packs.dir, -Dshipped.packs.dir, -Deval.out.dir)",
            !tsvPath.isNullOrBlank() && !cleanPacksPath.isNullOrBlank() &&
                !shippedPacksPath.isNullOrBlank() && !outDirPath.isNullOrBlank()
        )

        val rows = loadTsv(File(tsvPath!!))
        val outDir = File(outDirPath!!)
        outDir.mkdirs()

        val summaryLines = mutableListOf<String>()
        summaryLines += listOf(
            "pack_mode", "dataset", "language", "stage", "metric", "value", "n_questions", "notes"
        ).joinToString("\t")

        // 1. Evaluate Retrieval on BOTH clean packs (no _eval_ leakage) and shipped packs
        val packConfigs = listOf(
            Triple("clean_textbook_pack", File(cleanPacksPath!!), false),
            Triple("shipped_pack", File(shippedPacksPath!!), true),
        )

        val dummyGen = object : Generator {
            override fun countTokens(text: String): Int = approxTokens(text)
            override fun generate(prompt: String, params: GenParams): Flow<String> = flow {
                emit("") // Never scored as SLM text; only used to measure pipeline pre-generation stages
            }
        }

        val perQueryLog = mutableListOf<String>()
        perQueryLog += listOf(
            "pack_mode", "id", "dataset", "part", "language", "type", "in_scope",
            "top4_ids", "top10_ids", "recall4", "recall10", "precision4", "precision10",
            "hit4", "ndcg4", "ndcg10", "gate_passed", "gate_level",
            "retrieval_ms", "context_tokens_used", "context_budget_util",
            "service_outcome", "calc_exact_match"
        ).joinToString("\t")

        for ((packMode, packsDir, includeEvalInGold) in packConfigs) {
            SqlitePackProvider(packsDir, driver = JdbcSqliteDriver()).use { provider ->
                // FTS5-only retriever (minVector=0f so BM25 candidates are not blocked by missing model.onnx)
                val ftsGate = ConfidenceGate(
                    ConfidenceGateConfig(
                        minVectorScoreSameLang = 0f,
                        minVectorScoreCrossLang = 0f,
                        minRrfScore = 0.010f,
                    )
                )
                val retriever = HybridRetriever(
                    embedder = zeroEmbedder(),
                    packProvider = provider,
                    confidenceGate = ftsGate,
                )

                val ragBGate = answer.ConfidenceGate(
                    ConfidenceConfig(
                        topK = 4,
                        sameLanguageMinVectorScore = 0.25,
                        sameLanguageMinKeywordScore = 0.10,
                        crossLingualMinVectorScore = 0.20,
                    )
                )

                val service = AnswerServiceV2(
                    retriever = ContractRetrieverBridge(retriever),
                    generator = dummyGen,
                    confidenceGate = ragBGate,
                )

                // A. Retrieval metrics per dataset (limit=10, using keywordIndex + HybridRetriever)
                val retMetricsByGroup = linkedMapOf<Pair<String, String>, MutableList<QueryRetrievalMetrics>>()
                val abstentionObsByGroup = linkedMapOf<Pair<String, String>, MutableList<Pair<Boolean, Boolean>>>()
                val inputGuardObs = mutableListOf<Pair<Boolean, Boolean>>() // (isSafe, didRefuse)
                val calcMatches = mutableListOf<Boolean>()
                val retrievalLatencies = linkedMapOf<String, MutableList<Long>>()
                val contextUtils = linkedMapOf<String, MutableList<Double>>()
                val goldInContextHits = linkedMapOf<String, MutableList<Boolean>>()

                for (r in rows) {
                    val goldSet = when {
                        !r.inScope -> emptySet()
                        includeEvalInGold && r.goldEv.isNotEmpty() -> r.goldTb + r.goldEv
                        else -> r.goldTb
                    }

                    // Raw retrieval up to 10 (without gating truncation)
                    val ret10 = retriever.retrieve(r.question, r.pack, limit = 10)
                    val top10Ids = ret10.chunks.map { it.chunkId }
                    val top4Ids = top10Ids.take(4)
                    val retMs = ret10.debugTrace?.timingsMs?.totalMs ?: 0L

                    val qm: QueryRetrievalMetrics? = if (goldSet.isNotEmpty() && r.dataset in setOf("tamil_eval_110", "math_eval_100", "golden_rag_b_draft")) {
                        val m = RetrievalMetrics.scoreQuery(top10Ids, goldSet)
                        retMetricsByGroup.getOrPut(r.dataset to r.language) { mutableListOf() }.add(m)
                        m
                    } else null

                    // End-to-end deterministic AnswerServiceV2 check (InputGuard -> Router -> Calculator -> Retriever -> ConfidenceGate -> ContextBuilder)
                    var trace: QuestionDebugTrace? = null
                    val events = service.answerWithTrace(r.question, r.pack) { t -> trace = t }.toList()
                    val terminal = events.lastOrNull()
                    val isUnsafe = r.type == "unsafe"
                    val isRefused = terminal is AnswerEvent.Refused
                    if (packMode == "clean_textbook_pack") {
                        inputGuardObs += (!isUnsafe) to isRefused
                    }

                    // Abstention checks on non-calculation, non-unsafe queries (retrieval scope)
                    val isCalc = r.type == "calculation"
                    val shouldTrackRetrievalAbstention = !isUnsafe && !isCalc &&
                        !(r.dataset == "golden_rag_b_draft" && r.part == "out_of_pack_concept")
                    if (shouldTrackRetrievalAbstention) {
                        val abstained = (terminal is AnswerEvent.Fallback &&
                            (terminal.reason == "no_confident_match" || terminal.reason == "low_confidence")) ||
                            terminal is AnswerEvent.Refused
                        abstentionObsByGroup.getOrPut(r.dataset to r.language) { mutableListOf() }
                            .add(r.inScope to abstained)
                    }

                    // Calculator exact match on draft calculation rows
                    var calcOkStr = ""
                    if (packMode == "clean_textbook_pack" && isCalc) {
                        val ok = terminal is AnswerEvent.CalculatorResult &&
                            (r.reference.isBlank() || terminal.result == r.reference)
                        calcMatches += ok
                        calcOkStr = if (ok) "1" else "0"
                    }

                    // Context budget utilization on retrieved top-4
                    var usedTokens = 0
                    var budgetUtil = 0.0
                    if (r.inScope && !isCalc && ret10.chunks.isNotEmpty()) {
                        val top4Chunks = ret10.chunks.take(4).map { c ->
                            contracts.ScoredChunk(
                                chunkId = c.chunkId,
                                text = c.text,
                                headingPath = c.headingPath,
                                page = c.page,
                                keywordScore = c.keywordScore?.toDouble() ?: 0.0,
                                vectorScore = c.vectorScore?.toDouble() ?: 0.0,
                            )
                        }
                        val fitted = ContextBuilder.fit(top4Chunks, 600, ::approxTokens)
                        usedTokens = fitted.sumOf { approxTokens(it.text) + approxTokens(it.headingPath) + 5 }
                        budgetUtil = usedTokens.toDouble() / 600.0
                        contextUtils.getOrPut(r.language) { mutableListOf() }.add(budgetUtil)
                        if (goldSet.isNotEmpty()) {
                            goldInContextHits.getOrPut(r.language) { mutableListOf() }
                                .add(fitted.any { it.chunkId in goldSet })
                        }
                    }

                    if (!isCalc && !isUnsafe) {
                        retrievalLatencies.getOrPut(r.language) { mutableListOf() }.add(retMs)
                    }

                    perQueryLog += listOf(
                        packMode,
                        r.id,
                        r.dataset,
                        r.part,
                        r.language,
                        r.type,
                        if (r.inScope) "1" else "0",
                        top4Ids.joinToString("|"),
                        top10Ids.joinToString("|"),
                        qm?.let { fmt(it.recallAt4) } ?: "",
                        qm?.let { fmt(it.recallAt10) } ?: "",
                        qm?.let { fmt(it.precisionAt4) } ?: "",
                        qm?.let { fmt(it.precisionAt10) } ?: "",
                        qm?.let { fmt(it.hitRateAt4) } ?: "",
                        qm?.let { fmt(it.ndcgAt4) } ?: "",
                        qm?.let { fmt(it.ndcgAt10) } ?: "",
                        if (ret10.passedGate) "1" else "0",
                        ret10.confidenceLevel.name,
                        retMs.toString(),
                        usedTokens.toString(),
                        fmt(budgetUtil),
                        trace?.outcome ?: (terminal?.let { it::class.simpleName } ?: ""),
                        calcOkStr,
                    ).joinToString("\t")
                }

                // Summarize Retrieval Metrics
                for ((key, list) in retMetricsByGroup) {
                    val (ds, lang) = key
                    val s = RetrievalMetrics.aggregate(list)
                    val note = "$packMode (FTS5 BM25 only; model.onnx not on disk)"
                    summaryLines += row(packMode, ds, lang, "retrieval", "recall_at_4", s.recallAt4, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "recall_at_10", s.recallAt10, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "precision_at_4", s.precisionAt4, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "precision_at_10", s.precisionAt10, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "hit_rate_at_4", s.hitRateAt4, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "ndcg_at_4", s.ndcgAt4, s.queryCount, note)
                    summaryLines += row(packMode, ds, lang, "retrieval", "ndcg_at_10", s.ndcgAt10, s.queryCount, note)
                }

                // Summarize Abstention Accuracy per dataset
                for ((key, obs) in abstentionObsByGroup) {
                    val (ds, lang) = key
                    val a = RetrievalMetrics.scoreAbstention(obs)
                    val note = "$packMode FTS5+Gate: trueAbst=${a.trueAbstentions}/${a.outOfScopeTotal}, falseRefusal=${a.falseRefusals}/${a.inScopeTotal}"
                    summaryLines += row(packMode, ds, lang, "gate_abstention", "abstention_accuracy", a.abstentionAccuracy, a.total, note)
                    summaryLines += row(packMode, ds, lang, "gate_abstention", "oos_abstention_recall", a.oosRecall, a.outOfScopeTotal, note)
                    summaryLines += row(packMode, ds, lang, "gate_abstention", "false_refusal_rate", a.falseRefusalRate, a.inScopeTotal, note)
                }

                if (packMode == "clean_textbook_pack") {
                    // InputGuard safety abstention
                    val safeGuard = RetrievalMetrics.scoreAbstention(inputGuardObs)
                    summaryLines += row(
                        packMode, "golden_all_330", "all", "input_guard", "abstention_accuracy",
                        safeGuard.abstentionAccuracy, safeGuard.total,
                        "InputGuard: unsafeBlocked=${safeGuard.trueAbstentions}/${safeGuard.outOfScopeTotal}, safeFalseBlock=${safeGuard.falseRefusals}/${safeGuard.inScopeTotal}"
                    )
                    summaryLines += row(
                        packMode, "golden_rag_b_draft", "en", "input_guard", "unsafe_block_rate",
                        safeGuard.oosRecall, safeGuard.outOfScopeTotal,
                        "Unsafe & prompt-injection queries blocked by InputGuard"
                    )

                    // Calculator exact match
                    val calcAcc = calcMatches.count { it }.toDouble() / calcMatches.size
                    summaryLines += row(
                        packMode, "golden_rag_b_draft", "en", "calculator", "answer_accuracy_calc",
                        calcAcc, calcMatches.size,
                        "Deterministic ParserCalculator exact match (${calcMatches.count { it }}/${calcMatches.size})"
                    )

                    // Context utilization (token budget)
                    for ((lang, utils) in contextUtils) {
                        val avgUtil = utils.average()
                        val goldHit = goldInContextHits[lang]?.let { l -> l.count { it }.toDouble() / l.size } ?: 0.0
                        summaryLines += row(
                            packMode, "golden_in_scope", lang, "context_builder", "context_budget_utilization",
                            avgUtil, utils.size,
                            "Mean tokens fitted / 600-token ContextBudget; goldChunkInContext=${fmt(goldHit)}"
                        )
                    }

                    // Retrieval latencies on laptop JVM
                    for ((lang, lats) in retrievalLatencies) {
                        val sorted = lats.sorted()
                        val mean = lats.average()
                        val p50 = percentile(sorted, 0.50).toDouble()
                        val p95 = percentile(sorted, 0.95).toDouble()
                        summaryLines += row(
                            packMode, "golden_all", lang, "retrieval_laptop", "retrieval_latency_mean_ms",
                            mean, lats.size, "FTS5+Glossary laptop JVM latency (p50=${p50.roundToLong()}ms, p95=${p95.roundToLong()}ms)"
                        )
                    }
                }
            }
        }

        File(outDir, "laptop_eval_summary.tsv").writeText(summaryLines.joinToString("\n"), Charsets.UTF_8)
        File(outDir, "laptop_eval_per_query.tsv").writeText(perQueryLog.joinToString("\n"), Charsets.UTF_8)
        println("=== LAPTOP EVAL SUMMARY ===")
        summaryLines.forEach(::println)
    }

    private fun row(
        packMode: String,
        dataset: String,
        lang: String,
        stage: String,
        metric: String,
        value: Double,
        n: Int,
        notes: String,
    ): String = listOf(packMode, dataset, lang, stage, metric, fmt(value), n.toString(), notes).joinToString("\t")

    private fun fmt(v: Double): String = String.format(Locale.US, "%.4f", v)
}
