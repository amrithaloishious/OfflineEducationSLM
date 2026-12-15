package eval

import java.nio.file.Files
import java.nio.file.Path

data class GoldenQuestion(
    val id: String,
    val question: String,
    val language: String,
    val expectedChunks: List<String>,
    val reference: String,
    val type: String,
    val note: String? = null,
)

/**
 * Lightweight zero-dependency parser for the C5 Golden-set JSONL format.
 */
object GoldenSet {
    fun load(path: Path): List<GoldenQuestion> {
        require(Files.exists(path)) { "Golden set file not found: $path" }
        return Files.readAllLines(path)
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapIndexed { idx, line -> parseLine(line, idx + 1) }
            .toList()
    }

    fun parseLine(line: String, lineNumber: Int = 1): GoldenQuestion {
        val obj = parseJsonObject(line, lineNumber)
        val id = obj["id"] as? String ?: error("Line $lineNumber: missing 'id'")
        val question = obj["question"] as? String ?: error("Line $lineNumber: missing 'question'")
        val language = obj["language"] as? String ?: "en"
        @Suppress("UNCHECKED_CAST")
        val expectedChunks = (obj["expected_chunks"] as? List<String>) ?: emptyList()
        val reference = obj["reference"] as? String ?: ""
        val type = obj["type"] as? String ?: "concept"
        val note = obj["note"] as? String
        return GoldenQuestion(id, question, language, expectedChunks, reference, type, note)
    }

    private fun parseJsonObject(s: String, lineNumber: Int): Map<String, Any?> {
        val parser = JsonReader(s, lineNumber)
        return parser.readObject()
    }

    private class JsonReader(private val s: String, private val lineNumber: Int) {
        private var i = 0

        fun readObject(): Map<String, Any?> {
            skipWs()
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (peek() == '}') {
                i++
                return map
            }
            while (true) {
                skipWs()
                val key = readString()
                skipWs()
                expect(':')
                skipWs()
                val value = readValue()
                map[key] = value
                skipWs()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return map
                    }
                    else -> error("Line $lineNumber: expected ',' or '}' at col ${i + 1}")
                }
            }
        }

        private fun readValue(): Any? = when (peek()) {
            '"' -> readString()
            '[' -> readStringArray()
            't', 'f' -> readBoolean()
            'n' -> readNull()
            else -> readNumberOrRaw()
        }

        private fun readStringArray(): List<String> {
            expect('[')
            val out = mutableListOf<String>()
            skipWs()
            if (peek() == ']') {
                i++
                return out
            }
            while (true) {
                skipWs()
                out += readString()
                skipWs()
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> error("Line $lineNumber: expected ',' or ']' in array at col ${i + 1}")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) error("Line $lineNumber: unterminated escape")
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) error("Line $lineNumber: invalid unicode escape")
                                val hex = s.substring(i, i + 4)
                                sb.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> error("Line $lineNumber: unknown escape '\\$esc'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("Line $lineNumber: unterminated string")
        }

        private fun readBoolean(): Boolean = if (s.startsWith("true", i)) {
            i += 4; true
        } else if (s.startsWith("false", i)) {
            i += 5; false
        } else {
            error("Line $lineNumber: invalid boolean at col ${i + 1}")
        }

        private fun readNull(): Any? {
            if (!s.startsWith("null", i)) error("Line $lineNumber: invalid token at col ${i + 1}")
            i += 4
            return null
        }

        private fun readNumberOrRaw(): String {
            val start = i
            while (i < s.length && s[i] !in charArrayOf(',', '}', ']')) i++
            return s.substring(start, i).trim()
        }

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun peek(): Char {
            if (i >= s.length) error("Line $lineNumber: unexpected end of JSON")
            return s[i]
        }

        private fun expect(expected: Char) {
            val actual = peek()
            if (actual != expected) error("Line $lineNumber: expected '$expected' but got '$actual' at col ${i + 1}")
            i++
        }
    }
}
