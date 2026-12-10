package com.education.offlineslm.contracts

data class NormalizedQuery(
    val original: String,
    val normalized: String,
    val detectedLanguage: String // "en", "ta", "hi", "mixed"
)

interface LanguageProcessor {
    fun process(input: String): NormalizedQuery
}
