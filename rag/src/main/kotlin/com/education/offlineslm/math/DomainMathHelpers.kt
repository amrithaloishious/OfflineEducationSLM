package com.education.offlineslm.math

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Shared pure-JVM helpers for Phase 2b domain math tasks.
 * Zero Android imports, zero references to legacy ParserCalculator.
 */
object DomainMathHelpers {
    val MC_HIGH = MathContext(34, RoundingMode.HALF_UP)

    /**
     * High-precision π computed via Machin's formula: π/4 = 4*arctan(1/5) - arctan(1/239).
     * Used by the solver; the verifier cross-checks independently against IEEE-754 Math.PI / constant.
     */
    val PI_MACHIN: BigDecimal by lazy { computePiMachin(34) }

    fun computePiMachin(digits: Int): BigDecimal {
        val mc = MathContext(digits + 8, RoundingMode.HALF_UP)
        val four = BigDecimal(4)
        val sixteen = BigDecimal(16)
        val atan5 = arctanInv(5, mc)
        val atan239 = arctanInv(239, mc)
        return sixteen.multiply(atan5, mc).subtract(four.multiply(atan239, mc), mc)
            .round(MathContext(digits, RoundingMode.HALF_UP))
    }

    private fun arctanInv(denom: Int, mc: MathContext): BigDecimal {
        val inv = BigDecimal.ONE.divide(BigDecimal(denom), mc)
        val invSq = inv.multiply(inv, mc)
        var term = inv
        var sum = term
        var k = 1
        val eps = BigDecimal.ONE.movePointLeft(mc.precision)
        while (true) {
            term = term.multiply(invSq, mc)
            val contrib = term.divide(BigDecimal(2 * k + 1), mc)
            if (contrib.abs() < eps) break
            sum = if (k % 2 == 1) sum.subtract(contrib, mc) else sum.add(contrib, mc)
            k++
        }
        return sum
    }

    // ---------- Number theory helpers ----------

    private val TWO: BigInteger = BigInteger.valueOf(2)

    fun smallestDivisor(n: BigInteger, maxTrial: Long, deadlineNanos: Long = Long.MAX_VALUE): BigInteger {
        val absN = n.abs()
        if (absN < TWO) return absN
        if (absN.mod(TWO) == BigInteger.ZERO) return TWO
        val three = BigInteger.valueOf(3)
        if (absN.mod(three) == BigInteger.ZERO) return three
        var d = BigInteger.valueOf(5)
        val six = BigInteger.valueOf(6)
        val limit = BigInteger.valueOf(maxTrial)
        while (d.multiply(d) <= absN) {
            if (System.nanoTime() > deadlineNanos) {
                throw MathTimeoutException("Primality check timed out.")
            }
            if (d > limit) {
                throw MathLimitException("Number is too large for trial division within limit ($maxTrial).")
            }
            if (absN.mod(d) == BigInteger.ZERO) return d
            val dPlus2 = d.add(TWO)
            if (absN.mod(dPlus2) == BigInteger.ZERO) return dPlus2
            d = d.add(six)
        }
        return absN
    }

    fun isPrimeExact(n: BigInteger, maxTrial: Long, deadlineNanos: Long = Long.MAX_VALUE): Boolean {
        if (n < TWO) return false
        return smallestDivisor(n, maxTrial, deadlineNanos) == n
    }

    /**
     * Independent primality verifier using probabilistic Miller-Rabin (certainty 50)
     * plus exact small-prime division.
     */
    fun isPrimeIndependent(n: BigInteger): Boolean {
        if (n < TWO) return false
        val smallPrimes = intArrayOf(2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31)
        for (p in smallPrimes) {
            val bp = BigInteger.valueOf(p.toLong())
            if (n == bp) return true
            if (n.mod(bp) == BigInteger.ZERO) return false
        }
        return n.isProbablePrime(50)
    }

