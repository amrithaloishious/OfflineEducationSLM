package calc

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Lightweight, deterministic mathematical table generator.
 *
 * Designed to be rendered directly by the UI (0 SLM tokens, minimal memory)
 * for multiples tables, AP term/sum progressions, prime-factor ladders,
 * Euclidean/LCM multiples, and year-by-year financial growth.
 */
data class MathTable(
    val title: String,
    val headers: List<String>,
    val rows: List<List<String>>
) {
    /** Compact plain-text rows for lightweight display or trace summaries. */
    fun toCompactLines(): List<String> =
        rows.map { row -> row.joinToString(" | ") }

    /** Standard Markdown table for UI rendering. */
    fun toMarkdown(): String = buildString {
        appendLine("| ${headers.joinToString(" | ")} |")
        appendLine("| ${headers.joinToString(" | ") { "---" }} |")
        for (row in rows) {
            appendLine("| ${row.joinToString(" | ")} |")
        }
    }.trimEnd()
}

object MathTables {

    private const val MAX_ROWS = 50
    private val MC = MathContext(20, RoundingMode.HALF_UP)

    /**
     * Generates a multiples table for [n] from 1 up to [upto] (capped at [MAX_ROWS]).
     */
    fun multiplesTable(n: BigDecimal, upto: Int = 10): MathTable {
        require(upto in 1..MAX_ROWS) { "Table size 'upto' must be between 1 and $MAX_ROWS" }
        val base = formatDecimal(n)
        val rows = (1..upto).map { k ->
            val product = formatDecimal(n.multiply(BigDecimal(k), MC))
            listOf("$base × $k", product)
        }
        return MathTable(
            title = "Multiples of $base (1 to $upto)",
            headers = listOf("Expression", "Multiple"),
            rows = rows
        )
    }

    /**
     * Generates a side-by-side multiples table for multiple integers (useful for LCM / common multiples).
     */
    fun commonMultiplesTable(numbers: List<BigInteger>, rowsCount: Int = 10): MathTable {
        require(numbers.isNotEmpty()) { "At least one number is required" }
        require(rowsCount in 1..MAX_ROWS) { "Row count must be between 1 and $MAX_ROWS" }
        val headers = listOf("k") + numbers.map { "Multiples of $it" }
        val rows = (1..rowsCount).map { k ->
            val kBig = BigInteger.valueOf(k.toLong())
            listOf(k.toString()) + numbers.map { it.multiply(kBig).toString() }
        }
        return MathTable(
            title = "Multiples Comparison (${numbers.joinToString(", ")})",
            headers = headers,
            rows = rows
        )
    }

    /**
     * Generates an Arithmetic Progression table showing term index n, term value a_n, and partial sum S_n.
     */
    fun apTable(a: BigDecimal, d: BigDecimal, terms: Int = 10): MathTable {
        require(terms in 1..MAX_ROWS) { "Number of terms must be between 1 and $MAX_ROWS" }
        var runningSum = BigDecimal.ZERO
        val rows = (1..terms).map { n ->
            val an = a.add(d.multiply(BigDecimal(n - 1), MC), MC)
            runningSum = runningSum.add(an, MC)
            listOf(n.toString(), formatDecimal(an), formatDecimal(runningSum))
        }
        return MathTable(
            title = "AP Table (a = ${formatDecimal(a)}, d = ${formatDecimal(d)})",
            headers = listOf("n", "a_n", "S_n"),
            rows = rows
        )
    }

    /**
     * Generates a prime-factor division ladder table for integer [n] >= 2.
     */
    fun primeFactorLadder(n: BigInteger): MathTable {
        require(n >= BigInteger.TWO) { "Prime factor ladder requires an integer >= 2" }
        val rows = mutableListOf<List<String>>()
        var rem = n
        var d = BigInteger.TWO
        while (d.multiply(d) <= rem) {
            while (rem.mod(d) == BigInteger.ZERO) {
                val next = rem.divide(d)
                rows.add(listOf(rem.toString(), d.toString(), next.toString()))
                rem = next
            }
            d = if (d == BigInteger.TWO) BigInteger.valueOf(3) else d.add(BigInteger.TWO)
        }
        if (rem > BigInteger.ONE) {
            rows.add(listOf(rem.toString(), rem.toString(), "1"))
        }
        return MathTable(
            title = "Prime Factorization Ladder for $n",
            headers = listOf("Number", "Prime Factor", "Quotient"),
            rows = rows
        )
    }

