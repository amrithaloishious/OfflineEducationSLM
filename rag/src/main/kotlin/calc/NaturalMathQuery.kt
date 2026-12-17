package calc

/**
 * Matches natural-language queries for ParserCalculator's structured domain operations
 * (number theory, percentages, nth roots, multiplication tables, AP sequences,
 * simple/compound interest, and geometry) and dispatches them to [ParserCalculator.executeOperation].
 */
object NaturalMathQuery {

    data class OperationCall(
        val operation: String,
        val parameters: Map<String, String>,
    )

    fun parse(raw: String): OperationCall? {
        val text = raw.trim().lowercase()
            .trimEnd('?', '.', '!', ' ')
            .replace(SPACES, " ")
        if (text.isEmpty()) return null

        return parseNumberTheory(text)
            ?: parsePercentage(text)
            ?: parseNthRoot(text)
            ?: parseMultiplicationTable(text)
            ?: parseArithmeticProgression(text)
            ?: parseFinance(text)
            ?: parseGeometry(text)
    }

    fun matches(raw: String): Boolean = parse(raw) != null

    fun tryExecute(raw: String, calculator: ParserCalculator): CalcResult? {
        val call = parse(raw) ?: return null
        return calculator.executeOperation(call.operation, call.parameters)
    }

    private fun parseNumberTheory(text: String): OperationCall? {
        // HCF / GCD of a, b, ...
        HCF_REGEX.find(text)?.let { m ->
            val nums = extractNumbers(m.groupValues[1])
            if (nums.size >= 2) {
                return OperationCall("gcd_hcf_calculator", mapOf("numbers" to nums.joinToString(",")))
            }
        }
        // LCM of a, b, ...
        LCM_REGEX.find(text)?.let { m ->
            val nums = extractNumbers(m.groupValues[1])
            if (nums.size >= 2) {
                return OperationCall("lcm_calculator", mapOf("numbers" to nums.joinToString(",")))
            }
        }
        // Prime factorization of N
        PRIME_FACTOR_REGEX.find(text)?.let { m ->
            return OperationCall("prime_factorizer", mapOf("n" to m.groupValues[1]))
        }
        // Is N prime?
        PRIME_CHECK_REGEX.find(text)?.let { m ->
            return OperationCall("prime_checker", mapOf("n" to m.groupValues[1]))
        }
        // Is A divisible by B?
        DIVISIBILITY_REGEX.find(text)?.let { m ->
            return OperationCall("divisibility_checker", mapOf("a" to m.groupValues[1], "b" to m.groupValues[2]))
        }
        // Euclidean division of A by B
        EUCLIDEAN_REGEX.find(text)?.let { m ->
            return OperationCall("euclidean_division", mapOf("a" to m.groupValues[1], "b" to m.groupValues[2]))
        }
        return null
    }

    private fun parsePercentage(text: String): OperationCall? {
        WHAT_PERCENT_A_IS_B.find(text)?.let { m ->
            return OperationCall(
                "percentage_calculator",
                mapOf("mode" to "what_percent", "whole" to m.groupValues[1], "part" to m.groupValues[2])
            )
        }
        PART_IS_WHAT_PERCENT.find(text)?.let { m ->
            return OperationCall(
                "percentage_calculator",
                mapOf("mode" to "what_percent", "part" to m.groupValues[1], "whole" to m.groupValues[2])
            )
        }
        PERCENT_CHANGE.find(text)?.let { m ->
            return OperationCall(
                "percentage_calculator",
                mapOf("mode" to "percent_change", "old" to m.groupValues[1], "new" to m.groupValues[2])
            )
        }
        INCREASE_DECREASE_BY.find(text)?.let { m ->
            val mode = if (m.groupValues[1] == "increase") "increase_by" else "decrease_by"
            return OperationCall(
                "percentage_calculator",
                mapOf("mode" to mode, "value" to m.groupValues[2], "percent" to m.groupValues[3])
            )
        }
        return null
    }

    private fun parseNthRoot(text: String): OperationCall? {
        NTH_ROOT_REGEX.find(text)?.let { m ->
            return OperationCall(
                "power_root_calculator",
                mapOf("mode" to "nth_root", "n" to m.groupValues[1], "value" to m.groupValues[2])
            )
        }
        return null
    }

