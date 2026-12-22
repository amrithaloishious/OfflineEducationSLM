package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.pack.KeywordSimilarExamplesProvider
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.GoldenSetLoader
import com.education.offlineslm.pipeline.PackInfo
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.retrieval.ConceptRetrievalStageImpl
import com.education.offlineslm.retrieval.NoOpTextEmbedder
import com.education.offlineslm.retrieval.RealPackEvidenceProvider
import com.education.offlineslm.retrieval.UnavailableConceptSlm
import com.education.offlineslm.tamil.TamilLookupStageImpl
import eval.GoldenSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale

/**
 * Evaluates all 330 golden items against the REAL `tamil_pack_v3.sqlite` and `math_pack_v3.sqlite`
 * through the full v3 front pipeline + Tamil lookup + MathEngine + Concept Retrieval & Gate.
 *
 * On desktop JVM, Android-only `onnxruntime-android` is not loaded (`vector_available=false`,
 * `NoOpTextEmbedder` used), so the report records BM25 + gate keyword fallback metrics and writes
 * the full Phase 8 calibration CSV to `adapter-sqlite/build/reports/golden-gate-features.csv`.
 *
 * Does NOT fail the build on gate/threshold misses (Phase 8 calibrates thresholds).
 */
class ConceptGoldenEvalReportTest {

