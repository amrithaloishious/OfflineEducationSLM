package com.education.offlineslm.math

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Configurable safety and display limits for the deterministic [MathEngine].
 */
data class MathLimits(
    val maxExpressionLength: Int = 200,
    val maxExponent: Int = 100,
    val maxDigits: Int = 500,
    val maxSteps: Int = 200,
    val timeoutMs: Long = 2_000L,
    val decimalPlaces: Int = 4,
    val approxTolerance: Double = 1e-6,
    val maxTableRows: Int = 50,
    val maxPrimeFactorTrial: Long = 100_000L,
)

/**
 * Strict expression AST produced by [MathParser].
 */
sealed interface Expr {
    data class Num(val value: Rational) : Expr
    data class Var(val name: Char) : Expr
    data class UnaryMinus(val operand: Expr) : Expr
    data class Add(val left: Expr, val right: Expr) : Expr
    data class Sub(val left: Expr, val right: Expr) : Expr
    data class Mul(val left: Expr, val right: Expr) : Expr
    data class Div(val left: Expr, val right: Expr) : Expr
    data class Pow(val base: Expr, val exponent: Expr) : Expr
    data class Sqrt(val operand: Expr) : Expr
}

enum class PercentageKind {
    OF,
    INCREASE_BY,
    DECREASE_BY,
    STANDALONE,
    WHAT_PERCENT,
    PERCENT_CHANGE,
}

enum class PolyOperation {
    FACTORISE,
    ZEROES,
    ROOTS,
}

enum class PolyBinaryOp { ADD, SUB, MUL, DIV }

enum class PowerRootMode { POWER, SQRT, CBRT, NTH_ROOT }

enum class ApTaskKind {
    VALIDATE,
    COMMON_DIFF,
    NTH_TERM,
    FIRST_N_TERMS,
    TERM_POSITION,
    MISSING_TERMS,
    SUM,
    TERM_COUNT,
}

enum class GeometryShape {
    CIRCLE, RECTANGLE, SQUARE, TRIANGLE, CUBE, CUBOID, CYLINDER, SPHERE, CONE,
}

enum class GeometryMetric {
    AREA, PERIMETER, CIRCUMFERENCE, SURFACE_AREA, VOLUME,
}

enum class UnitDimension {
    LENGTH, MASS, VOLUME, TIME, TEMP,
}

/**
 * Typed math task produced by [MathParser] and consumed by [MathSolver].
 */
sealed interface Task {
    val taskType: String
    val original: String
    val normalized: String

    data class Arithmetic(
        val expr: Expr,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "ARITHMETIC"
    }

    data class Percentage(
        val kind: PercentageKind,
        val percent: Rational,
        val base: Rational? = null,
        val secondary: Rational? = null,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "PERCENTAGE"
    }

    data class LinearEquation(
        val variable: Char,
        val left: Expr,
        val right: Expr,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "LINEAR_EQUATION"
    }

    data class LinearSystem(
        val var1: Char,
        val var2: Char,
        val eq1Left: Expr,
        val eq1Right: Expr,
        val eq2Left: Expr,
        val eq2Right: Expr,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "LINEAR_SYSTEM"
    }

    data class PolynomialTask(
        val operation: PolyOperation,
        val variable: Char,
        /** Coefficients in descending degree order: [a, b, c] for ax² + bx + c. */
        val coeffsDesc: List<Rational>,
        val expr: Expr,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = when {
            coeffsDesc.size == 3 -> "POLYNOMIAL_QUADRATIC_${operation.name}"
            coeffsDesc.size == 4 -> "POLYNOMIAL_CUBIC_${operation.name}"
            else -> "POLYNOMIAL_${operation.name}"
        }
    }

    // ---- Phase 2b Tier A (exact) ----

    data class PowerRoot(
        val mode: PowerRootMode,
        val value: Rational,
        /** Exponent for POWER, root index n (positive integer) for NTH_ROOT/SQRT/CBRT. */
        val param: Rational,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POWER_ROOT_${mode.name}"
    }

    data class PrimeFactorize(
        val n: BigInteger,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "PRIME_FACTORIZE"
    }

    data class PrimeCheck(
        val n: BigInteger,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "PRIME_CHECK"
    }

    data class GcdHcf(
        val numbers: List<BigInteger>,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "GCD_HCF"
    }

