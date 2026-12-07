package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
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
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream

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
 * The display is a simple text view: ANSI escape
 * sequences are stripped by the AnsiStrip state
 * machine (mirrors tests/ansi_strip.py), so
 * full-screen programs do not render — line-based
 * work is the intended use, and the 非対応コマンド
 * button next to SSH設定 lists what does not work.
 * The USB serial console is a separate screen.
 */
class TerminalActivity : Activity() {

    /** One saved SSH destination. */
    private data class SshProfile(
        var name: String = "",
        var host: String = "",
        var port: String = "22",
        var user: String = "",
        var sshPass: String = "",
        var keyPem: String = "",
        var keyPass: String = ""
    )

    private val profiles = mutableListOf<SshProfile>()
    private var activeProfile = 0

    /** Which kind the next 接続 makes: "ssh" | "local". */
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

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            addView(ModeNav.button(this@TerminalActivity))
            addView(Button(this@TerminalActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            sshModeButton = modeButton("SSH", "ssh")
            localModeButton = modeButton("端末内シェル", "local")
            addView(sshModeButton)
            addView(localModeButton)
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
            for ((label, bytes) in listOf(
                "Esc" to byteArrayOf(0x1B),
                "Tab" to byteArrayOf(0x09),
                "Ctrl+C" to byteArrayOf(0x03),
                "↑" to byteArrayOf(0x1B, '['.code.toByte(), 'A'.code.toByte()),
                "↓" to byteArrayOf(0x1B, '['.code.toByte(), 'B'.code.toByte()),
                "→" to byteArrayOf(0x1B, '['.code.toByte(), 'C'.code.toByte()),
                "←" to byteArrayOf(0x1B, '['.code.toByte(), 'D'.code.toByte())
            )) {
                addView(Button(this@TerminalActivity).apply {
                    text = label
                    textSize = 13f
                    setTextColor(Color.BLACK)
                    background = null
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(dp(4), 0, dp(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { focusedSession()?.sendRaw(bytes) }
                })
            }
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
                    if ((keyCode == KeyEvent.KEYCODE_ENTER ||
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
        setContentView(root)
        render()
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

    private fun sendCurrentLine() {
        val line = input.text.toString()
        focusedSession()?.sendRaw((line + "\n").toByteArray(Charsets.UTF_8))
        input.text.clear()
    }

    private fun plainButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.BLACK)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
    }

    private fun modeButton(label: String, value: String): Button = Button(this).apply {
        text = label
        textSize = 14f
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
        dualButton.text = if (dual) "2画面: ON" else "2画面: OFF"
        val active = TerminalHub.active()
        statusView.text = when {
            active == null -> "未接続"
            TerminalHub.sessions.size > 1 ->
                "（${TerminalHub.activeIndex + 1}/${TerminalHub.sessions.size}）${active.statusText}"
            else -> active.statusText
        }
        val out = active?.outputText() ?: ""
        outputView.text = out
        outputScroll.post { outputScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        val dualOn = dual && TerminalHub.sessions.size >= 2
        if (!dualOn && focusPane != 0) focusPane = 0
        paneLabelA.visibility = if (dualOn) View.VISIBLE else View.GONE
        paneB.visibility = if (dualOn) View.VISIBLE else View.GONE
        if (dualOn) {
            val second = TerminalHub.second()
            paneLabelA.text = paneTitle(active, focusPane == 0)
            paneLabelB.text = paneTitle(second, focusPane == 1)
            outputView2.text = second?.outputText() ?: ""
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

    private fun connect() {
        if (TerminalHub.sessions.size >= TerminalHub.MAX_SESSIONS) {
            Toast.makeText(
                this, "接続は最大で${TerminalHub.MAX_SESSIONS}つまでです",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        focusArmed = true
        if (mode == "local") {
            TerminalHub.connectLocal()
        } else {
            val p = profiles.getOrNull(activeProfile)
            if (p == null || p.host.isEmpty() || p.user.isEmpty()) {
                Toast.makeText(this, "SSH設定でホストとユーザーを指定してください", Toast.LENGTH_LONG).show()
                showSshSettings()
                return
            }
            val hostKeyId = "${p.user}@${p.host}:${p.port}"
            TerminalHub.connectSsh(
                p.host, p.port, p.user, p.sshPass, p.keyPem, p.keyPass,
                knownHosts.optString(hostKeyId)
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

    /** 非対応コマンド (item 189): what this terminal
     *  cannot show, listed next to SSH設定. As support
     *  lands in later versions, entries leave the list. */
    private fun showUnsupported() {
        AlertDialog.Builder(this)
            .setTitle("非対応コマンド")
            .setMessage(
                "このターミナルは全画面表示の制御コード（ANSIエスケープシーケンス）を処理しないため、" +
                    "次のコマンドは正しく表示されません。行単位のコマンドは使えます。" +
                    "対応できたものから、この一覧から消えていきます。\n\n" +
                    UNSUPPORTED_COMMANDS.joinToString("、")
            )
            .setPositiveButton("閉じる", null)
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
                            keyPass = po.optString("keyPass")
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
                })
            }
            o.put("profiles", arr)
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
        /** Full-screen programs the ANSI-stripping
         *  display cannot render (item 189). When one
         *  becomes usable it leaves this list. */
        val UNSUPPORTED_COMMANDS = listOf(
            "vi", "vim", "nvim", "nano", "emacs",
            "top", "htop", "less", "more",
            "tmux", "screen", "mc", "watch"
        )
    }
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
        mainHandler.post { uiListener?.invoke() }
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
        onHostKeyLearned: (String) -> Unit = {}
    ): TermSession {
        val s = TermSession(uniqueLabel("$user@$host"), "ssh")
        sessions.add(s)
        activeIndex = sessions.size - 1
        s.startSsh(host, port, user, sshPass, keyPem, keyPass, knownFingerprint, onHostKeyLearned)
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

    private var session: Session? = null
    private var channel: ChannelShell? = null
    private var sshOut: OutputStream? = null
    private var process: Process? = null
    private var shellOut: OutputStream? = null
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

    fun outputText(): String = synchronized(output) { output.toString() }

    fun isConnected(): Boolean = session != null || process != null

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
                statusText = "起動できません: ${e.message}"
                notifyUi()
            }
        }.start()
    }

    fun startSsh(
        host: String, port: String, user: String,
        sshPass: String, keyPem: String, keyPass: String,
        knownFingerprint: String = "",
        onHostKeyLearned: (String) -> Unit = {}
    ) {
        statusText = "接続しています… $host"
        notifyUi()
        Thread {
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
                    statusText = "ホスト鍵が前回と違います（接続を中止しました）"
                    appendOut(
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
                    val ch = s.openChannel("shell") as ChannelShell
                    ch.setPtyType("xterm")
                    ch.setPtySize(80, 24, 640, 480)
                    val reader = InputStreamReader(ch.inputStream, Charsets.UTF_8)
                    sshOut = ch.outputStream
                    channel = ch
                    ch.connect()
                    statusText = "SSH接続中: $user@$host" +
                        if (fp.isNotEmpty()) "　鍵指紋: $fp" else ""
                    appendOut("（接続しました）\n")
                    notifyUi()
                    readLoop(reader)
                }
            } catch (e: Exception) {
                statusText = "接続できません: ${e.message}"
                notifyUi()
            }
        }.start()
    }

    fun disconnect() {
        generation++
        try { channel?.disconnect() } catch (e: Exception) {
        }
        try { session?.disconnect() } catch (e: Exception) {
        }
        try { process?.destroy() } catch (e: Exception) {
        }
        channel = null
        session = null
        sshOut = null
        process = null
        shellOut = null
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
                val cleaned = strip.feed(String(buf, 0, n))
                if (cleaned.isNotEmpty()) appendOut(cleaned)
                notifyUi()
            }
        } catch (e: Exception) {
        }
        // A stale loop (this session was disconnected on
        // purpose) leaves quietly.
        if (gen == generation) {
            statusText = "切断されました"
            appendOut("\n（切断されました）\n")
            notifyUi()
        }
    }

    fun sendRaw(bytes: ByteArray) {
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
