package jp.vwe.editor

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * The calculator's engine (spec item 140): an infix
 * expression evaluator and an RPN stack machine,
 * both free of Android so they can be mirrored in
 * tests (tests/calculator_test.py).
 *
 * Infix grammar: + - * / with the usual precedence,
 * ^ (right-associative), parentheses, postfix %
 * (a plain divide-by-100), prefix √, the functions
 * sin cos tan ln log (parenthesised), the constants
 * π and e, and implicit multiplication (2π, 3(1+2)).
 * Trig takes degrees unless deg is false.
 */
object Calc {

    class Error : Exception()

    /** Display form of a value: integers plainly,
     *  everything else at 12 significant digits with
     *  trailing zeros stripped. */
    fun format(v: Double): String {
        if (v.isNaN() || v.isInfinite()) throw Error()
        if (v == Math.floor(v) && Math.abs(v) < 1e16) {
            return v.toLong().toString()
        }
        var s = String.format(java.util.Locale.US, "%.12g", v)
        if (s.contains('.')) {
            val exp = s.indexOf('e')
            val mant = if (exp >= 0) s.substring(0, exp) else s
            val tail = if (exp >= 0) s.substring(exp) else ""
            s = mant.trimEnd('0').trimEnd('.') + tail
        }
        return s
    }

    fun applyUnary(op: String, x: Double, deg: Boolean): Double {
        val r = when (op) {
            "neg" -> -x
            "pct" -> x / 100.0
            "sqrt" -> {
                if (x < 0) throw Error()
                sqrt(x)
            }
            "sq" -> x * x
            "inv" -> {
                if (x == 0.0) throw Error()
                1.0 / x
            }
            "sin" -> sin(if (deg) Math.toRadians(x) else x)
            "cos" -> cos(if (deg) Math.toRadians(x) else x)
            "tan" -> tan(if (deg) Math.toRadians(x) else x)
            "ln" -> {
                if (x <= 0) throw Error()
                ln(x)
            }
            "log" -> {
                if (x <= 0) throw Error()
                log10(x)
            }
            "asin" -> {
                if (x < -1 || x > 1) throw Error()
                val a = asin(x)
                if (deg) Math.toDegrees(a) else a
            }
            "acos" -> {
                if (x < -1 || x > 1) throw Error()
                val a = acos(x)
                if (deg) Math.toDegrees(a) else a
            }
            "atan" -> {
                val a = atan(x)
                if (deg) Math.toDegrees(a) else a
            }
            // Hyperbolics take no degree conversion:
            // their argument is not an angle.
            "sinh" -> sinh(x)
            "cosh" -> cosh(x)
            "tanh" -> tanh(x)
            "abs" -> abs(x)
            "exp10" -> 10.0.pow(x)
            "expe" -> exp(x)
            "cbrt" -> Math.cbrt(x)
            "cube" -> x * x * x
            "fact" -> {
                if (x < 0 || x > 170 || x != Math.floor(x)) throw Error()
                var f = 1.0
                var i = 2.0
                while (i <= x) {
                    f *= i
                    i += 1.0
                }
                f
            }
            else -> throw Error()
        }
        if (r.isNaN() || r.isInfinite()) throw Error()
        return r
    }

