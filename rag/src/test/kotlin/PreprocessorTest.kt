import preprocess.Preprocessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreprocessorTest {
    private val pre = Preprocessor(maxChars = 50)

    @Test fun `whitespace is collapsed and trimmed`() {
        assertEquals("What is HCF?", pre.process("  What   is\t\nHCF?  ").text)
    }

    @Test fun `non-breaking and zero-width spaces are handled`() {
        assertEquals("a b", pre.process("a\u00A0b").text)
        assertEquals("ab", pre.process("a\u200Bb").text)
        assertEquals("ab", pre.process("\uFEFFab").text)
    }

    @Test fun `control characters are removed`() {
        assertEquals("ab", pre.process("a\u0000b\u0007").text)
    }

    @Test fun `zero-width joiner is kept for Indic shaping`() {
        assertEquals("a\u200Db", pre.process("a\u200Db").text)
    }

    @Test fun `unicode is normalised to NFC`() {
        val decomposed = "e\u0301"   // e + combining acute
        val composed = "\u00E9"      // precomposed
        assertEquals(composed, pre.process(decomposed).text)
        // Tamil two-part vowel sign: U+0BC6 + U+0BBE composes to U+0BCA
        assertEquals("\u0B95\u0BCA", pre.process("\u0B95\u0BC6\u0BBE").text)
    }

    @Test fun `long input is truncated and flagged`() {
        val r = pre.process("a".repeat(80))
        assertTrue(r.truncated)
        assertEquals(50, r.text.length)
        assertEquals(80, r.originalLength)
        assertFalse(pre.process("short").truncated)
    }

    @Test fun `truncation never splits a surrogate pair`() {
        val emoji = "\uD83D\uDE00" // one code point, two chars
        val r = Preprocessor(maxChars = 3).process(emoji.repeat(10))
        assertEquals(3, r.text.codePointCount(0, r.text.length))
    }

    @Test fun `scripts are detected`() {
        assertFalse(pre.process("What is HCF? café").hasNonEnglishScript)
        val tamil = pre.process("What does \u0B85\u0BAE\u0BCD\u0BAE\u0BBE mean?")
        assertTrue(tamil.hasNonEnglishScript)
        assertTrue("TAMIL" in tamil.scripts)
        assertTrue("DEVANAGARI" in pre.process("\u0928\u092E\u0938\u094D\u0924\u0947").scripts)
    }

    @Test fun `digits and symbols alone are not flagged`() {
        assertFalse(pre.process("12 + 5 = ?").hasNonEnglishScript)
    }
}