    private fun parseMultiplicationTable(text: String): OperationCall? {
        TABLE_REGEX.find(text)?.let { m ->
            val n = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return OperationCall("multiplication_table", mapOf("n" to n, "upto" to "10"))
        }
        return null
    }

    private fun parseArithmeticProgression(text: String): OperationCall? {
        AP_COMMON_DIFF.find(text)?.let { m ->
            val nums = extractNumbers(m.groupValues[1])
            if (nums.size >= 2) {
                return OperationCall("ap_common_difference", mapOf("terms" to nums.joinToString(",")))
            }
        }
        AP_VALIDATOR.find(text)?.let { m ->
            val nums = extractNumbers(m.groupValues[1])
            if (nums.size >= 3) {
                return OperationCall("ap_validator", mapOf("terms" to nums.joinToString(",")))
            }
        }
        AP_NTH_TERM.find(text)?.let { m ->
            val n = m.groupValues[1]
            val nums = extractNumbers(m.groupValues[2])
            if (nums.size >= 2) {
                val a = nums[0].toBigDecimal()
                val d = nums[1].toBigDecimal() - a
                return OperationCall("ap_nth_term", mapOf("a" to a.toPlainString(), "d" to d.toPlainString(), "n" to n))
            }
        }
        AP_SUM.find(text)?.let { m ->
            val n = m.groupValues[1]
            val nums = extractNumbers(m.groupValues[2])
            if (nums.size >= 2) {
                val a = nums[0].toBigDecimal()
                val d = nums[1].toBigDecimal() - a
                return OperationCall("ap_sum", mapOf("a" to a.toPlainString(), "d" to d.toPlainString(), "n" to n))
            }
        }
        return null
    }

    private fun parseFinance(text: String): OperationCall? {
        SIMPLE_INTEREST_REGEX.find(text)?.let { m ->
            return OperationCall(
                "simple_interest",
                mapOf("principal" to m.groupValues[1], "rate" to m.groupValues[2], "time" to m.groupValues[3])
            )
        }
        COMPOUND_INTEREST_REGEX.find(text)?.let { m ->
            return OperationCall(
                "compound_growth",
                mapOf("principal" to m.groupValues[1], "rate" to m.groupValues[2], "time" to m.groupValues[3])
            )
        }
        return null
    }

    private fun parseGeometry(text: String): OperationCall? {
        val metricMatch = GEOMETRY_METRIC_SHAPE.find(text) ?: return null
        val rawMetric = metricMatch.groupValues[1]
        val shape = metricMatch.groupValues[2]
        val metric = when (rawMetric) {
            "surface area", "total surface area" -> "surface_area"
            else -> rawMetric
        }
        val nums = extractNumbers(text.substring(metricMatch.range.last + 1))
        if (nums.isEmpty()) return null

        val params = mutableMapOf("shape" to shape, "metric" to metric)
        when (shape) {
            "circle", "sphere" -> params["radius"] = nums[0]
            "square", "cube" -> params["side"] = nums[0]
            "rectangle" -> {
                if (nums.size < 2) return null
                params["length"] = nums[0]
                params["width"] = nums[1]
            }
            "triangle" -> {
                if (metric == "area") {
                    if (nums.size < 2) return null
                    params["base"] = nums[0]
                    params["height"] = nums[1]
                } else {
                    if (nums.size < 3) return null
                    params["a"] = nums[0]
                    params["b"] = nums[1]
                    params["c"] = nums[2]
                }
            }
            "cylinder", "cone" -> {
                if (nums.size < 2) return null
                params["radius"] = nums[0]
                params["height"] = nums[1]
            }
            else -> return null
        }
        return OperationCall("geometry_calculator", params)
    }

    private fun extractNumbers(s: String): List<String> =
        NUMBER_REGEX.findAll(s).map { it.value }.toList()

    private val SPACES = Regex("\\s+")
    private val NUMBER_REGEX = Regex("-?\\d+(?:\\.\\d+)?")

