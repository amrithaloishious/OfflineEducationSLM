package com.education.offlineslm.math

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

class MathDomainException(message: String) : RuntimeException(message)
class MathLimitException(message: String) : RuntimeException(message)
class MathTimeoutException(message: String) : RuntimeException(message)

/**
 * Exact arbitrary-precision rational number backed solely by [BigInteger].
 * Zero floating-point arithmetic is used in solving or verification.
 * [toDecimalString] is strictly for display approximation in the verbaliser.
 */
@ConsistentCopyVisibility
data class Rational private constructor(
    val num: BigInteger,
    val den: BigInteger,
) : Comparable<Rational> {

    val isZero: Boolean get() = num == BigInteger.ZERO
    val isOne: Boolean get() = num == BigInteger.ONE && den == BigInteger.ONE
    val isInteger: Boolean get() = den == BigInteger.ONE
    val signum: Int get() = num.signum()

    operator fun plus(other: Rational): Rational =
        of(num.multiply(other.den).add(other.num.multiply(den)), den.multiply(other.den))

    operator fun minus(other: Rational): Rational =
        of(num.multiply(other.den).subtract(other.num.multiply(den)), den.multiply(other.den))

    operator fun times(other: Rational): Rational =
        of(num.multiply(other.num), den.multiply(other.den))

    operator fun div(other: Rational): Rational {
        if (other.num == BigInteger.ZERO) throw MathDomainException("Division by zero is undefined.")
        return of(num.multiply(other.den), den.multiply(other.num))
    }

    operator fun unaryMinus(): Rational = if (isZero) this else Rational(num.negate(), den)

    fun abs(): Rational = if (signum < 0) -this else this

    fun pow(exp: Int, maxExponent: Int = 100, maxDigits: Int = 500): Rational {
        if (kotlin.math.abs(exp) > maxExponent) {
            throw MathLimitException("Exponent $exp exceeds the limit ($maxExponent).")
        }
        return when {
            exp == 0 -> ONE
            exp > 0 -> {
                val n = safePow(num, exp, maxDigits)
                val d = safePow(den, exp, maxDigits)
                of(n, d).checkDigits(maxDigits)
            }
            else -> {
                if (isZero) throw MathDomainException("Zero cannot be raised to a negative power.")
                val m = -exp
                val n = safePow(den, m, maxDigits)
                val d = safePow(num, m, maxDigits)
                of(n, d).checkDigits(maxDigits)
            }
        }
    }

    fun checkDigits(maxDigits: Int): Rational {
        val nDigits = num.abs().toString().length
        val dDigits = den.toString().length
        if (nDigits > maxDigits || dDigits > maxDigits) {
            throw MathLimitException("Number grew beyond the $maxDigits-digit limit.")
        }
        return this
    }

    /**
     * Exact square root via integer Newton's method (no floating point).
     * Returns null if negative or not a perfect rational square.
     */
    fun exactSqrtOrNull(): Rational? {
        if (signum < 0) return null
        if (isZero) return ZERO
        val sn = intSqrtOrNull(num) ?: return null
        val sd = intSqrtOrNull(den) ?: return null
        return of(sn, sd)
    }

    fun toPlainString(): String = if (isInteger) num.toString() else "$num/$den"

    /**
     * Display-only decimal approximation for non-integers. Never used in solver/verifier logic.
     */
    fun toDecimalString(decimalPlaces: Int): String {
        if (isInteger) return num.toString()
        val scaled = BigDecimal(num).divide(BigDecimal(den), decimalPlaces, RoundingMode.HALF_UP)
        return scaled.stripTrailingZeros().toPlainString()
    }

    override fun compareTo(other: Rational): Int =
        num.multiply(other.den).compareTo(other.num.multiply(den))

    override fun toString(): String = toPlainString()

    companion object {
        val ZERO = Rational(BigInteger.ZERO, BigInteger.ONE)
        val ONE = Rational(BigInteger.ONE, BigInteger.ONE)
        val MINUS_ONE = Rational(BigInteger.ONE.negate(), BigInteger.ONE)
        val TWO = Rational(BigInteger.valueOf(2), BigInteger.ONE)

        fun of(n: Long, d: Long = 1L): Rational =
            of(BigInteger.valueOf(n), BigInteger.valueOf(d))

        fun of(n: BigInteger, d: BigInteger = BigInteger.ONE): Rational {
            if (d == BigInteger.ZERO) throw MathDomainException("Division by zero is undefined.")
            if (n == BigInteger.ZERO) return ZERO
            val sn = if (d.signum() < 0) n.negate() else n
            val sd = d.abs()
            val g = sn.abs().gcd(sd)
            return Rational(sn.divide(g), sd.divide(g))
        }

        /**
         * Parses an exact decimal string (e.g. "3.75", "-0.5", "42") without Double/Float.
         */
        fun fromDecimalLiteral(raw: String, maxDigits: Int = 500): Rational {
            val s = raw.trim()
            val dot = s.indexOf('.')
            if (dot < 0) {
                val clean = s.replace("+", "")
                if (clean.removePrefix("-").length > maxDigits) {
                    throw MathLimitException("Number exceeds the $maxDigits-digit limit.")
                }
                return of(BigInteger(clean), BigInteger.ONE)
            }
            val sign = if (s.startsWith('-')) -1 else 1
            val unsigned = s.removePrefix("-").removePrefix("+")
            val parts = unsigned.split('.')
            if (parts.size != 2) throw IllegalArgumentException("Invalid decimal literal: $raw")
            val digits = (parts[0] + parts[1]).ifEmpty { "0" }
            if (digits.length > maxDigits) {
                throw MathLimitException("Number exceeds the $maxDigits-digit limit.")
            }
            val num = BigInteger(digits).let { if (sign < 0) it.negate() else it }
            val den = BigInteger.TEN.pow(parts[1].length)
            return of(num, den)
        }

        /**
         * Exact integer square root via Newton's method on [BigInteger].
         * Returns `r` iff `r * r == n`, else null.
         */
        fun intSqrtOrNull(n: BigInteger): BigInteger? {
            if (n.signum() < 0) return null
            if (n == BigInteger.ZERO || n == BigInteger.ONE) return n
            var x = BigInteger.ONE.shiftLeft((n.bitLength() + 1) / 2)
            while (true) {
                val y = x.add(n.divide(x)).shiftRight(1)
                if (y >= x) break
                x = y
            }
            return if (x.multiply(x) == n) x else null
        }

        /**
         * Factors a positive integer `n` into `(k, d)` such that `n = k^2 * d` with `d` square-free
         * (for factors up to [maxFactor]). If `n` exceeds the trial bound, keeps residual inside `d`.
         */
        fun simplifySqrt(
            n: BigInteger,
            maxFactor: Long = 100_000L,
            deadlineNanos: Long = Long.MAX_VALUE,
        ): Pair<BigInteger, BigInteger> {
            require(n.signum() >= 0) { "Cannot simplify sqrt of negative number" }
            if (n == BigInteger.ZERO) return BigInteger.ZERO to BigInteger.ONE
            if (n == BigInteger.ONE) return BigInteger.ONE to BigInteger.ONE

            intSqrtOrNull(n)?.let { return it to BigInteger.ONE }

            var outside = BigInteger.ONE
            var inside = n
            val two = BigInteger.valueOf(2)
            val four = BigInteger.valueOf(4)

            while (inside.mod(four) == BigInteger.ZERO) {
                outside = outside.multiply(two)
                inside = inside.divide(four)
            }

            var f = 3L
            while (f <= maxFactor) {
                if (System.nanoTime() > deadlineNanos) {
                    throw MathTimeoutException("Square root simplification timed out.")
                }
                val bf = BigInteger.valueOf(f)
                val f2 = bf.multiply(bf)
                if (f2 > inside) break
                while (inside.mod(f2) == BigInteger.ZERO) {
                    outside = outside.multiply(bf)
                    inside = inside.divide(f2)
                }
                f += 2L
            }
            return outside to inside
        }

        private fun safePow(base: BigInteger, exp: Int, maxDigits: Int): BigInteger {
            if (base == BigInteger.ZERO) return BigInteger.ZERO
            if (base == BigInteger.ONE) return BigInteger.ONE
            if (base == BigInteger.ONE.negate()) return if (exp % 2 == 0) BigInteger.ONE else base
            val estDigits = (base.abs().bitLength() * exp * 0.30103).toInt()
            if (estDigits > maxDigits + 2) {
                throw MathLimitException("Power result exceeds the $maxDigits-digit limit.")
            }
            return base.pow(exp)
        }

        fun divisorsOf(n: BigInteger, maxDivisors: Int = 512, deadlineNanos: Long = Long.MAX_VALUE): List<BigInteger> {
            val absN = n.abs()
            if (absN == BigInteger.ZERO) return listOf(BigInteger.ZERO)
            val small = mutableListOf<BigInteger>()
            val large = mutableListOf<BigInteger>()
            var d = BigInteger.ONE
            while (d.multiply(d) <= absN) {
                if (System.nanoTime() > deadlineNanos) {
                    throw MathTimeoutException("Factor search timed out.")
                }
                if (absN.mod(d) == BigInteger.ZERO) {
                    small += d
                    val q = absN.divide(d)
                    if (q != d) large += q
                    if (small.size + large.size > maxDivisors) break
                }
                d = d.add(BigInteger.ONE)
            }
            return (small + large.reversed())
        }
    }
}

