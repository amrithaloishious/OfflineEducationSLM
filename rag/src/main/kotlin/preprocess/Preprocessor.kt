package preprocess

import java.text.Normalizer

data class Preprocessed(
    val text: String,                 // cleaned question
    val originalLength: Int,          // length in characters after cleaning, before truncation
    val truncated: Boolean,
    val hasNonEnglishScript: Boolean, // true if any letter is not Latin (Tamil, Devanagari, Hangul...)
    val scripts: Set<String>,         // e.g. ["TAMIL"]
) {
    val isTamil: Boolean get() = "TAMIL" in scripts
}

/**
 * Step 2 of the query pipeline. Must use the same Unicode form (NFC) as the pack builder.
 */
class Preprocessor(private val maxChars: Int = 1000) {

    fun process(raw: String): Preprocessed {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)

        val sb = StringBuilder()
        var i = 0
        while (i < nfc.length) {
            val cp = nfc.codePointAt(i)
            i += Character.charCount(cp)
            when {
                // Invisible junk. Keep ZWJ/ZWNJ (U+200C/U+200D): Tamil and Hindi shaping needs them.
                cp == 0x200B || cp == 0xFEFF || cp == 0x2060 -> {}
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> sb.append(' ')
                Character.getType(cp) == Character.CONTROL.toInt() -> {}
                else -> sb.appendCodePoint(cp)
            }
        }
        val cleaned = sb.toString().replace(Regex(" {2,}"), " ").trim()

        val length = cleaned.codePointCount(0, cleaned.length)
        val truncated = length > maxChars
        val text = if (truncated) {
            cleaned.substring(0, cleaned.offsetByCodePoints(0, maxChars)).trimEnd()
        } else cleaned

        val scripts = mutableSetOf<String>()
        var j = 0
        while (j < text.length) {
            val cp = text.codePointAt(j)
            j += Character.charCount(cp)
            if (Character.isLetter(cp)) {
                val script = Character.UnicodeScript.of(cp)
                if (script != Character.UnicodeScript.LATIN) scripts += script.name
            }
        }
        return Preprocessed(text, length, truncated, scripts.isNotEmpty(), scripts)
    }
}
