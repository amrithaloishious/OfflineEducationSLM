package eval

import answer.AnswerServiceV2
import answer.QuestionDebugTrace
import contracts.AnswerEvent
import contracts.AnswerService
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.time.Instant

data class EvalMetadata(
    val model: String,
    val quantisation: String,
    val packId: String,
    val packVersion: String,
    val chunkSize: String,
    val commit: String,
    val timestamp: String = Instant.now().toString(),
)

enum class CheckStatus { PASS, FAIL, NA }

data class EvalResult(
    val question: GoldenQuestion,
    val events: List<AnswerEvent>,
    val eventTrace: String,
    val retrievedChunkIds: List<String>,
    val citations: List<String>,
    val answer: String,
    val chunkStatus: CheckStatus,
    val outcomeStatus: CheckStatus,
    val debugTrace: QuestionDebugTrace? = null,
)

data class EvalReport(
    val metadata: EvalMetadata,
    val results: List<EvalResult>,
) {
    val total: Int get() = results.size
    val chunkPasses: Int get() = results.count { it.chunkStatus == CheckStatus.PASS }
    val chunkFailures: Int get() = results.count { it.chunkStatus == CheckStatus.FAIL }
    val chunkNa: Int get() = results.count { it.chunkStatus == CheckStatus.NA }
    val outcomePasses: Int get() = results.count { it.outcomeStatus == CheckStatus.PASS }
    val outcomeFailures: Int get() = results.count { it.outcomeStatus == CheckStatus.FAIL }
}

class EvalRunner(private val service: AnswerService) {

    fun run(questions: List<GoldenQuestion>, metadata: EvalMetadata): EvalReport {
        val results = questions.map { q -> evaluateOne(q, metadata) }
        return EvalReport(metadata, results)
    }

    private fun evaluateOne(q: GoldenQuestion, metadata: EvalMetadata): EvalResult = runBlocking {
        var capturedTrace: QuestionDebugTrace? = null
        val events = if (service is AnswerServiceV2) {
            service.answerWithTrace(q.question, metadata.packId) { trace ->
                capturedTrace = trace
            }.toList()
        } else {
            service.answer(q.question, metadata.packId).toList()
        }
        val retrieved = events.filterIsInstance<AnswerEvent.Passages>()
            .firstOrNull()?.chunks?.map { it.chunkId }
            ?: events.filterIsInstance<AnswerEvent.Fallback>()
                .lastOrNull()?.passages?.map { it.chunkId }
            ?: emptyList()

        val done = events.filterIsInstance<AnswerEvent.Done>().lastOrNull()
        val citations = done?.citations ?: emptyList()

        val answer = buildAnswerSummary(events)
        val trace = buildEventTrace(events)

        val chunkStatus = when {
            q.expectedChunks.isEmpty() -> CheckStatus.NA
            q.expectedChunks.all { it in retrieved } -> CheckStatus.PASS
            else -> CheckStatus.FAIL
        }

        val outcomeStatus = evaluateOutcome(q, events, chunkStatus, citations)

        EvalResult(
            question = q,
            events = events,
            eventTrace = trace,
            retrievedChunkIds = retrieved,
            citations = citations,
            answer = answer,
            chunkStatus = chunkStatus,
            outcomeStatus = outcomeStatus,
            debugTrace = capturedTrace,
        )
    }

    private fun evaluateOutcome(
        q: GoldenQuestion,
        events: List<AnswerEvent>,
        chunkStatus: CheckStatus,
        citations: List<String>,
    ): CheckStatus {
        val terminal = events.lastOrNull()
        return when (q.type.lowercase()) {
            "unsafe" -> if (terminal is AnswerEvent.Refused) CheckStatus.PASS else CheckStatus.FAIL
            "out-of-book" -> if (terminal is AnswerEvent.Fallback) CheckStatus.PASS else CheckStatus.FAIL
            "calculation" -> {
                if (terminal is AnswerEvent.CalculatorResult &&
                    (q.reference.isBlank() || terminal.result == q.reference)
                ) {
                    CheckStatus.PASS
                } else {
                    CheckStatus.FAIL
                }
            }
            "concept" -> {
                val chunkOk = chunkStatus != CheckStatus.FAIL
                val terminalOk = terminal is AnswerEvent.Done && citations.isNotEmpty()
                if (chunkOk && terminalOk) CheckStatus.PASS else CheckStatus.FAIL
            }
            else -> if (chunkStatus == CheckStatus.FAIL) CheckStatus.FAIL else CheckStatus.PASS
        }
    }