    data class Lcm(
        val numbers: List<BigInteger>,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "LCM"
    }

    data class GcdAndLcm(
        val numbers: List<BigInteger>,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "GCD_AND_LCM"
    }

    data class LcmFromGcd(
        val a: BigInteger,
        val b: BigInteger,
        val givenGcd: BigInteger,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "LCM_FROM_GCD"
    }

    data class EuclideanDivision(
        val a: BigInteger,
        val b: BigInteger,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "EUCLIDEAN_DIVISION"
    }

    data class DivisibilityCheck(
        val a: BigInteger,
        val b: BigInteger,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "DIVISIBILITY_CHECK"
    }

    data class PolynomialEval(
        val variable: Char,
        val coeffsDesc: List<Rational>,
        val x: Rational,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POLYNOMIAL_EVAL"
    }

    data class PolynomialBinary(
        val variable: Char,
        val pCoeffsDesc: List<Rational>,
        val qCoeffsDesc: List<Rational>,
        val op: PolyBinaryOp,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POLYNOMIAL_${op.name}"
    }

    data class PolynomialSimplify(
        val variable: Char,
        val expr: Expr,
        val coeffsDesc: List<Rational>,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POLYNOMIAL_SIMPLIFY"
    }

    data class PolynomialVieta(
        val variable: Char,
        val coeffsDesc: List<Rational>,
        val askSumOfSquares: Boolean = false,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = if (askSumOfSquares) "POLYNOMIAL_VIETA_SUM_SQ" else "POLYNOMIAL_VIETA"
    }

    data class PolynomialConstructFromRoots(
        val variable: Char,
        val roots: List<Rational>,
        val leadingScale: Rational = Rational.ONE,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POLYNOMIAL_FROM_ROOTS"
    }

    data class PolynomialConstructFromSumProduct(
        val variable: Char,
        val sum: Rational,
        val product: Rational,
        val leadingScale: Rational = Rational.ONE,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "POLYNOMIAL_FROM_SUM_PRODUCT"
    }

    data class ArithmeticProgression(
        val kind: ApTaskKind,
        val sequence: List<Rational> = emptyList(),
        val a: Rational? = null,
        val d: Rational? = null,
        val n: Int? = null,
        val last: Rational? = null,
        val targetValue: Rational? = null,
        val missingCount: Int? = null,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "AP_${kind.name}"
    }

    data class MultiplicationTable(
        val base: Rational,
        val upto: Int = 10,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "MULTIPLICATION_TABLE"
    }

    // ---- Phase 2b Tier B (approximate where decimal/π/non-terminating) ----

    data class SimpleInterest(
        val principal: Rational,
        val rate: Rational,
        val time: Rational,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "SIMPLE_INTEREST"
    }

    data class CompoundGrowth(
        val principal: Rational,
        val rate: Rational,
        val time: Rational,
        val compoundingPerYear: Int = 1,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "COMPOUND_GROWTH"
    }

    data class Geometry(
        val shape: GeometryShape,
        val metric: GeometryMetric,
        val dims: Map<String, Rational>,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "GEOMETRY_${shape.name}_${metric.name}"
    }

    data class UnitConversion(
        val value: Rational,
        val fromUnit: String,
        val toUnit: String,
        val dimension: UnitDimension,
        override val normalized: String,
        override val original: String,
    ) : Task {
        override val taskType: String = "UNIT_CONVERSION_${dimension.name}"
    }
}

enum class UnsupportedReason {
    EMPTY,
    TOO_LONG,
    UNPARSABLE,
    AMBIGUOUS,
    UNSUPPORTED_TYPE,
    DIVISION_BY_ZERO,
    LIMIT_EXCEEDED,
    TIMEOUT,
    VERIFICATION_FAILED,
    NO_UNIQUE_SOLUTION,
}

sealed interface MathParseResult {
    data class Parsed(val task: Task) : MathParseResult
    data class Unsupported(
        val reason: UnsupportedReason,
        val message: String,
    ) : MathParseResult
}

data class MathStep(
    val description: String,
    val expression: String? = null,
)

data class VerificationResult(
    val method: String,
    val passed: Boolean,
    val detail: String,
)