    fun factorize(n: BigInteger, maxTrial: Long, deadlineNanos: Long = Long.MAX_VALUE): Map<BigInteger, Int> {
        if (n < TWO) throw MathDomainException("Prime factorisation requires an integer ≥ 2.")
        val factors = linkedMapOf<BigInteger, Int>()
        var rem = n
        var twoCount = 0
        while (rem.mod(TWO) == BigInteger.ZERO) {
            rem = rem.divide(TWO)
            twoCount++
        }
        if (twoCount > 0) factors[TWO] = twoCount

        var d = BigInteger.valueOf(3)
        val limit = BigInteger.valueOf(maxTrial)
        while (d.multiply(d) <= rem) {
            if (System.nanoTime() > deadlineNanos) {
                throw MathTimeoutException("Prime factorisation timed out.")
            }
            if (d > limit) {
                if (isPrimeIndependent(rem)) break
                throw MathLimitException("Cannot factorise completely within trial limit ($maxTrial).")
            }
            var count = 0
            while (rem.mod(d) == BigInteger.ZERO) {
                rem = rem.divide(d)
                count++
            }
            if (count > 0) factors[d] = count
            d = d.add(TWO)
        }
        if (rem > BigInteger.ONE) {
            factors[rem] = (factors[rem] ?: 0) + 1
        }
        return factors
    }

    fun gcdByFactors(
        nums: List<BigInteger>,
        maxTrial: Long,
        deadlineNanos: Long = Long.MAX_VALUE,
    ): BigInteger? {
        val absNums = nums.map { it.abs() }
        if (absNums.any { it == BigInteger.ZERO }) {
            val nonZero = absNums.filter { it != BigInteger.ZERO }
            if (nonZero.isEmpty()) return BigInteger.ZERO
            return nonZero.reduce { acc, v -> acc.gcd(v) }
        }
        if (absNums.any { it == BigInteger.ONE }) return BigInteger.ONE
        return try {
            val maps = absNums.map { factorize(it, maxTrial, deadlineNanos) }
            val commonPrimes = maps.map { it.keys }.reduce { a, b -> a.intersect(b) }
            var g = BigInteger.ONE
            for (p in commonPrimes) {
                val minExp = maps.minOf { it[p] ?: 0 }
                g = g.multiply(p.pow(minExp))
            }
            g
        } catch (_: MathLimitException) {
            null
        }
    }

    fun lcmByFactors(
        nums: List<BigInteger>,
        maxTrial: Long,
        deadlineNanos: Long = Long.MAX_VALUE,
    ): BigInteger? {
        val absNums = nums.map { it.abs() }
        if (absNums.any { it == BigInteger.ZERO }) return BigInteger.ZERO
        return try {
            val maps = absNums.map { if (it == BigInteger.ONE) emptyMap() else factorize(it, maxTrial, deadlineNanos) }
            val allPrimes = maps.flatMap { it.keys }.toSet()
            var l = BigInteger.ONE
            for (p in allPrimes) {
                val maxExp = maps.maxOf { it[p] ?: 0 }
                l = l.multiply(p.pow(maxExp))
            }
            l
        } catch (_: MathLimitException) {
            null
        }
    }

    fun formatFactorMap(factors: Map<BigInteger, Int>): String =
        factors.entries.joinToString(" × ") { (p, e) -> if (e == 1) "$p" else "$p^$e" }

    // ---------- Exact nth root / decimal nth root ----------

    /** Returns exact `r` if `r^n == x` for non-negative `x` and `n >= 1`, else null. */
    fun exactIntNthRootOrNull(x: BigInteger, n: Int): BigInteger? {
        if (n == 1) return x
        if (x == BigInteger.ZERO || x == BigInteger.ONE) return x
        if (x.signum() < 0) {
            if (n % 2 == 0) return null
            val pos = exactIntNthRootOrNull(x.negate(), n) ?: return null
            return pos.negate()
        }
        // Binary search in [1, 2^(ceil(bitLength/n))]
        var lo = BigInteger.ONE
        var hi = BigInteger.ONE.shiftLeft((x.bitLength() + n - 1) / n + 1)
        while (lo <= hi) {
            val mid = lo.add(hi).shiftRight(1)
            val pow = mid.pow(n)
            val cmp = pow.compareTo(x)
            when {
                cmp == 0 -> return mid
                cmp < 0 -> lo = mid.add(BigInteger.ONE)
                else -> hi = mid.subtract(BigInteger.ONE)
            }
        }
        return null
    }

    fun exactRationalNthRootOrNull(r: Rational, n: Int): Rational? {
        if (n == 1) return r
        if (r.isZero) return Rational.ZERO
        if (r.signum < 0 && n % 2 == 0) return null
        val nr = exactIntNthRootOrNull(r.num, n) ?: return null
        val dr = exactIntNthRootOrNull(r.den, n) ?: return null
        return Rational.of(nr, dr)
    }

