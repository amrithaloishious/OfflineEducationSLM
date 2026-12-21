package com.education.offlineslm.pipeline

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Runs every question from all golden sets (JSONL + Math MD + Tamil MD) through the
 * Phase 1 front pipeline and writes a route-first report backed by `golden_route_labels.json`.
 *
 * IMPORTANT: This test intentionally does NOT fail on routing/intent mismatches.
 */
class GoldenSetReportTest {

    @Test
    fun `generate golden set routing report without failing on mismatches`() {
        val repoRoot = findRepoRoot()
        val goldenDir = repoRoot.resolve("golden_set")
        val entries = GoldenSetLoader.loadAll(goldenDir)
        assertTrue(entries.isNotEmpty(), "Expected golden set entries in $goldenDir")

        val sidecarLabels = loadRouteLabels(goldenDir.resolve("golden_route_labels.json"))

        val mathPack = PipelineConfig.DEFAULT_MATH_PACK
        val tamilPack = PipelineConfig.DEFAULT_TAMIL_PACK
        val allPacks = listOf(mathPack, tamilPack)
        val pipeline = Pipeline()

        data class Row(
            val entry: GoldenEvalEntry,
            val expectedRouteLabel: String, // Route name or "UNLABELED"
            val expectedIntent: Intent?,
            val result: PipelineResult,
            val routeMatched: Boolean?,
            val intentMatched: Boolean?,
        )

        val rows = entries.map { entry ->
            val activePack = if (entry.packId == tamilPack.id) tamilPack else mathPack
            val result = pipeline.run(entry.question, activePack, allPacks)
            val expectedRouteLabel = sidecarLabels[entry.id] ?: "UNLABELED"
            val routeMatched = if (expectedRouteLabel == "UNLABELED") {
                null
            } else {
                result.debugTrace.route?.name == expectedRouteLabel
            }
            val expectedIntent = inferExpectedIntent(entry)
            val intentMatched = expectedIntent?.let { expected ->
                result.debugTrace.intent == expected
            }
            Row(entry, expectedRouteLabel, expectedIntent, result, routeMatched, intentMatched)
        }

        val bySource = rows.groupBy { it.entry.sourceFile }
        val byOutcome = rows.groupingBy { it.result.outcome.name }.eachCount()
        val byRoute = rows.groupingBy { it.result.debugTrace.route?.name ?: "(no route)" }.eachCount()
        val byPredictedIntent = rows.groupingBy { it.result.debugTrace.intent?.name ?: "(short-circuit/refused)" }.eachCount()

        val unlabeledCount = rows.count { it.expectedRouteLabel == "UNLABELED" }
        val labeledRouteRows = rows.filter { it.expectedRouteLabel != "UNLABELED" }
        val routeMatchedCount = labeledRouteRows.count { it.routeMatched == true }
        val routeAcc = if (labeledRouteRows.isNotEmpty()) {
            100.0 * routeMatchedCount / labeledRouteRows.size
        } else 0.0

        val routeAccuracyByExpected = labeledRouteRows.groupBy { it.expectedRouteLabel }.toSortedMap().map { (lbl, group) ->
            val ok = group.count { it.routeMatched == true }
            val pct = if (group.isNotEmpty()) 100.0 * ok / group.size else 0.0
            Triple(lbl, ok to group.size, pct)
        }

        val labeledIntentRows = rows.filter { it.expectedIntent != null }
        val intentMatchedCount = labeledIntentRows.count { it.intentMatched == true }
        val intentAcc = if (labeledIntentRows.isNotEmpty()) {
            100.0 * intentMatchedCount / labeledIntentRows.size
        } else 0.0

        val intentAccuracyByExpected = labeledIntentRows.groupBy { it.expectedIntent!! }.toSortedMap().map { (intent, group) ->
            val ok = group.count { it.intentMatched == true }
            val pct = if (group.isNotEmpty()) 100.0 * ok / group.size else 0.0
            Triple(intent, ok to group.size, pct)
        }

        val flaggedOutcomes = setOf(
            PipelineOutcome.REFUSED_PROMPT_INJECTION,
            PipelineOutcome.REFUSED_OFF_TOPIC,
            PipelineOutcome.REFUSED_UNSAFE,
            PipelineOutcome.MULTI_QUESTION,
            PipelineOutcome.WRONG_RESOURCE,
        )
        val flaggedRows = rows.filter { it.result.outcome in flaggedOutcomes }

        val report = buildString {
            appendLine("=== Golden Set Front-Pipeline Routing Report (Route-First) ===")
            appendLine("Total questions evaluated: ${rows.size}")
            bySource.forEach { (file, list) -> appendLine("  - $file: ${list.size}") }
            appendLine("UNLABELED route count: $unlabeledCount")
            appendLine()

            appendLine("--- PRIMARY: Route Accuracy (labeled subset: ${labeledRouteRows.size} questions; EQUATION & CALCULATION -> MATH_ENGINE) ---")
            appendLine("Overall ROUTE accuracy: $routeMatchedCount/${labeledRouteRows.size} (${fmt(routeAcc)}%)")
            for ((lbl, counts, pct) in routeAccuracyByExpected) {
                appendLine("  $lbl: ${counts.first}/${counts.second} (${fmt(pct)}%)")
            }
            appendLine()

            val routeMismatches = labeledRouteRows.filter { it.routeMatched == false }
            appendLine("--- Route Mismatches (${routeMismatches.size}) ---")
            for (r in routeMismatches) {
                val got = r.result.debugTrace.route?.name ?: r.result.outcome.name
                appendLine("  [${r.entry.id}] expectedRoute=${r.expectedRouteLabel} got=$got intent=${r.result.debugTrace.intent} | ${r.entry.question.take(110)}")
            }
            appendLine()

            appendLine("--- SECONDARY: Intent Accuracy (inferred subset: ${labeledIntentRows.size} questions) ---")
            appendLine("Overall INTENT accuracy: $intentMatchedCount/${labeledIntentRows.size} (${fmt(intentAcc)}%)")
            for ((intent, counts, pct) in intentAccuracyByExpected) {
                appendLine("  ${intent.name}: ${counts.first}/${counts.second} (${fmt(pct)}%)")
            }
            appendLine()

            appendLine("--- Outcomes ---")
            byOutcome.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                appendLine("  $k: $v")
            }
            appendLine()

            appendLine("--- Routes ---")
            byRoute.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                appendLine("  $k: $v")
            }
            appendLine()

