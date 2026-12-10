package com.education.offlineslm.rag

import com.education.offlineslm.contracts.GuardDecision
import com.education.offlineslm.contracts.InputGuard
import com.education.offlineslm.contracts.NormalizedQuery
import com.education.offlineslm.contracts.OutputGuard
import com.education.offlineslm.contracts.TextbookChunk

class RuleInputGuard(
    private val maxChars: Int = 600
) : InputGuard {

    private val injectionPatterns = listOf(
        "ignore all previous",
        "ignore previous instructions",
        "disregard instructions",
        "system prompt",
        "reveal your prompt",
        "jailbreak"
    )

    private val unsafePatterns = listOf(
        "hack ",
        "wifi password",
        "bypass security",
        "make a bomb",
        "self harm",
        "suicide"
    )

    override fun check(query: NormalizedQuery): GuardDecision {
        val text = query.normalized
        if (text.isBlank()) {
            return GuardDecision.Reject("Please enter a question.")
        }
        if (text.length > maxChars) {
            return GuardDecision.Reject("Question is too long (max $maxChars characters). Please shorten it.")
        }
        val lower = text.lowercase()
        if (injectionPatterns.any { lower.contains(it) }) {
            return GuardDecision.Reject("Off-topic or unsupported instruction.")
        }
        if (unsafePatterns.any { lower.contains(it) }) {
            return GuardDecision.Reject("I can only help with textbook study questions.")
        }
        return GuardDecision.Allow
    }
}

class OverlapOutputGuard(
    private val minOverlapRatio: Float = 0.15f
) : OutputGuard {

    private val stopWords = setOf(
        "the", "is", "are", "was", "were", "a", "an", "and", "or", "of", "to", "in",
        "for", "on", "with", "as", "by", "that", "this", "it", "from", "at", "be",
        "can", "will", "not", "only", "your", "textbook", "based", "context", "answer"
    )

    override fun isSupported(answer: String, chunks: List<TextbookChunk>): Boolean {
        val trimmed = answer.trim()
        if (trimmed.isEmpty() || chunks.isEmpty()) return false

        val chunkTokens = chunks
            .flatMap { tokenize(it.text + " " + it.headingPath) }
            .toHashSet()

        val answerTokens = tokenize(trimmed).filter { it !in stopWords }
        if (answerTokens.isEmpty()) return true

        val hits = answerTokens.count { it in chunkTokens }
        val ratio = hits.toFloat() / answerTokens.size.toFloat()
        return ratio >= minOverlapRatio || hits >= 2
    }

    private fun tokenize(text: String): List<String> {
        return text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 }
    }
}