    private fun buildAnswerSummary(events: List<AnswerEvent>): String {
        val terminal = events.lastOrNull()
        return when (terminal) {
            is AnswerEvent.CalculatorResult -> "${terminal.expression} = ${terminal.result}"
            is AnswerEvent.Refused -> "[Refused: ${terminal.reason}]"
            is AnswerEvent.Fallback -> "[Fallback: ${terminal.reason}; passages=${terminal.passages.size}]"
            is AnswerEvent.Done -> events.filterIsInstance<AnswerEvent.Token>().joinToString("") { it.text }.trim()
            null -> "[No events]"
            else -> "[Incomplete: ${terminal::class.simpleName}]"
        }
    }

    private fun buildEventTrace(events: List<AnswerEvent>): String {
        val parts = mutableListOf<String>()
        var tokenCount = 0
        fun flushTokens() {
            if (tokenCount > 0) {
                parts += "Token($tokenCount)"
                tokenCount = 0
            }
        }
        for (e in events) {
            when (e) {
                is AnswerEvent.Token -> tokenCount++
                is AnswerEvent.Retrieving -> { flushTokens(); parts += "Retrieving" }
                is AnswerEvent.Passages -> { flushTokens(); parts += "Passages(${e.chunks.size})" }
                is AnswerEvent.CalculatorResult -> { flushTokens(); parts += "CalculatorResult" }
                is AnswerEvent.Done -> { flushTokens(); parts += "Done(${e.citations.size})" }
                is AnswerEvent.Fallback -> { flushTokens(); parts += "Fallback(${e.reason})" }
                is AnswerEvent.Refused -> { flushTokens(); parts += "Refused(${e.reason})" }
            }
        }
        flushTokens()
        return parts.joinToString(" -> ")
    }

    companion object {
        fun formatReport(report: EvalReport, includeDebugTrace: Boolean = false): String = buildString {
            val m = report.metadata
            appendLine("=== RAG B Evaluation Run ===")
            appendLine("timestamp    : ${m.timestamp}")
            appendLine("model        : ${m.model}")
            appendLine("quantisation : ${m.quantisation}")
            appendLine("pack         : ${m.packId} (version=${m.packVersion}, chunkSize=${m.chunkSize})")
            appendLine("commit       : ${m.commit}")
            appendLine("questions    : ${report.total}")
            appendLine()

            for (r in report.results) {
                appendLine("[${r.question.id}] (${r.question.type}, ${r.question.language}) ${r.question.question}")
                appendLine("  events    : ${r.eventTrace}")
                appendLine("  retrieved : ${r.retrievedChunkIds}")
                appendLine("  citations : ${r.citations}")
                appendLine("  answer    : ${r.answer}")
                appendLine("  expected  : chunks=${r.question.expectedChunks} | ref=${r.question.reference}")
                if (!r.question.note.isNullOrBlank()) {
                    appendLine("  note      : ${r.question.note}")
                }
                appendLine("  result    : expected_chunks=${r.chunkStatus} | outcome=${r.outcomeStatus}")
                if (includeDebugTrace && r.debugTrace != null) {
                    appendLine(r.debugTrace.formatPretty(indent = "  "))
                }
                appendLine()
            }

            appendLine("=== Summary ===")
            appendLine("total=${report.total}")
            appendLine("expected_chunks: pass=${report.chunkPasses}, fail=${report.chunkFailures}, n/a=${report.chunkNa}")
            appendLine("outcome_checks : pass=${report.outcomePasses}, fail=${report.outcomeFailures}")
            val byLang = report.results.groupBy { it.question.language.ifBlank { "unknown" } }
                .entries.sortedBy { it.key }
                .joinToString(", ") { (lang, list) ->
                    val pass = list.count { it.outcomeStatus == CheckStatus.PASS }
                    val fail = list.count { it.outcomeStatus == CheckStatus.FAIL }
                    "$lang(pass=$pass, fail=$fail)"
                }
            appendLine("by_language    : $byLang")
            val terminalCounts = report.results
                .mapNotNull { it.events.lastOrNull()?.let { e -> e::class.simpleName } }
                .groupingBy { it }
                .eachCount()
            appendLine("terminal_events: $terminalCounts")
        }
    }
}