    fun bigDecimalNthRoot(x: BigDecimal, n: Int, mc: MathContext = MC_HIGH): BigDecimal {
        if (n == 1) return x
        if (x.signum() == 0) return BigDecimal.ZERO
        if (x.signum() < 0) {
            if (n % 2 == 0) throw MathDomainException("Even root of a negative number is not real.")
            return bigDecimalNthRoot(x.negate(), n, mc).negate()
        }
        val nBd = BigDecimal(n)
        val nMinus1 = BigDecimal(n - 1)
        val xDouble = x.toDouble()
        var g = if (xDouble.isFinite() && xDouble > 0.0) {
            val approx = Math.pow(xDouble, 1.0 / n)
            if (approx.isFinite() && approx > 0.0) BigDecimal.valueOf(approx) else BigDecimal.ONE
        } else {
            BigDecimal.ONE.movePointRight(x.precision() / n)
        }
        if (g.signum() == 0) g = BigDecimal.ONE
        repeat(150) {
            val gPow = g.pow(n - 1, mc)
            if (gPow.signum() == 0) return g
            val next = g.multiply(nMinus1, mc).add(x.divide(gPow, mc), mc).divide(nBd, mc)
            if (next.compareTo(g) == 0) return next
            g = next
        }
        return g
    }

    // ---------- Polynomial helpers (descending degree order) ----------

    fun trimPolyDesc(coeffsDesc: List<Rational>): List<Rational> {
        val trimmed = coeffsDesc.dropWhile { it.isZero }
        return trimmed.ifEmpty { listOf(Rational.ZERO) }
    }

    fun addPolyDesc(p: List<Rational>, q: List<Rational>): List<Rational> {
        val maxLen = maxOf(p.size, q.size)
        val out = MutableList(maxLen) { Rational.ZERO }
        val pOff = maxLen - p.size
        val qOff = maxLen - q.size
        for (i in p.indices) out[pOff + i] += p[i]
        for (i in q.indices) out[qOff + i] += q[i]
        return trimPolyDesc(out)
    }

    fun subPolyDesc(p: List<Rational>, q: List<Rational>): List<Rational> =
        addPolyDesc(p, q.map { -it })

    fun mulPolyDesc(p: List<Rational>, q: List<Rational>): List<Rational> {
        if ((p.size == 1 && p[0].isZero) || (q.size == 1 && q[0].isZero)) return listOf(Rational.ZERO)
        val out = MutableList(p.size + q.size - 1) { Rational.ZERO }
        for (i in p.indices) {
            for (j in q.indices) {
                out[i + j] += p[i] * q[j]
            }
        }
        return trimPolyDesc(out)
    }

    fun divPolyDesc(pRaw: List<Rational>, qRaw: List<Rational>): Pair<List<Rational>, List<Rational>> {
        val p = trimPolyDesc(pRaw)
        val q = trimPolyDesc(qRaw)
        if (q.size == 1 && q[0].isZero) throw MathDomainException("Division by the zero polynomial is undefined.")
        val pDeg = p.size - 1
        val qDeg = q.size - 1
        if (pDeg < qDeg) return listOf(Rational.ZERO) to p
        val rem = p.toMutableList()
        val quot = MutableList(pDeg - qDeg + 1) { Rational.ZERO }
        for (i in 0..pDeg - qDeg) {
            val lead = rem[i] / q[0]
            quot[i] = lead
            if (!lead.isZero) {
                for (j in q.indices) {
                    rem[i + j] -= lead * q[j]
                }
            }
        }
        return trimPolyDesc(quot) to trimPolyDesc(rem)
    }

    /** Evaluates polynomial (descending order) at `x` via direct power sum (independent of Horner). */
    fun evalPolyDirect(coeffsDesc: List<Rational>, x: Rational, limits: MathLimits): Rational {
        var sum = Rational.ZERO
        val deg = coeffsDesc.size - 1
        for (i in coeffsDesc.indices) {
            val power = deg - i
            val term = coeffsDesc[i] * x.pow(power, limits.maxExponent, limits.maxDigits)
            sum += term
        }
        return sum
    }

    fun evalPolyHorner(coeffsDesc: List<Rational>, x: Rational): Rational {
        var acc = coeffsDesc.first()
        for (i in 1 until coeffsDesc.size) {
            acc = acc * x + coeffsDesc[i]
        }
        return acc
    }

