package com.education.offlineslm.rag

import com.education.offlineslm.contracts.Tool
import com.education.offlineslm.contracts.ToolOutput
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Deterministic calculator tool with recursive-descent parser.
 * Handles arithmetic, powers (^), percentages (e.g. "25% of 480"), sqrt(...), and parentheses.
 * Never evaluates raw text as code and never hijacks conceptual questions like "What is a square root?".
 */
class CalculatorTool : Tool {

    private val conceptualPrefixes = listOf(
        "what is a ", "what is an ", "what is the definition", "explain ", "define ", "why ", "how does "
    )

    override fun canHandle(query: String): Boolean {
        val lower = query.trim().lowercase()
        if (conceptualPrefixes.any { lower.startsWith(it) }) return false
        return extractExpression(query) != null
    }

    override fun execute(query: String): ToolOutput? {
        val expr = extractExpression(query) ?: return null
        return try {
            val value = eval(expr)
            if (value.isNaN() || value.isInfinite()) return null
            val formatted = if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) {
                value.toLong().toString()
            } else {
                String.format(java.util.Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
            }
            ToolOutput(expression = expr, result = formatted)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractExpression(raw: String): String? {
        var s = raw.trim()
        // Handle "25% of 480 ..." -> "(25 / 100) * 480 ..."
        s = s.replace(Regex("(\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)) { m ->
            "(${m.groupValues[1]} / 100) * ${m.groupValues[2]}"
        }
        // Handle standalone "25%" -> "(25 / 100)"
        s = s.replace(Regex("(\\d+(?:\\.\\d+)?)\\s*%")) { m ->
            "(${m.groupValues[1]} / 100)"
        }
        // Strip leading "calculate", "compute", "evaluate", "solve", "what is"
        s = s.replace(Regex("^(calculate|compute|evaluate|solve|find|what is)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('?', '=', ' ')

        // Must contain at least one digit and either an operator or sqrt(...)
        val hasDigit = s.any { it.isDigit() }
        val hasOpOrFn = s.any { it in charArrayOf('+', '-', '*', '/', '^') } ||
            s.contains("sqrt(", ignoreCase = true)
        if (!hasDigit || !hasOpOrFn) return null

        // Only allow safe math characters
        val stripped = s.replace(Regex("sqrt", RegexOption.IGNORE_CASE), "")
        if (!stripped.all { it.isDigit() || it in charArrayOf('+', '-', '*', '/', '^', '(', ')', '.', ' ') }) {
            return null
        }
        return s
    }

    private fun eval(expr: String): Double {
        return object {
            var pos = -1
            var ch = 0

            fun nextChar() {
                ch = if (++pos < expr.length) expr[pos].code else -1
            }

            fun eat(charToEat: Int): Boolean {
                while (ch == ' '.code) nextChar()
                if (ch == charToEat) {
                    nextChar()
                    return true
                }
                return false
            }

            fun parse(): Double {
                nextChar()
                val x = parseExpression()
                if (pos < expr.length) throw IllegalArgumentException("Unexpected: ${ch.toChar()}")
                return x
            }

            fun parseExpression(): Double {
                var x = parseTerm()
                while (true) {
                    x = when {
                        eat('+'.code) -> x + parseTerm()
                        eat('-'.code) -> x - parseTerm()
                        else -> return x
                    }
                }
            }

            fun parseTerm(): Double {
                var x = parsePower()
                while (true) {
                    x = when {
                        eat('*'.code) -> x * parsePower()
                        eat('/'.code) -> x / parsePower()
                        else -> return x
                    }
                }
            }

            fun parsePower(): Double {
                var x = parseFactor()
                if (eat('^'.code)) {
                    x = x.pow(parsePower())
                }
                return x
            }

            fun parseFactor(): Double {
                if (eat('+'.code)) return parseFactor()
                if (eat('-'.code)) return -parseFactor()

                val startPos = pos
                if (eat('('.code)) {
                    val x = parseExpression()
                    if (!eat(')'.code)) throw IllegalArgumentException("Missing ')'")
                    return x
                }
                if (ch in '0'.code..'9'.code || ch == '.'.code) {
                    while (ch in '0'.code..'9'.code || ch == '.'.code) nextChar()
                    return expr.substring(startPos, pos).toDouble()
                }
                if (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) {
                    while (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) nextChar()
                    val func = expr.substring(startPos, pos).lowercase()
                    val x = parseFactor()
                    return when (func) {
                        "sqrt" -> sqrt(x)
                        else -> throw IllegalArgumentException("Unknown func: $func")
                    }
                }
                throw IllegalArgumentException("Unexpected: ${ch.toChar()}")
            }
        }.parse()
    }
}

sealed interface Route {
    data class UseTool(val output: ToolOutput) : Route
    object UseRetrieval : Route
}

class QuestionRouter(
    private val calculator: Tool = CalculatorTool()
) {
    fun route(query: String): Route {
        if (calculator.canHandle(query)) {
            calculator.execute(query)?.let { return Route.UseTool(it) }
        }
        return Route.UseRetrieval
    }
}
