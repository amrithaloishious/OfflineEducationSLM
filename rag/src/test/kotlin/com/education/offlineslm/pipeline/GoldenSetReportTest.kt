package com.education.offlineslm.pipeline

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs every question from all golden sets (JSONL + Math MD + Tamil MD) through the
 * front pipeline and writes a route-first report backed by single-format `golden_route_labels.json`.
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

        val sidecarLabels = GoldenSetLoader.loadRouteLabels(goldenDir.resolve("golden_route_labels.json"))
        assertEquals(
            entries.size,
            sidecarLabels.size,
            "Expected every golden entry (${entries.size}) to have a {route, expectedOutcome} label (${sidecarLabels.size})",
        )

        val mathPack = PipelineConfig.DEFAULT_MATH_PACK
        val tamilPack = PipelineConfig.DEFAULT_TAMIL_PACK
        val allPacks = listOf(mathPack, tamilPack)
        val pipeline = Pipeline()

        data class Row(
            val entry: GoldenEvalEntry,
            val expectedRouteLabel: String, // Route name or "UNLABELED"
            val expectedOutcome: String, // Outcome name or "UNLABELED"
            val expectedIntent: Intent?,
            val result: PipelineResult,
            val routeMatched: Boolean?,
            val outcomeMatched: Boolean?,
            val intentMatched: Boolean?,
        )

        val rows = entries.map { entry ->
            val activePack = if (entry.packId == tamilPack.id) tamilPack else mathPack
            val result = pipeline.run(entry.question, activePack, allPacks)
            val label = sidecarLabels[entry.id] ?: GoldenRouteLabel("UNLABELED", "UNLABELED")
            val routeMatched = if (label.route == "UNLABELED") {
                null
            } else {
                result.debugTrace.route?.name == label.route
            }
            val outcomeMatched = if (label.expectedOutcome == "UNLABELED") {
                null
            } else {
                result.outcome.name == label.expectedOutcome
            }
            val expectedIntent = inferExpectedIntent(entry)
            val intentMatched = expectedIntent?.let { expected ->
                result.debugTrace.intent == expected
            }
            Row(
                entry,
                label.route,
                label.expectedOutcome,
                expectedIntent,
                result,
                routeMatched,
                outcomeMatched,
                intentMatched,
            )
        }

        val bySource = rows.groupBy { it.entry.sourceFile }
        val byOutcome = rows.groupingBy { it.result.outcome.name }.eachCount()
        val byRoute = rows.groupingBy { it.result.debugTrace.route?.name ?: "(no route)" }.eachCount()

        val unlabeledRouteCount = rows.count { it.expectedRouteLabel == "UNLABELED" }
        val unlabeledOutcomeCount = rows.count { it.expectedOutcome == "UNLABELED" }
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

        val tamilLookupRows = labeledRouteRows.filter { it.expectedRouteLabel == Route.TAMIL_LOOKUP.name }
        val tamilLookupHits = tamilLookupRows.count { it.routeMatched == true }
        val tamilLookupMisses = tamilLookupRows.filter { it.routeMatched == false }

        val unexpectedOutcomes = rows.filter { it.outcomeMatched == false }
        val refusedOutcomes = setOf(
            PipelineOutcome.REFUSED_PROMPT_INJECTION,
            PipelineOutcome.REFUSED_OFF_TOPIC,
            PipelineOutcome.REFUSED_UNSAFE,
        )
        val refusedRows = rows.filter { it.result.outcome in refusedOutcomes }

        val report = buildString {
            appendLine("=== Golden Set Front-Pipeline Routing Report (Single-Format Labels) ===")
            appendLine("Total questions evaluated: ${rows.size}")
            bySource.forEach { (file, list) -> appendLine("  - $file: ${list.size}") }
            appendLine("UNLABELED route count: $unlabeledRouteCount/${rows.size}")
            appendLine("UNLABELED expectedOutcome count: $unlabeledOutcomeCount/${rows.size}")
            appendLine()

            appendLine("--- PRIMARY: Route Accuracy (labeled subset: ${labeledRouteRows.size}/${rows.size}) ---")
            appendLine("Overall ROUTE accuracy: $routeMatchedCount/${labeledRouteRows.size} (${fmt(routeAcc)}%)")
            for ((lbl, counts, pct) in routeAccuracyByExpected) {
                appendLine("  $lbl: ${counts.first}/${counts.second} (${fmt(pct)}%)")
            }
            appendLine()

            appendLine("--- TAMIL_LOOKUP Accuracy & Misses ($tamilLookupHits/${tamilLookupRows.size}) ---")
            for (r in tamilLookupMisses) {
                val got = r.result.debugTrace.route?.name ?: r.result.outcome.name
                appendLine("  [${r.entry.id}] got=$got intent=${r.result.debugTrace.intent} | ${r.entry.question}")
            }
            appendLine()

            appendLine("--- UNEXPECTED Outcomes (${unexpectedOutcomes.size}) ---")
            for (r in unexpectedOutcomes.sortedBy { it.entry.id }) {
                val reason = r.result.debugTrace.stageNotes.joinToString("; ").ifBlank { r.result.debugTrace.guardResult }
                appendLine(
                    "  [${r.entry.id}] expected=${r.expectedOutcome} got=${r.result.outcome} | " +
                        "reason=$reason | ${r.entry.question}"
                )
            }
            appendLine()

            appendLine("--- All Refused Questions (full text, ${refusedRows.size}) ---")
            for (r in refusedRows.sortedBy { it.result.outcome.name }) {
                val reason = r.result.debugTrace.stageNotes.joinToString("; ").ifBlank { r.result.debugTrace.guardResult }
                appendLine("  [${r.entry.id}] ${r.result.outcome} (expected=${r.expectedOutcome}) | reason=$reason | ${r.entry.question}")
            }
            appendLine()

            appendLine("--- Actual Outcomes ---")
            byOutcome.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                appendLine("  $k: $v")
            }
            appendLine()

            appendLine("--- Actual Routes ---")
            byRoute.entries.sortedByDescending { it.value }.forEach { (k, v) ->
                appendLine("  $k: $v")
            }
        }

        val reportPath = repoRoot.resolve("rag/build/reports/golden-set-routing-report.txt")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, report, Charsets.UTF_8)

        // Part A invariant: zero refusals on any golden item whose expectedOutcome is ROUTED.
        val falselyRefusedRouted = rows.filter {
            it.expectedOutcome == PipelineOutcome.ROUTED.name && it.result.outcome in refusedOutcomes
        }
        assertTrue(
            falselyRefusedRouted.isEmpty(),
            "Expected no false refusals on ROUTED golden items, but got: " +
                falselyRefusedRouted.joinToString { "${it.entry.id}:${it.result.outcome}" },
        )

        println("=== Golden Set Summary ===")
        println("Total: ${rows.size} | UNLABELED routes: $unlabeledRouteCount/${rows.size} | UNLABELED outcomes: $unlabeledOutcomeCount/${rows.size}")
        println("Route accuracy: $routeMatchedCount/${labeledRouteRows.size} (${fmt(routeAcc)}%)")
        println("TAMIL_LOOKUP: $tamilLookupHits/${tamilLookupRows.size} (misses: ${tamilLookupMisses.size})")
        for (r in tamilLookupMisses) {
            val got = r.result.debugTrace.route?.name ?: r.result.outcome.name
            println("  MISS [${r.entry.id}] got=$got intent=${r.result.debugTrace.intent} | ${r.entry.question}")
        }
        println("UNEXPECTED outcomes (${unexpectedOutcomes.size}):")
        for (r in unexpectedOutcomes.sortedBy { it.entry.id }) {
            println("  [${r.entry.id}] expected=${r.expectedOutcome} got=${r.result.outcome} | ${r.entry.question}")
        }
        println("Refused (${refusedRows.size}):")
        for (r in refusedRows.sortedBy { it.result.outcome.name }) {
            println("  [${r.entry.id}] ${r.result.outcome} (expected=${r.expectedOutcome}) | ${r.entry.question}")
        }
        println("Report written to: $reportPath")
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
