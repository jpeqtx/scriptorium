package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Terminal (spec section 11; multi-connection rework
 * item 189): SSH (JSch, key or password authentication
 * — Tailscale addresses work as hosts) and in-device
 * shells (/system/bin/sh). Connections live in
 * TerminalHub, not in this screen: switching to another
 * app or closing the screen keeps every session alive,
 * and coming back shows the output that accumulated
 * meanwhile. Only 切断 ends a session.
 *
 * Several connections can be held at once and switched
 * with 切替; the connection settings are likewise a
 * list of named profiles, kept in this mode's own
 * settings file. A 2画面 mode (a setting in this
 * screen, recorded) shows two sessions at once; the
 * default is one screen.
 *
 * The display: SSH sessions (the kind with a PTY)
 * run the TermEmu screen model — cursor movement,
 * the alternate screen and scrolling regions are
 * reproduced, so full-screen programs render, and
 * the PTY follows the pane's measured size. The
 * local shell (no PTY) and Telnet (a line console
 * by design) keep the log display, whose ANSI
 * sequences are stripped by the AnsiStrip state
 * machine (mirrors tests/ansi_strip.py). The
 * 非対応コマンド button next to SSH設定 lists what
 * still does not work. The USB serial console is a
 * separate screen.
 */
class TerminalActivity : Activity() {

    /** One saved SSH destination. [forward] is the
     *  optional port-forwarding spec in the form
     *  "localPort:host:remotePort" (see
     *  parseForwardSpec). */
    private data class SshProfile(
        var name: String = "",
        var host: String = "",
        var port: String = "22",
        var user: String = "",
        var sshPass: String = "",
        var keyPem: String = "",
        var keyPass: String = "",
        var forward: String = ""
    )

    /** A reusable text for the input box （定型文）. */
    private data class Snippet(
        var name: String = "",
        var text: String = ""
    )

    /** Lines sent from the input box, newest last,
     *  recorded in this mode's settings. */
    private val history = mutableListOf<String>()

    private val snippets = mutableListOf<Snippet>()

    private val profiles = mutableListOf<SshProfile>()
    private var activeProfile = 0

    /** Which kind the next 接続 makes:
     *  "ssh" | "local" | "telnet". */
    private var mode = "ssh"

    /** 2画面 mode (item 189): a setting of this screen,
     *  recorded in the terminal settings file. */
    private var dual = false

    /** In 2画面 mode, which pane takes the input:
     *  0 = the active session (upper), 1 = the second
     *  session (lower). */
    private var focusPane = 0

    /** SSH host keys learned on first connection, keyed
     *  "user@host:port" -> fingerprint (item 157). */
    private var knownHosts = JSONObject()