    /**
     * Generates a year-by-year Simple or Compound Interest schedule table.
     */
    fun interestScheduleTable(
        principal: BigDecimal,
        ratePercent: BigDecimal,
        years: Int,
        compound: Boolean,
        compoundingPerYear: Int = 1
    ): MathTable {
        require(years in 1..MAX_ROWS) { "Years must be between 1 and $MAX_ROWS" }
        val hundred = BigDecimal(100)
        val rows = mutableListOf<List<String>>()
        var currentAmount = principal
        for (y in 1..years) {
            if (compound) {
                val ratePerPeriod = ratePercent.divide(hundred.multiply(BigDecimal(compoundingPerYear)), MC)
                val factor = BigDecimal.ONE.add(ratePerPeriod, MC).pow(compoundingPerYear, MC)
                val nextAmount = currentAmount.multiply(factor, MC)
                val yearInterest = nextAmount.subtract(currentAmount, MC)
                currentAmount = nextAmount
                rows.add(listOf(y.toString(), formatDecimal(yearInterest), formatDecimal(currentAmount)))
            } else {
                val annualInterest = principal.multiply(ratePercent, MC).divide(hundred, MC)
                currentAmount = principal.add(annualInterest.multiply(BigDecimal(y), MC), MC)
                rows.add(listOf(y.toString(), formatDecimal(annualInterest), formatDecimal(currentAmount)))
            }
        }
        val kind = if (compound) "Compound Growth" else "Simple Interest"
        return MathTable(
            title = "$kind Schedule (P = ${formatDecimal(principal)}, R = ${formatDecimal(ratePercent)}%)",
            headers = listOf("Year", "Interest", "Amount"),
            rows = rows
        )
    }

    /**
     * Builds the most relevant table for a given calculator operation and its parameters.
     */
    fun forOperation(operation: String, parameters: Map<String, String>): MathTable? {
        return when (operation.trim().lowercase()) {
            "multiplication_table", "multiples" -> {
                val n = parameters["n"]?.trim()?.toBigDecimalOrNull()
                    ?: parameters["number"]?.trim()?.toBigDecimalOrNull()
                    ?: return null
                val upto = parameters["upto"]?.trim()?.toIntOrNull()?.coerceIn(1, MAX_ROWS) ?: 10
                multiplesTable(n, upto)
            }
            "lcm_calculator", "gcd_hcf_calculator" -> {
                val nums = parameters["numbers"]?.split(",")
                    ?.mapNotNull { it.trim().toBigIntegerOrNull() }
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOfNotNull(
                        parameters["a"]?.trim()?.toBigIntegerOrNull(),
                        parameters["b"]?.trim()?.toBigIntegerOrNull()
                    )
                if (nums.isEmpty()) null else commonMultiplesTable(nums, 10)
            }
            "prime_factorizer" -> {
                val n = parameters["n"]?.trim()?.toBigIntegerOrNull() ?: return null
                if (n < BigInteger.TWO) null else primeFactorLadder(n)
            }
            "ap_nth_term", "ap_sum" -> {
                val a = parameters["a"]?.trim()?.toBigDecimalOrNull() ?: return null
                val d = parameters["d"]?.trim()?.toBigDecimalOrNull() ?: return null
                val n = parameters["n"]?.trim()?.toIntOrNull()?.coerceIn(1, MAX_ROWS) ?: 10
                apTable(a, d, n)
            }
            "simple_interest" -> {
                val p = parameters["principal"]?.trim()?.toBigDecimalOrNull() ?: return null
                val r = parameters["rate"]?.trim()?.toBigDecimalOrNull() ?: return null
                val t = parameters["time"]?.trim()?.toBigDecimalOrNull()?.toInt()?.coerceIn(1, MAX_ROWS) ?: return null
                interestScheduleTable(p, r, t, compound = false)
            }
            "compound_growth" -> {
                val p = parameters["principal"]?.trim()?.toBigDecimalOrNull() ?: return null
                val r = parameters["rate"]?.trim()?.toBigDecimalOrNull() ?: return null
                val t = parameters["time"]?.trim()?.toBigDecimalOrNull()?.toInt()?.coerceIn(1, MAX_ROWS) ?: return null
                val n = parameters["n"]?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                interestScheduleTable(p, r, t, compound = true, compoundingPerYear = n)
            }
            else -> null
        }
    }

    private fun formatDecimal(x: BigDecimal): String {
        var r = x
        if (r.scale() > 10) r = r.setScale(10, RoundingMode.HALF_UP)
        r = r.stripTrailingZeros()
        return if (r.signum() == 0) "0" else r.toPlainString()
    }
}