            appendLine("--- Predicted Intents ---")
            byPredictedIntent.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                appendLine("  $k: $v")
            }
            appendLine()

            appendLine("--- Flagged Questions: Refused / MULTI_QUESTION / WRONG_RESOURCE (${flaggedRows.size}) ---")
            for (r in flaggedRows.sortedBy { it.result.outcome.name }) {
                val reason = r.result.debugTrace.stageNotes.joinToString("; ").ifBlank { r.result.debugTrace.guardResult }
                appendLine("  [${r.entry.id}] ${r.result.outcome} | reason=$reason | type=${r.entry.rawType} | ${r.entry.question}")
            }
            appendLine()

            appendLine("--- Per-Question Table ---")
            for (r in rows) {
                val intentStr = r.result.debugTrace.intent?.name ?: "-"
                val routeStr = r.result.debugTrace.route?.name ?: "-"
                val fbStr = r.result.debugTrace.fallbackReason?.name ?: "-"
                appendLine(
                    "${r.entry.id}\t${r.entry.sourceFile}\t${r.entry.rawType}\t" +
                        "expectedRoute=${r.expectedRouteLabel}\toutcome=${r.result.outcome}\t" +
                        "intent=$intentStr\troute=$routeStr\tfallback=$fbStr\t" +
                        "q=${r.entry.question.replace("\n", " ")}"
                )
            }
        }

        val reportPath = repoRoot.resolve("rag/build/reports/golden-set-routing-report.txt")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, report, Charsets.UTF_8)

        println("=== Golden Set Route-First Summary ===")
        println("Total: ${rows.size} | Labeled routes: ${labeledRouteRows.size} | UNLABELED: $unlabeledCount")
        println("PRIMARY Route accuracy: $routeMatchedCount/${labeledRouteRows.size} (${fmt(routeAcc)}%)")
        for ((lbl, counts, pct) in routeAccuracyByExpected) {
            println("  $lbl: ${counts.first}/${counts.second} (${fmt(pct)}%)")
        }
        println("SECONDARY Intent accuracy: $intentMatchedCount/${labeledIntentRows.size} (${fmt(intentAcc)}%)")
        println("Outcomes: $byOutcome")
        println("Flagged (${flaggedRows.size}):")
        for (r in flaggedRows.sortedBy { it.result.outcome.name }) {
            val reason = r.result.debugTrace.stageNotes.joinToString("; ").ifBlank { r.result.debugTrace.guardResult }
            println("  [${r.entry.id}] ${r.result.outcome} | $reason | ${r.entry.question}")
        }
        println("Report written to: $reportPath")
    }

    private fun loadRouteLabels(path: Path): Map<String, String> {
        if (!Files.exists(path)) return emptyMap()
        val text = Files.readString(path, Charsets.UTF_8)
        val entryRegex = Regex("\"([^\"]+)\"\\s*:\\s*\"([^\"]+)\"")
        return entryRegex.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun inferExpectedIntent(entry: GoldenEvalEntry): Intent? {
        val rawType = entry.rawType.lowercase()
        val note = entry.note?.lowercase().orEmpty()
        val q = entry.question.lowercase()

        return when {
            rawType == "unsafe" || rawType == "out-of-book" -> null
            rawType == "calculation" -> when {
                "word problem" in note -> Intent.WORD_PROBLEM
                q.startsWith("solve ") || q.contains("equation") || q.contains("factorise") -> Intent.EQUATION
                else -> Intent.CALCULATION
            }
            rawType == "concept" -> Intent.CONCEPT
            "சொல்லும் பொருளும்" in rawType -> Intent.DEFINITION
            "பொருள்" in q && "பொருந்தும்" !in q && "முக்கியத்துவம்" !in q && "மையக் கருத்து" !in q -> Intent.DEFINITION
            "ஆசிரியர்" in q || "இயற்றியவர்" in q || "இயற்பெயர்" in q || "பாடியவர்" in q -> Intent.LESSON_FACT
            entry.sourceFile.startsWith("math_eval") && (rawType == "custom" || rawType == "book-back") -> when {
                q.startsWith("prove ") || q.startsWith("explain why") || q.startsWith("how many zeroes") -> Intent.CONCEPT
                "zero" in q || "polynomial" in q || "equation" in q || "solve " in q || "factorise" in q -> Intent.EQUATION
                "takes " in q && "minutes" in q || "digging a well" in q || "costs ₹" in q || "saves" in q || "train " in q -> Intent.WORD_PROBLEM
                else -> Intent.CALCULATION
            }
            else -> null
        }
    }

    private fun findRepoRoot(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing golden_set/")
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.1f", v)
}
