package calc

import text.ExpressionText
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Recursive-descent parser over BigDecimal. No eval, no scripting, no dependencies.
 *
 * Grammar (lowest to highest precedence):
 *   expr    := term (('+' | '-') term)*
 *   term    := unary (('*' | '/') unary | '(' ... | function ...)*    // last two = implicit multiplication
 *   unary   := ('-' | '+') unary | power
 *   power   := postfix ('^' unary)?                                    // right-associative
 *   postfix := primary ('%')* ('of' power)?                            // 15% of 240
 *   primary := number | '(' expr ')' | ('sqrt' | 'cbrt') (primary)
 */
class ParserCalculator(private val maxLength: Int = 200) : Calculator {

    override fun evaluate(expression: String): CalcResult {
        val expr = ExpressionText.normalize(expression).lowercase()
        if (expr.isEmpty()) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Empty expression")
        if (expr.length > maxLength) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Expression is too long")
        UnitConverter.tryConvert(expr)?.let { return it }
        return try {
            val value = Parser(tokenize(expr)).parseAll()
            CalcResult.Success(expr, format(value))
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Syntax error")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Cannot calculate this")
        } catch (e: ArithmeticException) {
            CalcResult.Failure(CalcErrorKind.MATH, "Cannot calculate this")
        }
    }
}

private class CalcSyntax(message: String) : Exception(message)
private class CalcMath(message: String) : Exception(message)

// ---------- tokens ----------
private sealed interface Tok
private data class Num(val v: BigDecimal) : Tok
private data class Op(val c: Char) : Tok
private object LP : Tok
private object RP : Tok
private data class Fn(val name: String) : Tok
private object OfTok : Tok

private fun describe(t: Tok): String = when (t) {
    is Num -> t.v.toPlainString()
    is Op -> t.c.toString()
    LP -> "("
    RP -> ")"
    is Fn -> t.name
    OfTok -> "of"
}

private fun tokenize(s: String): List<Tok> {
    val out = ArrayList<Tok>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == ' ' -> i++
            c in '0'..'9' || c == '.' -> {
                val start = i
                var dots = 0
                while (i < s.length && (s[i] in '0'..'9' || s[i] == '.')) {
                    if (s[i] == '.') dots++
                    i++
                }
                val text = s.substring(start, i)
                if (dots > 1 || text == ".") throw CalcSyntax("Invalid number '$text'")
                out.add(Num(BigDecimal(text)))
            }
            c in 'a'..'z' -> {
                val start = i
                while (i < s.length && s[i] in 'a'..'z') i++
                when (val name = s.substring(start, i)) {
                    "sqrt", "cbrt" -> out.add(Fn(name))
                    "of" -> out.add(OfTok)
                    else -> throw CalcSyntax("Unknown word '$name'")
                }
            }
            c == '(' -> { out.add(LP); i++ }
            c == ')' -> { out.add(RP); i++ }
            c == '*' && i + 1 < s.length && s[i + 1] == '*' -> { out.add(Op('^')); i += 2 }
            c in "+-*/^%" -> { out.add(Op(c)); i++ }
            else -> throw CalcSyntax("Unexpected character '$c'")
        }
    }
    return out
}

// ---------- numbers ----------
private val MC = MathContext(20, RoundingMode.HALF_UP)
private val MC34 = MathContext(34, RoundingMode.HALF_UP)

/** Reject absurdly large results; round only when the number has grown past what exact output needs. */
private fun fin(x: BigDecimal): BigDecimal {
    if (x.signum() != 0 && x.precision() - x.scale() > 300) throw CalcMath("The number is too large to show")
    return if (x.precision() > 220) x.round(MC34) else x
}

private fun format(x: BigDecimal): String {
    var r = x
    if (r.scale() > 10) r = r.setScale(10, RoundingMode.HALF_UP)
    r = r.stripTrailingZeros()
    return if (r.signum() == 0) "0" else r.toPlainString()
}

private fun power(base: BigDecimal, exp: BigDecimal): BigDecimal {
    val isInteger = exp.signum() == 0 || exp.stripTrailingZeros().scale() <= 0
    if (isInteger) {
        val n = exp.toBigInteger()
        if (n.abs() > BigInteger.valueOf(1000)) throw CalcMath("The exponent is too large")
        val k = n.toInt()
        if (k < 0 && base.signum() == 0) throw CalcMath("Zero cannot be raised to a negative power")
        val m = Math.abs(k)
        val pw = if (base.precision().toLong() * m <= 200) base.pow(m) else base.pow(m, MC34)
        return fin(if (k >= 0) pw else BigDecimal.ONE.divide(pw, MC))
    }
    if (base.signum() < 0) throw CalcMath("A negative number cannot be raised to a fractional power")
    val r = Math.pow(base.toDouble(), exp.toDouble())
    if (r.isNaN() || r.isInfinite()) throw CalcMath("The number is too large to show")
    return fin(BigDecimal.valueOf(r))
}

