package com.education.offlineslm.math

/**
 * Template verbaliser for Phase 2b domain [SolvedValue]s.
 * Plain English, zero model, and explicitly marks Tier B results with "approximately".
 */
object DomainMathVerbalizer {
    fun isApproximate(value: SolvedValue): Boolean = when (value) {
        is SolvedValue.ApproxDecimal -> !value.isExact
        is SolvedValue.FinanceValue -> value.isApproximate
        is SolvedValue.UnitConversionValue -> value.isApproximate
        else -> false
    }

    fun formatAnswer(value: SolvedValue, limits: MathLimits): String {
        val dp = limits.decimalPlaces
        return when (value) {
            is SolvedValue.BigIntValue -> value.value.toString()
            is SolvedValue.GcdAndLcmValue -> "HCF = ${value.gcd}, LCM = ${value.lcm}"
            is SolvedValue.PrimeFactorization -> DomainMathHelpers.formatFactorMap(value.factors)
            is SolvedValue.BooleanFact -> value.statement
            is SolvedValue.DivisionResult -> "q = ${value.quotient}, r = ${value.remainder}"
            is SolvedValue.PolynomialValue -> DomainMathHelpers.formatPolyDesc(value.coeffsDesc, value.variable)
            is SolvedValue.PolynomialDivision -> {
                val qStr = DomainMathHelpers.formatPolyDesc(value.quotientDesc, value.variable)
                val rStr = DomainMathHelpers.formatPolyDesc(value.remainderDesc, value.variable)
                if (value.remainderDesc.size == 1 && value.remainderDesc[0].isZero) qStr else "Q = $qStr, R = $rStr"
            }
            is SolvedValue.VietaRelations -> buildString {
                append("sum = ${formatRat(value.sum, dp)}, product = ${formatRat(value.product, dp)}")
                if (value.pairwiseSum != null) append(", pairwise sum = ${formatRat(value.pairwiseSum, dp)}")
                if (value.sumOfSquares != null) append(", α² + β² = ${formatRat(value.sumOfSquares, dp)}")
            }
            is SolvedValue.RationalList -> {
                val joined = value.values.joinToString(", ") { formatRat(it, dp) }
                if (value.label != null) "${value.label}: $joined" else joined
            }
            is SolvedValue.ApTermNotFound ->
                "No, ${value.targetValue.toPlainString()} is not a term of this AP (computed n = ${formatRat(value.computedN, dp)})."
            is SolvedValue.MultiplicationTableValue ->
                value.entries.joinToString(", ") { (_, p) -> formatRat(p, dp) }
            is SolvedValue.ApproxDecimal -> {
                val numStr = DomainMathHelpers.formatDecimal(value.value, dp)
                val unitPart = if (value.unit != null) " ${value.unit}" else ""
                when {
                    value.exactSurd != null && !value.exactSurd.isPureRational ->
                        "${value.exactSurd.formatExact()} ≈ $numStr$unitPart"
                    value.isExact -> "$numStr$unitPart"
                    else -> "approximately $numStr$unitPart"
                }
            }
            is SolvedValue.FinanceValue -> {
                val label = if (value.isCompound) "CI" else "SI"
                val iStr = DomainMathHelpers.formatDecimal(value.interest, dp)
                val aStr = DomainMathHelpers.formatDecimal(value.amount, dp)
                "approximately $label = $iStr, Amount = $aStr"
            }
            is SolvedValue.UnitConversionValue -> {
                if (!value.isApproximate && value.exactRational != null) {
                    val str = DomainMathHelpers.formatDecimal(value.value, maxOf(dp, 6))
                    "$str ${value.unit}"
                } else {
                    val str = DomainMathHelpers.formatDecimal(value.value, dp)
                    "approximately $str ${value.unit}"
                }
            }
            else -> ""
        }
    }

    private fun formatRat(r: Rational, dp: Int): String {
        if (r.isInteger) return r.toPlainString()
        return "${r.toPlainString()} (≈ ${r.toDecimalString(dp)})"
    }
}