    fun formatPolyDesc(coeffsDesc: List<Rational>, variable: Char): String {
        val c = trimPolyDesc(coeffsDesc)
        val deg = c.size - 1
        val parts = mutableListOf<String>()
        for (i in c.indices) {
            val coeff = c[i]
            val p = deg - i
            if (coeff.isZero) continue
            val absC = coeff.abs()
            val term = when {
                p == 0 -> absC.toPlainString()
                p == 1 -> if (absC.isOne) "$variable" else "${absC.toPlainString()}$variable"
                else -> if (absC.isOne) "$variable^$p" else "${absC.toPlainString()}$variable^$p"
            }
            if (parts.isEmpty()) {
                parts += if (coeff.signum < 0) "-$term" else term
            } else {
                parts += if (coeff.signum < 0) "- $term" else "+ $term"
            }
        }
        return if (parts.isEmpty()) "0" else parts.joinToString(" ")
    }

    // ---------- Unit definitions ----------

    data class UnitDef(
        val canonical: String,
        val dimension: UnitDimension,
        val toBaseFactor: Rational,
    )

    val UNITS: Map<String, UnitDef> = buildMap {
        fun add(dim: UnitDimension, canonical: String, factor: Rational, vararg aliases: String) {
            val def = UnitDef(canonical, dim, factor)
            put(canonical.lowercase(), def)
            for (a in aliases) put(a.lowercase(), def)
        }
        // Length (base: m)
        add(UnitDimension.LENGTH, "mm", Rational.of(1, 1000), "millimeter", "millimeters", "millimetre", "millimetres")
        add(UnitDimension.LENGTH, "cm", Rational.of(1, 100), "centimeter", "centimeters", "centimetre", "centimetres")
        add(UnitDimension.LENGTH, "m", Rational.ONE, "meter", "meters", "metre", "metres")
        add(UnitDimension.LENGTH, "km", Rational.of(1000), "kilometer", "kilometers", "kilometre", "kilometres")
        // Mass (base: g)
        add(UnitDimension.MASS, "mg", Rational.of(1, 1000), "milligram", "milligrams")
        add(UnitDimension.MASS, "g", Rational.ONE, "gram", "grams")
        add(UnitDimension.MASS, "kg", Rational.of(1000), "kilogram", "kilograms")
        // Volume (base: ml)
        add(UnitDimension.VOLUME, "ml", Rational.ONE, "milliliter", "milliliters", "millilitre", "millilitres")
        add(UnitDimension.VOLUME, "l", Rational.of(1000), "liter", "liters", "litre", "litres")
        // Time (base: s)
        add(UnitDimension.TIME, "s", Rational.ONE, "sec", "secs", "second", "seconds")
        add(UnitDimension.TIME, "min", Rational.of(60), "mins", "minute", "minutes")
        add(UnitDimension.TIME, "h", Rational.of(3600), "hr", "hrs", "hour", "hours")
        add(UnitDimension.TIME, "d", Rational.of(86400), "day", "days")
        // Temperature
        add(UnitDimension.TEMP, "°C", Rational.ONE, "c", "°c", "celsius", "centigrade")
        add(UnitDimension.TEMP, "°F", Rational.ONE, "f", "°f", "fahrenheit")
        add(UnitDimension.TEMP, "K", Rational.ONE, "k", "kelvin")
    }

    fun convertTemperatureRational(v: Rational, fromCanonical: String, toCanonical: String): Rational {
        if (fromCanonical == toCanonical) return v
        val celsius = when (fromCanonical) {
            "°C" -> v
            "°F" -> (v - Rational.of(32)) * Rational.of(5, 9)
            "K" -> v - Rational.of(27315, 100)
            else -> v
        }
        return when (toCanonical) {
            "°C" -> celsius
            "°F" -> celsius * Rational.of(9, 5) + Rational.of(32)
            "K" -> celsius + Rational.of(27315, 100)
            else -> celsius
        }
    }

    /** Returns true if a reduced rational has a terminating base-10 decimal expansion. */
    fun hasTerminatingDecimal(r: Rational): Boolean {
        var d = r.den
        val two = TWO
        val five = BigInteger.valueOf(5)
        while (d.mod(two) == BigInteger.ZERO) d = d.divide(two)
        while (d.mod(five) == BigInteger.ZERO) d = d.divide(five)
        return d == BigInteger.ONE
    }

    fun rationalToBigDecimal(r: Rational, mc: MathContext = MC_HIGH): BigDecimal =
        BigDecimal(r.num).divide(BigDecimal(r.den), mc)

    fun formatDecimal(x: BigDecimal, decimalPlaces: Int): String {
        val rounded = x.setScale(decimalPlaces, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }
}
