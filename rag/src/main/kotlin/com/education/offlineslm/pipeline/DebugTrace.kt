package com.education.offlineslm.pipeline

import java.util.Locale

/**
 * Per-stage wall-clock timings in milliseconds (sub-ms values rounded using nanos).
 */
data class StageTimings(
    val preprocessMs: Double = 0.0,
    val greetingCheckMs: Double = 0.0,
    val inputGuardMs: Double = 0.0,
    val queryAnalysisMs: Double = 0.0,
    val resourceCheckMs: Double = 0.0,
    val routeMs: Double = 0.0,
    val totalMs: Double = 0.0,
) {
    fun toJson(): String = buildString {
        append('{')
        append("\"preprocessMs\":").append(fmtNum(preprocessMs)).append(',')
        append("\"greetingCheckMs\":").append(fmtNum(greetingCheckMs)).append(',')
        append("\"inputGuardMs\":").append(fmtNum(inputGuardMs)).append(',')
        append("\"queryAnalysisMs\":").append(fmtNum(queryAnalysisMs)).append(',')
        append("\"resourceCheckMs\":").append(fmtNum(resourceCheckMs)).append(',')
        append("\"routeMs\":").append(fmtNum(routeMs)).append(',')
        append("\"totalMs\":").append(fmtNum(totalMs))
        append('}')
    }

    private fun fmtNum(v: Double): String = String.format(Locale.US, "%.3f", v)
}

/**
 * Complete internal debug trace recorded per question across the front pipeline.
 * Contains internal codes and pack IDs; MUST ONLY be shown in the debug panel or logs.
 */