    private val HCF_REGEX = Regex("(?:hcf|gcd)\\s*(?:of|:|\\()\\s*([\\d\\s,and]+)\\)?")
    private val LCM_REGEX = Regex("lcm\\s*(?:of|:|\\()\\s*([\\d\\s,and]+)\\)?")
    private val PRIME_FACTOR_REGEX = Regex("prime\\s+factor(?:s|i[sz]ation)\\s+(?:of\\s+)?(\\d+)")
    private val PRIME_CHECK_REGEX = Regex("^is\\s+(\\d+)\\s+(?:a\\s+)?prime(?:\\s+number)?$")
    private val DIVISIBILITY_REGEX = Regex("^is\\s+(-?\\d+)\\s+divisible\\s+by\\s+(-?\\d+)$")
    private val EUCLIDEAN_REGEX = Regex("(?:euclidean\\s+division|quotient\\s+and\\s+remainder)\\s+(?:of\\s+)?(-?\\d+)\\s+(?:by|divided\\s+by)\\s+(-?\\d+)")

    private val WHAT_PERCENT_A_IS_B = Regex("what\\s+percent(?:age)?\\s+of\\s+(-?\\d+(?:\\.\\d+)?)\\s+is\\s+(-?\\d+(?:\\.\\d+)?)")
    private val PART_IS_WHAT_PERCENT = Regex("(-?\\d+(?:\\.\\d+)?)\\s+is\\s+what\\s+percent(?:age)?\\s+of\\s+(-?\\d+(?:\\.\\d+)?)")
    private val PERCENT_CHANGE = Regex("percent(?:age)?\\s+change\\s+from\\s+(-?\\d+(?:\\.\\d+)?)\\s+to\\s+(-?\\d+(?:\\.\\d+)?)")
    private val INCREASE_DECREASE_BY = Regex("(increase|decrease)\\s+(-?\\d+(?:\\.\\d+)?)\\s+by\\s+(\\d+(?:\\.\\d+)?)\\s*%?")

    private val NTH_ROOT_REGEX = Regex("(\\d+)(?:st|nd|rd|th)\\s+root\\s+of\\s+(-?\\d+(?:\\.\\d+)?)")
    private val TABLE_REGEX = Regex("(?:(\\d+)\\s+times\\s+table|(?:multiplication\\s+)?table\\s+(?:of|for)\\s+(\\d+))")

    private val AP_COMMON_DIFF = Regex("common\\s+difference\\s+of\\s+(?:the\\s+)?ap\\s+([\\d\\s,.-]+)")
    private val AP_VALIDATOR = Regex("^is\\s+([\\d\\s,.-]+)\\s+an\\s+ap$")
    private val AP_NTH_TERM = Regex("(\\d+)(?:st|nd|rd|th)\\s+term\\s+of\\s+(?:the\\s+)?ap\\s+([\\d\\s,.-]+)")
    private val AP_SUM = Regex("sum\\s+of\\s+(?:first\\s+)?(\\d+)\\s+terms\\s+of\\s+(?:the\\s+)?ap\\s+([\\d\\s,.-]+)")

    private val SIMPLE_INTEREST_REGEX = Regex("simple\\s+interest\\s+(?:on|for)\\s+(\\d+(?:\\.\\d+)?)\\s+(?:at|rate)\\s+(\\d+(?:\\.\\d+)?)%?\\s+(?:for|in)\\s+(\\d+(?:\\.\\d+)?)\\s+years?")
    private val COMPOUND_INTEREST_REGEX = Regex("compound\\s+(?:interest|growth)\\s+(?:on|for)\\s+(\\d+(?:\\.\\d+)?)\\s+(?:at|rate)\\s+(\\d+(?:\\.\\d+)?)%?\\s+(?:for|in)\\s+(\\d+(?:\\.\\d+)?)\\s+years?")

    private val GEOMETRY_METRIC_SHAPE = Regex("(surface\\s+area|total\\s+surface\\s+area|area|perimeter|circumference|volume)\\s+of\\s+(?:a\\s+)?(circle|square|rectangle|triangle|cylinder|sphere|cone|cube)\\b")
}