data class LinearFactor(
    val variable: Char,
    val a: Rational,
    val b: Rational,
) {
    /** Represents `(a*v + b)`. */
    fun format(): String {
        val aStr = when {
            a.isOne -> "$variable"
            a == Rational.MINUS_ONE -> "-$variable"
            else -> "${a.toPlainString()}$variable"
        }
        return when {
            b.isZero -> "($aStr)"
            b.signum > 0 -> "($aStr + ${b.toPlainString()})"
            else -> "($aStr - ${b.abs().toPlainString()})"
        }
    }
}

sealed interface SolvedValue {
    data class ExactRational(val value: Rational, val suffix: String = "") : SolvedValue
    data class LinearSolution(val variable: Char, val value: Rational) : SolvedValue
    data class SystemSolution(
        val var1: Char,
        val val1: Rational,
        val var2: Char,
        val val2: Rational,
    ) : SolvedValue
    data class QuadraticRoots(
        val variable: Char,
        val discriminant: Rational,
        val root1: ExactSurd,
        val root2: ExactSurd,
    ) : SolvedValue
    data class CubicRoots(
        val variable: Char,
        val roots: List<ExactSurd>,
    ) : SolvedValue
    data class FactoredPolynomial(
        val variable: Char,
        val leadingScale: Rational,
        val factors: List<LinearFactor>,
        val originalCoeffsDesc: List<Rational>,
    ) : SolvedValue
    data class NoRealRoots(
        val variable: Char,
        val discriminant: Rational,
    ) : SolvedValue

    // ---- Phase 2b additions ----

    data class BigIntValue(val value: BigInteger) : SolvedValue
    data class GcdAndLcmValue(val gcd: BigInteger, val lcm: BigInteger) : SolvedValue
    data class PrimeFactorization(val n: BigInteger, val factors: Map<BigInteger, Int>) : SolvedValue
    data class BooleanFact(
        val result: Boolean,
        val statement: String,
        val witness: BigInteger? = null,
    ) : SolvedValue
    data class DivisionResult(
        val a: BigInteger,
        val b: BigInteger,
        val quotient: BigInteger,
        val remainder: BigInteger,
    ) : SolvedValue
    data class PolynomialValue(
        val variable: Char,
        val coeffsDesc: List<Rational>,
    ) : SolvedValue
    data class PolynomialDivision(
        val variable: Char,
        val quotientDesc: List<Rational>,
        val remainderDesc: List<Rational>,
    ) : SolvedValue
    data class VietaRelations(
        val variable: Char,
        val degree: Int,
        val sum: Rational,
        val product: Rational,
        val pairwiseSum: Rational? = null,
        val sumOfSquares: Rational? = null,
    ) : SolvedValue
    data class RationalList(
        val values: List<Rational>,
        val label: String? = null,
    ) : SolvedValue
    data class ApTermNotFound(
        val targetValue: Rational,
        val computedN: Rational,
    ) : SolvedValue
    data class MultiplicationTableValue(
        val base: Rational,
        val upto: Int,
        val entries: List<Pair<Int, Rational>>,
    ) : SolvedValue
    data class ApproxDecimal(
        val value: BigDecimal,
        val unit: String? = null,
        val label: String? = null,
        val isExact: Boolean = false,
        val exactSurd: ExactSurd? = null,
    ) : SolvedValue
    data class FinanceValue(
        val isCompound: Boolean,
        val principal: BigDecimal,
        val interest: BigDecimal,
        val amount: BigDecimal,
        val isApproximate: Boolean = true,
    ) : SolvedValue
    data class UnitConversionValue(
        val value: BigDecimal,
        val unit: String,
        val exactRational: Rational? = null,
        val isApproximate: Boolean = false,
    ) : SolvedValue
}

sealed interface MathEngineResult {
    val engineMs: Double

    data class Solved(
        val task: Task,
        val value: SolvedValue,
        val answerText: String,
        val steps: List<MathStep>,
        val verification: VerificationResult,
        val verbalizedBody: String,
        val verbalizedSteps: List<String>,
        val isApproximate: Boolean = false,
        override val engineMs: Double = 0.0,
    ) : MathEngineResult

    data class Unsupported(
        val reason: UnsupportedReason,
        val friendlyMessage: String,
        val taskType: String? = null,
        val verification: VerificationResult? = null,
        override val engineMs: Double = 0.0,
    ) : MathEngineResult
}