    @Test
    fun realPackGoldenEval_writesGateFeatureCsvAndSummaryReport() {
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

        val config = PipelineConfig.DEFAULT
        val evidenceProvider = RealPackEvidenceProvider(
            repositoryProvider = repoProvider,
            embedder = NoOpTextEmbedder,
            config = config,
        )
        val pipeline = Pipeline(
            config = config,
            evidenceProvider = evidenceProvider,
            similarExamplesProvider = KeywordSimilarExamplesProvider(
                mathRepositoryProvider = { mathRepo },
                config = config.tamilLookup,
            ),
            tamilLookup = TamilLookupStageImpl(
                repositoryProvider = repoProvider,
                config = config.tamilLookup,
            ),
            conceptRetrieval = ConceptRetrievalStageImpl(
                repositoryProvider = repoProvider,
                embedder = NoOpTextEmbedder,
                slm = UnavailableConceptSlm,
                evidenceProvider = evidenceProvider,
                config = config,
            ),
        )

        val goldenDir = repoRoot.resolve("golden_set")
        val entries = GoldenSetLoader.loadAll(goldenDir)
        val labels = GoldenSetLoader.loadRouteLabels(goldenDir.resolve("golden_route_labels.json"))
        val expectedPagesMap = parseExpectedTamilPages(goldenDir.resolve("tamil_eval_110_questions_and_answers_v2.md"))
        val expectedChunksMap = GoldenSet.load(goldenDir.resolve("golden_rag_b_draft.jsonl"))
            .associate { it.id to it.expectedChunks }
        assertEquals(entries.size, labels.size)

        val refusedOutcomes = setOf(
            PipelineOutcome.REFUSED_PROMPT_INJECTION,
            PipelineOutcome.REFUSED_OFF_TOPIC,
            PipelineOutcome.REFUSED_UNSAFE,
        )

        var unexpectedOutcomeCount = 0
        val unexpectedLines = mutableListOf<String>()
        val outcomeCounts = linkedMapOf<String, Int>()
        val fallbackCounts = linkedMapOf<String, Int>()

        // Gate verdict counts: same-language vs cross-language
        val sameLangVerdicts = linkedMapOf<String, Int>()
        val crossLangVerdicts = linkedMapOf<String, Int>()

        // Retrieval hit tracking where expected page is known
        var sourceEvalTotal = 0
        var sourceEvalHitsTop4 = 0

        val csvLines = mutableListOf(
            "id,pack_id,language,is_cross_lang,intent,expected_route,actual_route,expected_outcome,actual_outcome,fallback_reason,reached_concept_gate,gate_verdict,gate_reason,top_rrf,rrf_gap,best_vec,vec_gap,top_bm25,in_both_count,has_kw,vector_available,top4_chunk_ids,chosen_chunk_ids,expected_source,hit_top4,total_ms"
        )

        val allLatencies = mutableListOf<Double>()

        for (entry in entries) {
            val activePack = if (entry.packId == PipelineConfig.DEFAULT_TAMIL_PACK.id || entry.language == "ta") {
                tamilPack
            } else {
                mathPack
            }
            val label = labels[entry.id]!!
            val res = pipeline.run(entry.question, activePack, installedPacks)
            val trace = res.debugTrace
            allLatencies += trace.timings.totalMs

            val outKey = res.outcome.name
            outcomeCounts[outKey] = (outcomeCounts[outKey] ?: 0) + 1
            res.answerCard.fallbackReason?.name?.let { fb ->
                fallbackCounts[fb] = (fallbackCounts[fb] ?: 0) + 1
            }

            // Never falsely refuse any ROUTED golden item
            if (label.expectedOutcome == PipelineOutcome.ROUTED.name) {
                assertTrue(
                    "False refusal on ROUTED ${entry.id}: ${res.outcome}",
                    res.outcome !in refusedOutcomes,
                )
            }

            val outcomeMatched = if (label.expectedOutcome == "UNLABELED") {
                true
            } else {
                res.outcome.name == label.expectedOutcome ||
                    res.answerCard.fallbackReason?.name == label.expectedOutcome
            }
            if (!outcomeMatched) {
                unexpectedOutcomeCount++
                unexpectedLines += "[${entry.id}] expected=${label.expectedOutcome} got=${res.outcome}/${res.answerCard.fallbackReason} | route=${trace.route} | ${entry.question}"
            }

            val concept = trace.conceptTrace
            val gateInputs = concept?.gateInputs
            if (concept != null) {
                val map = if (gateInputs?.isCrossLanguage == true) crossLangVerdicts else sameLangVerdicts
                map[concept.gateVerdict] = (map[concept.gateVerdict] ?: 0) + 1
            }

            val expectedPages = expectedPagesMap[entry.id].orEmpty()
            val expectedChunkIds = expectedChunksMap[entry.id].orEmpty()
            var hitTop4 = ""
            if (concept != null && (expectedPages.isNotEmpty() || expectedChunkIds.isNotEmpty())) {
                sourceEvalTotal++
                val activeRepo = repos[activePack.id]
                val retrievedIds = concept.fusedHits.map { it.chunkId }
                val retrievedPages = retrievedIds.mapNotNull { cid ->
                    activeRepo?.getChunkById(cid)?.page
                }
                val pageMatched = expectedPages.isNotEmpty() &&
                    retrievedPages.any { p -> expectedPages.any { exp -> kotlin.math.abs(p - exp) <= 1 } }
                val chunkMatched = expectedChunkIds.isNotEmpty() &&
                    retrievedIds.any { it in expectedChunkIds }
                val matched = pageMatched || chunkMatched
                if (matched) sourceEvalHitsTop4++
                hitTop4 = matched.toString()
            }

            // Never leak internal chunk/pack IDs into student-facing body when answered directly
            if (res.answerCard.fallbackReason == null && concept != null) {
                for (cid in concept.chosenContextChunkIds) {
                    assertTrue(
                        "Chunk ID '$cid' leaked into student body on ${entry.id}",
                        !res.answerCard.body.contains(cid),
                    )
                }
            }

            val expSrcStr = when {
                expectedPages.isNotEmpty() -> "p.${expectedPages.joinToString("/")}"
                expectedChunkIds.isNotEmpty() -> expectedChunkIds.joinToString("|")
                else -> ""
            }
            csvLines += listOf(
                csv(entry.id),
                csv(activePack.id),
                csv(entry.language),
                csv(gateInputs?.isCrossLanguage?.toString() ?: ""),
                csv(trace.intent?.name ?: ""),
                csv(label.route),
                csv(trace.route?.name ?: ""),
                csv(label.expectedOutcome),
                csv(res.outcome.name),
                csv(res.answerCard.fallbackReason?.name ?: ""),
                csv((concept != null).toString()),
                csv(concept?.gateVerdict ?: ""),
                csv(concept?.gateReason ?: ""),
                csv(gateInputs?.topRrfScore?.let { fmt(it.toDouble(), 5) } ?: ""),
                csv(gateInputs?.rrfGap?.let { fmt(it.toDouble(), 5) } ?: ""),
                csv(gateInputs?.bestVectorScore?.let { fmt(it.toDouble(), 4) } ?: ""),
                csv(gateInputs?.vectorGap?.let { fmt(it.toDouble(), 4) } ?: ""),
                csv(gateInputs?.topBm25Score?.let { fmt(it, 4) } ?: ""),
                csv(gateInputs?.inBothLanesCount?.toString() ?: ""),
                csv(gateInputs?.hasKeywordEvidence?.toString() ?: ""),
                csv(gateInputs?.vectorAvailable?.toString() ?: ""),
                csv(concept?.fusedHits?.joinToString("|") { it.chunkId } ?: ""),
                csv(concept?.chosenContextChunkIds?.joinToString("|") ?: ""),
                csv(expSrcStr),
                csv(hitTop4),
                csv(fmt(trace.timings.totalMs, 3)),
            ).joinToString(",")
        }

        val reportsDir = repoRoot.resolve("adapter-sqlite/build/reports")
        Files.createDirectories(reportsDir)
        val csvPath = reportsDir.resolve("golden-gate-features.csv")
        Files.writeString(csvPath, csvLines.joinToString("\n"), Charsets.UTF_8)

        val sortedLat = allLatencies.sorted()
        val avgLat = if (sortedLat.isNotEmpty()) sortedLat.average() else 0.0
        val p95Lat = if (sortedLat.isNotEmpty()) sortedLat[(sortedLat.size * 0.95).toInt().coerceAtMost(sortedLat.lastIndex)] else 0.0

        val hitPct = if (sourceEvalTotal > 0) 100.0 * sourceEvalHitsTop4 / sourceEvalTotal else 0.0
        val reportText = buildString {
            appendLine("=== Phase 5+6 Real-Pack Golden Evaluation Report ===")
            appendLine("Total golden items: ${entries.size}")
            appendLine("Embedder on JVM: NoOpTextEmbedder (vector_available=false; Android ONNX AAR runs on device)")
            appendLine("SLM on JVM: UnavailableConceptSlm (gate verdicts & BM25/RRF features fully measured)")
            appendLine()
            appendLine("--- Outcome & Fallback Counts ---")
            appendLine("Outcomes: $outcomeCounts")
            appendLine("FallbackReasons: $fallbackCounts")
            appendLine("UNEXPECTED outcomes (expectedOutcome mismatch): $unexpectedOutcomeCount / ${entries.size}")
            unexpectedLines.forEach { appendLine("  $it") }
            appendLine()
            appendLine("--- Concept Gate Verdicts (Same-Language vs Cross-Language) ---")
            appendLine("Same-language verdicts:  $sameLangVerdicts")
            appendLine("Cross-language verdicts: $crossLangVerdicts")
            appendLine()
            appendLine("--- Concept Retrieval Hit Rate (items with expected Tamil page citation) ---")
            appendLine("Top-4 page hit rate (+/- 1 page): $sourceEvalHitsTop4 / $sourceEvalTotal (${fmt(hitPct, 1)}%)")
            appendLine()
            appendLine("--- End-to-End Pipeline Latency (excluding unavailable SLM) ---")
            appendLine("Mean: ${fmt(avgLat, 2)} ms | p95: ${fmt(p95Lat, 2)} ms")
            appendLine("Gate features CSV: $csvPath")
        }

        val reportPath = reportsDir.resolve("concept-golden-eval-report.txt")
        Files.writeString(reportPath, reportText, Charsets.UTF_8)
        println(reportText)

        assertTrue("Expected CSV to have header + 330 rows", csvLines.size == entries.size + 1)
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

    private fun parseExpectedTamilPages(path: Path): Map<String, List<Int>> {
        if (!Files.exists(path)) return emptyMap()
        val out = linkedMapOf<String, List<Int>>()
        val qRegex = Regex("^\\*\\*(Q\\d+|BB\\d+)\\.\\*\\*\\s*(.+)$")
        val pageTrailer = Regex("\\((?:பக்கங்கள்|பக்கம்)\\s*([^)]*)\\)\\s*$")
        val intRegex = Regex("\\d+")
        var currentId: String? = null
        val buf = StringBuilder()

        fun flush() {
            val qId = currentId ?: return
            val full = buf.toString().trim()
            val trailer = pageTrailer.find(full)
            if (trailer != null) {
                val pages = intRegex.findAll(trailer.groupValues[1])
                    .mapNotNull { it.value.toIntOrNull() }
                    .toList()
                if (pages.isNotEmpty()) {
                    out[qId] = pages
                }
            }
            currentId = null
            buf.setLength(0)
        }

        for (rawLine in Files.readAllLines(path, Charsets.UTF_8)) {
            val line = rawLine.trim()
            val m = qRegex.find(line)
            if (m != null) {
                flush()
                currentId = "t-${m.groupValues[1]}"
                buf.append(m.groupValues[2])
            } else if (currentId != null) {
                if (line.isBlank() || line.startsWith(">") || line.startsWith("#")) {
                    flush()
                } else {
                    buf.append(' ').append(line)
                }
            }
        }
        flush()
        return out
    }

    private fun csv(v: String): String {
        val escaped = v.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun fmt(v: Double, digits: Int): String = String.format(Locale.US, "%.${digits}f", v)

    private fun findRepoRoot(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing golden_set/")
    }
}
