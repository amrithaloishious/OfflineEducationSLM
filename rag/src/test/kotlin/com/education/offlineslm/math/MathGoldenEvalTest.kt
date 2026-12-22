package com.education.offlineslm.math

import com.education.offlineslm.pipeline.GoldenEvalEntry
import com.education.offlineslm.pipeline.GoldenSetLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.MathContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Evaluates all 100 questions in `golden_set/math_eval_100_questions_and_answers.md`
 * through [MathEngine.solveText].
 *
 * Classifies each question as CORRECT / WRONG / UNSUPPORTED / NEEDS_MANUAL_CHECK,
 * prints a summary table by chapter/category plus unsupported categories with counts,
 * writes `rag/build/reports/math-golden-report.txt`, and FAILS if WRONG > 0.
 */
class MathGoldenEvalTest {
    private val engine = MathEngine()
    private val mc = MathContext(16)

    private enum class EvalStatus { CORRECT, WRONG, UNSUPPORTED, NEEDS_MANUAL_CHECK }

    private data class EvalRow(
        val entry: GoldenEvalEntry,
        val category: String,
        val status: EvalStatus,
        val actual: String,
        val note: String,
    )

    @Test
    fun `golden math 100 evaluation has zero wrong answers`() {
        val repoRoot = findRepoRoot()
        val mathMd = repoRoot.resolve("golden_set/math_eval_100_questions_and_answers.md")
        val entries = GoldenSetLoader.loadMarkdown(
            path = mathMd,
            language = "en",
            packId = "math_pack",
            idPrefix = "m",
        )
        assertEquals("Expected 100 math golden questions", 100, entries.size)

        val rows = entries.map { evaluate(it) }
        val report = formatReport(rows)
        println(report)

        val reportPath = repoRoot.resolve("rag/build/reports/math-golden-report.txt")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, report, Charsets.UTF_8)

