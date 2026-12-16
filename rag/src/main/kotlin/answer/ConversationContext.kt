package answer

import contracts.ScoredChunk

/**
 * Tracks the most recent grounded turn and classifies/rewrites short multi-turn
 * follow-ups so retrieval and generation stay on the previous topic.
 */
object ConversationContext {

    data class Turn(
        val question: String,
        val answer: String,
        val passages: List<ScoredChunk>,
    )

    sealed interface Resolution {
        data class Continue(val turn: Turn) : Resolution
        data class RewrittenQuery(val query: String) : Resolution
        data class DirectQuery(val query: String) : Resolution
        object MissingPreviousTurn : Resolution
    }

    private val CONTINUATION_PREFIXES = listOf(
        "continue",
        "go on",
        "keep going",
        "complete the solution",
        "finish the answer",
        "finish the solution",
        "தொடரவும்",
        "தொடர்ந்து",
    )

    private val CONTINUATION_EXACT = setOf(
        "more",
        "next",
        "please continue",
    )

    private val FOLLOW_UP_PREFIXES = listOf(
        "explain more",
        "tell me more",
        "elaborate",
        "why",
        "how",
        "give an example",
        "example",
        "what about",
        "clarify",
        "details",
        "விளக்குக",
        "மேலும் விளக்கவும்",
    )

    fun isContinuationRequest(text: String): Boolean {
        val normalized = normalize(text)
        if (normalized in CONTINUATION_EXACT) return true
        return matchesAnyPrefix(normalized, CONTINUATION_PREFIXES)
    }

    fun isTopicFollowUp(text: String): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty() || isContinuationRequest(normalized)) return false
        val wordCount = normalized.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount > 6) return false
        return matchesAnyPrefix(normalized, FOLLOW_UP_PREFIXES)
    }

    fun resolve(query: String, lastTurn: Turn?): Resolution {
        val trimmed = query.trim()
        if (isContinuationRequest(trimmed)) {
            return if (lastTurn != null && lastTurn.passages.isNotEmpty()) {
                Resolution.Continue(lastTurn)
            } else {
                Resolution.MissingPreviousTurn
            }
        }
        if (lastTurn != null && isTopicFollowUp(trimmed)) {
            return Resolution.RewrittenQuery("${lastTurn.question} — $trimmed")
        }
        return Resolution.DirectQuery(trimmed)
    }

    private fun normalize(text: String): String =
        text.trim().lowercase().trimEnd('.', '!', '?')

    private fun matchesAnyPrefix(normalized: String, prefixes: List<String>): Boolean =
        prefixes.any { prefix ->
            normalized == prefix ||
                normalized.startsWith("$prefix ") ||
                normalized.startsWith("$prefix,") ||
                normalized.startsWith("$prefix:")
        }
}
