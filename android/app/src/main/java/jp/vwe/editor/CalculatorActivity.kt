package jp.vwe.editor

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.KeyEvent
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A calculator with two notations (spec item 140):
 * the ordinary infix notation and RPN, switchable
 * at the top — the author's preference. Basic
 * operations, %, √ and the simple functions; the
 * engine is Calc, mirrored in tests. Monochrome,
 * big keys, no animation, in the house style.
 * The keypad is built in and always on screen,
 * whether or not an external keyboard is connected
 * (items 147, 158); the display is a TextView, not
 * an input field, so no soft keyboard is summoned.
 */
class CalculatorActivity : Activity() {

    private var rpnMode = false
    private var deg = true
    private var expr = ""
    private val rpn = Calc.Rpn()
    private var errorFlash = false
    /** The last infix result, and the full-precision
     *  text expr starts with when it continues from
     *  that result (item 161): the display shows the
     *  formatted head, the evaluation keeps every
     *  digit — chaining 1/3 = ×3 now gives exactly 1,
     *  as PoMaS's double registers do. */
    private var lastResult: Double = 0.0
    private var seed: String? = null
    /** The memory register (item 188): one register,
     *  shared by both notations, kept in Prefs so it
     *  survives the screen and the process. */
    private var memory: Double = 0.0

    private fun seedOf(v: Double): String =
        v.toString().replace('-', '−')

    private lateinit var displayMain: TextView
    private lateinit var stackView: TextView
    private lateinit var modeButton: Button
    private lateinit var degButton: Button
    private lateinit var grid: LinearLayout

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rpnMode = Prefs.get(this).getBoolean("calc_rpn", false)
        deg = Prefs.get(this).getBoolean("calc_deg", true)
        // Item 188: the work itself is recorded too, so
        // coming back to the calculator resumes the
        // calculation in progress, not a blank 0.
        val prefs = Prefs.get(this)
        memory = prefs.getString("calc_mem", null)?.toDoubleOrNull() ?: 0.0
        expr = prefs.getString("calc_expr", "") ?: ""
        lastResult = prefs.getString("calc_last", null)?.toDoubleOrNull() ?: 0.0
        seed = if (prefs.getBoolean("calc_hasseed", false)) {
            prefs.getString("calc_seed", null)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val savedStack = prefs.getString("calc_stack", "") ?: ""
        if (savedStack.isNotEmpty()) {
            for (part in savedStack.split(",")) {
                part.toDoubleOrNull()?.let { rpn.stack.add(it) }
            }
        }
        rpn.x = prefs.getString("calc_x", null)?.toDoubleOrNull() ?: 0.0
        rpn.entry = prefs.getString("calc_entry", "0") ?: "0"
        rpn.entering = prefs.getBoolean("calc_entering", false)
        rpn.lastX = prefs.getString("calc_lastx", null)?.toDoubleOrNull() ?: 0.0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.WHITE)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        modeButton = headerButton("") {
            rpnMode = !rpnMode
            Prefs.get(this).edit().putBoolean("calc_rpn", rpnMode).apply()
            errorFlash = false
            buildGrid()
            render()
        }
        header.addView(modeButton)
        degButton = headerButton("") {
            deg = !deg
            Prefs.get(this).edit().putBoolean("calc_deg", deg).apply()
            render()
        }
        header.addView(degButton)
        header.addView(headerButton("C") { clearAll() })
        header.addView(headerButton("移動") { ModeNav.show(this) })
        header.addView(headerButton("ホーム") { goHome() })
        root.addView(header)

        stackView = TextView(this).apply {
            textSize = 30f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.END
            setTextColor(Color.DKGRAY)
            setPadding(dp(8), dp(10), dp(8), dp(0))
        }
        root.addView(stackView)
        displayMain = TextView(this).apply {
            textSize = 64f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextColor(Color.BLACK)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.START
            setPadding(dp(8), dp(2), dp(8), dp(10))
        }
        root.addView(displayMain)

        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(grid)