/**
 * Exact quadratic surd value: `rational + sqrtCoeff * sqrt(radicand)`.
 * Used for irrational quadratic roots so Vieta's checks run symbolically with zero floats!
 */
data class ExactSurd(
    val rational: Rational,
    val sqrtCoeff: Rational,
    val radicand: BigInteger, // square-free positive integer, or 1 if pure rational
) {
    val isPureRational: Boolean get() = sqrtCoeff.isZero || radicand == BigInteger.ONE

    fun toPureRational(): Rational {
        require(isPureRational) { "Surd is irrational: $this" }
        return if (sqrtCoeff.isZero) rational else rational + sqrtCoeff
    }

    operator fun plus(other: ExactSurd): ExactSurd {
        require(radicand == other.radicand || sqrtCoeff.isZero || other.sqrtCoeff.isZero) {
            "Cannot add surds with different radicands"
        }
        val rad = if (!sqrtCoeff.isZero) radicand else other.radicand
        return ExactSurd(rational + other.rational, sqrtCoeff + other.sqrtCoeff, rad)
    }

    /**
     * Exact product for conjugate pairs `(r + s√d)(r - s√d) = r² - s² * d`.
     */
    fun timesConjugate(other: ExactSurd): Rational {
        require(radicand == other.radicand && sqrtCoeff == -other.sqrtCoeff && rational == other.rational) {
            "Not a conjugate pair: $this and $other"
        }
        return rational * rational - sqrtCoeff * sqrtCoeff * Rational.of(radicand)
    }

    fun formatExact(): String {
        if (isPureRational) return toPureRational().toPlainString()
        val sign = if (sqrtCoeff.signum < 0) "-" else "+"
        val absCoeff = sqrtCoeff.abs()
        val sqrtPart = if (absCoeff.isOne) "√$radicand" else "${absCoeff.toPlainString()}√$radicand"
        return if (rational.isZero) {
            if (sqrtCoeff.signum < 0) "-$sqrtPart" else sqrtPart
        } else {
            "${rational.toPlainString()} $sign $sqrtPart"
        }
    }

    fun toDecimalApprox(decimalPlaces: Int): String {
        if (isPureRational) return toPureRational().toDecimalString(decimalPlaces)
        val rootApprox = bigDecimalSqrt(BigDecimal(radicand), decimalPlaces + 6)
        val r = BigDecimal(rational.num).divide(BigDecimal(rational.den), decimalPlaces + 6, RoundingMode.HALF_UP)
        val c = BigDecimal(sqrtCoeff.num).divide(BigDecimal(sqrtCoeff.den), decimalPlaces + 6, RoundingMode.HALF_UP)
        return r.add(c.multiply(rootApprox))
            .setScale(decimalPlaces, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    companion object {
        fun pure(r: Rational): ExactSurd = ExactSurd(r, Rational.ZERO, BigInteger.ONE)

        /**
         * Display-only BigDecimal square root using Newton's method.
         */
        fun bigDecimalSqrt(value: BigDecimal, scale: Int): BigDecimal {
            if (value.signum() == 0) return BigDecimal.ZERO
            val two = BigDecimal.valueOf(2)
            var x = BigDecimal.valueOf(kotlin.math.sqrt(value.toDouble().coerceAtLeast(1.0)))
                .setScale(scale, RoundingMode.HALF_UP)
            repeat(20) {
                val next = x.add(value.divide(x, scale, RoundingMode.HALF_UP))
                    .divide(two, scale, RoundingMode.HALF_UP)
                if (next.compareTo(x) == 0) return next
                x = next
            }
            return x
        }
    }
}