private fun sqrt(x: BigDecimal): BigDecimal {
    if (x.signum() == 0) return BigDecimal.ZERO
    var g = BigDecimal(Math.sqrt(x.toDouble())).let { if (it.signum() == 0) BigDecimal.ONE else it }
    val two = BigDecimal(2)
    repeat(100) {
        val next = g.add(x.divide(g, MC34)).divide(two, MC34)
        if (next.compareTo(g) == 0) return next.round(MC)
        g = next
    }
    return g.round(MC)
}

private fun cbrt(x: BigDecimal): BigDecimal {
    if (x.signum() == 0) return BigDecimal.ZERO
    var g = BigDecimal(Math.cbrt(x.toDouble())).let { if (it.signum() == 0) BigDecimal.ONE else it }
    val two = BigDecimal(2)
    val three = BigDecimal(3)
    repeat(100) {
        val next = g.multiply(two).add(x.divide(g.multiply(g), MC34)).divide(three, MC34)
        if (next.compareTo(g) == 0) return next.round(MC)
        g = next
    }
    return g.round(MC)
}

private fun applyFn(name: String, x: BigDecimal): BigDecimal = when (name) {
    "sqrt" -> {
        if (x.signum() < 0) throw CalcMath("The square root of a negative number is not a real number")
        fin(sqrt(x))
    }
    "cbrt" -> {
        val r = cbrt(x.abs())
        fin(if (x.signum() < 0) r.negate() else r)
    }
    else -> throw CalcSyntax("Unknown function '$name'")
}

// ---------- parser ----------
private class Parser(private val t: List<Tok>) {
    private var p = 0

    private fun peek(): Tok? = t.getOrNull(p)
    private fun isOp(c: Char): Boolean {
        val x = peek()
        return x is Op && x.c == c
    }

    fun parseAll(): BigDecimal {
        val v = parseExpr()
        if (p < t.size) throw CalcSyntax("Unexpected '${describe(t[p])}'")
        return v
    }

    private fun parseExpr(): BigDecimal {
        var v = parseTerm()
        while (true) {
            if (isOp('+')) { p++; v = fin(v.add(parseTerm())) }
            else if (isOp('-')) { p++; v = fin(v.subtract(parseTerm())) }
            else return v
        }
    }

    private fun parseTerm(): BigDecimal {
        var v = parseUnary()
        while (true) {
            val x = peek()
            v = when {
                x is Op && x.c == '*' -> { p++; fin(v.multiply(parseUnary())) }
                x is Op && x.c == '/' -> {
                    p++
                    val d = parseUnary()
                    if (d.signum() == 0) throw CalcMath("Division by zero is undefined")
                    fin(v.divide(d, MC))
                }
                x === LP || x is Fn -> fin(v.multiply(parseUnary())) // 2(3+4), 2sqrt(9)
                else -> return v
            }
        }
    }

    private fun parseUnary(): BigDecimal = when {
        isOp('-') -> { p++; parseUnary().negate() }
        isOp('+') -> { p++; parseUnary() }
        else -> parsePower()
    }

    private fun parsePower(): BigDecimal {
        val base = parsePostfix()
        if (isOp('^')) {
            p++
            return power(base, parseUnary())
        }
        return base
    }

    private fun parsePostfix(): BigDecimal {
        var v = parsePrimary()
        var percent = false
        while (isOp('%')) { p++; v = v.movePointLeft(2); percent = true }
        if (percent && peek() === OfTok) {
            p++
            v = fin(v.multiply(parsePower()))
        }
        return v
    }

    private fun parseBracketed(): BigDecimal {
        // the opening bracket has already been consumed
        val v = parseExpr()
        if (peek() !== RP) throw CalcSyntax("Missing closing bracket")
        p++
        return v
    }

    private fun parsePrimary(): BigDecimal {
        val x = peek() ?: throw CalcSyntax("The expression ended unexpectedly")
        p++
        return when {
            x is Num -> x.v
            x === LP -> parseBracketed()
            x is Fn -> {
                val arg = if (peek() === LP) { p++; parseBracketed() } else parsePrimary()
                applyFn(x.name, arg)
            }
            x === RP -> throw CalcSyntax("Unexpected closing bracket")
            else -> throw CalcSyntax("Unexpected '${describe(x)}'")
        }
    }
}
