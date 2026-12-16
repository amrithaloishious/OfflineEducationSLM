package calc

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Simple deterministic unit converter for Decision 8:
 * length (mm, cm, m, km), mass (mg, g, kg), volume (ml, l),
 * time (s, min, h, d), and temperature (c, f, k).
 */
object UnitConverter {
    private enum class Dimension { LENGTH, MASS, VOLUME, TIME, TEMP }

    private data class UnitDef(
        val canonical: String,
        val dimension: Dimension,
        val toBaseFactor: BigDecimal = BigDecimal.ONE,
    )

    private val UNITS: Map<String, UnitDef> = buildMap {
        fun add(dim: Dimension, canonical: String, factor: String, vararg aliases: String) {
            val def = UnitDef(canonical, dim, BigDecimal(factor))
            put(canonical, def)
            for (a in aliases) put(a, def)
        }

        // Length (base: m)
        add(Dimension.LENGTH, "mm", "0.001", "millimeter", "millimeters", "millimetre", "millimetres")
        add(Dimension.LENGTH, "cm", "0.01", "centimeter", "centimeters", "centimetre", "centimetres")
        add(Dimension.LENGTH, "m", "1", "meter", "meters", "metre", "metres")
        add(Dimension.LENGTH, "km", "1000", "kilometer", "kilometers", "kilometre", "kilometres")

        // Mass (base: g)
        add(Dimension.MASS, "mg", "0.001", "milligram", "milligrams")
        add(Dimension.MASS, "g", "1", "gram", "grams")
        add(Dimension.MASS, "kg", "1000", "kilogram", "kilograms")

        // Volume (base: ml)
        add(Dimension.VOLUME, "ml", "1", "milliliter", "milliliters", "millilitre", "millilitres")
        add(Dimension.VOLUME, "l", "1000", "liter", "liters", "litre", "litres")

        // Time (base: s)
        add(Dimension.TIME, "s", "1", "sec", "secs", "second", "seconds")
        add(Dimension.TIME, "min", "60", "mins", "minute", "minutes")
        add(Dimension.TIME, "h", "3600", "hr", "hrs", "hour", "hours")
        add(Dimension.TIME, "d", "86400", "day", "days")

        // Temperature
        add(Dimension.TEMP, "°C", "1", "c", "°c", "celsius", "centigrade")
        add(Dimension.TEMP, "°F", "1", "f", "°f", "fahrenheit")
        add(Dimension.TEMP, "K", "1", "k", "kelvin")
    }

    private val PATTERN = Regex(
        "^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*([a-z°]+)\\s+(?:to|in|into|as)\\s+([a-z°]+)\\s*$",
        RegexOption.IGNORE_CASE,
    )

    private val MC = MathContext(20, RoundingMode.HALF_UP)

    fun isConversionQuery(normalizedExpr: String): Boolean {
        val m = PATTERN.matchEntire(normalizedExpr.trim()) ?: return false
        val from = UNITS[m.groupValues[2].lowercase()] ?: return false
        val to = UNITS[m.groupValues[3].lowercase()] ?: return false
        return from.dimension == to.dimension
    }

    fun tryConvert(normalizedExpr: String): CalcResult? {
        val m = PATTERN.matchEntire(normalizedExpr.trim()) ?: return null
        val rawNum = m.groupValues[1]
        val fromKey = m.groupValues[2].lowercase()
        val toKey = m.groupValues[3].lowercase()
        val from = UNITS[fromKey] ?: return null
        val to = UNITS[toKey] ?: return null

        if (from.dimension != to.dimension) {
            return CalcResult.Failure(
                CalcErrorKind.MATH,
                "Cannot convert ${from.canonical} to ${to.canonical}",
            )
        }

        val value = rawNum.toBigDecimalOrNull()
            ?: return CalcResult.Failure(CalcErrorKind.SYNTAX, "Invalid number '$rawNum'")

        val converted = if (from.dimension == Dimension.TEMP) {
            convertTemp(value, from.canonical, to.canonical)
        } else {
            value.multiply(from.toBaseFactor, MC).divide(to.toBaseFactor, MC)
        }

        return CalcResult.Success(normalizedExpr.trim(), "${format(converted)} ${to.canonical}")
    }

    private fun convertTemp(v: BigDecimal, from: String, to: String): BigDecimal {
        if (from == to) return v
        val celsius = when (from) {
            "°C" -> v
            "°F" -> v.subtract(BigDecimal(32)).multiply(BigDecimal(5)).divide(BigDecimal(9), MC)
            "K" -> v.subtract(BigDecimal("273.15"))
            else -> v
        }
        return when (to) {
            "°C" -> celsius
            "°F" -> celsius.multiply(BigDecimal(9)).divide(BigDecimal(5), MC).add(BigDecimal(32))
            "K" -> celsius.add(BigDecimal("273.15"))
            else -> celsius
        }
    }

    private fun format(x: BigDecimal): String {
        var r = x
        if (r.scale() > 10) r = r.setScale(10, RoundingMode.HALF_UP)
        r = r.stripTrailingZeros()
        return if (r.signum() == 0) "0" else r.toPlainString()
    }
}