    private lateinit var outputView: TextView
    private lateinit var outputScroll: ScrollView
    private lateinit var outputView2: TextView
    private lateinit var outputScroll2: ScrollView
    private lateinit var paneLabelA: TextView
    private lateinit var paneLabelB: TextView
    private lateinit var paneB: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var input: EditText
    private lateinit var dualButton: Button
    private lateinit var sshModeButton: Button
    private lateinit var localModeButton: Button
    private lateinit var telnetModeButton: Button

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TerminalHub.bind(this)
        loadSettings()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@TerminalActivity).apply {
                text = "ターミナル"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@TerminalActivity).apply {
                text = "SSH設定"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSshSettings() }
            })
            addView(Button(this@TerminalActivity).apply {
                text = "非対応コマンド"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showUnsupported() }
            })
            addView(Button(this@TerminalActivity).apply {
                text = "切替"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSwitcher() }
            })
            addView(Button(this@TerminalActivity).apply {
                text = "出力"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showOutputOps() }
            })
            addView(Button(this@TerminalActivity).apply {
                text = "転送"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showTransfer() }
            })
            addView(Button(this@TerminalActivity).apply {
                text = "履歴"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showHistory() }
            })
            addView(ModeNav.button(this@TerminalActivity))
            addView(Button(this@TerminalActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        // The mode/action row is a ScrollBar (one line,
        // sideways scroll) like the top bars: in a plain
        // row the three weighted action buttons were
        // crushed to a few pixels on a phone-width
        // screen once Telnet joined the mode buttons,
        // and their labels wrapped one character per
        // line (YNGMT's screenshot, 2026-12-08 — the
        // exact failure the scrolling bar exists to
        // prevent). In the ScrollBar the buttons keep
        // their natural width; on a wide screen the
        // weights still spread them across the row.
        root.addView(ScrollBar(this).apply {
            sshModeButton = modeButton("SSH", "ssh")
            localModeButton = modeButton("端末内シェル", "local")
            telnetModeButton = modeButton("Telnet", "telnet")
            addView(sshModeButton)
            addView(localModeButton)
            addView(telnetModeButton)
            addView(plainButton("接続").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener { connect() }
            })
            addView(plainButton("切断").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener { disconnectFocused() }
            })
            dualButton = plainButton("").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(12), dp(6)) }
                setOnClickListener {
                    dual = !dual
                    saveSettings()
                    render()
                }
            }
            addView(dualButton)
        })
        statusView = TextView(this).apply {
            textSize = 13f
            setTextColor(grey)
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        root.addView(statusView)
        // Pane A: the active session. Its label shows
        // only in 2画面 mode.
        paneLabelA = paneLabel { focusPane = 0; render() }
        outputView = outputTextView()
        outputScroll = ScrollView(this).apply {
            addView(outputView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(paneLabelA)
            addView(outputScroll)
        })
        // Pane B: the second session (2画面 mode only).
        paneLabelB = paneLabel { focusPane = 1; render() }
        outputView2 = outputTextView()
        outputScroll2 = ScrollView(this).apply {
            addView(outputView2)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        paneB = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            visibility = View.GONE
            addView(paneLabelB)
            addView(outputScroll2)
        }
        root.addView(paneB)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(keyButton("Esc") {
                focusedSession()?.sendRaw(byteArrayOf(0x1B))
            })
            addView(keyButton("Tab") {
                focusedSession()?.sendRaw(byteArrayOf(0x09))
            })
            addView(keyButton("Ctrl+C") {
                focusedSession()?.sendRaw(byteArrayOf(0x03))
            })
            addView(keyButton("↑") {
                focusedSession()?.sendRaw(escSeq("A"))
            })
            addView(keyButton("↓") {
                focusedSession()?.sendRaw(escSeq("B"))
            })
            addView(keyButton("→") {
                focusedSession()?.sendRaw(escSeq("C"))
            })
            addView(keyButton("←") {
                focusedSession()?.sendRaw(escSeq("D"))
            })
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            ctrlButton = keyButton("Ctrl") {
                ctrlArmed = !ctrlArmed
                render()
            }
            addView(ctrlButton)
            altButton = keyButton("Alt") {
                altArmed = !altArmed
                render()
            }
            addView(altButton)
            addView(keyButton("Home") {
                focusedSession()?.sendRaw(escSeq("H"))
            })
            addView(keyButton("End") {
                focusedSession()?.sendRaw(escSeq("F"))
            })
            addView(keyButton("PgUp") {
                focusedSession()?.sendRaw(escSeq("5~"))
            })
            addView(keyButton("PgDn") {
                focusedSession()?.sendRaw(escSeq("6~"))
            })
            addView(keyButton("Del") {
                focusedSession()?.sendRaw(escSeq("3~"))
            })
            addView(keyButton("Ins") {
                focusedSession()?.sendRaw(escSeq("2~"))
            })
        })
        // F1–F12 ride their own sideways-scrolling row:
        // twelve more weighted buttons would crush the
        // labels on a phone-width screen — the failure
        // the ScrollBar rows above exist to prevent.
        root.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(this@TerminalActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                for (i in 1..12) {
                    addView(keyButton("F$i", 0f) {
                        focusedSession()?.sendRaw(fKeyBytes(i))
                    })
                }
            })
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            input = EditText(this@TerminalActivity).apply {
                hint = "コマンド"
                textSize = 15f
                setTextColor(Color.BLACK)
                // Enter SENDS (the terminal convention);
                // Shift+Enter inserts a newline, so
                // multi-line input can still be composed or
                // pasted with a hardware keyboard (YNGMT's
                // choice, 0.3.51). The 送信 button does the
                // same as Enter. Software keyboards that
                // offer a send action fire it too.
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId ==
                        android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    ) {
                        sendCurrentLine()
                        true
                    } else {
                        false
                    }
                }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
                        (ctrlArmed || altArmed || event.isCtrlPressed)
                    ) {
                        // A hardware letter key with Ctrl
                        // (held, or armed on screen) or an
                        // armed Alt: the control byte goes
                        // out, the letter never lands.
                        sendModified(
                            'a' + (keyCode - KeyEvent.KEYCODE_A),
                            event.isCtrlPressed
                        )
                        true
                    } else if ((keyCode == KeyEvent.KEYCODE_ENTER ||
                            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                        event.action == KeyEvent.ACTION_DOWN &&
                        !event.isShiftPressed
                    ) {
                        sendCurrentLine()
                        true
                    } else {
                        false
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), dp(4), dp(6), dp(8)) }
            }
            addView(input)
            addView(plainButton("送信").apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(6), dp(4), dp(12), dp(8)) }
                setOnClickListener { sendCurrentLine() }
            })
        })
        // The PTY and the screen model follow the
        // panes' measured sizes (see updateEmuSizes).
        outputView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateEmuSizes()
        }
        outputView2.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateEmuSizes()
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(
                s: CharSequence?, start: Int, count: Int, after: Int
            ) {
            }

            override fun onTextChanged(
                s: CharSequence?, start: Int, before: Int, count: Int
            ) {
            }

            override fun afterTextChanged(s: android.text.Editable?) {
                handleBoxChanged(s)
            }
        })
        setContentView(root)
        render()
    }

    /** One special-key button in the rows above the
     *  input box. [weight] 0 keeps the natural width
     *  (the F-key strip, which scrolls sideways). */
    private fun keyButton(
        label: String, weight: Float = 1f, onClick: () -> Unit
    ): Button = Button(this).apply {
        text = label
        textSize = 13f
        maxLines = 1
        setTextColor(Color.BLACK)
        background = null
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), 0, dp(4), 0)
        layoutParams = if (weight > 0f) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        setOnClickListener { onClick() }
    }

    /** "ESC [ …" as bytes (cursor keys, Home/End, the
     *  tilde keys). */
    private fun escSeq(tail: String): ByteArray =
        ("\u001B[" + tail).toByteArray(Charsets.UTF_8)

    /** F1–F4 are the xterm SS3 forms, F5–F12 the CSI
     *  tilde forms. */
    private fun fKeyBytes(n: Int): ByteArray {
        val s = when (n) {
            1 -> "\u001BOP"
            2 -> "\u001BOQ"
            3 -> "\u001BOR"
            4 -> "\u001BOS"
            5 -> "\u001B[15~"
            6 -> "\u001B[17~"
            7 -> "\u001B[18~"
            8 -> "\u001B[19~"
            9 -> "\u001B[20~"
            10 -> "\u001B[21~"
            11 -> "\u001B[23~"
            else -> "\u001B[24~"
        }
        return s.toByteArray(Charsets.UTF_8)
    }

    private fun outputTextView(): TextView = TextView(this).apply {
        textSize = 13f
        setTextColor(Color.BLACK)
        typeface = BundledFonts.terminalTypeface(context)
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }

    /** A pane's name strip in 2画面 mode: tapping it
     *  moves the input to that pane (● = input here). */
    private fun paneLabel(onTap: () -> Unit): TextView = TextView(this).apply {
        textSize = 13f
        setPadding(dp(16), dp(4), dp(16), dp(4))
        visibility = View.GONE
        setOnClickListener { onTap() }
    }

    override fun onResume() {
        super.onResume()
        TerminalHub.uiListener = { render() }
        render()
    }

    override fun onPause() {
        TerminalHub.uiListener = null
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 「ホーム」 goes home: the button used to be a plain
     *  finish(), which lands on whatever screen opened
     *  this one — from the editor's menu that is the
     *  editor, not home. The editor and the calculator
     *  already went home properly; every ホーム button
     *  now does the same (audit 2026-11-29). */
    private fun goHome() {
        val intent = Intent(this, HomeActivity::class.java)
        intent.putExtra(HomeActivity.EXTRA_SHOW_HOME, true)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
        finish()
    }

    /** The session the input goes to: in 2画面 mode the
     *  pane last tapped, otherwise the active session. */
    private fun focusedSession(): TermSession? {
        if (dual && focusPane == 1) {
            TerminalHub.second()?.let { return it }
        }
        return TerminalHub.active()
    }

    // Telnet keystroke streaming: a telnet server of the
    // simple kind (the disaster-report receiver's
    // console) echoes and edits character by character,
    // so the composed line must reach it as typed, not
    // only when 送信 is pressed. The input box mirrors
    // the line the server holds: [telnetMirror] is what
    // the focused telnet session has already been sent,
    // and every edit is forwarded as the difference —
    // appended characters as themselves, deletions as
    // DEL (the server erases one character per DEL).
    private var telnetMirror = ""
    private var telnetFocusSession: TermSession? = null
    private var telnetSuppress = false

    // One-shot Ctrl/Alt (the key rows): armed by their
    // buttons, consumed by the next character sent
    // from the input box — typed on a software
    // keyboard (which commits text, not key events),
    // typed on a hardware keyboard, or streamed to a
    // telnet session. A hardware Ctrl held down works
    // without arming. The buttons show bold while
    // armed, like the mode buttons show the mode.
    private var ctrlArmed = false
    private var altArmed = false
    private lateinit var ctrlButton: Button
    private lateinit var altButton: Button
    /** The input box's text at the last watcher pass:
     *  the append detection for the modifier path. */
    private var lastBoxText = ""
    /** Set while the box is edited by the screen
     *  itself (the modifier path removing the character
     *  it just consumed), so the watcher does not treat
     *  that edit as typing. */
    private var guardBoxEdit = false

    /** Send one character with the armed Ctrl/Alt (or
     *  a hardware Ctrl) applied. Ctrl turns a letter
     *  into its control byte (A=0x01 … Z=0x1A; the same
     *  subtraction covers @ [ \ ] ^ _, space is NUL,
     *  ? is DEL); Alt prefixes ESC. Arming is one-shot:
     *  the character consumes it, modified or not. */
    private fun sendModified(ch: Char, physicalCtrl: Boolean) {
        val ctrl = ctrlArmed || physicalCtrl
        val alt = altArmed
        if (!ctrl && !alt) return
        ctrlArmed = false
        altArmed = false
        val out = mutableListOf<Byte>()
        if (alt) out.add(0x1B)
        var consumed = false
        if (ctrl) {
            val up = ch.uppercaseChar()
            val b = when {
                up in 'A'..'Z' -> up.code - 0x40
                ch in '@'..'_' -> ch.code - 0x40
                ch == ' ' -> 0
                ch == '?' -> 0x7F
                else -> -1
            }
            if (b >= 0) {
                out.add(b.toByte())
                consumed = true
            }
        }
        if (!consumed) {
            for (x in ch.toString().toByteArray(Charsets.UTF_8)) {
                out.add(x)
            }
        }
        focusedSession()?.sendRaw(out.toByteArray())
        render()
    }

    /** The input box changed: the modifier path first
     *  (a character typed with Ctrl/Alt armed leaves as
     *  the modified byte and never stays in the box),
     *  then the telnet streaming pass. */
    private fun handleBoxChanged(s: android.text.Editable?) {
        val now = s?.toString() ?: ""
        if (guardBoxEdit) {
            lastBoxText = now
            return
        }
        val sess = focusedSession()
        if (sess != null && sess.mode != "telnet" &&
            (ctrlArmed || altArmed) &&
            now.length == lastBoxText.length + 1 &&
            now.startsWith(lastBoxText)
        ) {
            val ch = now[now.length - 1]
            guardBoxEdit = true
            input.setText(lastBoxText)
            input.setSelection(lastBoxText.length)
            guardBoxEdit = false
            lastBoxText = lastBoxText
            sendModified(ch, false)
            return
        }
        lastBoxText = now
        onTelnetInputChanged()
    }

    private fun onTelnetInputChanged() {
        val s = focusedSession() ?: return
        if (s.mode != "telnet") return
        if (telnetSuppress) {
            telnetMirror = input.text.toString()
            return
        }
        if (s !== telnetFocusSession) {
            // The box was composed against another
            // session: take its text as the baseline
            // without sending any of it.
            telnetFocusSession = s
            telnetMirror = input.text.toString()
            return
        }
        // While an IME composition is in progress the
        // text is not final (romaji half-converted);
        // forwarding waits for the commit, which arrives
        // as a change with no composing span.
        val text = input.text
        val cs = android.view.inputmethod.BaseInputConnection
            .getComposingSpanStart(text)
        val ce = android.view.inputmethod.BaseInputConnection
            .getComposingSpanEnd(text)
        if (cs >= 0 && ce > cs) return
        val now = text.toString()
        forwardTelnetDiff(s, telnetMirror, now)
        telnetMirror = now
    }

    /** Send the edit that turns [old] into [new] on a
     *  telnet session whose line buffer mirrors [old]. */
    private fun forwardTelnetDiff(s: TermSession, old: String, new: String) {
        when {
            new.startsWith(old) -> {
                val suffix = new.substring(old.length)
                if (suffix.length == 1 && (ctrlArmed || altArmed)) {
                    // A modified character: the control
                    // byte goes out instead of the letter.
                    // The box keeps the letter and the
                    // mirror keeps tracking the box; what
                    // the server does with a control byte
                    // (interrupt, clear) is its own line
                    // state, and the next middle edit
                    // re-sends the box's line whole.
                    sendModified(suffix[0], false)
                } else if (suffix.isNotEmpty()) {
                    s.sendRaw(suffix.toByteArray(Charsets.UTF_8))
                }
            }
            old.startsWith(new) -> {
                val n = old.length - new.length
                if (n > 0) s.sendRaw(ByteArray(n) { 0x7F })
            }
            else -> {
                // A middle edit or a replacement: erase
                // the whole line and send it afresh. The
                // server processes the bytes in order, so
                // its buffer ends up holding [new].
                if (old.isNotEmpty()) {
                    s.sendRaw(ByteArray(old.length) { 0x7F })
                }
                if (new.isNotEmpty()) {
                    s.sendRaw(new.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    /** Record a sent line in the history (newest
     *  last, duplicates moved to the end, capped). */
    private fun recordHistory(line: String) {
        if (line.isBlank()) return
        history.remove(line)
        history.add(line)
        while (history.size > 200) history.removeAt(0)
        saveSettings()
    }

    private fun sendCurrentLine() {
        val s = focusedSession()
        if (s != null && s.mode == "telnet") {
            // The characters have already streamed as
            // typed; Enter only executes. Flush anything
            // the watcher held back (an IME composition
            // committed by the Enter key itself) first.
            if (s === telnetFocusSession) {
                forwardTelnetDiff(s, telnetMirror, input.text.toString())
            } else {
                val line = input.text.toString()
                if (line.isNotEmpty()) {
                    s.sendRaw(line.toByteArray(Charsets.UTF_8))
                }
            }
            s.sendRaw(byteArrayOf(0x0A))
            recordHistory(input.text.toString())
            telnetSuppress = true
            input.text.clear()
            telnetSuppress = false
            telnetMirror = ""
            return
        }
        val line = input.text.toString()
        s?.sendRaw((line + "\n").toByteArray(Charsets.UTF_8))
        if (s != null) recordHistory(line)
        input.text.clear()
    }

    private fun plainButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 15f
        maxLines = 1
        setTextColor(Color.BLACK)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
    }

    private fun modeButton(label: String, value: String): Button = Button(this).apply {
        text = label
        textSize = 14f
        maxLines = 1
        setTextColor(Color.BLACK)
        background = null
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(8), dp(6), dp(0), dp(6)) }
        setOnClickListener {
            if (mode != value) {
                // The kind the NEXT connection takes.
                // Sessions already open are untouched
                // (item 189: several live at once).
                mode = value
                saveSettings()
                render()
            }
        }
    }

    // Set when a connection starts; the first render that
    // finds the session connected moves the cursor into
    // the command field (spec item 99).
    private var focusArmed = false
    // E-ink ghosting control (spec item 99): a render with
    // new output counts as a page turn at most once a
    // second, so EInk escalates to a full refresh on its
    // usual cadence instead of the veil building up.
    private var lastEinkMs = 0L
    private var lastEinkLen = -1

    private fun render() {
        sshModeButton.typeface =
            if (mode == "ssh") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        localModeButton.typeface =
            if (mode == "local") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        telnetModeButton.typeface =
            if (mode == "telnet") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (::ctrlButton.isInitialized) {
            ctrlButton.typeface =
                if (ctrlArmed) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            altButton.typeface =
                if (altArmed) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        // Keep the telnet keystroke mirror aimed at the
        // session the input now goes to: switching panes
        // or sessions re-baselines it on the box's text,
        // so nothing composed elsewhere is ever streamed.
        val fs = focusedSession()
        if (fs !== telnetFocusSession) {
            telnetFocusSession = fs
            telnetMirror = input.text.toString()
        }
        dualButton.text = if (dual) "2画面: ON" else "2画面: OFF"
        val active = TerminalHub.active()
        statusView.text = when {
            active == null -> "未接続"
            TerminalHub.sessions.size > 1 ->
                "（${TerminalHub.activeIndex + 1}/${TerminalHub.sessions.size}）${active.statusText}"
            else -> active.statusText
        }
        val out = active?.outputText() ?: ""
        setPaneText(outputView, active)
        outputScroll.post { outputScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        val dualOn = dual && TerminalHub.sessions.size >= 2
        if (!dualOn && focusPane != 0) focusPane = 0
        paneLabelA.visibility = if (dualOn) View.VISIBLE else View.GONE
        paneB.visibility = if (dualOn) View.VISIBLE else View.GONE
        if (dualOn) {
            val second = TerminalHub.second()
            paneLabelA.text = paneTitle(active, focusPane == 0)
            paneLabelB.text = paneTitle(second, focusPane == 1)
            setPaneText(outputView2, second)
            outputScroll2.post { outputScroll2.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        if (focusArmed && active?.isConnected() == true) {
            focusArmed = false
            input.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (out.length != lastEinkLen && now - lastEinkMs >= 1000L) {
            lastEinkLen = out.length
            lastEinkMs = now
            EInk.notePageTurn(this)
        }
    }

    private fun paneTitle(s: TermSession?, focused: Boolean): String =
        (if (focused) "● " else "○ ") + (s?.label ?: "")

    /** One pane's text: the session's output, with the
     *  block cursor drawn over the character the screen
     *  model reports (black ground, white letter — the
     *  monochrome inverse of the page). Log sessions
     *  have no cursor and show plain text. */
    private fun setPaneText(view: TextView, s: TermSession?) {
        val text = s?.outputText() ?: ""
        val off = s?.cursorOffset() ?: -1
        if (off < 0 || off >= text.length) {
            view.text = text
            return
        }
        val span = android.text.SpannableString(text)
        span.setSpan(
            android.text.style.BackgroundColorSpan(Color.BLACK),
            off, off + 1,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        span.setSpan(
            android.text.style.ForegroundColorSpan(Color.WHITE),
            off, off + 1,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        view.text = span
    }

    /** Feed the panes' measured character sizes to the
     *  sessions they show: the PTY and the screen model
     *  follow the pane, so a full-screen program draws
     *  at the size actually on display. Measured from
     *  the output font: a wide "M" for the column, the
     *  font's line height for the row. */
    private fun updateEmuSizes() {
        fun sizeOf(view: TextView): Pair<Int, Int>? {
            val paint = view.paint
            val charW = paint.measureText("M")
            if (charW <= 0f || view.width <= 0 || view.height <= 0) {
                return null
            }
            val fm = paint.fontMetrics
            val lineH = fm.descent - fm.ascent + fm.leading
            if (lineH <= 0f) return null
            val cols = ((view.width - view.paddingLeft - view.paddingRight) / charW).toInt()
            val rows = ((view.height - view.paddingTop - view.paddingBottom) / lineH).toInt()
            return cols to rows
        }
        sizeOf(outputView)?.let { (c, r) ->
            TerminalHub.active()?.setSize(c, r)
        }
        if (dual) {
            sizeOf(outputView2)?.let { (c, r) ->
                TerminalHub.second()?.setSize(c, r)
            }
        }
    }

    private fun connect() {
        if (TerminalHub.sessions.size >= TerminalHub.MAX_SESSIONS) {
            Toast.makeText(
                this, "接続は最大で${TerminalHub.MAX_SESSIONS}つまでです",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        focusArmed = true
        updateEmuSizes()
        if (mode == "local") {
            TerminalHub.connectLocal()
        } else if (mode == "telnet") {
            // The destination list is shared with SSH
            // (the same profiles, in SSH設定): a telnet
            // destination uses the profile's host and
            // port — 23 when the port is left empty —
            // and none of its SSH credentials.
            val p = profiles.getOrNull(activeProfile)
            if (p == null || p.host.isEmpty()) {
                Toast.makeText(this, "SSH設定でホストを指定してください", Toast.LENGTH_LONG).show()
                showSshSettings()
                return
            }
            TerminalHub.connectTelnet(p.host, p.port.ifEmpty { "23" })
        } else {
            val p = profiles.getOrNull(activeProfile)
            if (p == null || p.host.isEmpty() || p.user.isEmpty()) {
                Toast.makeText(this, "SSH設定でホストとユーザーを指定してください", Toast.LENGTH_LONG).show()
                showSshSettings()
                return
            }
            val hostKeyId = "${p.user}@${p.host}:${p.port}"
            val fwd = if (p.forward.isBlank()) null
                else parseForwardSpec(p.forward)
            if (p.forward.isNotBlank() && fwd == null) {
                Toast.makeText(
                    this,
                    "ポート転送の指定が不正なため、転送なしで接続します",
                    Toast.LENGTH_LONG
                ).show()
            }
            TerminalHub.connectSsh(
                p.host, p.port, p.user, p.sshPass, p.keyPem, p.keyPass,
                knownHosts.optString(hostKeyId), fwd
            ) { fp ->
                // First sight of this host: remember its key
                // so a later change is caught (trust on
                // first use, item 157).
                knownHosts.put(hostKeyId, fp)
                saveSettings()
            }
        }
        render()
    }

    /** 切断 ends the session the input is aimed at (in
     *  2画面 mode, the focused pane's session). */
    private fun disconnectFocused() {
        val s = focusedSession() ?: return
        TerminalHub.disconnectSession(s)
        focusPane = 0
        render()
    }

    /** 切替: choose which session the (upper) screen
     *  shows. Every session stays connected. */
    private fun showSwitcher() {
        val sessions = TerminalHub.sessions
        if (sessions.isEmpty()) {
            Toast.makeText(this, "接続がありません", Toast.LENGTH_SHORT).show()
            return
        }
        val names = sessions.mapIndexed { i, s ->
            "${i + 1}. ${s.label}（${s.statusText}）"
        }
        AlertDialog.Builder(this)
            .setTitle("切り替え")
            .setItems(names.toTypedArray()) { _, which ->
                TerminalHub.setActive(which)
                focusPane = 0
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** 非対応コマンド: what this terminal still
     *  cannot show, listed next to SSH設定. SSH sessions
     *  reproduce the screen (cursor movement, the
     *  alternate screen, scrolling regions), so
     *  full-screen programs — vi, less, top, tmux —
     *  work there. The local shell and Telnet stay
     *  line-based. As support lands in later versions,
     *  entries leave the list. */
    private fun showUnsupported() {
        AlertDialog.Builder(this)
            .setTitle("非対応コマンド")
            .setMessage(
                "SSH接続では画面の制御コードを再現するため、全画面プログラム（vi、less、top、tmuxなど）も使えます。" +
                    "端末内シェルとTelnetは行単位の表示のままです。" +
                    "まだ正しく表示できないものは次のとおりです。\n\n" +
                    UNSUPPORTED_COMMANDS.joinToString("、")
            )
            .setPositiveButton("閉じる", null)
            .show()
    }

    // ---- output: copy, search, save ----

    private var searchQuery = ""
    private var searchPos = 0

    /** 出力: work on the focused session's displayed
     *  output — copy it, search it, or save it to a
     *  file in the SCRIPTORIUM folder. For an SSH
     *  session the text is the screen model's
     *  scrollback plus the current screen. */
    private fun showOutputOps() {
        val s = focusedSession()
        if (s == null) {
            Toast.makeText(this, "接続がありません", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("出力（${s.label}）")
            .setItems(
                arrayOf(
                    "出力をコピー", "出力を検索",
                    "ログをファイルに保存"
                )
            ) { _, which ->
                when (which) {
                    0 -> {
                        val cm = getSystemService(CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "terminal", s.outputText()
                            )
                        )
                        Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
                    }
                    1 -> promptSearch()
                    2 -> saveLog(s)
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun promptSearch() {
        val field = EditText(this).apply {
            setText(searchQuery)
            setTextColor(Color.BLACK)
            hint = "検索する文字列"
        }
        AlertDialog.Builder(this)
            .setTitle("出力を検索")
            .setView(field)
            .setPositiveButton("検索") { _, _ ->
                val q = field.text.toString()
                if (q.isNotEmpty()) doSearch(q)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Find the next occurrence after the last one
     *  (the same query continues; a new query starts
     *  from the top) and scroll the focused pane to
     *  its line. */
    private fun doSearch(q: String) {
        val s = focusedSession() ?: return
        val text = s.outputText()
        if (q != searchQuery) {
            searchQuery = q
            searchPos = 0
        }
        var idx = text.indexOf(q, searchPos)
        if (idx < 0 && searchPos > 0) {
            searchPos = 0
            idx = text.indexOf(q, 0)
        }
        if (idx < 0) {
            Toast.makeText(this, "見つかりません: $q", Toast.LENGTH_SHORT).show()
            return
        }
        searchPos = idx + q.length
        val toSecond = dual && focusPane == 1
        val view = if (toSecond) outputView2 else outputView
        val scroll = if (toSecond) outputScroll2 else outputScroll
        val line = text.substring(0, idx).count { it == '\n' }
        scroll.post {
            scroll.scrollTo(
                0,
                (line * view.lineHeight - view.paddingTop)
                    .coerceAtLeast(0)
            )
        }
        Toast.makeText(
            this, "見つかりました（もう一度検索すると次へ）",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun saveLog(s: TermSession) {
        val name = "terminal-log-" +
            java.text.SimpleDateFormat(
                "yyyyMMdd-HHmmss", java.util.Locale.US
            ).format(java.util.Date()) + ".txt"
        val text = s.outputText()
        Thread {
            val ok = try {
                val f = File(Storage.docsDir(this), name)
                f.writeText(text, Charsets.UTF_8)
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) "保存しました: $name" else "保存できませんでした",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    // ---- SFTP transfer ----

    /** The remote path asked for before a download's
     *  save picker opens. */
    private var pendingDownloadRemote = ""

    /** The session 転送 was opened for: the file
     *  picker's result comes back later, and the
     *  transfer must go to the session the dialog
     *  named — not to whatever session happens to be
     *  focused by then. */
    private var transferSession: TermSession? = null

    /** 転送: one file each way over SFTP on the
     *  focused SSH session's connection. */
    private fun showTransfer() {
        val s = focusedSession()
        if (s == null || !s.isSshConnected()) {
            Toast.makeText(
                this, "SSH接続中ではありません", Toast.LENGTH_SHORT
            ).show()
            return
        }
        transferSession = s
        AlertDialog.Builder(this)
            .setTitle("ファイル転送（${s.label}）")
            .setItems(arrayOf("ファイルを送る", "ファイルを受ける")) { _, which ->
                if (which == 0) {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    startActivityForResult(intent, REQ_PICK_UPLOAD)
                } else {
                    promptText("受けるファイル（サーバー上のパス）", "") { remote ->
                        if (remote.isBlank()) return@promptText
                        pendingDownloadRemote = remote
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/octet-stream"
                            putExtra(
                                Intent.EXTRA_TITLE,
                                remote.substringAfterLast('/')
                                    .ifEmpty { "download.bin" }
                            )
                        }
                        startActivityForResult(intent, REQ_PICK_DOWNLOAD)
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** A one-line text prompt. */
    private fun promptText(
        title: String, initial: String, onOk: (String) -> Unit
    ) {
        val field = EditText(this).apply {
            setText(initial)
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(field)
            .setPositiveButton("OK") { _, _ ->
                onOk(field.text.toString().trim())
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun displayName(uri: android.net.Uri): String {
        var name = ""
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(
                    android.provider.OpenableColumns.DISPLAY_NAME
                )
                if (idx >= 0 && c.moveToFirst()) {
                    name = c.getString(idx) ?: ""
                }
            }
        } catch (e: Exception) {
        }
        return name.ifEmpty { "upload.bin" }
    }

    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val s = transferSession ?: return
        if (requestCode == REQ_PICK_UPLOAD) {
            promptText("送り先（サーバー上のパス）", displayName(uri)) { remote ->
                if (remote.isBlank()) return@promptText
                Thread {
                    val ch = s.openSftp()
                    val ok = if (ch == null) {
                        false
                    } else {
                        try {
                            val ins = contentResolver.openInputStream(uri)
                            if (ins == null) {
                                false
                            } else {
                                ins.use { ch.put(it, remote) }
                                true
                            }
                        } catch (e: Exception) {
                            false
                        } finally {
                            try { ch.disconnect() } catch (e: Exception) {
                            }
                        }
                    }
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (ok) "送りました: $remote" else "送れませんでした",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.start()
            }
        } else if (requestCode == REQ_PICK_DOWNLOAD) {
            val remote = pendingDownloadRemote
            if (remote.isBlank()) return
            Thread {
                val ch = s.openSftp()
                val ok = if (ch == null) {
                    false
                } else {
                    try {
                        val outs = contentResolver.openOutputStream(uri)
                        if (outs == null) {
                            false
                        } else {
                            outs.use { ch.get(remote, it) }
                            true
                        }
                    } catch (e: Exception) {
                        false
                    } finally {
                        try { ch.disconnect() } catch (e: Exception) {
                        }
                    }
                }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) "受けました: $remote" else "受けられませんでした",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
        }
    }

    // ---- history and snippets ----

    /** 履歴: the snippets and the sent-line history.
     *  Tapping one inserts it into the input box (on a
     *  telnet session the streaming pass sends it as
     *  typed). 管理 adds/deletes snippets and clears
     *  the history. */
    private fun showHistory() {
        val labels = mutableListOf<String>()
        val inserts = mutableListOf<String>()
        for (sn in snippets) {
            labels.add("定型文: ${sn.name}")
            inserts.add(sn.text)
        }
        for (h in history.asReversed()) {
            labels.add(h)
            inserts.add(h)
        }
        if (labels.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("履歴")
                .setMessage("まだ履歴も定型文もありません。送った行がここに溜まります。")
                .setNeutralButton("管理") { _, _ -> showHistoryManage() }
                .setPositiveButton("閉じる", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("履歴（タップで入力欄へ）")
            .setItems(labels.toTypedArray()) { _, which ->
                insertIntoInput(inserts[which])
            }
            .setNeutralButton("管理") { _, _ -> showHistoryManage() }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun insertIntoInput(text: String) {
        val start = input.selectionStart.coerceAtLeast(0)
        input.text.insert(start, text)
        input.requestFocus()
    }

    private fun showHistoryManage() {
        AlertDialog.Builder(this)
            .setTitle("管理")
            .setItems(
                arrayOf("定型文を追加", "定型文を削除", "履歴をすべて消す")
            ) { _, which ->
                when (which) {
                    0 -> showSnippetAdd()
                    1 -> showSnippetDelete()
                    2 -> {
                        history.clear()
                        saveSettings()
                        Toast.makeText(this, "履歴を消しました", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showSnippetAdd() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val fName = EditText(this).apply {
            hint = "名前"
            setTextColor(Color.BLACK)
        }
        val fText = EditText(this).apply {
            hint = "本文"
            setTextColor(Color.BLACK)
            minLines = 2
        }
        layout.addView(fName)
        layout.addView(fText)
        AlertDialog.Builder(this)
            .setTitle("定型文を追加")
            .setView(layout)
            .setPositiveButton("保存") { _, _ ->
                val name = fName.text.toString().trim()
                val text = fText.text.toString()
                if (name.isEmpty() || text.isEmpty()) {
                    Toast.makeText(this, "名前と本文を入れてください", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                snippets.add(Snippet(name, text))
                if (saveSettings()) {
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showSnippetDelete() {
        if (snippets.isEmpty()) {
            Toast.makeText(this, "定型文がありません", Toast.LENGTH_SHORT).show()
            return
        }
        val names = snippets.map { it.name }
        AlertDialog.Builder(this)
            .setTitle("定型文を削除")
            .setItems(names.toTypedArray()) { _, which ->
                snippets.removeAt(which)
                saveSettings()
                Toast.makeText(this, "削除しました", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- settings (this mode's own, recorded) ----

    private fun settingsFile(): File = File(filesDir, "terminal.json")

    private fun loadSettings() {
        try {
            val bytes = Storage.stateBytesMigrating(this, "terminal.json", settingsFile())
                ?: return
            val o = JSONObject(bytes.toString(Charsets.UTF_8))
            knownHosts = o.optJSONObject("knownHosts") ?: JSONObject()
            mode = o.optString("mode", "ssh")
            dual = o.optBoolean("dual", false)
            val arr = o.optJSONArray("profiles")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val po = arr.optJSONObject(i) ?: continue
                    profiles.add(
                        SshProfile(
                            name = po.optString("name"),
                            host = po.optString("host"),
                            port = po.optString("port", "22"),
                            user = po.optString("user"),
                            sshPass = po.optString("sshPass"),
                            keyPem = po.optString("keyPem"),
                            keyPass = po.optString("keyPass"),
                            forward = po.optString("forward")
                        )
                    )
                }
            } else if (o.has("host")) {
                // The pre-189 single destination becomes
                // the first profile, unchanged.
                profiles.add(
                    SshProfile(
                        host = o.optString("host"),
                        port = o.optString("port", "22"),
                        user = o.optString("user"),
                        sshPass = o.optString("sshPass"),
                        keyPem = o.optString("keyPem"),
                        keyPass = o.optString("keyPass")
                    )
                )
            }
            for (p in profiles) {
                if (p.name.isEmpty()) p.name = "${p.user}@${p.host}"
            }
            val harr = o.optJSONArray("history")
            if (harr != null) {
                for (i in 0 until harr.length()) {
                    val h = harr.optString(i)
                    if (h.isNotEmpty()) history.add(h)
                }
            }
            val sarr = o.optJSONArray("snippets")
            if (sarr != null) {
                for (i in 0 until sarr.length()) {
                    val so = sarr.optJSONObject(i) ?: continue
                    snippets.add(
                        Snippet(so.optString("name"), so.optString("text"))
                    )
                }
            }
            activeProfile = o.optInt("activeProfile", 0)
                .coerceIn(0, maxOf(0, profiles.size - 1))
        } catch (e: Exception) {
        }
    }

    /** True when the settings were written: the caller
     *  used to toast 保存しました unconditionally while this
     *  swallowed every failure (audit 2026-11-29). */
    private fun saveSettings(): Boolean {
        return try {
            val o = JSONObject()
            val arr = JSONArray()
            for (p in profiles) {
                arr.put(JSONObject().apply {
                    put("name", p.name)
                    put("host", p.host)
                    put("port", p.port)
                    put("user", p.user)
                    put("sshPass", p.sshPass)
                    put("keyPem", p.keyPem)
                    put("keyPass", p.keyPass)
                    put("forward", p.forward)
                })
            }
            o.put("profiles", arr)
            o.put("history", JSONArray().apply {
                for (h in history) put(h)
            })
            o.put("snippets", JSONArray().apply {
                for (sn in snippets) {
                    put(JSONObject().apply {
                        put("name", sn.name)
                        put("text", sn.text)
                    })
                }
            })
            o.put("activeProfile", activeProfile)
            o.put("mode", mode)
            o.put("dual", dual)
            o.put("knownHosts", knownHosts)
            Storage.writeStateBytes(this, "terminal.json", o.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            false
        }
    }

    /** SSH設定: the list of saved destinations. Choosing
     *  one makes it the destination of the next 接続;
     *  編集 opens its form (or a new one). */
    private fun showSshSettings() {
        if (profiles.isEmpty()) {
            showProfileForm(null)
            return
        }
        val names = profiles.map { it.name } + "＋ 新規追加"
        var sel = activeProfile
        AlertDialog.Builder(this)
            .setTitle("SSH設定（接続先）")
            .setSingleChoiceItems(names.toTypedArray(), sel) { _, which ->
                sel = which
            }
            .setPositiveButton("この接続先を使う") { _, _ ->
                if (sel in profiles.indices) {
                    activeProfile = sel
                    if (saveSettings()) {
                        Toast.makeText(this, "接続先: ${profiles[sel].name}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNeutralButton("編集") { _, _ ->
                showProfileForm(if (sel in profiles.indices) sel else null)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** The form for one destination (index null = new). */
    private fun showProfileForm(index: Int?) {
        val cur = index?.let { profiles.getOrNull(it) } ?: SshProfile()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(label: String, value: String, lines: Int = 1): EditText {
            layout.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grey)
            })
            val input = EditText(this).apply {
                setText(value)
                setTextColor(Color.BLACK)
                if (lines > 1) minLines = lines
            }
            layout.addView(input)
            return input
        }
        val fName = field("名前（接続先の呼び名）", cur.name)
        val fHost = field("ホスト（Tailscaleのアドレスも可）", cur.host)
        val fPort = field("ポート", cur.port)
        val fUser = field("ユーザー", cur.user)
        val fPass = field("パスワード（鍵を使う場合は空欄）", cur.sshPass)
        val fKey = field("秘密鍵（PEMを貼り付け、パスワード認証なら空欄）", cur.keyPem, 4)
        val fKeyPass = field("鍵のパスフレーズ（あれば）", cur.keyPass)
        val fForward = field(
            "ポート転送（任意。書式: この端末のポート:転送先ホスト:転送先ポート。例 2323:192.168.10.101:23）",
            cur.forward
        )
        layout.addView(TextView(this).apply {
            text = "ホスト鍵は初回接続時に覚え、次回から変わっていないか照合します（変わっていたら接続を中止します）。サーバーの鍵を作り直したときは「ホスト鍵を忘れる」で覚え直せます。"
            textSize = 12f
            setTextColor(grey)
        })
        // Deleting closes the form: the profile it was
        // editing is gone, so a later 保存 on the same
        // form would write into a detached object and
        // report success for a save that went nowhere.
        var formDialog: AlertDialog? = null
        if (index != null) {
            layout.addView(Button(this).apply {
                text = "この接続先を削除"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    profiles.removeAt(index)
                    if (activeProfile >= profiles.size) {
                        activeProfile = maxOf(0, profiles.size - 1)
                    }
                    saveSettings()
                    Toast.makeText(this@TerminalActivity, "削除しました", Toast.LENGTH_SHORT).show()
                    formDialog?.dismiss()
                }
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (index == null) "接続先を追加" else "接続先を編集")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                cur.host = fHost.text.toString().trim()
                cur.port = fPort.text.toString().trim().ifEmpty { "22" }
                cur.user = fUser.text.toString().trim()
                cur.name = fName.text.toString().trim()
                    .ifEmpty { "${cur.user}@${cur.host}" }
                cur.sshPass = fPass.text.toString()
                cur.keyPem = fKey.text.toString().trim()
                cur.keyPass = fKeyPass.text.toString()
                cur.forward = fForward.text.toString().trim()
                if (index == null) {
                    profiles.add(cur)
                    activeProfile = profiles.size - 1
                }
                if (saveSettings()) {
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("やめる", null)
            .setNeutralButton("ホスト鍵を忘れる") { _, _ ->
                val h = fHost.text.toString().trim()
                val p = fPort.text.toString().trim().ifEmpty { "22" }
                val u = fUser.text.toString().trim()
                knownHosts.remove("$u@$h:$p")
                if (saveSettings()) {
                    Toast.makeText(this, "ホスト鍵を忘れました。次回接続時に覚え直します", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
        formDialog = dialog
    }

    companion object {
        /** What the terminal still cannot show. SSH
         *  sessions run the screen model (TerminalEmu),
         *  so full-screen programs work there; what
         *  remains is mc, whose display leans on
         *  features the model does not reproduce. When
         *  one becomes usable it leaves this list. */
        val UNSUPPORTED_COMMANDS = listOf("mc")

        /** File-picker request codes (SFTP transfer). */
        const val REQ_PICK_UPLOAD = 4101
        const val REQ_PICK_DOWNLOAD = 4102
    }
}

/** One parsed port-forwarding spec: connections to
 *  this device's [localPort] are carried over the SSH
 *  connection to [host]:[remotePort]. */
data class ForwardSpec(
    val localPort: Int,
    val host: String,
    val remotePort: Int
)

/** Parse a profile's forwarding spec,
 *  "localPort:host:remotePort" (for example
 *  "2323:192.168.10.101:23"). Null when the text is
 *  not exactly that: three colon-separated parts, a
 *  port number at each end (1..65535), and a non-empty
 *  host between them. Mirrors tests/forward_parse.py. */
fun parseForwardSpec(text: String): ForwardSpec? {
    val parts = text.trim().split(":")
    if (parts.size != 3) return null
    val local = parts[0].trim().toIntOrNull() ?: return null
    val host = parts[1].trim()
    val remote = parts[2].trim().toIntOrNull() ?: return null
    if (local !in 1..65535 || remote !in 1..65535) return null
    if (host.isEmpty() || host.any { it.isWhitespace() }) return null
    return ForwardSpec(local, host, remote)
}

/**
 * The terminal sessions, held independently of the
 * screen so app switching cannot drop them (item 189:
 * several at once, switched from the screen; each keeps
 * its own output, which accumulates while another
 * session is on display).
 */
object TerminalHub {

    const val MAX_SESSIONS = 6

    val sessions = mutableListOf<TermSession>()
    var activeIndex = 0
    var uiListener: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private var appContext: Context? = null

    fun bind(context: Context) {
        appContext = context.applicationContext
    }

    /** Sessions still holding a connection (or still
     *  establishing one): the foreground service keeps
     *  the process alive for these (item 215). */
    fun anyAlive(): Boolean = sessions.any { !it.ended }

    fun active(): TermSession? = sessions.getOrNull(activeIndex)

    /** The session shown in the lower pane in 2画面
     *  mode: the next one after the active session. */
    fun second(): TermSession? =
        if (sessions.size < 2) null else sessions[(activeIndex + 1) % sessions.size]

    fun setActive(index: Int) {
        if (index in sessions.indices) {
            activeIndex = index
            notifyUi()
        }
    }

    fun notifyUi() {
        mainHandler.post {
            MonitorService.syncKeepAlive(appContext)
            uiListener?.invoke()
        }
    }

    /** A label not already taken by a live session:
     *  the second shell to the same host is "… (2)". */
    private fun uniqueLabel(base: String): String {
        if (sessions.none { it.label == base }) return base
        var n = 2
        while (sessions.any { it.label == "$base ($n)" }) n++
        return "$base ($n)"
    }

    fun connectLocal(): TermSession {
        val s = TermSession(uniqueLabel("端末内シェル"), "local")
        sessions.add(s)
        activeIndex = sessions.size - 1
        s.startLocal()
        notifyUi()
        return s
    }

    fun connectSsh(
        host: String, port: String, user: String,
        sshPass: String, keyPem: String, keyPass: String,
        knownFingerprint: String = "",
        forward: ForwardSpec? = null,
        onHostKeyLearned: (String) -> Unit = {}
    ): TermSession {
        val s = TermSession(uniqueLabel("$user@$host"), "ssh")
        sessions.add(s)
        activeIndex = sessions.size - 1
        s.startSsh(host, port, user, sshPass, keyPem, keyPass, knownFingerprint, forward, onHostKeyLearned)
        notifyUi()
        return s
    }

    fun connectTelnet(host: String, port: String): TermSession {
        val s = TermSession(uniqueLabel("telnet $host:$port"), "telnet")
        sessions.add(s)
        activeIndex = sessions.size - 1
        s.startTelnet(host, port)
        notifyUi()
        return s
    }

    fun disconnectSession(s: TermSession) {
        val idx = sessions.indexOf(s)
        if (idx < 0) return
        s.disconnect()
        sessions.removeAt(idx)
        if (sessions.isEmpty()) {
            activeIndex = 0
        } else if (activeIndex > idx) {
            activeIndex--
        } else if (activeIndex >= sessions.size) {
            activeIndex = sessions.size - 1
        }
        notifyUi()
    }
}

/** One connection: its streams, its output buffer and
 *  its reader thread. What TerminalHub used to hold for
 *  the single session, one per connection now. */
class TermSession(val label: String, val mode: String) {

    @Volatile var statusText = "未接続"

    /** True once this session's connection is over —
     *  ended by 切断， dropped by the far end, or never
     *  established. The foreground service holds the
     *  process for sessions that are not ended
     *  (item 215). */
    @Volatile var ended = false

    private var session: Session? = null
    private var channel: ChannelShell? = null
    private var sshOut: OutputStream? = null
    private var process: Process? = null
    private var shellOut: OutputStream? = null
    private var socket: Socket? = null
    private var telnetOut: OutputStream? = null
    // Telnet writes (the user's keystrokes and the
    // negotiation answers alike) go through one queue so
    // their order on the wire is the order they were
    // issued in: sendRaw's thread-per-call would let two
    // fast keystrokes overtake each other.
    private var telnetWriter: ExecutorService? = null
    // The reader loop's generation: disconnecting and
    // reconnecting quickly used to let the OLD reader
    // thread wake up, see the shared "running" flag the
    // NEW loop had set, stamp the new session 切断されま
    // した and then clear the flag — killing the new
    // session silently. Each loop now owns a generation
    // number and only the current generation may touch
    // the status or keep reading (audit 2026-11-28).
    @Volatile private var generation = 0

    private val strip = AnsiStrip()
    private val output = StringBuilder()

    /** The screen model for SSH sessions (the only
     *  kind with a PTY): output feeds it instead of the
     *  log buffer, and the display shows its rendered
     *  screen. Local and telnet sessions keep the log
     *  buffer — the local shell has no PTY to size, and
     *  the telnet console is line-based by design. All
     *  access is synchronized on the model itself: the
     *  reader thread feeds it while the screen renders
     *  it. */
    var emu: TermEmu? = null
        private set

    /** The last size the screen asked for; a session
     *  created before its pane is measured starts at
     *  80x24 and is resized when the pane reports. */
    @Volatile private var wantCols = 80
    @Volatile private var wantRows = 24

    /** The pane's size, in characters: resize the
     *  screen model and tell the shell's PTY. Repeated
     *  calls with the same size do nothing. */
    fun setSize(cols: Int, rows: Int) {
        val c = cols.coerceIn(20, 300)
        val r = rows.coerceIn(5, 200)
        if (c == wantCols && r == wantRows && emu != null) return
        wantCols = c
        wantRows = r
        emu?.let { synchronized(it) { it.resize(c, r) } }
        try {
            channel?.setPtySize(c, r, c * 8, r * 16)
        } catch (e: Exception) {
        }
    }

    fun outputText(): String {
        emu?.let { return synchronized(it) { it.renderText() } }
        return synchronized(output) { output.toString() }
    }

    /** Where the block cursor goes in [outputText],
     *  or -1 when there is none (log sessions, or the
     *  program hid the cursor). */
    fun cursorOffset(): Int {
        emu?.let { return synchronized(it) { it.cursorOffset() } }
        return -1
    }

    /** A note from this side (connected, cut off, a
     *  host-key refusal): into the screen model as
     *  printed text on an emulated session, into the
     *  log otherwise. */
    private fun note(text: String) {
        val e = emu
        if (e != null) {
            synchronized(e) { e.feed(text.replace("\n", "\r\n")) }
        } else {
            appendOut(text)
        }
    }

    fun isConnected(): Boolean =
        session != null || process != null || socket != null

    /** An SSH session is open (the shell may still be
     *  connecting; SFTP rides the same connection). */
    fun isSshConnected(): Boolean = session != null

    /** Open an SFTP channel on this session's
     *  connection, or null when there is none. The
     *  caller disconnects the channel when done. */
    fun openSftp(): ChannelSftp? {
        val s = session ?: return null
        return try {
            val ch = s.openChannel("sftp") as ChannelSftp
            ch.connect()
            ch
        } catch (e: Exception) {
            null
        }
    }

    private fun appendOut(text: String) {
        synchronized(output) {
            output.append(text)
            if (output.length > 200_000) {
                val cut = output.indexOf("\n", output.length - 200_000)
                output.delete(0, if (cut > 0) cut + 1 else output.length - 200_000)
            }
        }
    }

    private fun notifyUi() = TerminalHub.notifyUi()

    fun startLocal() {
        statusText = "起動しています…"
        notifyUi()
        Thread {
            try {
                val p = ProcessBuilder("/system/bin/sh")
                    .redirectErrorStream(true)
                    .start()
                process = p
                shellOut = p.outputStream
                statusText = "端末内シェル（/system/bin/sh）"
                appendOut("（端末内シェルを開始しました）\n")
                notifyUi()
                readLoop(InputStreamReader(p.inputStream, Charsets.UTF_8))
            } catch (e: Exception) {
                ended = true
                statusText = "起動できません: ${e.message}"
                notifyUi()
            }
        }.start()
    }

    fun startSsh(
        host: String, port: String, user: String,
        sshPass: String, keyPem: String, keyPass: String,
        knownFingerprint: String = "",
        forward: ForwardSpec? = null,
        onHostKeyLearned: (String) -> Unit = {}
    ) {
        statusText = "接続しています… $host"
        notifyUi()
        Thread {
            // The screen model exists from the start of
            // an SSH session, so this side's own notes
            // (and a host-key refusal, which never opens
            // a shell) have a screen to land on. Its
            // device-status answers go back as raw bytes.
            val e = TermEmu(wantCols, wantRows)
            e.respond = { resp ->
                sendRaw(resp.toByteArray(Charsets.UTF_8))
            }
            emu = e
            try {
                val jsch = JSch()
                val s = jsch.getSession(user, host, port.toIntOrNull() ?: 22)
                if (keyPem.isNotBlank()) {
                    jsch.addIdentity(
                        "key",
                        keyPem.toByteArray(Charsets.UTF_8),
                        null,
                        if (keyPass.isEmpty()) null else keyPass.toByteArray(Charsets.UTF_8)
                    )
                } else if (sshPass.isNotEmpty()) {
                    s.setPassword(sshPass)
                }
                s.setConfig("StrictHostKeyChecking", "no")
                s.connect(15_000)
                // Trust on first use (item 157): JSch's own
                // checking stays off, but the fingerprint is
                // compared with the one learned on the first
                // connection. A changed key stops the session
                // before any shell opens — the old behaviour
                // accepted every key silently and only
                // displayed the fingerprint.
                val fp = try { s.hostKey?.getFingerPrint(jsch) ?: "" } catch (e: Exception) { "" }
                if (fp.isNotEmpty() && knownFingerprint.isNotEmpty() && fp != knownFingerprint) {
                    try { s.disconnect() } catch (e: Exception) {
                    }
                    ended = true
                    statusText = "ホスト鍵が前回と違います（接続を中止しました）"
                    note(
                        "（ホスト鍵の指紋が前回接続時と異なります: $fp。" +
                            "サーバーの鍵が作り直されたか、別の中継が入っている可能性があります。" +
                            "心当たりがある場合は、SSH設定の「ホスト鍵を忘れる」で覚え直してください）\n"
                    )
                    notifyUi()
                } else {
                    if (fp.isNotEmpty() && knownFingerprint.isEmpty()) {
                        try {
                            onHostKeyLearned(fp)
                        } catch (e: Exception) {
                        }
                    }
                    session = s
                    // The profile's port forwarding, if
                    // any: a failure is reported on the
                    // screen and the shell still opens —
                    // the connection itself was asked
                    // for, the forward is an addition.
                    if (forward != null) {
                        try {
                            s.setPortForwardingL(
                                forward.localPort, forward.host,
                                forward.remotePort
                            )
                            note(
                                "（ポート転送を開始しました: この端末の" +
                                    "${forward.localPort}番 → " +
                                    "${forward.host}:${forward.remotePort}）\n"
                            )
                        } catch (e: Exception) {
                            note("（ポート転送を開始できませんでした: ${e.message}）\n")
                        }
                    }
                    val ch = s.openChannel("shell") as ChannelShell
                    ch.setPtyType("xterm")
                    ch.setPtySize(wantCols, wantRows, wantCols * 8, wantRows * 16)
                    val reader = InputStreamReader(ch.inputStream, Charsets.UTF_8)
                    sshOut = ch.outputStream
                    channel = ch
                    ch.connect()
                    statusText = "SSH接続中: $user@$host" +
                        if (fp.isNotEmpty()) "　鍵指紋: $fp" else ""
                    note("（接続しました）\n")
                    notifyUi()
                    readLoop(reader)
                }
            } catch (e: Exception) {
                ended = true
                statusText = "接続できません: ${e.message}"
                notifyUi()
            }
        }.start()
    }

    /** Plain TCP (telnet) to a host:port. The stream is
     *  filtered by [TelnetInputStream], which consumes
     *  the negotiation bytes and answers them minimally;
     *  what reaches the display is the server's text as
     *  UTF-8, and the server does all the echoing — this
     *  side never echoes locally. */
    fun startTelnet(host: String, port: String) {
        statusText = "接続しています… $host"
        notifyUi()
        Thread {
            try {
                val sock = Socket()
                sock.connect(
                    InetSocketAddress(host, port.toIntOrNull() ?: 23),
                    15_000
                )
                socket = sock
                telnetOut = sock.outputStream
                telnetWriter = Executors.newSingleThreadExecutor()
                statusText = "Telnet接続中: $host:$port"
                appendOut("（接続しました）\n")
                notifyUi()
                val filtered = TelnetInputStream(
                    BufferedInputStream(sock.inputStream)
                ) { response -> writeTelnet(response) }
                readLoop(InputStreamReader(filtered, Charsets.UTF_8))
            } catch (e: Exception) {
                ended = true
                statusText = "接続できません: ${e.message}"
                notifyUi()
            }
        }.start()
    }

    /** One queued write to the telnet socket: user
     *  keystrokes and negotiation answers share the
     *  queue, so the wire order is the issue order. */
    private fun writeTelnet(bytes: ByteArray) {
        val w = telnetWriter ?: return
        try {
            w.execute {
                try {
                    val out = telnetOut ?: return@execute
                    out.write(bytes)
                    out.flush()
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
            // The queue is shut down (disconnect raced us).
        }
    }

    fun disconnect() {
        ended = true
        generation++
        try { channel?.disconnect() } catch (e: Exception) {
        }
        try { session?.disconnect() } catch (e: Exception) {
        }
        try { process?.destroy() } catch (e: Exception) {
        }
        try { socket?.close() } catch (e: Exception) {
        }
        try { telnetWriter?.shutdownNow() } catch (e: Exception) {
        }
        channel = null
        session = null
        sshOut = null
        process = null
        shellOut = null
        socket = null
        telnetOut = null
        telnetWriter = null
        statusText = "未接続"
    }

    private fun readLoop(reader: InputStreamReader) {
        val gen = ++generation
        val buf = CharArray(4096)
        try {
            while (gen == generation) {
                val n = reader.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val chunk = String(buf, 0, n)
                val e = emu
                if (e != null) {
                    synchronized(e) { e.feed(chunk) }
                } else {
                    val cleaned = strip.feed(chunk)
                    if (cleaned.isNotEmpty()) appendOut(cleaned)
                }
                notifyUi()
            }
        } catch (e: Exception) {
        }
        // A stale loop (this session was disconnected on
        // purpose) leaves quietly.
        if (gen == generation) {
            ended = true
            statusText = "切断されました"
            note("\n（切断されました）\n")
            notifyUi()
        }
    }

    fun sendRaw(bytes: ByteArray) {
        if (mode == "telnet") {
            // Keystrokes go one by one, in order (see
            // telnetWriter).
            writeTelnet(bytes)
            return
        }
        val out = sshOut ?: shellOut ?: return
        Thread {
            try {
                out.write(bytes)
                out.flush()
            } catch (e: Exception) {
            }
        }.start()
    }
}

/**
 * ANSI escape stripping state machine; mirrors
 * tests/ansi_strip.py (battery passing, chunk-safe).
 */
class AnsiStrip {

    private var state = NORMAL

    fun feed(text: String): String {
        val out = StringBuilder()
        for (ch in text) {
            val o = ch.code
            when (state) {
                NORMAL -> {
                    if (ch == ESC) state = ESC_STATE
                    else if (ch != '\r') out.append(ch)
                }
                ESC_STATE -> {
                    state = when (ch) {
                        '[' -> CSI
                        ']' -> OSC
                        '(', ')' -> CHARSET
                        else -> NORMAL
                    }
                }
                CSI -> {
                    if (o in 0x40..0x7E) state = NORMAL
                }
                OSC -> {
                    if (ch == BEL) state = NORMAL
                    else if (ch == ESC) state = OSC_ESC
                }
                OSC_ESC -> {
                    state = if (ch == '\\') NORMAL else OSC
                }
                CHARSET -> {
                    state = NORMAL
                }
            }
        }
        return out.toString()
    }

    companion object {
        private const val NORMAL = 0
        private const val ESC_STATE = 1
        private const val CSI = 2
        private const val OSC = 3
        private const val OSC_ESC = 4
        private const val CHARSET = 5
        private const val ESC = '\u001B'
        private const val BEL = '\u0007'
    }
}

/**
 * Telnet negotiation filter (RFC 854): wraps the raw
 * socket stream and removes the IAC command sequences,
 * so none of them reach the display as garbage. The
 * answers are the minimal refusals — WILL is answered
 * DONT, DO is answered WONT, everything else is consumed
 * silently — delivered through [respond] as they arise.
 * A doubled IAC in the data is one literal 0xFF byte.
 * Subnegotiations are consumed through their closing
 * IAC SE. The state persists across reads, so a sequence
 * split across packets is still one sequence.
 * Mirrors tests/telnet_filter.py.
 */
class TelnetInputStream(
    private val raw: InputStream,
    private val respond: (ByteArray) -> Unit
) : InputStream() {

    private var state = DATA
    private var eof = false

    /** The next data byte (0..255), or -1 at the end of
     *  the stream. Negotiation bytes are consumed — and
     *  answered — on the way. */
    private fun nextByte(): Int {
        while (true) {
            val c = raw.read()
            if (c < 0) {
                eof = true
                return -1
            }
            when (state) {
                DATA -> {
                    if (c == IAC) state = CMD
                    else return c
                }
                CMD -> {
                    state = when (c) {
                        IAC -> {
                            // A doubled IAC is one
                            // literal 0xFF data byte.
                            state = DATA
                            return IAC
                        }
                        WILL -> OPT_WILL
                        WONT -> OPT_QUIET
                        DO -> OPT_DO
                        DONT -> OPT_QUIET
                        SB -> IN_SB
                        else -> DATA // a two-byte command
                    }
                }
                OPT_WILL -> {
                    respond(byteArrayOf(IAC.toByte(), DONT.toByte(), c.toByte()))
                    state = DATA
                }
                OPT_DO -> {
                    respond(byteArrayOf(IAC.toByte(), WONT.toByte(), c.toByte()))
                    state = DATA
                }
                OPT_QUIET -> {
                    state = DATA
                }
                IN_SB -> {
                    if (c == IAC) state = SB_IAC
                }
                SB_IAC -> {
                    state = if (c == SE) DATA else IN_SB
                }
            }
        }
    }

    override fun read(): Int = nextByte()

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var n = 0
        while (n < len) {
            // After the first byte, keep filling only
            // while more input is already at hand (or a
            // negotiation is mid-sequence): a reader must
            // see the greeting promptly, not when the
            // next packet happens to arrive.
            if (n > 0 && state == DATA && raw.available() == 0) break
            val c = nextByte()
            if (c < 0) break
            b[off + n] = c.toByte()
            n++
        }
        return if (n > 0) n else if (eof) -1 else 0
    }

    override fun close() {
        raw.close()
    }

    companion object {
        private const val DATA = 0
        private const val CMD = 1
        private const val OPT_WILL = 2
        private const val OPT_DO = 3
        private const val OPT_QUIET = 4
        private const val IN_SB = 5
        private const val SB_IAC = 6

        private const val IAC = 255
        private const val SE = 240
        private const val SB = 250
        private const val WILL = 251
        private const val WONT = 252
        private const val DO = 253
        private const val DONT = 254
    }
}
