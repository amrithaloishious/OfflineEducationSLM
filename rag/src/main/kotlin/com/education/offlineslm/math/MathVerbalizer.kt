package com.education.offlineslm.math

/**
 * Step 5 of Page 2: Template verbaliser (plain English, no model).
 * - Formats integers cleanly, reduced fractions plus decimal approximation (places from [MathLimits]).
 * - Accepts optional [setupLine] so the Phase 7 word-problem path can print "My setup: ..." first.
 */
class MathVerbalizer(
    private val limits: MathLimits = MathLimits(),
) {
    fun verbalize(
        task: Task,
        value: SolvedValue,
        rawSteps: List<MathStep>,
        setupLine: String? = null,
    ): Triple<String, String, List<String>> {
        val answerText = formatAnswer(value)
        val stepsOut = buildList {
            if (!setupLine.isNullOrBlank()) {
                add("My setup: ${setupLine.trim()}")
            }
            rawSteps.forEach { step ->
                add(if (step.expression != null) "${step.description}: ${step.expression}" else step.description)
            }
        }
        val body = buildString {
            if (!setupLine.isNullOrBlank()) {
                appendLine("My setup: ${setupLine.trim()}")
            }
            append(
                when (value) {
                    is SolvedValue.NoRealRoots -> "No real roots (discriminant Δ = ${formatRational(value.discriminant)})."
                    else -> "Answer: $answerText"
                }
            )
        }
        return Triple(answerText, body, stepsOut)
    }

    fun formatAnswer(value: SolvedValue): String = when (value) {
        is SolvedValue.ExactRational -> "${formatRationalWithApprox(value.value)}${value.suffix}"
        is SolvedValue.LinearSolution -> "${value.variable} = ${formatRationalWithApprox(value.value)}"
        is SolvedValue.SystemSolution ->
            "${value.var1} = ${formatRationalWithApprox(value.val1)}, ${value.var2} = ${formatRationalWithApprox(value.val2)}"
        is SolvedValue.QuadraticRoots -> {
            val v = value.variable
            if (value.root1 == value.root2) {
                "$v = ${formatSurdWithApprox(value.root1)} (repeated root)"
            } else {
                "$v = ${formatSurdWithApprox(value.root1)}, $v = ${formatSurdWithApprox(value.root2)}"
            }
        }
        is SolvedValue.CubicRoots -> {
            val v = value.variable
            value.roots.joinToString(", ") { "$v = ${formatSurdWithApprox(it)}" }
        }
        is SolvedValue.FactoredPolynomial -> MathSolver.formatFactored(value.leadingScale, value.factors)
        is SolvedValue.NoRealRoots -> "No real roots (Δ = ${formatRational(value.discriminant)})"
        else -> DomainMathVerbalizer.formatAnswer(value, limits)
    }

    private fun formatRational(r: Rational): String = r.toPlainString()

    private fun formatRationalWithApprox(r: Rational): String {
        if (r.isInteger) return r.toPlainString()
        val approx = r.toDecimalString(limits.decimalPlaces)
        return "${r.toPlainString()} (≈ $approx)"
    }

    private fun formatSurdWithApprox(s: ExactSurd): String {
        if (s.isPureRational) return formatRationalWithApprox(s.toPureRational())
        val approx = s.toDecimalApprox(limits.decimalPlaces)
        return "${s.formatExact()} (≈ $approx)"
    }
}
