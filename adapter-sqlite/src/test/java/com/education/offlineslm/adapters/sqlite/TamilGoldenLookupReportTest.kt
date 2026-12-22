package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.GoldenSetLoader
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.QueryAnalyzer
import com.education.offlineslm.pipeline.Route
import com.education.offlineslm.tamil.TamilLookupStageImpl
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Locale

/**
 * Runs all `t-*` DEFINITION and LESSON_FACT golden questions against the REAL
 * `pack-builder/packs/tamil_pack_v3.sqlite`.
 *
 * - Reports lane used, `NOT_COVERED`, fall-through counts, and lookup latency vs budget.
 * - Asserts that verbatim answers returned from glossary/lesson/chunk lookup truly exist in the pack.
 * - Does NOT fail the build on lookup misses / NOT_COVERED / fall-throughs.
 */
class TamilGoldenLookupReportTest {

    @Test
    fun realTamilGoldenLookupReport_verifiesVerbatimGroundTruth() {
        val repoRoot = findRepoRoot()
        val tamilV3 = repoRoot.resolve("pack-builder/packs/tamil_pack_v3.sqlite").toFile()
        val goldenDir = repoRoot.resolve("golden_set")
        assumeTrue("tamil_pack_v3.sqlite not found", tamilV3.exists())

        val conn = JdbcSqliteDriver().open(tamilV3.absolutePath)
        val loadResult = try {
            SqlitePackRepository.openAndValidate(conn, tamilV3.name)
        } finally {
            conn.close()
        }
        assertTrue("Expected valid v3 pack", loadResult.isUsable)
        val repo = loadResult.repository!!
        val tamilPack = repo.meta.toPackInfo()

        val config = PipelineConfig.DEFAULT
        val analyzer = QueryAnalyzer(config)
        val pipeline = Pipeline(
            config = config,
            tamilLookup = TamilLookupStageImpl(
                repositoryProvider = { if (it.id == tamilPack.id) repo else null },
                config = config.tamilLookup,
            ),
        )

        val entries = GoldenSetLoader.loadAll(goldenDir)
            .filter { it.id.startsWith("t-") }
            .filter {
                val intent = analyzer.analyze(it.question).intent
                intent == Intent.DEFINITION || intent == Intent.LESSON_FACT
            }

        assertTrue("Expected Tamil DEFINITION / LESSON_FACT golden items", entries.isNotEmpty())

        val laneCounts = linkedMapOf<String, Int>()
        var notCoveredCount = 0
        var fallThroughCount = 0
        var budgetExceededCount = 0
        val rows = mutableListOf<String>()

        for (entry in entries) {
            val res = pipeline.run(entry.question, tamilPack, listOf(tamilPack))
            val trace = res.debugTrace
            val lane = trace.lookupLane ?: res.outcome.name
            laneCounts[lane] = (laneCounts[lane] ?: 0) + 1
            if (res.answerCard.fallbackReason == FallbackReason.NOT_COVERED) notCoveredCount++
            if (trace.routeChain.size > 1 && trace.routeChain.last() == Route.CONCEPT_RETRIEVAL.name) {
                fallThroughCount++
            }
            if (trace.lookupBudgetExceeded == true) budgetExceededCount++

            // Verify verbatim fidelity against pack records for every matched lookup!
            when (trace.lookupLane) {
                "lesson_table" -> {
                    val lessonId = trace.matchedEntryKeys.firstOrNull()
                    val lesson = lessonId?.let { repo.getLessonById(it) }
                    assertTrue("Matched lesson '$lessonId' must exist in pack", lesson != null)
                    val body = res.answerCard.body
                    val knownValues = listOf(
                        lesson!!.author, lesson.genre, lesson.chapter, lesson.firstPage.toString(),
                        lesson.titleTa, lesson.titleEn,
                    ).filter { it.isNotBlank() }
                    assertTrue(
                        "Lesson fact body '$body' must contain verbatim pack value from $knownValues",
                        knownValues.any { body.contains(it) },
                    )
                }
                "keyword" -> {
                    val chunkId = trace.matchedEntryKeys.firstOrNull()
                    val chunk = chunkId?.let { repo.getChunkById(it) }
                    assertTrue("Matched chunk '$chunkId' must exist in pack", chunk != null)
                    assertTrue(
                        "Keyword sentence '${res.answerCard.body}' must appear verbatim in chunk $chunkId",
                        chunk!!.text.contains(res.answerCard.body),
                    )
                }
                else -> if (trace.lookupLane?.split("+")?.all { it in setOf("exact", "synonym", "reverse") } == true) {
                    assertTrue("Expected non-empty matchedEntryKeys for lane=${trace.lookupLane}", trace.matchedEntryKeys.isNotEmpty())
                    val glossaryConn = JdbcSqliteDriver().open(tamilV3.absolutePath)
                    try {
                        for (key in trace.matchedEntryKeys) {
                            glossaryConn.prepare("SELECT meaning_ta, meaning_en FROM glossary WHERE entry_id = ?").use { stmt ->
                                stmt.bindText(1, key)
                                assertTrue("Matched glossary entry '$key' must exist in pack", stmt.step())
                                val meaningTa = if (stmt.isNull(0)) "" else stmt.getText(0)
                                val meaningEn = if (stmt.isNull(1)) "" else stmt.getText(1)
                                if (meaningTa.isNotBlank()) {
                                    assertTrue(
                                        "Verbatim meaning_ta '$meaningTa' must appear in answer body '${res.answerCard.body}'",
                                        res.answerCard.body.contains(meaningTa),
                                    )
                                }
                                if (meaningEn.isNotBlank()) {
                                    assertTrue(
                                        "Verbatim meaning_en '$meaningEn' must appear in answer body '${res.answerCard.body}'",
                                        res.answerCard.body.contains(meaningEn),
                                    )
                                }
                            }
                        }
                    } finally {
                        glossaryConn.close()
                    }
                }
            }

            // Never leak internal IDs into student-facing body!
            for (key in trace.matchedEntryKeys) {
                assertTrue(
                    "Internal key '$key' leaked into student answer for ${entry.id}: ${res.answerCard.body}",
                    !res.answerCard.body.contains(key),
                )
            }

            val ms = trace.lookupMs?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
            rows += "[${entry.id}] intent=${trace.intent} route=${trace.route} chain=${trace.routeChain} lane=$lane ms=$ms keys=${trace.matchedEntryKeys} | ${entry.question}"
            rows += "    -> ${res.answerCard.body.replace("\n", " / ").take(140)}"
        }

        val reportText = buildString {
            appendLine("=== Tamil Golden Deterministic Lookup Report (Real tamil_pack_v3.sqlite) ===")
            appendLine("Total Tamil DEFINITION/LESSON_FACT items evaluated: ${entries.size}")
            appendLine("NOT_COVERED count: $notCoveredCount")
            appendLine("Fall-through to CONCEPT_RETRIEVAL count: $fallThroughCount")
            appendLine("Lookup latency budget (${config.tamilLookup.lookupLatencyBudgetMs} ms) exceeded: $budgetExceededCount")
            appendLine("Lanes: $laneCounts")
            appendLine()
            rows.forEach { appendLine(it) }
        }

        val outFile = repoRoot.resolve("adapter-sqlite/build/reports/tamil-golden-lookup-report.txt")
        Files.createDirectories(outFile.parent)
        Files.writeString(outFile, reportText, Charsets.UTF_8)
        println(reportText)
        println("Report written to: $outFile")
    }

    private fun findRepoRoot(): java.nio.file.Path {
        var dir: java.nio.file.Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing golden_set/")
    }
}
