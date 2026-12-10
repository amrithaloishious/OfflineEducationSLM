package com.education.offlineslm.rag

import com.education.offlineslm.contracts.LanguageProcessor
import com.education.offlineslm.contracts.NormalizedQuery
import java.text.Normalizer

class DefaultLanguageProcessor : LanguageProcessor {

    override fun process(input: String): NormalizedQuery {
        var nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
            // Repair detached Tamil vowel signs / pulli pasted from PDFs (e.g. "மொ ொ" -> "மொ", "க ்" -> "க்")
            .replace(Regex("([\u0B85-\u0BB9])\u0BCA\\s+\u0BCA"), "$1\u0BCA")
            .replace(Regex("([\u0B85-\u0BB9])\u0BCB\\s+\u0BCB"), "$1\u0BCB")
            .replace(Regex("([\u0B85-\u0BB9])\u0BCC\\s+\u0BCC"), "$1\u0BCC")
            .replace(Regex("\\s+([\u0B82\u0BBE-\u0BCD\u0BD7])"), "$1")
            // Collapse repeated Tamil combining vowel signs / pulli (e.g. "ஆழமாாக" -> "ஆழமாக", "வகைை" -> "வகை")
            .replace(Regex("([\u0B82\u0BBE-\u0BCD\u0BD7])\\1+"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()

        var hasTamil = false
        var hasHindi = false
        var hasLatin = false

        for (ch in nfc) {
            when (ch.code) {
                in 0x0B80..0x0BFF -> hasTamil = true
                in 0x0900..0x097F -> hasHindi = true
                in 0x0041..0x005A, in 0x0061..0x007A -> hasLatin = true
            }
        }

        val lang = when {
            hasTamil && hasLatin -> "mixed"
            hasHindi && hasLatin -> "mixed"
            hasTamil -> "ta"
            hasHindi -> "hi"
            else -> "en"
        }

        return NormalizedQuery(
            original = input,
            normalized = nfc,
            detectedLanguage = lang
        )
    }
}
