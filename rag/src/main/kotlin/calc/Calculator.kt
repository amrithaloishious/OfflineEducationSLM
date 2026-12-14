package calc

import com.education.offlineslm.contracts.CalculationTrace

enum class CalcErrorKind {
    SYNTAX, // not a valid expression: the caller should fall back to retrieval
    MATH,   // valid expression, undefined result (divide by zero...): show the message
}

sealed interface CalcResult {
    data class Success(
        val expression: String,
        val result: String,
        val trace: CalculationTrace? = null
    ) : CalcResult

    data class Failure(val kind: CalcErrorKind, val message: String) : CalcResult
}

/** Swap the implementation freely (own parser, EvalEx, mXparser) as long as this holds. */
interface Calculator {
    fun evaluate(expression: String): CalcResult
}
