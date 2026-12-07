package jp.vwe.editor

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Formula engine for the card DB's formula fields (Fullfree's
 * Excel-compatible formulas, adapted). This is a line-by-line
 * port of the reference implementation in tests/formula_engine.py,
 * whose battery (65 cases: arithmetic, strings, dates, lazy
 * IF/IFERROR, nested formulas, cycle detection) passes.
 *
 * Syntax: field references are [項目名]; operators + - * / % ^ &
 * and = <> < <= > >=; functions are Excel-named (SUM, IF, ...).
 * Values: numbers, strings, dates (yyyy-MM-dd), booleans, empty,
 * and Excel-style errors (#VALUE!, #DIV/0!, #REF!, #NAME?,
 * #NUM!, #CIRC!).
 */
object Formula {

    enum class Kind { NUM, STR, DATE, BOOL, EMPTY, ERR }

    data class Value(val kind: Kind, val num: Double = 0.0, val str: String = "", val date: LocalDate? = null, val bool: Boolean = false) {
        companion object {
            fun num(x: Double) = Value(Kind.NUM, num = x)
            fun str(s: String) = Value(Kind.STR, str = s)
            fun err(e: String) = Value(Kind.ERR, str = e)
            fun bool(b: Boolean) = Value(Kind.BOOL, bool = b)
            fun date(d: LocalDate) = Value(Kind.DATE, date = d)
            val EMPTY = Value(Kind.EMPTY)
        }
    }

    private val DATE_RE = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""")

    fun parseDate(s: String): LocalDate? {
        val m = DATE_RE.matchEntire(s.trim()) ?: return null
        return try {
            LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        } catch (e: Exception) {
            null
        }
    }

    fun fmtNum(x: Double): String {
        if (x == floor(x) && abs(x) < 1e15) return x.toLong().toString()
        val bd = java.math.BigDecimal.valueOf(x).stripTrailingZeros()
        return bd.toPlainString()
    }

    fun toNumber(v: Value): Value {
        return when (v.kind) {
            Kind.ERR -> v
            Kind.NUM -> v
            Kind.BOOL -> Value.num(if (v.bool) 1.0 else 0.0)
            Kind.EMPTY -> Value.num(0.0)
            Kind.DATE -> Value.num(v.date!!.toEpochDay().toDouble())
            Kind.STR -> {
                val s = v.str.trim()
                if (s.isEmpty()) return Value.num(0.0)
                s.toDoubleOrNull()?.let { return Value.num(it) }
                parseDate(s)?.let { return Value.num(it.toEpochDay().toDouble()) }
                Value.err("#VALUE!")
            }
        }
    }

    fun toDate(v: Value): Value {
        return when (v.kind) {
            Kind.ERR -> v
            Kind.DATE -> v
            Kind.STR -> parseDate(v.str)?.let { Value.date(it) } ?: Value.err("#VALUE!")
            Kind.NUM -> try {
                Value.date(LocalDate.ofEpochDay(v.num.toLong()))
            } catch (e: Exception) {
                Value.err("#VALUE!")
            }
            else -> Value.err("#VALUE!")
        }
    }

    fun toStr(v: Value): String {
        return when (v.kind) {
            Kind.STR -> v.str
            Kind.NUM -> fmtNum(v.num)
            Kind.DATE -> v.date.toString()
            Kind.BOOL -> if (v.bool) "TRUE" else "FALSE"
            Kind.EMPTY -> ""
            Kind.ERR -> v.str
        }
    }

    fun toBool(v: Value): Value {
        return when (v.kind) {
            Kind.ERR -> v
            Kind.BOOL -> v
            Kind.NUM -> Value.bool(v.num != 0.0)
            Kind.EMPTY -> Value.bool(false)
            Kind.STR -> {
                val s = v.str.trim().uppercase()
                if (s == "TRUE") Value.bool(true)
                else if (s == "FALSE") Value.bool(false)
                else {
                    val n = toNumber(v)
                    if (n.kind == Kind.ERR) n else Value.bool(n.num != 0.0)
                }
            }
            Kind.DATE -> Value.err("#VALUE!")
        }
    }

    fun display(v: Value): String = if (v.kind == Kind.ERR) v.str else toStr(v)

    fun fromRaw(raw: String): Value = if (raw.isEmpty()) Value.EMPTY else Value.str(raw)

    // ---------------- tokenizer ----------------

    private data class Tok(val kind: String, val str: String = "", val num: Double = 0.0)

    private fun tokenize(s: String): List<Tok> {
        val toks = mutableListOf<Tok>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == ' ' || c == '\t' || c == '\r' || c == '\n' -> i++
                c == '[' -> {
                    val j = s.indexOf(']', i + 1)
                    require(j >= 0) { "unclosed [" }
                    toks.add(Tok("ref", s.substring(i + 1, j)))
                    i = j + 1
                }
                c == '"' -> {
                    val buf = StringBuilder()
                    i++
                    var closed = false
                    while (i < s.length) {
                        if (s[i] == '"') {
                            if (i + 1 < s.length && s[i + 1] == '"') {
                                buf.append('"'); i += 2
                            } else {
                                i++; closed = true; break
                            }
                        } else {
                            buf.append(s[i]); i++
                        }
                    }
                    require(closed) { "unclosed string" }
                    toks.add(Tok("str", buf.toString()))
                }
                c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> {
                    var j = i
                    while (j < s.length && (s[j].isDigit() || s[j] == '.')) j++
                    // Scientific notation (1E5, 2.5e-3): without it
                    // the E became an identifier and the value was
                    // #VALUE!.
                    if (j < s.length && (s[j] == 'e' || s[j] == 'E')) {
                        var k = j + 1
                        if (k < s.length && (s[k] == '+' || s[k] == '-')) k++
                        if (k < s.length && s[k].isDigit()) {
                            while (k < s.length && s[k].isDigit()) k++
                            j = k
                        }
                    }
                    toks.add(Tok("num", num = s.substring(i, j).toDouble()))
                    i = j
                }
                c.isLetter() || c == '_' -> {
                    var j = i
                    while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_')) j++
                    toks.add(Tok("ident", s.substring(i, j).uppercase()))
                    i = j
                }
                s.startsWith("<>", i) || s.startsWith("<=", i) || s.startsWith(">=", i) -> {
                    toks.add(Tok("op", s.substring(i, i + 2))); i += 2
                }
                c in "+-*/%^&=<>()," -> {
                    toks.add(Tok("op", c.toString())); i++
                }
                else -> throw IllegalArgumentException("bad char $c")
            }
        }
        toks.add(Tok("end"))
        return toks
    }

    // ---------------- parser ----------------

    private sealed interface Node
    private data class Lit(val v: Value) : Node
    private data class Ref(val name: String) : Node
    private data class Neg(val inner: Node) : Node
    private data class Bin(val op: String, val l: Node, val r: Node) : Node
    private data class Call(val name: String, val args: List<Node>) : Node

    private class Parser(private val toks: List<Tok>) {
        private var pos = 0
        private fun peek() = toks[pos]
        private fun next() = toks[pos++]
        private fun expectOp(op: String) {
            val t = next()
            require(t.kind == "op" && t.str == op) { "expected $op" }
        }
        fun parse(): Node {
            val n = cmp()
            require(peek().kind == "end") { "trailing tokens" }
            return n
        }
        private fun cmp(): Node {
            val left = concat()
            val t = peek()
            if (t.kind == "op" && t.str in listOf("=", "<>", "<", "<=", ">", ">=")) {
                next()
                return Bin(t.str, left, cmp())
            }
            return left
        }
        private fun concat(): Node {
            var node = add()
            while (peek().kind == "op" && peek().str == "&") {
                next(); node = Bin("&", node, add())
            }
            return node
        }
        private fun add(): Node {
            var node = mul()
            while (peek().kind == "op" && peek().str in listOf("+", "-")) {
                val op = next().str; node = Bin(op, node, mul())
            }
            return node
        }
        private fun mul(): Node {
            var node = pow()
            while (peek().kind == "op" && peek().str in listOf("*", "/", "%")) {
                val op = next().str; node = Bin(op, node, pow())
            }
            return node
        }
        private fun pow(): Node {
            val base = unary()
            if (peek().kind == "op" && peek().str == "^") {
                next(); return Bin("^", base, pow())
            }
            return base
        }
        private fun unary(): Node {
            val t = peek()
            if (t.kind == "op" && t.str == "-") {
                next(); return Neg(unary())
            }
            if (t.kind == "op" && t.str == "+") {
                next(); return unary()
            }
            return primary()
        }
        private fun primary(): Node {
            val t = next()
            return when {
                t.kind == "num" -> Lit(Value.num(t.num))
                t.kind == "str" -> Lit(Value.str(t.str))
                t.kind == "ref" -> Ref(t.str)
                t.kind == "ident" && t.str == "TRUE" -> Lit(Value.bool(true))
                t.kind == "ident" && t.str == "FALSE" -> Lit(Value.bool(false))
                t.kind == "ident" -> {
                    expectOp("(")
                    val args = mutableListOf<Node>()
                    if (!(peek().kind == "op" && peek().str == ")")) {
                        args.add(cmp())
                        while (peek().kind == "op" && peek().str == ",") {
                            next(); args.add(cmp())
                        }
                    }
                    expectOp(")")
                    Call(t.str, args)
                }
                t.kind == "op" && t.str == "(" -> {
                    val n = cmp()
                    expectOp(")")
                    n
                }
                else -> throw IllegalArgumentException("unexpected token")
            }
        }
    }

    // ---------------- evaluator ----------------

    class EvalContext(
        val resolve: (String) -> Value,
        val today: LocalDate = LocalDate.now()
    )

    /** Parsed-formula cache: a formula's AST depends only
     *  on its text, and a list screen re-evaluates the same
     *  formulas for every row — tokenising and parsing per
     *  cell was the card DB list's main cost on large
     *  databases (audit 2026-11-28). Bounded, cleared whole
     *  when full: formulas are few and stable. A formula
     *  that fails to parse caches its failure as a null
     *  AST and reports #VALUE! as before. */
    private val astCache = HashMap<String, Node?>()
    private const val AST_CACHE_MAX = 256

    private fun astOf(formula: String): Node? {
        if (astCache.containsKey(formula)) return astCache[formula]
        val node = try {
            Parser(tokenize(formula)).parse()
        } catch (e: Exception) {
            null
        }
        if (astCache.size >= AST_CACHE_MAX) astCache.clear()
        astCache[formula] = node
        return node
    }

    fun evaluate(formula: String, ctx: EvalContext): Value {
        val node = astOf(formula) ?: return Value.err("#VALUE!")
        return try {
            ev(node, ctx)
        } catch (e: Exception) {
            Value.err("#VALUE!")
        }
    }

    private fun ev(node: Node, ctx: EvalContext): Value {
        return when (node) {
            is Lit -> node.v
            is Ref -> ctx.resolve(node.name)
            is Neg -> {
                val n = toNumber(ev(node.inner, ctx))
                if (n.kind == Kind.ERR) n else Value.num(-n.num)
            }
            is Bin -> evBin(node.op, node.l, node.r, ctx)
            is Call -> evCall(node.name, node.args, ctx)
        }
    }

    private fun evBin(op: String, ln: Node, rn: Node, ctx: EvalContext): Value {
        if (op == "&") {
            val a = ev(ln, ctx)
            if (a.kind == Kind.ERR) return a
            val b = ev(rn, ctx)
            if (b.kind == Kind.ERR) return b
            return Value.str(toStr(a) + toStr(b))
        }
        val a = ev(ln, ctx)
        if (a.kind == Kind.ERR) return a
        val b = ev(rn, ctx)
        if (b.kind == Kind.ERR) return b
        if (op in listOf("=", "<>", "<", "<=", ">", ">=")) return compare(op, a, b)
        if (op == "+" || op == "-") {
            val da = if (a.kind == Kind.DATE) a else if (a.kind == Kind.STR && parseDate(a.str) != null) toDate(a) else null
            val db = if (b.kind == Kind.DATE) b else if (b.kind == Kind.STR && parseDate(b.str) != null) toDate(b) else null
            if (da != null && db != null && op == "-") {
                return Value.num((da.date!!.toEpochDay() - db.date!!.toEpochDay()).toDouble())
            }
            if (da != null && (b.kind == Kind.NUM || b.kind == Kind.STR)) {
                val nb = toNumber(b)
                if (nb.kind == Kind.ERR) return nb
                val days = nb.num.toLong()
                return Value.date(if (op == "+") da.date!!.plusDays(days) else da.date!!.minusDays(days))
            }
            if (db != null && op == "+" && (a.kind == Kind.NUM || a.kind == Kind.STR)) {
                val na = toNumber(a)
                if (na.kind == Kind.ERR) return na
                return Value.date(db.date!!.plusDays(na.num.toLong()))
            }
        }
        val na = toNumber(a)
        if (na.kind == Kind.ERR) return na
        val nb = toNumber(b)
        if (nb.kind == Kind.ERR) return nb
        val x = na.num
        val y = nb.num
        return when (op) {
            "+" -> Value.num(x + y)
            "-" -> Value.num(x - y)
            "*" -> Value.num(x * y)
            "/" -> if (y == 0.0) Value.err("#DIV/0!") else Value.num(x / y)
            "%" -> if (y == 0.0) Value.err("#DIV/0!") else Value.num(x - floor(x / y) * y)
            "^" -> try {
                Value.num(x.pow(y))
            } catch (e: Exception) {
                Value.err("#NUM!")
            }
            else -> Value.err("#VALUE!")
        }
    }

    private fun compare(op: String, a: Value, b: Value): Value {
        // Dates compare as dates when both sides convert.
        if (a.kind == Kind.DATE || b.kind == Kind.DATE ||
            (a.kind == Kind.STR && parseDate(a.str) != null) ||
            (b.kind == Kind.STR && parseDate(b.str) != null)
        ) {
            val da = toDate(a)
            val db = toDate(b)
            if (da.kind != Kind.ERR && db.kind != Kind.ERR) {
                return cmpResult(op, da.date!!.compareTo(db.date!!))
            }
        }
        val na = toNumber(a)
        val nb = toNumber(b)
        if (na.kind != Kind.ERR && nb.kind != Kind.ERR && numLike(a) && numLike(b)) {
            return cmpResult(op, na.num.compareTo(nb.num))
        }
        val sa = toStr(a)
        val sb = toStr(b)
        return when (op) {
            "=" -> Value.bool(sa.equals(sb, ignoreCase = true))
            "<>" -> Value.bool(!sa.equals(sb, ignoreCase = true))
            else -> cmpResult(op, sa.compareTo(sb))
        }
    }

    private fun numLike(v: Value): Boolean {
        return when (v.kind) {
            Kind.NUM, Kind.BOOL, Kind.EMPTY, Kind.DATE -> true
            Kind.STR -> v.str.trim().toDoubleOrNull() != null
            Kind.ERR -> false
        }
    }

    private fun cmpResult(op: String, c: Int): Value {
        return Value.bool(
            when (op) {
                "=" -> c == 0
                "<>" -> c != 0
                "<" -> c < 0
                "<=" -> c <= 0
                ">" -> c > 0
                ">=" -> c >= 0
                else -> false
            }
        )
    }

    private fun evCall(name: String, args: List<Node>, ctx: EvalContext): Value {
        // Lazy functions evaluate only the branch they take.
        if (name == "IF") {
            if (args.size !in 2..3) return Value.err("#VALUE!")
            val c = toBool(ev(args[0], ctx))
            if (c.kind == Kind.ERR) return c
            return if (c.bool) ev(args[1], ctx)
            else if (args.size == 3) ev(args[2], ctx) else Value.bool(false)
        }
        if (name == "IFERROR") {
            if (args.size != 2) return Value.err("#VALUE!")
            val v = ev(args[0], ctx)
            return if (v.kind == Kind.ERR) ev(args[1], ctx) else v
        }
        val vals = args.map { ev(it, ctx) }
        for (v in vals) {
            if (v.kind == Kind.ERR && name != "AND" && name != "OR") return v
        }
        fun numAt(i: Int): Value = toNumber(vals[i])
        return when (name) {
            "SUM", "AVERAGE", "MIN", "MAX", "COUNT" -> {
                val ns = mutableListOf<Double>()
                for (a in args) {
                    val v = ev(a, ctx)
                    if (v.kind == Kind.ERR) return v
                    if (v.kind == Kind.EMPTY) continue
                    val n = toNumber(v)
                    if (n.kind == Kind.ERR) continue // aggregates ignore text, as Excel does
                    ns.add(n.num)
                }
                when (name) {
                    "SUM" -> Value.num(ns.sum())
                    "COUNT" -> Value.num(ns.size.toDouble())
                    "AVERAGE" -> if (ns.isEmpty()) Value.err("#DIV/0!") else Value.num(ns.sum() / ns.size)
                    "MIN" -> Value.num(if (ns.isEmpty()) 0.0 else ns.min())
                    else -> Value.num(if (ns.isEmpty()) 0.0 else ns.max())
                }
            }
            "AND" -> {
                var out = true
                for (v in vals) {
                    val b = toBool(v)
                    if (b.kind == Kind.ERR) return b
                    out = out && b.bool
                }
                Value.bool(out)
            }
            "OR" -> {
                var out = false
                for (v in vals) {
                    val b = toBool(v)
                    if (b.kind == Kind.ERR) return b
                    out = out || b.bool
                }
                Value.bool(out)
            }
            "NOT" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                val b = toBool(vals[0])
                if (b.kind == Kind.ERR) b else Value.bool(!b.bool)
            }
            "ABS", "INT", "SQRT", "EXP", "LN", "LOG10" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                val n = numAt(0)
                if (n.kind == Kind.ERR) return n
                val x = n.num
                when (name) {
                    "ABS" -> Value.num(abs(x))
                    "INT" -> Value.num(floor(x))
                    "SQRT" -> if (x < 0) Value.err("#NUM!") else Value.num(sqrt(x))
                    "EXP" -> Value.num(exp(x))
                    "LN" -> if (x <= 0) Value.err("#NUM!") else Value.num(ln(x))
                    else -> if (x <= 0) Value.err("#NUM!") else Value.num(log10(x))
                }
            }
            "ROUND", "ROUNDUP", "ROUNDDOWN" -> {
                if (vals.size !in 1..2) return Value.err("#VALUE!")
                val n = numAt(0)
                if (n.kind == Kind.ERR) return n
                var d = 0
                if (vals.size == 2) {
                    val nd = numAt(1)
                    if (nd.kind == Kind.ERR) return nd
                    d = nd.num.toInt()
                }
                val f = 10.0.pow(d)
                val x = n.num
                val sign = if (x >= 0) 1.0 else -1.0
                when (name) {
                    "ROUND" -> Value.num(floor(abs(x) * f + 0.5) / f * sign)
                    "ROUNDUP" -> Value.num(ceil(abs(x) * f) / f * sign)
                    else -> Value.num(floor(abs(x) * f) / f * sign)
                }
            }
            "MOD" -> {
                if (vals.size != 2) return Value.err("#VALUE!")
                val a = numAt(0); if (a.kind == Kind.ERR) return a
                val b = numAt(1); if (b.kind == Kind.ERR) return b
                if (b.num == 0.0) Value.err("#DIV/0!")
                else Value.num(a.num - floor(a.num / b.num) * b.num)
            }
            "POWER" -> {
                if (vals.size != 2) return Value.err("#VALUE!")
                val a = numAt(0); if (a.kind == Kind.ERR) return a
                val b = numAt(1); if (b.kind == Kind.ERR) return b
                try {
                    Value.num(a.num.pow(b.num))
                } catch (e: Exception) {
                    Value.err("#NUM!")
                }
            }
            "LEN" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                Value.num(toStr(vals[0]).length.toDouble())
            }
            "LEFT", "RIGHT" -> {
                if (vals.size !in 1..2) return Value.err("#VALUE!")
                val s = toStr(vals[0])
                var n = 1
                if (vals.size == 2) {
                    val nv = numAt(1)
                    if (nv.kind == Kind.ERR) return nv
                    n = maxOf(0, nv.num.toInt())
                }
                if (name == "LEFT") Value.str(s.take(n))
                else Value.str(if (n == 0) "" else s.takeLast(n))
            }
            "MID" -> {
                if (vals.size != 3) return Value.err("#VALUE!")
                val s = toStr(vals[0])
                val st = numAt(1); if (st.kind == Kind.ERR) return st
                val lnv = numAt(2); if (lnv.kind == Kind.ERR) return lnv
                val start = maxOf(0, st.num.toInt() - 1)
                Value.str(s.drop(start).take(maxOf(0, lnv.num.toInt())))
            }
            "CONCAT", "CONCATENATE" -> Value.str(vals.joinToString("") { toStr(it) })
            "UPPER" -> if (vals.size == 1) Value.str(toStr(vals[0]).uppercase()) else Value.err("#VALUE!")
            "LOWER" -> if (vals.size == 1) Value.str(toStr(vals[0]).lowercase()) else Value.err("#VALUE!")
            "TRIM" -> if (vals.size == 1) {
                Value.str(toStr(vals[0]).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" "))
            } else Value.err("#VALUE!")
            "SUBSTITUTE" -> {
                if (vals.size !in 3..4) return Value.err("#VALUE!")
                val s = toStr(vals[0])
                val old = toStr(vals[1])
                val new = toStr(vals[2])
                if (old.isEmpty()) return Value.str(s)
                if (vals.size == 3) {
                    Value.str(s.replace(old, new))
                } else {
                    val nv = numAt(3)
                    if (nv.kind == Kind.ERR) return nv
                    var count = nv.num.toInt()
                    val sb = StringBuilder()
                    var idx = 0
                    while (count > 0) {
                        val found = s.indexOf(old, idx)
                        if (found < 0) break
                        sb.append(s, idx, found).append(new)
                        idx = found + old.length
                        count--
                    }
                    sb.append(s, idx, s.length)
                    Value.str(sb.toString())
                }
            }
            "FIND" -> {
                if (vals.size != 2) return Value.err("#VALUE!")
                val idx = toStr(vals[1]).indexOf(toStr(vals[0]))
                if (idx < 0) Value.err("#VALUE!") else Value.num(idx + 1.0)
            }
            "VALUE" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                val v = vals[0]
                if (v.kind == Kind.STR) parseDate(v.str)?.let { return Value.date(it) }
                toNumber(v)
            }
            "TODAY", "NOW" -> Value.date(ctx.today)
            "DATE" -> {
                if (vals.size != 3) return Value.err("#VALUE!")
                val ys = vals.map { toNumber(it) }
                for (y in ys) if (y.kind == Kind.ERR) return y
                try {
                    Value.date(LocalDate.of(ys[0].num.toInt(), ys[1].num.toInt(), ys[2].num.toInt()))
                } catch (e: Exception) {
                    Value.err("#VALUE!")
                }
            }
            "YEAR", "MONTH", "DAY" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                val d = toDate(vals[0])
                if (d.kind == Kind.ERR) return d
                Value.num(
                    when (name) {
                        "YEAR" -> d.date!!.year.toDouble()
                        "MONTH" -> d.date!!.monthValue.toDouble()
                        else -> d.date!!.dayOfMonth.toDouble()
                    }
                )
            }
            "WEEKDAY" -> {
                if (vals.size != 1) return Value.err("#VALUE!")
                val d = toDate(vals[0])
                if (d.kind == Kind.ERR) return d
                // Excel default: 1 = Sunday .. 7 = Saturday.
                Value.num((d.date!!.dayOfWeek.value % 7 + 1).toDouble())
            }
            "DATEDIF" -> {
                if (vals.size != 3) return Value.err("#VALUE!")
                val a = toDate(vals[0]); if (a.kind == Kind.ERR) return a
                val b = toDate(vals[1]); if (b.kind == Kind.ERR) return b
                val unit = toStr(vals[2]).uppercase()
                val da = a.date!!
                val db = b.date!!
                if (db.isBefore(da)) return Value.err("#NUM!")
                when (unit) {
                    "D" -> Value.num((db.toEpochDay() - da.toEpochDay()).toDouble())
                    "Y" -> {
                        var y = db.year - da.year
                        if (db.monthValue < da.monthValue ||
                            (db.monthValue == da.monthValue && db.dayOfMonth < da.dayOfMonth)
                        ) y--
                        Value.num(y.toDouble())
                    }
                    "M" -> {
                        var m = (db.year - da.year) * 12 + (db.monthValue - da.monthValue)
                        if (db.dayOfMonth < da.dayOfMonth) m--
                        Value.num(m.toDouble())
                    }
                    else -> Value.err("#VALUE!")
                }
            }
            else -> Value.err("#NAME?")
        }
    }
}

/**
 * Computes a record's field values, resolving formula fields
 * recursively (with memoisation and cycle detection), for the
 * card DB's display, search, and sorting.
 */
class RecordEvaluator(
    private val fields: List<CardDbStore.Field>,
    private val record: List<String>,
    private val refValue: ((Int) -> String)? = null
) {
    private val cache = mutableMapOf<Int, Formula.Value>()
    private val visiting = mutableSetOf<Int>()

    private fun valueOf(index: Int): Formula.Value {
        cache[index]?.let { return it }
        val field = fields[index]
        if (field.type == "ref" && refValue != null) {
            if (!visiting.add(index)) return Formula.Value.err("#CIRC!")
            val v = Formula.fromRaw(refValue(index))
            visiting.remove(index)
            cache[index] = v
            return v
        }
        if (field.type != "formula") {
            val v = Formula.fromRaw(record.getOrElse(index) { "" })
            cache[index] = v
            return v
        }
        if (!visiting.add(index)) return Formula.Value.err("#CIRC!")
        val ctx = Formula.EvalContext(resolve = { name ->
            val fi = fields.indexOfFirst { it.name == name }
            if (fi < 0) Formula.Value.err("#REF!") else valueOf(fi)
        })
        val v = Formula.evaluate(field.formula, ctx)
        visiting.remove(index)
        cache[index] = v
        return v
    }

    fun displayOf(index: Int): String = Formula.display(valueOf(index))

    fun valueOfField(index: Int): Formula.Value = valueOf(index)
}
