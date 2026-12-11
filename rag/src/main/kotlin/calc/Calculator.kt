package calc

enum class CalcErrorKind {
    SYNTAX, // not a valid expression: the caller should fall back to retrieval
    MATH,   // valid expression, undefined result (divide by zero...): show the message
}

sealed interface CalcResult {
    data class Success(val expression: String, val result: String) : CalcResult
    data class Failure(val kind: CalcErrorKind, val message: String) : CalcResult
}

/** Swap the implementation freely (own parser, EvalEx, mXparser) as long as this holds. */
interface Calculator {
    fun evaluate(expression: String): CalcResult
}