data class PipelineDebugTrace(
    val originalInput: String,
    val cleanedInput: String,
    val segments: List<String> = emptyList(),
    val truncated: Boolean = false,
    val activePackId: String = "",
    val installedPackIds: List<String> = emptyList(),
    val guardResult: String = "NOT_RUN",
    val scriptSpans: List<ScriptSpan> = emptyList(),
    val intent: Intent? = null,
    val intentReason: String? = null,
    val subjectHints: Set<String> = emptySet(),
    val resourceCheckResult: String = "NOT_RUN",
    val evidenceChecked: Boolean = false,
    val route: Route? = null,
    val routeChain: List<String> = emptyList(),
    val lookupLane: String? = null,
    val matchedEntryKeys: List<String> = emptyList(),
    val lookupMs: Double? = null,
    val lookupBudgetExceeded: Boolean? = null,
    val fallbackReason: FallbackReason? = null,
    val outcome: PipelineOutcome = PipelineOutcome.ROUTED,
    val mathTaskType: String? = null,
    val mathStepCount: Int? = null,
    val mathVerificationMethod: String? = null,
    val mathVerificationPassed: Boolean? = null,
    val mathIsApproximate: Boolean? = null,
    val mathEngineMs: Double? = null,
    val timings: StageTimings = StageTimings(),
    val stageNotes: List<String> = emptyList(),
) {
    /**
     * Serialises the entire trace to valid JSON without external dependencies.
     */
    fun toJson(pretty: Boolean = true): String {
        val nl = if (pretty) "\n" else ""
        val ind = if (pretty) "  " else ""
        val sp = if (pretty) " " else ""

        return buildString {
            append('{').append(nl)
            append(ind).append("\"originalInput\":").append(sp).append(jsonString(originalInput)).append(',').append(nl)
            append(ind).append("\"cleanedInput\":").append(sp).append(jsonString(cleanedInput)).append(',').append(nl)
            append(ind).append("\"segments\":").append(sp).append(jsonStringArray(segments)).append(',').append(nl)
            append(ind).append("\"truncated\":").append(sp).append(truncated).append(',').append(nl)
            append(ind).append("\"activePackId\":").append(sp).append(jsonString(activePackId)).append(',').append(nl)
            append(ind).append("\"installedPackIds\":").append(sp).append(jsonStringArray(installedPackIds)).append(',').append(nl)
            append(ind).append("\"guardResult\":").append(sp).append(jsonString(guardResult)).append(',').append(nl)
            append(ind).append("\"scriptSpans\":").append(sp).append(scriptSpansToJson(pretty)).append(',').append(nl)
            append(ind).append("\"intent\":").append(sp).append(intent?.let { jsonString(it.name) } ?: "null").append(',').append(nl)
            append(ind).append("\"intentReason\":").append(sp).append(intentReason?.let { jsonString(it) } ?: "null").append(',').append(nl)
            append(ind).append("\"subjectHints\":").append(sp).append(jsonStringArray(subjectHints.sorted())).append(',').append(nl)
            append(ind).append("\"resourceCheckResult\":").append(sp).append(jsonString(resourceCheckResult)).append(',').append(nl)
            append(ind).append("\"evidenceChecked\":").append(sp).append(evidenceChecked).append(',').append(nl)
            append(ind).append("\"route\":").append(sp).append(route?.let { jsonString(it.name) } ?: "null").append(',').append(nl)
            append(ind).append("\"routeChain\":").append(sp).append(jsonStringArray(routeChain)).append(',').append(nl)
            append(ind).append("\"lookupLane\":").append(sp).append(lookupLane?.let { jsonString(it) } ?: "null").append(',').append(nl)
            append(ind).append("\"matchedEntryKeys\":").append(sp).append(jsonStringArray(matchedEntryKeys)).append(',').append(nl)
            append(ind).append("\"lookupMs\":").append(sp).append(lookupMs?.let { String.format(Locale.US, "%.3f", it) } ?: "null").append(',').append(nl)
            append(ind).append("\"lookupBudgetExceeded\":").append(sp).append(lookupBudgetExceeded?.toString() ?: "null").append(',').append(nl)
            append(ind).append("\"fallbackReason\":").append(sp).append(fallbackReason?.let { jsonString(it.name) } ?: "null").append(',').append(nl)
            append(ind).append("\"outcome\":").append(sp).append(jsonString(outcome.name)).append(',').append(nl)
            append(ind).append("\"mathTaskType\":").append(sp).append(mathTaskType?.let { jsonString(it) } ?: "null").append(',').append(nl)
            append(ind).append("\"mathStepCount\":").append(sp).append(mathStepCount?.toString() ?: "null").append(',').append(nl)
            append(ind).append("\"mathVerificationMethod\":").append(sp).append(mathVerificationMethod?.let { jsonString(it) } ?: "null").append(',').append(nl)
            append(ind).append("\"mathVerificationPassed\":").append(sp).append(mathVerificationPassed?.toString() ?: "null").append(',').append(nl)
            append(ind).append("\"mathIsApproximate\":").append(sp).append(mathIsApproximate?.toString() ?: "null").append(',').append(nl)
            append(ind).append("\"mathEngineMs\":").append(sp).append(mathEngineMs?.let { String.format(Locale.US, "%.3f", it) } ?: "null").append(',').append(nl)
            append(ind).append("\"timings\":").append(sp).append(timings.toJson()).append(',').append(nl)
            append(ind).append("\"stageNotes\":").append(sp).append(jsonStringArray(stageNotes)).append(nl)
            append('}')
        }
    }

    private fun scriptSpansToJson(pretty: Boolean): String {
        if (scriptSpans.isEmpty()) return "[]"
        val nl = if (pretty) "\n" else ""
        val ind = if (pretty) "    " else ""
        val closeInd = if (pretty) "  " else ""
        return buildString {
            append('[').append(nl)
            scriptSpans.forEachIndexed { idx, span ->
                append(ind)
                append("{\"type\":").append(jsonString(span.type.name))
                append(",\"text\":").append(jsonString(span.text))
                append(",\"start\":").append(span.start)
                append(",\"end\":").append(span.end)
                append('}')
                if (idx < scriptSpans.lastIndex) append(',')
                append(nl)
            }
            append(closeInd).append(']')
        }
    }

    companion object {
        internal fun jsonString(value: String): String = buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            append("\\u%04x".format(ch.code))
                        } else {
                            append(ch)
                        }
                    }
                }
            }
            append('"')
        }

        private fun jsonStringArray(values: Collection<String>): String =
            values.joinToString(prefix = "[", postfix = "]", separator = ", ") { jsonString(it) }
    }
}
