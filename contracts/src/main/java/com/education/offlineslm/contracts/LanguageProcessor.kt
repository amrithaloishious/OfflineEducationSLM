
package com.education.offlineslm.contracts

data class LanguageResult(
    val detectedLanguage: String,
    val normalizedText: String
)

interface LanguageProcessor {

    suspend fun detectAndNormalize(
        input: String
    ): LanguageResult
}