    fun applyBinary(op: String, a: Double, b: Double): Double {
        val r = when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> {
                if (b == 0.0) throw Error()
                a / b
            }
            "^" -> a.pow(b)
            "root" -> {
                // The b-th root of a (the x-root-of-y key).
                if (b == 0.0) throw Error()
                if (a < 0) {
                    if (b == Math.floor(b) && Math.abs(b % 2.0) == 1.0) {
                        -((-a).pow(1.0 / b))
                    } else {
                        throw Error()
                    }
                } else {
                    a.pow(1.0 / b)
                }
            }
            else -> throw Error()
        }
        if (r.isNaN() || r.isInfinite()) throw Error()
        return r
    }

    // ---- infix ----

    private sealed class Tok {
        class Num(val v: Double) : Tok()
        class Sym(val c: Char) : Tok()
        class Func(val name: String) : Tok()
        object Ans : Tok()
    }

    private fun lex(expr: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            when {
                c.isDigit() || c == '.' -> {
                    var j = i
                    var dots = 0
                    while (j < expr.length &&
                        (expr[j].isDigit() || expr[j] == '.')
                    ) {
                        if (expr[j] == '.') dots++
                        j++
                    }
                    // An exponent belongs to the number:
                    // format() emits forms like 1e+16, and a
                    // result reused in the next expression
                    // used to lex as 1 × e (Euler) + 16 —
                    // the value silently changed (audit
                    // 2026-11-28). A bare "e" with no digits
                    // after it stays Euler's constant.
                    if (j < expr.length && (expr[j] == 'e' || expr[j] == 'E')) {
                        var k = j + 1
                        if (k < expr.length && (expr[k] == '+' || expr[k] == '-')) k++
                        if (k < expr.length && expr[k].isDigit()) {
                            while (k < expr.length && expr[k].isDigit()) k++
                            j = k
                        }
                    }
                    val text = expr.substring(i, j)
                    if (dots > 1 || text == ".") throw Error()
                    out.add(Tok.Num(text.toDoubleOrNull() ?: throw Error()))
                    i = j
                }
                c in "+-*/^%(),!" -> {
                    out.add(Tok.Sym(c))
                    i++
                }
                c == '√' -> {
                    out.add(Tok.Func("sqrt"))
                    i++
                }
                c == 'π' -> {
                    out.add(Tok.Num(Math.PI))
                    i++
                }
                c.isLetter() -> {
                    var j = i
                    while (j < expr.length && expr[j].isLetter()) j++
                    val name = expr.substring(i, j)
                    when (name) {
                        "e" -> out.add(Tok.Num(Math.E))
                        "Ans" -> out.add(Tok.Ans)
                        "sin", "cos", "tan", "ln", "log", "sqrt",
                        "asin", "acos", "atan", "cbrt", "root",
                        "sinh", "cosh", "tanh", "abs" ->
                            out.add(Tok.Func(name))
                        else -> throw Error()
                    }
                    i = j
                }
                c == ' ' -> i++
                else -> throw Error()
            }
        }
        return out
    }

    fun evalInfix(expr: String, deg: Boolean, ans: Double = 0.0): Double {
        val toks = lex(expr)
        if (toks.isEmpty()) throw Error()
        return InfixParser(toks, deg, ans).parse()
    }

    /** Recursive descent over the token list. A
     *  class, not local functions: the grammar is
     *  mutually recursive (a primary holds a whole
     *  expression in parentheses), and Kotlin local
     *  functions cannot call each other forward. */
    private class InfixParser(
        private val toks: List<Tok>,
        private val deg: Boolean,
        private val ans: Double
    ) {
        private var pos = 0

        fun parse(): Double {
            val v = parseExpr()
            if (pos != toks.size) throw Error()
            if (v.isNaN() || v.isInfinite()) throw Error()
            return v
        }

        private fun peek(): Tok? = toks.getOrNull(pos)

        private fun next(): Tok =
            toks.getOrNull(pos++) ?: throw Error()

        private fun parseExpr(): Double {
            var v = parseTerm()
            while (true) {
                val t = peek() as? Tok.Sym ?: break
                if (t.c != '+' && t.c != '-') break
                next()
                val r = parseTerm()
                v = Calc.applyBinary(if (t.c == '+') "+" else "-", v, r)
            }
            return v
        }

        private fun startsPrimary(t: Tok?): Boolean = when (t) {
            is Tok.Num, is Tok.Func, is Tok.Ans -> true
            is Tok.Sym -> t.c == '('
            null -> false
        }

        private fun parseTerm(): Double {
            var v = parsePower()
            while (true) {
                val t = peek()
                if (t is Tok.Sym && (t.c == '*' || t.c == '/')) {
                    next()
                    val r = parsePower()
                    v = Calc.applyBinary(if (t.c == '*') "*" else "/", v, r)
                } else if (startsPrimary(t)) {
                    // Implicit multiplication: 2π, 3(1+2).
                    val r = parsePower()
                    v = Calc.applyBinary("*", v, r)
                } else {
                    break
                }
            }
            return v
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            val t = peek() as? Tok.Sym
            if (t != null && t.c == '^') {
                next()
                val exp = parsePower()
                return Calc.applyBinary("^", base, exp)
            }
            return base
        }

        private fun parseUnary(): Double {
            val t = peek() as? Tok.Sym
            if (t != null && t.c == '-') {
                next()
                return -parseUnary()
            }
            if (t != null && t.c == '+') {
                next()
                return parseUnary()
            }
            return parsePostfix()
        }

        private fun parsePostfix(): Double {
            var v = parsePrimary()
            while (true) {
                val t = peek() as? Tok.Sym ?: break
                if (t.c != '%' && t.c != '!') break
                next()
                v = Calc.applyUnary(if (t.c == '%') "pct" else "fact", v, deg)
            }
            return v
        }

        private fun parsePrimary(): Double {
            return when (val t = next()) {
                is Tok.Num -> t.v
                is Tok.Ans -> ans
                is Tok.Func -> {
                    if (t.name == "root") {
                        // root(a, b): the b-th root of a.
                        val open = next() as? Tok.Sym ?: throw Error()
                        if (open.c != '(') throw Error()
                        val a = parseExpr()
                        val comma = next() as? Tok.Sym ?: throw Error()
                        if (comma.c != ',') throw Error()
                        val b = parseExpr()
                        val close = next() as? Tok.Sym ?: throw Error()
                        if (close.c != ')') throw Error()
                        Calc.applyBinary("root", a, b)
                    } else if (t.name == "sqrt") {
                        // √ binds to the primary after
                        // it, with or without parens.
                        Calc.applyUnary("sqrt", parsePrimary(), deg)
                    } else {
                        val open = next() as? Tok.Sym ?: throw Error()
                        if (open.c != '(') throw Error()
                        val v = parseExpr()
                        val close = next() as? Tok.Sym ?: throw Error()
                        if (close.c != ')') throw Error()
                        Calc.applyUnary(t.name, v, deg)
                    }
                }
                is Tok.Sym -> {
                    if (t.c != '(') throw Error()
                    val v = parseExpr()
                    val close = next() as? Tok.Sym ?: throw Error()
                    if (close.c != ')') throw Error()
                    v
                }
            }
        }
    }


    // ---- RPN ----

    /**
     * An RPN stack machine, modelled on PoMaS — the
     * author's own calculator firmware (jpeqtx/PoMaS),
     * whose stack and registers are Doubles and whose
     * formatting is for the display only. The stack
     * list holds Y, Z, T... below X (last element is
     * Y); the entry text exists only while the user is
     * typing. ENTER copies X onto the stack; a binary
     * key takes Y and X and leaves the result in X; a
     * unary key rewrites X. After an operation the
     * entry is complete: the next digit starts a new
     * number, and ENTER or a binary key uses the value
     * as it stands.
     *
     * Until item 161 the X register WAS the entry
     * text: every operation stored format(result) —
     * 12 significant digits — back into the entry, and
     * the next operation re-parsed the truncated text,
     * so 1 ENTER 3 ÷ 3 × gave 0.999999999999 while the
     * infix side, which keeps Doubles throughout one
     * expression, gave exactly 1 (YNGMT 2026-11-29).
     */
    class Rpn {
        val stack = mutableListOf<Double>()
        var x: Double = 0.0
        var entry: String = "0"
        var entering: Boolean = false
        /** The X an operation consumed (LASTx), as on
         *  hardware RPN calculators. */
        var lastX: Double = 0.0

        fun xValue(): Double {
            if (!entering) return x
            entry.toDoubleOrNull()?.let { return it }
            // Mid-EXP entry ("1.5e" with the exponent
            // still to come) the text does not parse;
            // the value is the mantissa so far.
            val cut = entry.indexOf('e').let {
                if (it < 0) entry.indexOf('E') else it
            }
            if (cut > 0) return entry.substring(0, cut).toDoubleOrNull() ?: 0.0
            return 0.0
        }

        /** What the X line shows: the typed text while
         *  typing, the formatted value otherwise. */
        fun displayX(): String = if (entering) entry else format(x)

        fun typeChar(c: Char) {
            if (!entering) {
                entry = ""
                entering = true
            }
            if (c == '.') {
                if (entry.contains('e') || entry.contains('E')) return
                if (entry.contains('.')) return
                if (entry.isEmpty()) entry = "0"
            }
            entry += c
        }

        fun backspace() {
            if (!entering) return
            entry = entry.dropLast(1)
            if (entry.isEmpty() || entry == "-") {
                entry = "0"
                x = 0.0
                entering = false
            }
        }

        fun enter() {
            val v = xValue()
            stack.add(v)
            x = v
            entering = false
        }

        fun binary(op: String) {
            if (stack.isEmpty()) throw Error()
            lastX = xValue()
            val y = stack.removeAt(stack.size - 1)
            x = applyBinary(op, y, lastX)
            entering = false
        }

        fun unary(op: String, deg: Boolean) {
            lastX = xValue()
            x = applyUnary(op, lastX, deg)
            entering = false
        }

        /** The EXP key: what follows is the exponent of
         *  ten. From rest it starts a fresh "1e" entry. */
        fun typeExp() {
            if (!entering) {
                entry = "1"
                entering = true
            }
            if (!entry.contains('e') && !entry.contains('E')) entry += "e"
        }

        /** LASTx: bring back the X the last operation
         *  consumed (lifting the current entry first,
         *  like a constant). */
        fun recallLast() {
            if (entering) enter()
            x = lastX
            entering = false
        }

        fun constant(v: Double) {
            if (entering) enter()
            x = v
            entering = false
        }

        fun swap() {
            if (stack.isEmpty()) throw Error()
            val y = stack.removeAt(stack.size - 1)
            stack.add(xValue())
            x = y
            entering = false
        }

        fun drop() {
            x = if (stack.isNotEmpty()) {
                stack.removeAt(stack.size - 1)
            } else {
                0.0
            }
            entering = false
        }

        fun clearAll() {
            stack.clear()
            x = 0.0
            entry = "0"
            entering = false
            lastX = 0.0
        }
    }
}
