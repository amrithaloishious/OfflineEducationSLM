package answer

import com.education.offlineslm.contracts.RetrievalDebugTrace
import java.util.Locale

data class GenerationAttemptTrace(
    val attempt: Int,
    val isRetry: Boolean,
    val finalPrompt: String,
    val rawModelOutput: String,
    val guardResult: String,
    val promptBuildMs: Long = 0L,
    val generationMs: Long = 0L,
    val outputGuardMs: Long = 0L,
)

data class QuestionTimings(
    val preprocessMs: Long = 0L,
    val inputGuardMs: Long = 0L,
    val routeMs: Long = 0L,
    val calculatorMs: Long = 0L,
    val retrievalMs: Long = 0L,
    val contextBuildMs: Long = 0L,
    val promptBuildMs: Long = 0L,
    val generationMs: Long = 0L,
    val outputGuardMs: Long = 0L,
    val totalMs: Long = 0L,
)

data class QuestionDebugTrace(
    val question: String,
    val packId: String,
    val detectedLanguage: String,
    val detectedScripts: Set<String> = emptySet(),
    val intent: String,
    val retrievalTrace: RetrievalDebugTrace? = null,
    val ragBGatePassed: Boolean? = null,
    val ragBGateReason: String? = null,
    val finalPrompt: String? = null,
    val rawModelOutput: String? = null,
    val guardResult: String? = null,
    val outcome: String = "",
    val attempts: List<GenerationAttemptTrace> = emptyList(),
    val timingsMs: QuestionTimings = QuestionTimings(),
) {
    fun formatPretty(indent: String = ""): String = buildString {
        appendLine("${indent}=== Debug Trace ===")
        appendLine("${indent}question          : $question")
        appendLine("${indent}pack              : $packId")
        appendLine("${indent}detected_language : $detectedLanguage (scripts=${detectedScripts.ifEmpty { setOf("LATIN") }})")
        appendLine("${indent}intent            : $intent")

        if (retrievalTrace != null) {
            appendLine("${indent}retrieval_query   : ${retrievalTrace.normalizedQuery} (lang=${retrievalTrace.detectedLanguage}, pack=${retrievalTrace.packId})")
            appendLine("${indent}lane_keyword_top5 :")
            if (retrievalTrace.keywordTop5.isEmpty()) {
                appendLine("${indent}  (none)")
            } else {
                retrievalTrace.keywordTop5.forEachIndexed { idx, hit ->
                    appendLine("${indent}  ${idx + 1}. chunk=${hit.chunkId} score=${fmt(hit.score)} pack=${hit.packId}")
                }
            }
            appendLine("${indent}lane_vector_top5  :")
            if (retrievalTrace.vectorTop5.isEmpty()) {
                appendLine("${indent}  (none)")
            } else {
                retrievalTrace.vectorTop5.forEachIndexed { idx, hit ->
                    appendLine("${indent}  ${idx + 1}. chunk=${hit.chunkId} score=${fmt(hit.score)} pack=${hit.packId}")
                }
            }
            appendLine("${indent}lane_glossary_top5:")
            if (retrievalTrace.glossaryTop5.isEmpty()) {
                appendLine("${indent}  (none)")
            } else {
                retrievalTrace.glossaryTop5.forEachIndexed { idx, hit ->
                    val scoreStr = hit.score?.let { fmt(it) } ?: "n/a"
                    appendLine("${indent}  ${idx + 1}. term=${hit.term} (${hit.language}) chunk=${hit.chunkId} score=$scoreStr pack=${hit.packId} meaning=${hit.meaningEn}")
                }
            }
            val gate = retrievalTrace.gateDecision
            if (gate != null) {
                appendLine(
                    "${indent}gate_decision     : level=${gate.level} passed=${gate.passed} " +
                        "needsFeedback=${gate.needsFeedback} topRrf=${gate.topRrfScore?.let { fmt(it) } ?: "n/a"} " +
                        "bestVec=${gate.bestVectorScore?.let { fmt(it) } ?: "n/a"} reason=${gate.reason ?: "ok"}"
                )
            }
            val rt = retrievalTrace.timingsMs
            appendLine(
                "${indent}retrieval_timings : lang=${rt.languageMs}ms kw=${rt.keywordMs}ms embed=${rt.embedMs}ms " +
                    "vec=${rt.vectorMs}ms glossary=${rt.glossaryMs}ms rrf=${rt.rrfMs}ms enrich=${rt.enrichMs}ms " +
                    "gate=${rt.gateMs}ms total=${rt.totalMs}ms"
            )
        } else {
            appendLine("${indent}retrieval_trace   : (not executed)")
        }

        if (ragBGatePassed != null) {
            appendLine("${indent}ragb_gate         : passed=$ragBGatePassed reason=${ragBGateReason ?: "ok"}")
        }
        appendLine("${indent}guard_result      : ${guardResult ?: "(none)"}")
        appendLine("${indent}outcome           : $outcome")
        if (finalPrompt != null) {
            appendLine("${indent}final_prompt      :")
            finalPrompt.lines().forEach { line -> appendLine("${indent}  | $line") }
        } else {
            appendLine("${indent}final_prompt      : (none)")
        }
        if (rawModelOutput != null) {
            appendLine("${indent}raw_model_output  :")
            rawModelOutput.lines().forEach { line -> appendLine("${indent}  | $line") }
        } else {
            appendLine("${indent}raw_model_output  : (none)")
        }
        if (attempts.size > 1) {
            appendLine("${indent}attempts (${attempts.size}):")
            for (a in attempts) {
                appendLine(
                    "${indent}  - attempt=${a.attempt} retry=${a.isRetry} guard=${a.guardResult} " +
                        "timings(prompt=${a.promptBuildMs}ms gen=${a.generationMs}ms guard=${a.outputGuardMs}ms)"
                )
            }
        }
        val t = timingsMs
        appendLine(
            "${indent}timings_ms        : preprocess=${t.preprocessMs} inputGuard=${t.inputGuardMs} route=${t.routeMs} " +
                "calc=${t.calculatorMs} retrieval=${t.retrievalMs} context=${t.contextBuildMs} " +
                "prompt=${t.promptBuildMs} gen=${t.generationMs} outputGuard=${t.outputGuardMs} total=${t.totalMs}"
        )
    }.trimEnd()

    private fun fmt(value: Float): String = String.format(Locale.US, "%.4f", value)
}
