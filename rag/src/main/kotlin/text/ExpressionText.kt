package text

/**
 * Turns the many ways students write maths into one plain form: ASCII digits,
 * * / - symbols, no thousands separators. Used by the Router and the Calculator.
 */
object ExpressionText {
    // 1,000 and Indian-style 1,00,000: a comma between digits followed by a 2-3 digit group
    private val THOUSANDS = Regex("(?<=\\d),(?=\\d{2,3}(?!\\d))")
    // "3 x 4" or "2(x)(3)" style multiplication sign between numbers/brackets
    private val TIMES_X = Regex("(?<=[\\d)])\\s*[xX]\\s*(?=[\\d(])")
    private val SPACES = Regex("\\s+")

    fun normalize(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            val digit = Character.digit(cp, 10) // any Unicode decimal digit: Tamil, Hindi, full-width...
            when {
                digit >= 0 -> sb.append(digit)
                cp == 0x00B2 -> sb.append("^2")
                cp == 0x00B3 -> sb.append("^3")
                cp == 0x00D7 || cp == 0x2715 || cp == 0x22C5 || cp == 0x00B7 -> sb.append('*')
                cp == 0x00F7 -> sb.append('/')
                cp == 0x2212 || cp == 0x2013 || cp == 0x2014 -> sb.append('-')
                cp == 0x221A -> sb.append(" sqrt ")
                cp == 0x221B -> sb.append(" cbrt ")
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
            .replace(THOUSANDS, "")
            .replace(TIMES_X, " * ")
            .replace(SPACES, " ")
            .trim()
    }
}