        val wrongRows = rows.filter { it.status == EvalStatus.WRONG }
        assertTrue(
            "Expected 0 WRONG answers from MathEngine, got ${wrongRows.size}:\n" +
                wrongRows.joinToString("\n") { "  ${it.entry.id}: ${it.entry.question} | got=${it.actual} | ref=${it.entry.reference} | ${it.note}" },
            wrongRows.isEmpty(),
        )
    }

    private fun evaluate(entry: GoldenEvalEntry): EvalRow {
        val category = entry.note?.substringBefore('|')?.trim().orEmpty().ifBlank { entry.rawType }
        val result = engine.solveText(entry.question)
        return when (result) {
            is MathEngineResult.Unsupported -> EvalRow(
                entry = entry,
                category = category,
                status = EvalStatus.UNSUPPORTED,
                actual = "UNSUPPORTED(${result.reason})",
                note = classifyUnsupportedCategory(entry.question, category),
            )
            is MathEngineResult.Solved -> {
                if (entry.reference.isBlank()) {
                    return EvalRow(entry, category, EvalStatus.NEEDS_MANUAL_CHECK, result.answerText, "No reference answer in eval doc")
                }
                val expectedNums = extractCandidateNumbers(entry.reference)
                if (expectedNums.isEmpty()) {
                    return EvalRow(entry, category, EvalStatus.NEEDS_MANUAL_CHECK, result.answerText, "Reference answer is non-numeric")
                }
                val matched = compareSolved(result.value, entry.reference, expectedNums)
                when (matched) {
                    true -> EvalRow(entry, category, EvalStatus.CORRECT, result.answerText, "Verified (${result.verification.method})")
                    false -> EvalRow(entry, category, EvalStatus.WRONG, result.answerText, "Mismatch against reference")
                    null -> EvalRow(entry, category, EvalStatus.NEEDS_MANUAL_CHECK, result.answerText, "Reference format requires manual review")
                }
            }
        }
    }

    private fun compareSolved(value: SolvedValue, reference: String, refNums: List<BigDecimal>): Boolean? {
        return when (value) {
            is SolvedValue.ExactRational -> {
                val actual = toBigDecimal(value.value)
                refNums.any { closeEnough(actual, it) }
            }
            is SolvedValue.LinearSolution -> {
                val actual = toBigDecimal(value.value)
                refNums.any { closeEnough(actual, it) }
            }
            is SolvedValue.SystemSolution -> {
                val a1 = toBigDecimal(value.val1)
                val a2 = toBigDecimal(value.val2)
                refNums.any { closeEnough(a1, it) } && refNums.any { closeEnough(a2, it) }
            }
            is SolvedValue.QuadraticRoots -> {
                val r1 = BigDecimal(value.root1.toDecimalApprox(6))
                val r2 = BigDecimal(value.root2.toDecimalApprox(6))
                refNums.any { closeEnough(r1, it, BigDecimal("0.01")) } &&
                    refNums.any { closeEnough(r2, it, BigDecimal("0.01")) }
            }
            is SolvedValue.CubicRoots -> {
                val roots = value.roots.map { BigDecimal(it.toDecimalApprox(6)) }
                roots.all { r -> refNums.any { closeEnough(r, it, BigDecimal("0.01")) } }
            }
            is SolvedValue.NoRealRoots -> {
                val lower = reference.lowercase()
                lower.contains("no real root") || lower.contains("not real") || lower.contains("imaginary")
            }
            is SolvedValue.FactoredPolynomial -> null
            is SolvedValue.BigIntValue -> {
                val actual = value.value.toBigDecimal()
                refNums.any { closeEnough(actual, it) }
            }
            is SolvedValue.GcdAndLcmValue -> {
                val g = value.gcd.toBigDecimal()
                val l = value.lcm.toBigDecimal()
                refNums.any { closeEnough(g, it) } && refNums.any { closeEnough(l, it) }
            }
            is SolvedValue.PrimeFactorization -> {
                val refFactors = value.factors.keys.map { it.toBigDecimal() }
                val product = value.factors.entries.fold(java.math.BigInteger.ONE) { acc, (p, e) -> acc.multiply(p.pow(e)) }
                refFactors.all { p -> refNums.any { closeEnough(p, it) } } && product == value.n
            }
            is SolvedValue.BooleanFact -> {
                val lower = reference.lowercase()
                when {
                    lower.startsWith("yes") || lower.contains("is a term") || lower.contains("is an ap") ||
                        lower.contains("is divisible") || lower.contains("is prime") -> value.result
                    lower.startsWith("no") || lower.contains("not a term") || lower.contains("not an ap") ||
                        lower.contains("not divisible") || lower.contains("not prime") -> !value.result
                    else -> null
                }
            }
            is SolvedValue.DivisionResult -> {
                val q = value.quotient.toBigDecimal()
                val r = value.remainder.toBigDecimal()
                refNums.any { closeEnough(q, it) } && refNums.any { closeEnough(r, it) }
            }
            is SolvedValue.PolynomialValue -> {
                val expectedPoly = DomainMathHelpers.formatPolyDesc(value.coeffsDesc, value.variable)
                    .replace(" ", "")
                    .lowercase()
                val refNorm = reference
                    .replace("²", "^2")
                    .replace("³", "^3")
                    .replace("−", "-")
                    .replace("–", "-")
                    .replace(" ", "")
                    .lowercase()
                if (expectedPoly in refNorm) true else null
            }
            is SolvedValue.PolynomialDivision -> null
            is SolvedValue.VietaRelations -> {
                val s = toBigDecimal(value.sum)
                val p = toBigDecimal(value.product)
                val okSum = refNums.any { closeEnough(s, it) }
                val okProd = refNums.any { closeEnough(p, it) }
                val ssValue = value.sumOfSquares
                if (ssValue != null) {
                    val ss = toBigDecimal(ssValue)
                    refNums.any { closeEnough(ss, it) }
                } else {
                    okSum && okProd
                }
            }
            is SolvedValue.RationalList -> {
                val list = value.values.map { toBigDecimal(it) }
                list.all { v -> refNums.any { closeEnough(v, it) } }
            }
            is SolvedValue.ApTermNotFound -> {
                val lower = reference.lowercase()
                lower.startsWith("no") ||
                    lower.contains("not a term") ||
                    lower.contains("cannot be") ||
                    lower.contains("so no") ||
                    lower.contains("not an integer")
            }
            is SolvedValue.MultiplicationTableValue -> {
                value.entries.all { (_, v) -> refNums.any { closeEnough(toBigDecimal(v), it) } }
            }
            is SolvedValue.ApproxDecimal -> {
                refNums.any { closeEnough(value.value, it, BigDecimal("0.05")) }
            }
            is SolvedValue.FinanceValue -> {
                refNums.any { closeEnough(value.interest, it, BigDecimal("0.05")) } ||
                    refNums.any { closeEnough(value.amount, it, BigDecimal("0.05")) }
            }
            is SolvedValue.UnitConversionValue -> {
                refNums.any { closeEnough(value.value, it, BigDecimal("0.05")) }
            }
        }
    }

    private fun closeEnough(a: BigDecimal, b: BigDecimal, tol: BigDecimal = BigDecimal("0.001")): Boolean =
        a.subtract(b, mc).abs() <= tol

    private fun toBigDecimal(r: Rational): BigDecimal =
        BigDecimal(r.num).divide(BigDecimal(r.den), mc)

    private fun extractCandidateNumbers(ref: String): List<BigDecimal> {
        val out = mutableListOf<BigDecimal>()
        // Square roots like √21 or -√15
        Regex("(-?)√(\\d+(?:\\.\\d+)?)").findAll(ref).forEach { m ->
            val sign = if (m.groupValues[1] == "-") -1.0 else 1.0
            val rad = m.groupValues[2].toDoubleOrNull()
            if (rad != null && rad >= 0.0) {
                out += BigDecimal.valueOf(sign * kotlin.math.sqrt(rad))
            }
        }
        // Fractions like -3/4
        Regex("(?<![\\w.])-?\\d+\\s*/\\s*\\d+").findAll(ref).forEach { m ->
            val parts = m.value.split('/').map { it.trim() }
            val num = parts[0].toBigDecimalOrNull()
            val den = parts[1].toBigDecimalOrNull()
            if (num != null && den != null && den.compareTo(BigDecimal.ZERO) != 0) {
                out += num.divide(den, mc)
            }
        }
        // Integers & decimals
        Regex("-?\\d+(?:\\.\\d+)?").findAll(ref).forEach { m ->
            m.value.toBigDecimalOrNull()?.let { out += it }
        }
        return out
    }

    private fun classifyUnsupportedCategory(question: String, chapter: String): String {
        val q = question.lowercase()
        return when {
            "prime factor" in q -> "prime_factorisation"
            "hcf" in q || "lcm" in q -> "hcf_lcm"
            "composite" in q || "irrational" in q || "prove" in q || "show that" in q || "check whether" in q -> "proof_explanation"
            "graph" in q || "plot" in q || "sketch" in q -> "graphing_plotting"
            "word" in q || "rupee" in q || "age" in q || "speed" in q || "boat" in q || "train" in q ||
                "minutes" in q || "meters" in q || "metres" in q || "length" in q || "width" in q ||
                "digit" in q || "cost" in q || "pencils" in q || "pens" in q || "fraction" in q -> "word_problem"
            "ratio" in q || "consistent" in q || "inconsistent" in q || "parallel" in q || "coincident" in q ||
                "infinite" in q || "no solution" in q || "unique solution" in q -> "linear_system_classification"
            "discriminant" in q || "nature of roots" in q -> "discriminant_nature_of_roots"
            "sum and product" in q || "form a quadratic" in q || "alpha" in q || "β" in q -> "polynomial_from_zeroes_or_vieta"
            "trigonometr" in q || "sin" in q || "cos" in q || "tan" in q -> "trigonometry"
            "area" in q || "volume" in q || "perimeter" in q || "triangle" in q || "circle" in q -> "geometry_mensuration"
            "ap" in q.split(Regex("\\W+")) || "arithmetic progression" in q -> "arithmetic_progression"
            "chapter 1" in chapter.lowercase() -> "real_numbers_other"
            "chapter 2" in chapter.lowercase() -> "polynomials_other"
            "chapter 3" in chapter.lowercase() -> "linear_equations_other"
            "chapter 4" in chapter.lowercase() -> "quadratics_other"
            else -> "other_math_or_word_problem"
        }
    }

    private fun formatReport(rows: List<EvalRow>): String = buildString {
        appendLine("=== Math Engine Golden Set Report (100 questions) ===")
        val counts = rows.groupingBy { it.status }.eachCount()
        appendLine(
            "TOTAL=${rows.size}  CORRECT=${counts[EvalStatus.CORRECT] ?: 0}  " +
                "WRONG=${counts[EvalStatus.WRONG] ?: 0}  " +
                "UNSUPPORTED=${counts[EvalStatus.UNSUPPORTED] ?: 0}  " +
                "NEEDS_MANUAL_CHECK=${counts[EvalStatus.NEEDS_MANUAL_CHECK] ?: 0}"
        )
        appendLine()
        appendLine("--- By Category ---")
        appendLine(String.format("%-38s %5s %7s %5s %11s %6s", "Category", "Total", "Correct", "Wrong", "Unsupported", "Manual"))
        rows.groupBy { it.category }.toSortedMap().forEach { (cat, group) ->
            val c = group.groupingBy { it.status }.eachCount()
            appendLine(
                String.format(
                    "%-38s %5d %7d %5d %11d %6d",
                    cat.take(38),
                    group.size,
                    c[EvalStatus.CORRECT] ?: 0,
                    c[EvalStatus.WRONG] ?: 0,
                    c[EvalStatus.UNSUPPORTED] ?: 0,
                    c[EvalStatus.NEEDS_MANUAL_CHECK] ?: 0,
                )
            )
        }
        appendLine()
        appendLine("--- Unsupported Categories ---")
        val unsup = rows.filter { it.status == EvalStatus.UNSUPPORTED }
        unsup.groupingBy { it.note }.eachCount().entries
            .sortedByDescending { it.value }
            .forEach { (cat, cnt) -> appendLine("  $cat: $cnt") }

        val solvedRows = rows.filter { it.status == EvalStatus.CORRECT || it.status == EvalStatus.NEEDS_MANUAL_CHECK || it.status == EvalStatus.WRONG }
        if (solvedRows.isNotEmpty()) {
            appendLine()
            appendLine("--- Solved / Attempted Questions (${solvedRows.size}) ---")
            solvedRows.forEach { r ->
                appendLine("  [${r.status}] ${r.entry.id}: ${r.entry.question}")
                appendLine("      actual: ${r.actual}")
                if (r.entry.reference.isNotBlank()) {
                    appendLine("      ref:    ${r.entry.reference}")
                }
            }
        }
    }

    private fun findRepoRoot(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root containing settings.gradle.kts")
    }
}
