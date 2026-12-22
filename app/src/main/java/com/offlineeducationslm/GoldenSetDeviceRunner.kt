package com.offlineeducationslm

import android.content.Context
import android.content.pm.ApplicationInfo
import com.education.offlineslm.pipeline.GoldenEvalEntry
import com.education.offlineslm.pipeline.GoldenRouteLabel
import com.education.offlineslm.pipeline.GoldenSetLoader
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class GoldenRunProgress(
    val completed: Int,
    val total: Int,
    val currentId: String = "",
)

data class GoldenRunSummary(
    val outputDirPath: String,
    val totalQuestions: Int,
    val gateRows: Int,
    val wordProblemRows: Int,
    val embedderWarmupMs: Double,
    val slmLoadMs: Double?,
    val includeSlm: Boolean,
    val hasCrossLanguageRows: Boolean,
)

/**
 * Phase 8a: Debug-build-only on-device golden set runner.
 * Runs all golden questions (plus optional golden_cross_language.jsonl) through the real
 * [AppServices.createPipeline] with the real embedder (and optional SLM), writing CSVs and
 * cold-start timings to the app's external files dir.
 */
object GoldenSetDeviceRunner {

    fun isDebugBuild(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    suspend fun run(
        context: Context,
        appServices: AppServices,
        includeSlm: Boolean,
        onProgress: (GoldenRunProgress) -> Unit = {},
    ): GoldenRunSummary = withContext(Dispatchers.IO) {
        check(isDebugBuild(context)) { "Golden set runner is only available in debug builds." }

        val entries = loadFromAssets(context)
        val labels = loadLabelsFromAssets(context)

        val embedderWarmupMs = appServices.measureEmbedderWarmupMs()
        val slmLoadMs = if (includeSlm) appServices.measureSlmLoadMs() else null

        val pipeline = appServices.createPipeline(
            config = PipelineConfig.DEFAULT,
            includeSlm = includeSlm,
        )
        val mathPack = PipelineConfig.DEFAULT_MATH_PACK
        val tamilPack = PipelineConfig.DEFAULT_TAMIL_PACK
        val allPacks = listOf(mathPack, tamilPack)

        val outBase = context.getExternalFilesDir(null) ?: context.filesDir
        val outDir = File(outBase, "golden_eval").apply { mkdirs() }

        val gateCsv = File(outDir, "golden-gate-features.csv")
        val wpCsv = File(outDir, "word-problem-run.csv")
        val coldFile = File(outDir, "cold-start-timings.txt")

        var gateRowCount = 0
        var wpRowCount = 0
        var hasCrossLang = false

        gateCsv.bufferedWriter(Charsets.UTF_8).use { gateOut ->
            gateOut.appendLine(
                listOf(
                    "id", "source_file", "raw_type", "question_type", "language_mode",
                    "is_cross_language", "expected_outcome", "expected_route",
                    "actual_outcome", "actual_route", "fallback_reason",
                    "gate_verdict", "gate_reason", "answer_mode",
                    "top_rrf", "rrf_gap", "best_vector", "vector_gap", "top_bm25",
                    "in_both_lanes", "has_keyword_evidence", "vector_available",
                    "embed_ms", "bm25_ms", "vector_ms", "fuse_ms", "gate_ms",
                    "slm_first_token_ms", "slm_total_ms", "total_ms",
                ).joinToString(",")
            )

            wpCsv.bufferedWriter(Charsets.UTF_8).use { wpOut ->
                wpOut.appendLine(
                    listOf(
                        "id", "question", "raw_setup", "parse_result",
                        "sanity_results", "verdict", "internal_subcode",
                        "answer", "expected", "slm_ms",
                    ).joinToString(",")
                )

                entries.forEachIndexed { idx, entry ->
                    coroutineContext.ensureActive()
                    onProgress(GoldenRunProgress(idx, entries.size, entry.id))

                    val activePack = if (entry.packId == tamilPack.id) tamilPack else mathPack
                    val result = try {
                        pipeline.runSuspend(
                            question = entry.question,
                            activePack = activePack,
                            installedPacks = allPacks,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    }
                    val trace = result.debugTrace
                    val label = labels[entry.id] ?: GoldenRouteLabel("UNLABELED", "UNLABELED")
                    val cTrace = trace.conceptTrace
                    val gIn = cTrace?.gateInputs
                    if (entry.languageMode != "same" || gIn?.isCrossLanguage == true) {
                        hasCrossLang = true
                    }

                    if (cTrace != null) {
                        gateRowCount++
                        gateOut.appendLine(
                            listOf(
                                entry.id,
                                entry.sourceFile,
                                entry.rawType,
                                cTrace.questionType.ifBlank { trace.intent?.name ?: "" },
                                entry.languageMode,
                                (gIn?.isCrossLanguage ?: (entry.languageMode != "same")).toString(),
                                label.expectedOutcome,
                                label.route,
                                result.outcome.name,
                                trace.route?.name ?: "",
                                trace.fallbackReason?.name ?: "",
                                cTrace.gateVerdict,
                                cTrace.gateReason,
                                cTrace.answerMode,
                                gIn?.topRrfScore?.let { fmt(it.toDouble()) } ?: "",
                                gIn?.rrfGap?.let { fmt(it.toDouble()) } ?: "",
                                gIn?.bestVectorScore?.let { fmt(it.toDouble()) } ?: "",
                                gIn?.vectorGap?.let { fmt(it.toDouble()) } ?: "",
                                gIn?.topBm25Score?.let { fmt(it) } ?: "",
                                gIn?.inBothLanesCount?.toString() ?: "",
                                gIn?.hasKeywordEvidence?.toString() ?: "",
                                gIn?.vectorAvailable?.toString() ?: "",
                                fmt(cTrace.timings.embedMs),
                                fmt(cTrace.timings.bm25Ms),
                                fmt(cTrace.timings.vectorSearchMs),
                                fmt(cTrace.timings.fuseMs),
                                fmt(cTrace.timings.gateMs),
                                cTrace.timings.slmFirstTokenMs?.let { fmt(it) } ?: "",
                                cTrace.timings.slmTotalMs?.let { fmt(it) } ?: "",
                                fmt(trace.timings.totalMs),
                            ).joinToString(",") { csvEscape(it) }
                        )
                    }

                    val wpTrace = trace.wordProblemTrace
                    if (trace.route == Route.WORD_PROBLEM || wpTrace != null) {
                        wpRowCount++
                        val sanityStr = wpTrace?.sanityChecks?.entries
                            ?.joinToString(";") { "${it.key}=${it.value}" } ?: ""
                        wpOut.appendLine(
                            listOf(
                                entry.id,
                                entry.question,
                                wpTrace?.rawOutput ?: "",
                                wpTrace?.parseResult ?: "",
                                sanityStr,
                                wpTrace?.verdict ?: "",
                                wpTrace?.internalSubcode ?: "",
                                result.answerCard.body,
                                entry.reference,
                                wpTrace?.slmMs?.let { fmt(it) } ?: "",
                            ).joinToString(",") { csvEscape(it) }
                        )
                    }
                }
            }
        }

        coldFile.writeText(
            buildString {
                appendLine("include_slm=$includeSlm")
                appendLine("embedder_warmup_ms=${fmt(embedderWarmupMs)}")
                appendLine("slm_load_ms=${slmLoadMs?.let { fmt(it) } ?: "not_loaded"}")
                appendLine("total_questions=${entries.size}")
                appendLine("gate_rows=$gateRowCount")
                appendLine("word_problem_rows=$wpRowCount")
                appendLine("has_cross_language_rows=$hasCrossLang")
            },
            Charsets.UTF_8,
        )

        onProgress(GoldenRunProgress(entries.size, entries.size, "done"))

        GoldenRunSummary(
            outputDirPath = outDir.absolutePath,
            totalQuestions = entries.size,
            gateRows = gateRowCount,
            wordProblemRows = wpRowCount,
            embedderWarmupMs = embedderWarmupMs,
            slmLoadMs = slmLoadMs,
            includeSlm = includeSlm,
            hasCrossLanguageRows = hasCrossLang,
        )
    }

    private fun loadFromAssets(context: Context): List<GoldenEvalEntry> {
        val assets = context.assets
        val out = mutableListOf<GoldenEvalEntry>()
        readAssetLinesOrNull(assets, "golden_rag_b_draft.jsonl")?.let { lines ->
            out += GoldenSetLoader.loadJsonlLines(lines, "golden_rag_b_draft.jsonl")
        }
        // Optional cross-language golden set; skip silently if absent.
        readAssetLinesOrNull(assets, "golden_cross_language.jsonl")?.let { lines ->
            out += GoldenSetLoader.loadJsonlLines(lines, "golden_cross_language.jsonl")
        }
        readAssetLinesOrNull(assets, "math_eval_100_questions_and_answers.md")?.let { lines ->
            out += GoldenSetLoader.loadMarkdownLines(
                lines = lines,
                fileName = "math_eval_100_questions_and_answers.md",
                language = "en",
                packId = PipelineConfig.DEFAULT_MATH_PACK.id,
                idPrefix = "m",
            )
        }
        readAssetLinesOrNull(assets, "tamil_eval_110_questions_and_answers_v2.md")?.let { lines ->
            out += GoldenSetLoader.loadMarkdownLines(
                lines = lines,
                fileName = "tamil_eval_110_questions_and_answers_v2.md",
                language = "ta",
                packId = PipelineConfig.DEFAULT_TAMIL_PACK.id,
                idPrefix = "t",
            )
        }
        return out
    }

    private fun loadLabelsFromAssets(context: Context): Map<String, GoldenRouteLabel> {
        val text = try {
            context.assets.open("golden_route_labels.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Throwable) {
            return emptyMap()
        }
        return GoldenSetLoader.loadRouteLabelsText(text, "assets/golden_route_labels.json")
    }

    private fun readAssetLinesOrNull(assets: android.content.res.AssetManager, name: String): List<String>? =
        try {
            assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readLines() }
        } catch (_: Throwable) {
            null
        }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.4f", v)

    private fun csvEscape(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (!needsQuotes) {
            value
        } else {
            "\"" + value.replace("\"", "\"\"") + "\""
        }
    }
}
