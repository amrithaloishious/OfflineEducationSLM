package com.education.offlineslm.math

import java.math.BigInteger

/**
 * Strict parser for Phase 2b domain math operations (English and Tamil phrasings).
 * Returns null when the input does not strictly match a documented domain form so
 * [MathParser] can continue with its core arithmetic/equation/polynomial grammar.
 * Never guesses.
 */
object DomainMathParser {
    private val NUM_STR = "-?\\d+(?:\\.\\d+)?(?:/\\d+)?"
    private val POS_INT_STR = "\\d+"
    private val ANY_INT_STR = "-?\\d+"
    private val NUMBER_FIND = Regex("-?\\d+(?:\\.\\d+)?(?:/\\d+)?")
    private val INT_FIND = Regex("-?\\d+")

    // Guard: reject conceptual proofs/definitions so they don't accidentally parse as computations.
    private val CONCEPT_GUARD = Regex(
        "^(?:please\\s+)?(?:prove|show\\s+that|explain\\s+why|state\\s+and\\s+prove|derive|define|what\\s+is\\s+(?:an?|the)?\\s*[a-z\\s]+\\??$)",
        RegexOption.IGNORE_CASE,
    )

    // ---- Number theory (EN + TA) ----
    private val GIVEN_HCF_FIND_LCM = Regex(
        "^given\\s+(?:that\\s+)?(?:hcf|gcd)\\s*\\(\\s*($ANY_INT_STR)\\s*,\\s*($ANY_INT_STR)\\s*\\)\\s*=\\s*($ANY_INT_STR)\\s*,?\\s*(?:find|calculate|what\\s+is)\\s+lcm\\s*\\(\\s*($ANY_INT_STR)\\s*,\\s*($ANY_INT_STR)\\s*\\)$",
        RegexOption.IGNORE_CASE,
    )
    private val HCF_AND_LCM = Regex(
        "^(?:find\\s+(?:the\\s+)?|calculate\\s+(?:the\\s+)?|compute\\s+(?:the\\s+)?)?(?:hcf|gcd)\\s+and\\s+lcm\\s+of\\s+([\\d\\s,and-]+?)(?:\\s+(?:by|using)\\s+prime\\s+factori[sz]ation|\\s+and\\s+verify.*)?$",
        RegexOption.IGNORE_CASE,
    )
    private val LCM_AND_HCF = Regex(
        "^(?:find\\s+(?:the\\s+)?|calculate\\s+(?:the\\s+)?|compute\\s+(?:the\\s+)?)?lcm\\s+and\\s+(?:hcf|gcd)\\s+of\\s+([\\d\\s,and-]+?)(?:\\s+(?:by|using)\\s+prime\\s+factori[sz]ation|\\s+and\\s+verify.*)?$",
        RegexOption.IGNORE_CASE,
    )
    private val HCF_ONLY = Regex(
        "^(?:what\\s+is\\s+(?:the\\s+)?|find\\s+(?:the\\s+)?|calculate\\s+(?:the\\s+)?)?(?:hcf|gcd)\\s*(?:of|:|\\()\\s*([\\d\\s,and-]+?)\\)?$",
        RegexOption.IGNORE_CASE,
    )
    private val LCM_ONLY = Regex(
        "^(?:what\\s+is\\s+(?:the\\s+)?|find\\s+(?:the\\s+)?|calculate\\s+(?:the\\s+)?)?lcm\\s*(?:of|:|\\()\\s*([\\d\\s,and-]+?)\\)?$",
        RegexOption.IGNORE_CASE,
    )
    private val PRIME_FACTOR_EN = Regex(
        "^(?:express\\s+($POS_INT_STR)\\s+as\\s+a\\s+product\\s+of\\s+(?:its\\s+)?prime\\s+factors?|(?:find\\s+(?:the\\s+)?)?prime\\s+factor(?:s|i[sz]ation)\\s+(?:of\\s+)?($POS_INT_STR))$",
        RegexOption.IGNORE_CASE,
    )
    private val PRIME_FACTOR_TA = Regex(
        "^(?:பகாக்?\\s*காரணிப்படுத்துக|பகாக்?\\s*காரணிப்பாக்கம்|பகா\\s*காரணிகள்)\\s*[:\\s]*($POS_INT_STR)$"
    )
    private val HCF_TA = Regex(
        "^((?:\\d+\\s*(?:,|மற்றும்|and)\\s*)+\\d+)\\s*(?:இன்|ஆகியவற்றின்)?\\s*(?:மீ\\.?பொ\\.?கா|மீப்பெரு\\s+பொதுக்?\\s*காரணி|மீப்பெரு\\s+பொது\\s+வகுத்தி)(?:\\s*காண்க|\\s*என்ன)?$"
    )
    private val LCM_TA = Regex(
        "^((?:\\d+\\s*(?:,|மற்றும்|and)\\s*)+\\d+)\\s*(?:இன்|ஆகியவற்றின்)?\\s*(?:மீ\\.?சி\\.?ம|மீச்சிறு\\s+பொது\\s+மடங்கு)(?:\\s*காண்க|\\s*என்ன)?$"
    )
    private val PRIME_CHECK = Regex(
        "^(?:is\\s+($ANY_INT_STR)\\s+(?:a\\s+)?prime(?:\\s+number)?|check\\s+(?:whether|if)\\s+($ANY_INT_STR)\\s+is\\s+(?:a\\s+)?prime(?:\\s+number)?)$",
        RegexOption.IGNORE_CASE,
    )
    private val DIVISIBILITY = Regex(
        "^(?:is\\s+($ANY_INT_STR)\\s+divisible\\s+by\\s+($ANY_INT_STR)|check\\s+(?:whether|if)\\s+($ANY_INT_STR)\\s+is\\s+divisible\\s+by\\s+($ANY_INT_STR))$",
        RegexOption.IGNORE_CASE,
    )
    private val EUCLIDEAN_DIV = Regex(
        "^(?:(?:find\\s+(?:the\\s+)?)?(?:euclidean\\s+division|quotient\\s+and\\s+remainder)\\s+(?:of\\s+)?($ANY_INT_STR)\\s+(?:by|divided\\s+by)\\s+($ANY_INT_STR)|divide\\s+($ANY_INT_STR)\\s+by\\s+($ANY_INT_STR))$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Extended percentage ----
    private val WHAT_PERCENT_OF_IS = Regex(
        "^what\\s+percent(?:age)?\\s+of\\s+($NUM_STR)\\s+is\\s+($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val IS_WHAT_PERCENT_OF = Regex(
        "^($NUM_STR)\\s+is\\s+what\\s+percent(?:age)?\\s+of\\s+($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val PERCENT_CHANGE = Regex(
        "^(?:find\\s+(?:the\\s+)?)?percent(?:age)?\\s+change\\s+from\\s+($NUM_STR)\\s+to\\s+($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val INC_DEC_BY = Regex(
        "^(increase|decrease)\\s+($NUM_STR)\\s+by\\s+($NUM_STR)\\s*%?$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Power / Root ----
    private val CBRT_FN = Regex(
        "^(?:cbrt\\s*\\(\\s*($NUM_STR)\\s*\\)|cube\\s+root\\s+of\\s+($NUM_STR))$",
        RegexOption.IGNORE_CASE,
    )
    private val SQRT_WORD = Regex(
        "^(?:square\\s+root\\s+of\\s+($NUM_STR)|sqrt\\s*\\(\\s*($NUM_STR)\\s*\\)|sqrt\\s+($NUM_STR))$",
        RegexOption.IGNORE_CASE,
    )
    private val NTH_ROOT = Regex(
        "^($POS_INT_STR)(?:st|nd|rd|th)\\s+root\\s+of\\s+($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val FRACTIONAL_POWER = Regex(
        "^\\(?($NUM_STR)\\)?\\s*\\^\\s*\\(?($NUM_STR)\\)?$",
    )

    // ---- Multiplication tables ----
    private val MULT_TABLE = Regex(
        "^(?:($NUM_STR)\\s+times\\s+table|(?:multiplication\\s+)?table\\s+(?:of|for)\\s+($NUM_STR))(?:\\s+(?:up\\s*to|upto|till)\\s+($POS_INT_STR))?$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Polynomial domain forms ----
    private val POLY_EVAL = Regex(
        "^(?:evaluate|find\\s+(?:the\\s+)?value\\s+of)\\s+(?:p\\(([a-z])\\)\\s*=\\s*)?(.+?)\\s+(?:at|when)\\s+([a-z])\\s*=\\s*($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_SIMPLIFY = Regex(
        "^simplify\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_VIETA_QUAD = Regex(
        "^(?:if\\s+α\\s+and\\s+β\\s+are\\s+(?:the\\s+)?zeroe?s\\s+of\\s+(.+?)\\s*,\\s*find\\s+(α\\^2\\s*\\+\\s*β\\^2|α\\+β|α\\s*\\+\\s*β.*)|(sum\\s+and\\s+product\\s+of\\s+(?:the\\s+)?zeroe?s\\s+of\\s+(.+)))$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_VIETA_CUBIC = Regex(
        "^for\\s+(?:the\\s+)?cubic\\s+polynomial\\s+(.+?)\\s*,\\s*find\\s+α\\s*\\+\\s*β\\s*\\+\\s*γ\\s+and\\s+αβγ$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_FROM_SUM_PROD = Regex(
        "^(?:find\\s+)?a?\\s*quadratic\\s+polynomial\\s+(?:whose\\s+|with\\s+)?sum\\s+and\\s+product\\s+of\\s+(?:its\\s+)?zeroe?s\\s+(?:are\\s+)?($NUM_STR)\\s+and\\s+($NUM_STR)(?:\\s+respectively)?$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_FROM_ROOTS = Regex(
        "^(?:find\\s+)?a?\\s*(?:quadratic|cubic|polynomial)\\s+(?:polynomial\\s+)?(?:whose\\s+|with\\s+)?(?:zeroe?s|roots?)\\s+(?:are\\s+)?([\\d\\s,./and-]+?)$",
        RegexOption.IGNORE_CASE,
    )
    private val POLY_BINARY = Regex(
        "^(add|subtract|multiply|divide)\\s+polynomials?\\s+(.+?)\\s+(?:and|by|from)\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Arithmetic Progression (AP) ----
    private val AP_VALIDATE = Regex(
        "^(?:is\\s+([\\d\\s,./-]+?)\\s+an\\s+ap|check\\s+(?:whether|if)\\s+([\\d\\s,./-]+?)\\s+is\\s+an\\s+ap)$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_FIRST_AND_COMMON = Regex(
        "^(?:find\\s+(?:the\\s+)?|write\\s+(?:the\\s+)?)?first\\s+term(?:\\s+a)?\\s+and\\s+common\\s+difference(?:\\s+d)?\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)(?:\\s*,?\\s*\\.{2,})?$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_COMMON_DIFF = Regex(
        "^(?:find\\s+(?:the\\s+)?)?common\\s+difference\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)(?:\\s*,?\\s*\\.{2,})?$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_FIRST_N = Regex(
        "^write\\s+(?:the\\s+)?first\\s+(four|five|six|three|\\d+)\\s+terms\\s+of\\s+(?:the\\s+)?ap\\s+when\\s+a\\s*=\\s*($NUM_STR)\\s*(?:,|;|and)\\s*d\\s*=\\s*($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_NTH_TERM = Regex(
        "^(?:find\\s+(?:the\\s+)?)?($POS_INT_STR)(?:st|nd|rd|th)\\s+term\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)(?:\\s*,?\\s*\\.{2,})?$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_TERM_POSITION = Regex(
        "^(?:which\\s+term\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)\\s*(?:,\\s*\\.{2,}\\s*)?is\\s+($NUM_STR)|check\\s+(?:whether|if)\\s+($NUM_STR)\\s+is\\s+a\\s+term\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)(?:\\s*,?\\s*\\.{2,})?)$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_SUM_FIRST_N = Regex(
        "^(?:find\\s+(?:the\\s+)?)?sum\\s+of\\s+(?:the\\s+)?(?:first\\s+)?($POS_INT_STR)\\s+terms\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)(?:\\s*,?\\s*\\.{2,})?$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_SUM_TO_N_TERMS = Regex(
        "^(?:find\\s+(?:the\\s+)?)?sum\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*([\\d\\s,./-]+?)\\s*(?:,\\s*\\.{2,}\\s*)?to\\s+($POS_INT_STR)\\s+terms$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_SUM_SERIES = Regex(
        "^(?:find\\s+(?:the\\s+)?)?sum\\s*:?\\s*($NUM_STR)\\s*\\+\\s*($NUM_STR)\\s*\\+\\s*($NUM_STR)\\s*\\+\\s*\\.{2,}\\s*\\+\\s*($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_MISSING_TERMS = Regex(
        "^(?:find\\s+)?($POS_INT_STR)\\s+missing\\s+terms?\\s+(?:of\\s+ap\\s+)?between\\s+($NUM_STR)\\s+and\\s+($NUM_STR)$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_GIVEN_ADN_FIND_AN = Regex(
        "^given\\s+a\\s*=\\s*($NUM_STR)\\s*,\\s*d\\s*=\\s*($NUM_STR)\\s*,\\s*n\\s*=\\s*($POS_INT_STR)\\s*,\\s*find\\s+a_?n$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_GIVEN_AN_FIND_D = Regex(
        "^given\\s+a\\s*=\\s*($NUM_STR)\\s*,\\s*n\\s*=\\s*($POS_INT_STR)\\s*,\\s*a_?(?:n|\\d+)\\s*=\\s*($NUM_STR)\\s*,\\s*find\\s+d$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_GIVEN_AD_AN_FIND_N = Regex(
        "^given\\s+a\\s*=\\s*($NUM_STR)\\s*,\\s*d\\s*=\\s*($NUM_STR)\\s*,\\s*a_?(?:n|\\d+)\\s*=\\s*($NUM_STR)\\s*,\\s*find\\s+n$",
        RegexOption.IGNORE_CASE,
    )
    private val AP_SUM_FIRST_K_POS_INTS = Regex(
        "^(?:find\\s+(?:the\\s+)?)?sum\\s+of\\s+(?:the\\s+)?first\\s+($POS_INT_STR)\\s+positive\\s+integers$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Finance ----
    private val SIMPLE_INTEREST = Regex(
        "^(?:find\\s+(?:the\\s+)?)?simple\\s+interest\\s+(?:on|for)\\s+($NUM_STR)\\s+(?:at|rate)\\s+($NUM_STR)\\s*%?\\s+(?:for|in)\\s+($NUM_STR)\\s+years?$",
        RegexOption.IGNORE_CASE,
    )
    private val COMPOUND_INTEREST = Regex(
        "^(?:find\\s+(?:the\\s+)?)?compound\\s+(?:interest|growth)\\s+(?:on|for)\\s+($NUM_STR)\\s+(?:at|rate)\\s+($NUM_STR)\\s*%?\\s+(?:for|in)\\s+($NUM_STR)\\s+years?(?:\\s+compounded\\s+(annually|half[- ]yearly|semi[- ]annually|quarterly|monthly))?$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Geometry ----
    private val GEOMETRY_HEADER = Regex(
        "^(?:find\\s+(?:the\\s+)?)?(total\\s+surface\\s+area|surface\\s+area|area|perimeter|circumference|volume)\\s+of\\s+(?:a\\s+)?(circle|square|rectangle|triangle|cylinder|sphere|cone|cube|cuboid)\\b(.*)$",
        RegexOption.IGNORE_CASE,
    )

    // ---- Unit Conversion ----
    private val UNIT_CONVERT = Regex(
        "^(?:convert\\s+)?($NUM_STR)\\s*([a-z°]+)\\s+(?:to|in|into|as)\\s+([a-z°]+)$",
        RegexOption.IGNORE_CASE,
    )

    fun tryParse(normalized: String, original: String, limits: MathLimits): MathParseResult? {
        val text = normalized.trim()
            .replace("–", "-")
            .replace("—", "-")
            .replace("−", "-")
            .replace("…", "...")
            .replace(Regex("\\s+"), " ")

        if (text.isEmpty()) return null
        // Allow "find ..." / "express ..." / "check whether ...", reject conceptual prose.
        if (CONCEPT_GUARD.containsMatchIn(text)) {
            if (!text.lowercase().startsWith("find ") && !text.lowercase().startsWith("check whether")) {
                return null
            }
        }
        // Only handle explicit domain queries here (keep simple math for MathParser).
        try {
            parseUnitConversion(text, original)?.let { return MathParseResult.Parsed(it) }
            parseNumberTheory(text, original)?.let { return it }
            parseExtendedPercentage(text, original)?.let { return MathParseResult.Parsed(it) }
            parsePowerRoot(text, original)?.let { return MathParseResult.Parsed(it) }
            parseMultiplicationTable(text, original)?.let { return it }
            parseAp(text, original)?.let { return it }
            parseFinance(text, original)?.let { return MathParseResult.Parsed(it) }
            parseGeometry(text, original)?.let { return it }
            parsePolynomialDomain(text, original, limits)?.let { return it }
        } catch (e: MathSyntaxException) {
            return MathParseResult.Unsupported(e.reason, e.message ?: "Unable to parse math query.")
        } catch (e: MathLimitException) {
            return MathParseResult.Unsupported(UnsupportedReason.LIMIT_EXCEEDED, e.message ?: "Limit exceeded.")
        } catch (_: ArithmeticException) {
            return MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Invalid number in math query.")
        }
        return null
    }

    private fun parseUnitConversion(text: String, original: String): Task? {
        val m = UNIT_CONVERT.matchEntire(text) ?: return null
        val fromDef = DomainMathHelpers.UNITS[m.groupValues[2].lowercase()] ?: return null
        val toDef = DomainMathHelpers.UNITS[m.groupValues[3].lowercase()] ?: return null
        if (fromDef.dimension != toDef.dimension) {
            throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Cannot convert ${fromDef.canonical} to ${toDef.canonical}.")
        }
        val value = parseRationalStrict(m.groupValues[1])
        return Task.UnitConversion(value, fromDef.canonical, toDef.canonical, fromDef.dimension, text, original)
    }

    private fun parseNumberTheory(text: String, original: String): MathParseResult? {
        GIVEN_HCF_FIND_LCM.matchEntire(text)?.let { m ->
            val a1 = m.groupValues[1].toBigInteger()
            val b1 = m.groupValues[2].toBigInteger()
            val g = m.groupValues[3].toBigInteger()
            val a2 = m.groupValues[4].toBigInteger()
            val b2 = m.groupValues[5].toBigInteger()
            if (setOf(a1.abs(), b1.abs()) != setOf(a2.abs(), b2.abs())) {
                return MathParseResult.Unsupported(UnsupportedReason.AMBIGUOUS, "The pairs in HCF(...) and LCM(...) do not match.")
            }
            return MathParseResult.Parsed(Task.LcmFromGcd(a1, b1, g, text, original))
        }
        HCF_AND_LCM.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.GcdAndLcm(nums, text, original))
        }
        LCM_AND_HCF.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.GcdAndLcm(nums, text, original))
        }
        HCF_ONLY.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.GcdHcf(nums, text, original))
        }
        LCM_ONLY.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.Lcm(nums, text, original))
        }
        HCF_TA.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.GcdHcf(nums, text, original))
        }
        LCM_TA.matchEntire(text)?.let { m ->
            val nums = extractBigInts(m.groupValues[1])
            if (nums.size >= 2) return MathParseResult.Parsed(Task.Lcm(nums, text, original))
        }
        PRIME_FACTOR_EN.matchEntire(text)?.let { m ->
            val nStr = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return MathParseResult.Parsed(Task.PrimeFactorize(nStr.toBigInteger(), text, original))
        }
        PRIME_FACTOR_TA.matchEntire(text)?.let { m ->
            return MathParseResult.Parsed(Task.PrimeFactorize(m.groupValues[1].toBigInteger(), text, original))
        }
        PRIME_CHECK.matchEntire(text)?.let { m ->
            val nStr = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return MathParseResult.Parsed(Task.PrimeCheck(nStr.toBigInteger(), text, original))
        }
        DIVISIBILITY.matchEntire(text)?.let { m ->
            val aStr = m.groupValues[1].ifEmpty { m.groupValues[3] }
            val bStr = m.groupValues[2].ifEmpty { m.groupValues[4] }
            return MathParseResult.Parsed(Task.DivisibilityCheck(aStr.toBigInteger(), bStr.toBigInteger(), text, original))
        }
        EUCLIDEAN_DIV.matchEntire(text)?.let { m ->
            val aStr = m.groupValues[1].ifEmpty { m.groupValues[3] }
            val bStr = m.groupValues[2].ifEmpty { m.groupValues[4] }
            return MathParseResult.Parsed(
                Task.EuclideanDivision(aStr.toBigInteger(), bStr.toBigInteger(), text, original)
            )
        }
        return null
    }

    private fun parseExtendedPercentage(text: String, original: String): Task? {
        WHAT_PERCENT_OF_IS.matchEntire(text)?.let { m ->
            val whole = parseRationalStrict(m.groupValues[1])
            val part = parseRationalStrict(m.groupValues[2])
            return Task.Percentage(PercentageKind.WHAT_PERCENT, part, base = whole, normalized = text, original = original)
        }
        IS_WHAT_PERCENT_OF.matchEntire(text)?.let { m ->
            val part = parseRationalStrict(m.groupValues[1])
            val whole = parseRationalStrict(m.groupValues[2])
            return Task.Percentage(PercentageKind.WHAT_PERCENT, part, base = whole, normalized = text, original = original)
        }
        PERCENT_CHANGE.matchEntire(text)?.let { m ->
            val oldVal = parseRationalStrict(m.groupValues[1])
            val newVal = parseRationalStrict(m.groupValues[2])
            return Task.Percentage(PercentageKind.PERCENT_CHANGE, newVal, base = oldVal, normalized = text, original = original)
        }
        INC_DEC_BY.matchEntire(text)?.let { m ->
            val kind = if (m.groupValues[1].equals("increase", ignoreCase = true)) {
                PercentageKind.INCREASE_BY
            } else {
                PercentageKind.DECREASE_BY
            }
            val base = parseRationalStrict(m.groupValues[2])
            val pct = parseRationalStrict(m.groupValues[3])
            return Task.Percentage(kind, pct, base = base, normalized = text, original = original)
        }
        return null
    }

    private fun parsePowerRoot(text: String, original: String): Task? {
        CBRT_FN.matchEntire(text)?.let { m ->
            val xStr = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return Task.PowerRoot(PowerRootMode.CBRT, parseRationalStrict(xStr), Rational.of(3), text, original)
        }
        SQRT_WORD.matchEntire(text)?.let { m ->
            val xStr = m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }
            return Task.PowerRoot(PowerRootMode.SQRT, parseRationalStrict(xStr), Rational.of(2), text, original)
        }
        NTH_ROOT.matchEntire(text)?.let { m ->
            val n = m.groupValues[1].toLong()
            val x = parseRationalStrict(m.groupValues[2])
            return Task.PowerRoot(PowerRootMode.NTH_ROOT, x, Rational.of(n), text, original)
        }
        FRACTIONAL_POWER.matchEntire(text)?.let { m ->
            val base = parseRationalStrict(m.groupValues[1])
            val exp = parseRationalStrict(m.groupValues[2])
            if (!exp.isInteger) {
                return Task.PowerRoot(PowerRootMode.POWER, base, exp, text, original)
            }
        }
        return null
    }

    private fun parseMultiplicationTable(text: String, original: String): MathParseResult? {
        val m = MULT_TABLE.matchEntire(text) ?: return null
        val nStr = m.groupValues[1].ifEmpty { m.groupValues[2] }
        val upto = m.groupValues[3].toIntOrNull() ?: 10
        return MathParseResult.Parsed(Task.MultiplicationTable(parseRationalStrict(nStr), upto, text, original))
    }

    private fun parseAp(text: String, original: String): MathParseResult? {
        AP_VALIDATE.matchEntire(text)?.let { m ->
            val seq = extractRationals(m.groupValues[1].ifEmpty { m.groupValues[2] })
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.VALIDATE, sequence = seq, normalized = text, original = original))
            }
        }
        AP_FIRST_AND_COMMON.matchEntire(text)?.let { m ->
            val seq = extractRationals(m.groupValues[1])
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.COMMON_DIFF, sequence = seq, normalized = text, original = original))
            }
        }
        AP_COMMON_DIFF.matchEntire(text)?.let { m ->
            val seq = extractRationals(m.groupValues[1])
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.COMMON_DIFF, sequence = seq, normalized = text, original = original))
            }
        }
        AP_FIRST_N.matchEntire(text)?.let { m ->
            val nWord = m.groupValues[1].lowercase()
            val n = when (nWord) {
                "three" -> 3; "four" -> 4; "five" -> 5; "six" -> 6
                else -> nWord.toIntOrNull() ?: return null
            }
            val a = parseRationalStrict(m.groupValues[2])
            val d = parseRationalStrict(m.groupValues[3])
            return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.FIRST_N_TERMS, a = a, d = d, n = n, normalized = text, original = original))
        }
        AP_NTH_TERM.matchEntire(text)?.let { m ->
            val n = m.groupValues[1].toInt()
            val seq = extractRationals(m.groupValues[2])
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.NTH_TERM, sequence = seq, n = n, normalized = text, original = original))
            }
        }
        AP_TERM_POSITION.matchEntire(text)?.let { m ->
            val (seqStr, valStr) = if (m.groupValues[1].isNotEmpty()) {
                m.groupValues[1] to m.groupValues[2]
            } else {
                m.groupValues[4] to m.groupValues[3]
            }
            val seq = extractRationals(seqStr)
            if (seq.size >= 2) {
                return MathParseResult.Parsed(
                    Task.ArithmeticProgression(
                        ApTaskKind.TERM_POSITION,
                        sequence = seq,
                        targetValue = parseRationalStrict(valStr),
                        normalized = text,
                        original = original,
                    )
                )
            }
        }
        AP_SUM_FIRST_N.matchEntire(text)?.let { m ->
            val n = m.groupValues[1].toInt()
            val seq = extractRationals(m.groupValues[2])
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.SUM, sequence = seq, n = n, normalized = text, original = original))
            }
        }
        AP_SUM_TO_N_TERMS.matchEntire(text)?.let { m ->
            val seq = extractRationals(m.groupValues[1])
            val n = m.groupValues[2].toInt()
            if (seq.size >= 2) {
                return MathParseResult.Parsed(Task.ArithmeticProgression(ApTaskKind.SUM, sequence = seq, n = n, normalized = text, original = original))
            }
        }
        AP_SUM_SERIES.matchEntire(text)?.let { m ->
            val t1 = parseRationalStrict(m.groupValues[1])
            val t2 = parseRationalStrict(m.groupValues[2])
            val t3 = parseRationalStrict(m.groupValues[3])
            val last = parseRationalStrict(m.groupValues[4])
            val d = t2 - t1
            if (t3 - t2 != d) return MathParseResult.Unsupported(UnsupportedReason.UNSUPPORTED_TYPE, "Series is not an arithmetic progression.")
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(ApTaskKind.SUM, sequence = listOf(t1, t2, t3), a = t1, d = d, last = last, normalized = text, original = original)
            )
        }
        AP_MISSING_TERMS.matchEntire(text)?.let { m ->
            val count = m.groupValues[1].toInt()
            val start = parseRationalStrict(m.groupValues[2])
            val end = parseRationalStrict(m.groupValues[3])
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(ApTaskKind.MISSING_TERMS, a = start, last = end, missingCount = count, normalized = text, original = original)
            )
        }
        AP_GIVEN_ADN_FIND_AN.matchEntire(text)?.let { m ->
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(
                    ApTaskKind.NTH_TERM,
                    a = parseRationalStrict(m.groupValues[1]),
                    d = parseRationalStrict(m.groupValues[2]),
                    n = m.groupValues[3].toInt(),
                    normalized = text,
                    original = original,
                )
            )
        }
        AP_GIVEN_AN_FIND_D.matchEntire(text)?.let { m ->
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(
                    ApTaskKind.COMMON_DIFF,
                    a = parseRationalStrict(m.groupValues[1]),
                    n = m.groupValues[2].toInt(),
                    last = parseRationalStrict(m.groupValues[3]),
                    normalized = text,
                    original = original,
                )
            )
        }
        AP_GIVEN_AD_AN_FIND_N.matchEntire(text)?.let { m ->
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(
                    ApTaskKind.TERM_COUNT,
                    a = parseRationalStrict(m.groupValues[1]),
                    d = parseRationalStrict(m.groupValues[2]),
                    last = parseRationalStrict(m.groupValues[3]),
                    normalized = text,
                    original = original,
                )
            )
        }
        AP_SUM_FIRST_K_POS_INTS.matchEntire(text)?.let { m ->
            val n = m.groupValues[1].toInt()
            return MathParseResult.Parsed(
                Task.ArithmeticProgression(
                    ApTaskKind.SUM,
                    a = Rational.ONE,
                    d = Rational.ONE,
                    n = n,
                    normalized = text,
                    original = original,
                )
            )
        }
        return null
    }

    private fun parseFinance(text: String, original: String): Task? {
        SIMPLE_INTEREST.matchEntire(text)?.let { m ->
            return Task.SimpleInterest(
                principal = parseRationalStrict(m.groupValues[1]),
                rate = parseRationalStrict(m.groupValues[2]),
                time = parseRationalStrict(m.groupValues[3]),
                normalized = text,
                original = original,
            )
        }
        COMPOUND_INTEREST.matchEntire(text)?.let { m ->
            val freq = when (m.groupValues[4].lowercase().replace('-', ' ')) {
                "half yearly", "semi annually" -> 2
                "quarterly" -> 4
                "monthly" -> 12
                else -> 1
            }
            return Task.CompoundGrowth(
                principal = parseRationalStrict(m.groupValues[1]),
                rate = parseRationalStrict(m.groupValues[2]),
                time = parseRationalStrict(m.groupValues[3]),
                compoundingPerYear = freq,
                normalized = text,
                original = original,
            )
        }
        return null
    }

    private fun parseGeometry(text: String, original: String): MathParseResult? {
        val m = GEOMETRY_HEADER.matchEntire(text) ?: return null
        val metric = when (m.groupValues[1].lowercase().replace(Regex("\\s+"), " ")) {
            "surface area", "total surface area" -> GeometryMetric.SURFACE_AREA
            "area" -> GeometryMetric.AREA
            "perimeter" -> GeometryMetric.PERIMETER
            "circumference" -> GeometryMetric.CIRCUMFERENCE
            "volume" -> GeometryMetric.VOLUME
            else -> return null
        }
        val shape = when (m.groupValues[2].lowercase()) {
            "circle" -> GeometryShape.CIRCLE
            "square" -> GeometryShape.SQUARE
            "rectangle" -> GeometryShape.RECTANGLE
            "triangle" -> GeometryShape.TRIANGLE
            "cylinder" -> GeometryShape.CYLINDER
            "sphere" -> GeometryShape.SPHERE
            "cone" -> GeometryShape.CONE
            "cube" -> GeometryShape.CUBE
            "cuboid" -> GeometryShape.CUBOID
            else -> return null
        }
        val nums = extractRationals(m.groupValues[3])
        if (nums.isEmpty()) return null
        val dims = linkedMapOf<String, Rational>()
        when (shape) {
            GeometryShape.CIRCLE, GeometryShape.SPHERE -> dims["radius"] = nums[0]
            GeometryShape.SQUARE, GeometryShape.CUBE -> dims["side"] = nums[0]
            GeometryShape.RECTANGLE -> {
                if (nums.size < 2) return null
                dims["length"] = nums[0]; dims["width"] = nums[1]
            }
            GeometryShape.CUBOID -> {
                if (nums.size < 3) return null
                dims["length"] = nums[0]; dims["width"] = nums[1]; dims["height"] = nums[2]
            }
            GeometryShape.TRIANGLE -> {
                if (metric == GeometryMetric.AREA) {
                    if (nums.size < 2) return null
                    dims["base"] = nums[0]; dims["height"] = nums[1]
                } else {
                    if (nums.size < 3) return null
                    dims["a"] = nums[0]; dims["b"] = nums[1]; dims["c"] = nums[2]
                }
            }
            GeometryShape.CYLINDER, GeometryShape.CONE -> {
                if (nums.size < 2) return null
                dims["radius"] = nums[0]; dims["height"] = nums[1]
            }
        }
        return MathParseResult.Parsed(Task.Geometry(shape, metric, dims, text, original))
    }

    private fun parsePolynomialDomain(text: String, original: String, limits: MathLimits): MathParseResult? {
        POLY_EVAL.matchEntire(text)?.let { m ->
            val exprStr = m.groupValues[2].trim()
            val v = m.groupValues[3].lowercase()[0]
            val x = parseRationalStrict(m.groupValues[4])
            val expr = MathParser.parseExpr(exprStr, limits)
            val coeffs = MathParser.extractPolynomial(expr, v, limits)
            return MathParseResult.Parsed(Task.PolynomialEval(v, coeffs, x, text, original))
        }
        POLY_SIMPLIFY.matchEntire(text)?.let { m ->
            val exprStr = m.groupValues[1].trim()
            val expr = MathParser.parseExpr(exprStr, limits)
            val vars = collectVarsLocal(expr)
            if (vars.size == 1) {
                val v = vars.first()
                val coeffs = MathParser.extractPolynomial(expr, v, limits)
                return MathParseResult.Parsed(Task.PolynomialSimplify(v, expr, coeffs, text, original))
            }
            return null
        }
        POLY_FROM_SUM_PROD.matchEntire(text)?.let { m ->
            val sum = parseRationalStrict(m.groupValues[1])
            val prod = parseRationalStrict(m.groupValues[2])
            return MathParseResult.Parsed(Task.PolynomialConstructFromSumProduct('x', sum, prod, Rational.ONE, text, original))
        }
        POLY_FROM_ROOTS.matchEntire(text)?.let { m ->
            val roots = extractRationals(m.groupValues[1])
            if (roots.isNotEmpty() && roots.size <= 5) {
                return MathParseResult.Parsed(Task.PolynomialConstructFromRoots('x', roots, Rational.ONE, text, original))
            }
        }
        POLY_VIETA_QUAD.matchEntire(text)?.let { m ->
            val polyStr = m.groupValues[1].ifEmpty { m.groupValues[4] }.trim()
            val askSumSq = m.groupValues[2].contains("α^2") || m.groupValues[2].contains("α²")
            val expr = MathParser.parseExpr(polyStr, limits)
            val v = collectVarsLocal(expr).firstOrNull() ?: 'x'
            val coeffs = MathParser.extractPolynomial(expr, v, limits)
            return MathParseResult.Parsed(Task.PolynomialVieta(v, coeffs, askSumSq, text, original))
        }
        POLY_VIETA_CUBIC.matchEntire(text)?.let { m ->
            val expr = MathParser.parseExpr(m.groupValues[1].trim(), limits)
            val v = collectVarsLocal(expr).firstOrNull() ?: 'x'
            val coeffs = MathParser.extractPolynomial(expr, v, limits)
            return MathParseResult.Parsed(Task.PolynomialVieta(v, coeffs, false, text, original))
        }
        POLY_BINARY.matchEntire(text)?.let { m ->
            val op = when (m.groupValues[1].lowercase()) {
                "add" -> PolyBinaryOp.ADD
                "subtract" -> PolyBinaryOp.SUB
                "multiply" -> PolyBinaryOp.MUL
                "divide" -> PolyBinaryOp.DIV
                else -> return null
            }
            val pExpr = MathParser.parseExpr(m.groupValues[2].trim(), limits)
            val qExpr = MathParser.parseExpr(m.groupValues[3].trim(), limits)
            val vars = (collectVarsLocal(pExpr) + collectVarsLocal(qExpr)).toSortedSet()
            if (vars.size > 1) return MathParseResult.Unsupported(UnsupportedReason.UNSUPPORTED_TYPE, "Polynomial operations require a single variable.")
            val v = vars.firstOrNull() ?: 'x'
            val p = MathParser.extractPolynomial(pExpr, v, limits)
            val q = MathParser.extractPolynomial(qExpr, v, limits)
            return MathParseResult.Parsed(Task.PolynomialBinary(v, p, q, op, text, original))
        }
        return null
    }

    private fun parseRationalStrict(raw: String): Rational {
        val s = raw.trim()
        if (s.contains('/')) {
            val parts = s.split('/')
            if (parts.size != 2) throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Invalid fraction '$s'.")
            val num = Rational.fromDecimalLiteral(parts[0].trim())
            val den = Rational.fromDecimalLiteral(parts[1].trim())
            if (den.isZero) throw MathDomainException("Division by zero.")
            return num / den
        }
        return Rational.fromDecimalLiteral(s)
    }

    private fun extractBigInts(s: String): List<BigInteger> =
        INT_FIND.findAll(s).map { it.value.toBigInteger() }.toList()

    private fun extractRationals(s: String): List<Rational> =
        NUMBER_FIND.findAll(s).map { parseRationalStrict(it.value) }.toList()

    private fun collectVarsLocal(expr: Expr): Set<Char> = when (expr) {
        is Expr.Num -> emptySet()
        is Expr.Var -> setOf(expr.name)
        is Expr.UnaryMinus -> collectVarsLocal(expr.operand)
        is Expr.Sqrt -> collectVarsLocal(expr.operand)
        is Expr.Add -> collectVarsLocal(expr.left) + collectVarsLocal(expr.right)
        is Expr.Sub -> collectVarsLocal(expr.left) + collectVarsLocal(expr.right)
        is Expr.Mul -> collectVarsLocal(expr.left) + collectVarsLocal(expr.right)
        is Expr.Div -> collectVarsLocal(expr.left) + collectVarsLocal(expr.right)
        is Expr.Pow -> collectVarsLocal(expr.base) + collectVarsLocal(expr.exponent)
    }
}
