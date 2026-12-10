package com.education.offlineslm.contracts

sealed interface GuardDecision {
    object Allow : GuardDecision
    data class Reject(val reason: String) : GuardDecision
}

interface InputGuard {
    fun check(query: NormalizedQuery): GuardDecision
}

interface OutputGuard {
    fun isSupported(answer: String, chunks: List<TextbookChunk>): Boolean
}