        setContentView(root)
        // Item 199: on a short screen (a tablet in
        // landscape, a cover display) the fixed blocks
        // — header, stack line, the big display — ate
        // so much height that the keypad rows came out
        // stubby and the labels sat tight against the
        // key edges (YNGMT rejected that shape: the
        // buttons need more height in reserve). When
        // the measured row unit falls short, the fixed
        // blocks step down once and the freed height
        // flows to the grid (it holds the weight).
        // Tall screens are untouched.
        root.post {
            val unit = grid.height / 8f
            if (unit < dp(50)) {
                displayMain.textSize = 46f
                stackView.textSize = 22f
                for (i in 0 until header.childCount) {
                    (header.getChildAt(i) as? Button)?.minHeight = dp(44)
                }
            }
        }
        buildGrid()
        render()
    }

    private fun headerButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.BLACK)
            }
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(54)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
            ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            setOnClickListener { onClick() }
        }

    /** One key of the built-in keypad (item 158). The
     *  height must be MATCH_PARENT: the weight in a
     *  horizontal row distributes the WIDTH only, so a
     *  height of 0 left every key with no height at all
     *  and the whole keypad rendered as empty space —
     *  the keys were built but never visible, on any
     *  device, since item 140. */
    /** Item 192: the keypad has two sections. The
     *  function rows (above the 7-8-9 row) are half
     *  the height of the main rows; the main rows —
     *  from 7/8/9/÷/⌫ down — keep the large type and
     *  get a slightly heavier frame, as the keys that
     *  are pressed most. */
    private fun keyButton(label: String, weight: Float = 1f, main: Boolean = false): Button =
        Button(this).apply {
        text = label
        // Item 197: the stock Button style forces all
        // caps, which silently rewrote the labels the
        // code actually carries — π became Π (the gate
        // shape YNGMT had called a U-turn mark), e
        // became E, x² became X², Ans became ANS. The
        // labels are written as they are meant to read.
        isAllCaps = false
        textSize = if (main) {
            if (label.length > 3) 25f else 36f
        } else if (label == "π" || label == "e") {
            // Item 194: at 19sp the pi glyph read like
            // a U-turn mark and the Napier "e" was hard
            // to make out (YNGMT, on the layout drawing).
            // The two symbol keys are drawn larger.
            26f
        } else {
            if (label.length > 3) 15f else 19f
        }
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        isSingleLine = true
        // Item 198: the row heights come from weights,
        // so on a short screen (a tablet in landscape)
        // a function row can be shorter than its text:
        // the labels overflowed the key and were cut
        // in half (YNGMT's screenshot from the second
        // device). The text now auto-sizes DOWN to fit
        // the key, capped at the size set above — the
        // same mechanism as the home grid buttons.
        val baseSp = textSize / resources.displayMetrics.scaledDensity
        val presets = intArrayOf(10, 12, 14, 15, 17, 19, 22, 25, 26, 28, 32, 36)
            .filter { it <= baseSp.toInt() }
            .toIntArray()
        if (presets.size >= 2) {
            setAutoSizeTextTypeUniformWithPresetSizes(
                presets, android.util.TypedValue.COMPLEX_UNIT_SP
            )
        }
        if (!main) {
            // Item 197 (was 194's Noto Sans CJK): the
            // function keys are drawn in the bundled
            // Mincho (YNGMT first asked for Mincho
            // bold, then lifted the bold: 関数や機能
            // ボタンはボールド解除). In the serif face
            // the π is the Greek letter's own shape,
            // not the sans gate that read as a U-turn.
            typeface = BundledFonts.fallbackTypeface(
                this@CalculatorActivity, BundledFonts.Family.SERIF
            )
        } else {
            // Item 197: the main keys (the thick-frame
            // rows, 7-8-9 down) are Gothic bold and a
            // step larger (YNGMT).
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        // The stock Button minimums would fight the
        // half-height function rows (the same family
        // of defect as item 183's cut tab frames):
        // the row weights alone decide the sizes.
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(if (main) dp(2) else dp(1), Color.BLACK)
        }
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, weight
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        setOnClickListener { onKey(label) }
    }

    private fun buildGrid() {
        grid.removeAllViews()
        fun addRow(labels: List<String>, rowWeight: Float, main: Boolean) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, rowWeight
                )
            }
            for (label in labels) line.addView(keyButton(label, main = main))
            grid.addView(line)
        }
        // Function section: six rows of five, half
        // height (item 192). "^" moved up from the
        // bottom-left corner, where it sat oddly among
        // the digits, plus the four functions the
        // cheapest scientific calculators still had
        // missing here — the hyperbolics and Abs — so
        // the row is full and the grid aligns. Item
        // 193: the trigonometric family is grouped —
        // the hyperbolics sit directly under the
        // inverse trig row, in the same columns
        // (sin/asin/sinh, cos/acos/cosh, tan/atan/tanh).
        val funcRows = listOf(
            listOf("MC", "MR", "M+", "M−", "MS"),
            listOf("sin", "cos", "tan", "ln", "log"),
            listOf("asin", "acos", "atan", "10ˣ", "eˣ"),
            listOf("sinh", "cosh", "tanh", "^", "Abs"),
            listOf("√", "³√", "x²", "x³", "1/x"),
            listOf("π", "e", "n!", "EXP", "x√y")
        )
        for (row in funcRows) addRow(row, 0.5f, main = false)
        // Main section: full height, larger type,
        // heavier frames (item 192).
        val mainRows = mutableListOf<List<String>>()
        mainRows.add(listOf("7", "8", "9", "÷", "⌫"))
        mainRows.add(listOf("4", "5", "6", "×", "±"))
        if (rpnMode) {
            mainRows.add(listOf("1", "2", "3", "−", "SWAP"))
            mainRows.add(listOf("0", ".", "%", "+", "DROP"))
        } else {
            mainRows.add(listOf("1", "2", "3", "−", "("))
            mainRows.add(listOf("0", ".", "%", "+", ")"))
        }
        for (row in mainRows) addRow(row, 1f, main = true)
        // Bottom row: "00" where "^" used to sit (item
        // 192), the recall key (Ans in infix, LASTx in
        // RPN) and the wide equals / ENTER key, like a
        // desktop calculator (items 158, 188).
        val wide = if (rpnMode) "ENTER" else "＝"
        val recall = if (rpnMode) "LASTx" else "Ans"
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        line.addView(keyButton("00", 1f, main = true))
        line.addView(keyButton(recall, 1f, main = true))
        line.addView(keyButton(wide, 3f, main = true))
        grid.addView(line)
    }

    private fun render() {
        modeButton.text = if (rpnMode) "RPN" else "ALG"
        degButton.text = if (deg) "DEG" else "RAD"
        if (errorFlash) {
            stackView.text = ""
            displayMain.text = "エラー"
            return
        }
        if (rpnMode) {
            // Item 188: the registers are always all
            // shown, labelled T / Z / Y with X on the
            // main line, as on the hardware RPN
            // calculator YNGMT uses; an empty level
            // reads 0.
            fun level(below: Int): String = Calc.format(
                rpn.stack.getOrNull(rpn.stack.size - 1 - below) ?: 0.0
            )
            stackView.text = "T:  ${level(2)}\nZ:  ${level(1)}\nY:  ${level(0)}"
            displayMain.text = "X:  ${rpn.displayX()}"
        } else {
            stackView.text = ""
            val s = seed
            displayMain.text = when {
                expr.isEmpty() -> "0"
                s != null && expr.startsWith(s) ->
                    Calc.format(lastResult) + expr.substring(s.length)
                else -> expr
            }
        }
    }

    /** One-action return to Home, like every other
     *  screen (0.3.66: the calculator had no way back
     *  but the system Back key). */
    private fun goHome() {
        val intent = Intent(this, HomeActivity::class.java)
        intent.putExtra(HomeActivity.EXTRA_SHOW_HOME, true)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

    private fun clearAll() {
        if (rpnMode) rpn.clearAll() else expr = ""
        seed = null
        errorFlash = false
        render()
    }

    /** A physical keyboard is accepted alongside the
     *  on-screen keys (item 147): the keys stay on
     *  screen whether a keyboard is connected or not,
     *  and both input routes drive the same onKey. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val label: String? = when (event.keyCode) {
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> "⌫"
                KeyEvent.KEYCODE_ESCAPE -> {
                    clearAll()
                    return true
                }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_EQUALS ->
                    if (rpnMode) "ENTER" else "＝"
                KeyEvent.KEYCODE_NUMPAD_0 -> "0"
                KeyEvent.KEYCODE_NUMPAD_1 -> "1"
                KeyEvent.KEYCODE_NUMPAD_2 -> "2"
                KeyEvent.KEYCODE_NUMPAD_3 -> "3"
                KeyEvent.KEYCODE_NUMPAD_4 -> "4"
                KeyEvent.KEYCODE_NUMPAD_5 -> "5"
                KeyEvent.KEYCODE_NUMPAD_6 -> "6"
                KeyEvent.KEYCODE_NUMPAD_7 -> "7"
                KeyEvent.KEYCODE_NUMPAD_8 -> "8"
                KeyEvent.KEYCODE_NUMPAD_9 -> "9"
                KeyEvent.KEYCODE_NUMPAD_ADD -> "+"
                KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> "−"
                KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> "×"
                KeyEvent.KEYCODE_NUMPAD_DIVIDE -> "÷"
                KeyEvent.KEYCODE_NUMPAD_DOT -> "."
                else -> {
                    val ch = event.unicodeChar
                    if (ch == 0) null else when (ch.toChar()) {
                        in '0'..'9' -> ch.toChar().toString()
                        '.' -> "."
                        '+' -> "+"
                        '-' -> "−"
                        '*' -> "×"
                        '/' -> "÷"
                        '^' -> "^"
                        '%' -> "%"
                        '!' -> "n!"
                        '(' -> "("
                        ')' -> ")"
                        else -> null
                    }
                }
            }
            if (label != null) {
                onKey(label)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun onKey(label: String) {
        errorFlash = false
        try {
            // The memory keys are notation-independent
            // (item 188: the same calculations in both).
            when (label) {
                "MC" -> {
                    memory = 0.0
                    saveMemory()
                }
                "MS" -> {
                    memory = currentValue()
                    saveMemory()
                }
                "M+" -> {
                    memory += currentValue()
                    saveMemory()
                }
                "M−" -> {
                    memory -= currentValue()
                    saveMemory()
                }
                "MR" -> recallMemory()
                else -> if (rpnMode) onRpnKey(label) else onInfixKey(label)
            }
        } catch (e: Calc.Error) {
            errorFlash = true
            if (!rpnMode) {
                expr = ""
                seed = null
            }
        }
        render()
    }

    private fun saveMemory() {
        Prefs.get(this).edit().putString("calc_mem", memory.toString()).apply()
    }

    /** The value the memory keys act on. In RPN it is
     *  X; in infix it is the settled value of the
     *  expression — an unsettled expression is
     *  evaluated first, exactly as "=" would settle it,
     *  so MS never stores a half-typed formula. */
    private fun currentValue(): Double {
        if (rpnMode) return rpn.xValue()
        if (seed != null) return lastResult
        if (expr.isBlank()) return lastResult
        val ascii = expr.replace('−', '-')
            .replace('×', '*').replace('÷', '/')
        val r = Calc.evalInfix(ascii, deg, lastResult)
        lastResult = r
        seed = seedOf(r)
        expr = seed!!
        return r
    }

    private fun recallMemory() {
        if (rpnMode) {
            rpn.constant(memory)
        } else if (seed != null && expr == seed) {
            // Right after "=": the recalled value starts
            // the next expression as a plain entry.
            expr = seedOf(memory)
            seed = null
        } else {
            // Parenthesised, so it can land anywhere in
            // an expression without merging into the
            // digits before it (implicit multiplication
            // does the rest).
            expr += "(" + seedOf(memory) + ")"
        }
    }

    /** Item 188: record the work in progress (and the
     *  memory register) so the calculator resumes where
     *  it stopped. Mode and DEG/RAD are already saved
     *  when they are toggled. */
    override fun onPause() {
        val e = Prefs.get(this).edit()
        e.putString("calc_expr", expr)
        e.putString("calc_seed", seed ?: "")
        e.putBoolean("calc_hasseed", seed != null)
        e.putString("calc_last", lastResult.toString())
        e.putString("calc_mem", memory.toString())
        e.putString("calc_stack", rpn.stack.joinToString(",") { it.toString() })
        e.putString("calc_x", rpn.x.toString())
        e.putString("calc_entry", rpn.entry)
        e.putBoolean("calc_entering", rpn.entering)
        e.putString("calc_lastx", rpn.lastX.toString())
        e.apply()
        super.onPause()
    }

    private fun onInfixKey(label: String) {
        // Just after "=", expr IS the result's
        // full-precision seed (item 161). An operator
        // chains from it untouched; a digit or a fresh
        // term starts a new expression; ± negates the
        // result itself.
        if (seed != null && expr == seed) {
            when (label) {
                "⌫" -> {
                    expr = expr.dropLast(1)
                    seed = null
                    return
                }
                "±" -> {
                    lastResult = -lastResult
                    seed = seedOf(lastResult)
                    expr = seed!!
                    return
                }
                "+", "−", "×", "÷", "^", "%", "x²", "x³", "n!", "1/x", ")", "＝" -> {
                    // Chain from the seed: fall through.
                }
                else -> {
                    expr = ""
                    seed = null
                }
            }
        }
        when (label) {
            "⌫" -> expr = expr.dropLast(1)
            "＝" -> {
                val ascii = expr.replace('−', '-')
                    .replace('×', '*').replace('÷', '/')
                val r = Calc.evalInfix(ascii, deg, lastResult)
                lastResult = r
                seed = seedOf(r)
                expr = seed!!
            }
            "±" -> infixNegate()
            "sin", "cos", "tan", "ln", "log",
            "asin", "acos", "atan",
            "sinh", "cosh", "tanh" -> expr += "$label("
            "Abs" -> expr += "abs("
            "√" -> expr += "√("
            "³√" -> expr += "cbrt("
            "10ˣ" -> expr += "10^("
            "eˣ" -> expr += "e^("
            "x√y" -> expr += "root("
            "Ans" -> expr += "Ans"
            "EXP" -> expr += if (expr.isEmpty()) "1E" else "E"
            "x²" -> expr += "^2"
            "x³" -> expr += "^3"
            "n!" -> expr += "!"
            "1/x" -> expr += "^(-1)"
            else -> expr += label
        }
    }

    /** Toggle the sign of the number at the end of
     *  the expression; with no number there, start a
     *  negative one. */
    private fun infixNegate() {
        val m = Regex("""(\d+\.?\d*|\.\d+)$""").find(expr)
        if (m == null) {
            expr += "−"
            return
        }
        val start = m.range.first
        val before = if (start > 0) expr[start - 1] else null
        val before2 = if (start > 1) expr[start - 2] else null
        if (before == '−' &&
            (start - 1 == 0 || before2 in listOf('+', '−', '×', '÷', '(', '^'))
        ) {
            expr = expr.removeRange(start - 1, start)
        } else {
            expr = expr.substring(0, start) + "−" + expr.substring(start)
        }
    }

    private fun onRpnKey(label: String) {
        when (label) {
            "⌫" -> rpn.backspace()
            "ENTER" -> rpn.enter()
            "SWAP" -> rpn.swap()
            "DROP" -> rpn.drop()
            "±" -> rpn.unary("neg", deg)
            "%" -> rpn.unary("pct", deg)
            "√" -> rpn.unary("sqrt", deg)
            "x²" -> rpn.unary("sq", deg)
            "1/x" -> rpn.unary("inv", deg)
            "sin", "cos", "tan", "ln", "log",
            "asin", "acos", "atan",
            "sinh", "cosh", "tanh" -> rpn.unary(label, deg)
            "Abs" -> rpn.unary("abs", deg)
            "10ˣ" -> rpn.unary("exp10", deg)
            "eˣ" -> rpn.unary("expe", deg)
            "³√" -> rpn.unary("cbrt", deg)
            "x³" -> rpn.unary("cube", deg)
            "n!" -> rpn.unary("fact", deg)
            "x√y" -> rpn.binary("root")
            "EXP" -> rpn.typeExp()
            "LASTx" -> rpn.recallLast()
            "π" -> rpn.constant(Math.PI)
            "e" -> rpn.constant(Math.E)
            "+", "−", "×", "÷", "^" -> rpn.binary(
                when (label) {
                    "−" -> "-"
                    "×" -> "*"
                    "÷" -> "/"
                    else -> label
                }
            )
            "00" -> {
                rpn.typeChar('0')
                rpn.typeChar('0')
            }
            ".", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9" ->
                rpn.typeChar(label[0])
            else -> {}
        }
    }
}
