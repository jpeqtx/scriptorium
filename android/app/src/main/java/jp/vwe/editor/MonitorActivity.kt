package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * MQTT monitoring screen. The connections themselves live in
 * MonitorService / MonitorHub (background monitoring); this
 * screen manages PROFILES — several brokers can be connected
 * at once — and shows the selected profile's live log. Closing
 * this screen disconnects nothing.
 */
class MonitorActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var profileView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView

    private var profiles: MutableList<MqttProfile> = ArrayList()
    private var currentId: String = ""

    // Channel filter for the log view: ALL, or the checked
    // connections only — merged chronologically either way.
    private var filterAll = true
    private val filterIds = HashSet<String>()

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    private val current: MqttProfile?
        get() = profiles.firstOrNull { it.id == currentId } ?: profiles.firstOrNull()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Monitoring: the device must not sleep while
        // this screen watches (YNGMT, 0.3.51).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        profiles = MqttProfiles.load(this)
        currentId = Prefs.get(this)
            .getString("mqtt_current_profile", "") ?: ""
        if (profiles.none { it.id == currentId }) {
            currentId = profiles.firstOrNull()?.id ?: ""
        }
        val prefs = Prefs.get(this)
        filterAll = prefs.getBoolean("mqtt_filter_all", true)
        filterIds.addAll(prefs.getStringSet("mqtt_filter_ids", emptySet()) ?: emptySet())
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@MonitorActivity).apply {
                text = "MQTT監視"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@MonitorActivity).apply {
                text = "表示"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showDisplayMenu() }
            })
            addView(Button(this@MonitorActivity).apply {
                text = "設定"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSettings() }
            })
            addView(Button(this@MonitorActivity).apply {
                text = "ルール"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showRules() }
            })
            addView(Button(this@MonitorActivity).apply {
                text = "Meshtastic"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    startActivity(Intent(this@MonitorActivity, MeshtasticActivity::class.java))
                }
            })
            addView(ModeNav.button(this@MonitorActivity))
            addView(Button(this@MonitorActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        profileView = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(6), dp(16), dp(6))
            setOnClickListener { showProfiles() }
        }
        root.addView(profileView)
        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(2), dp(16), dp(6))
        }
        root.addView(statusView)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(plainButton("接続").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), dp(6), dp(6), dp(6)) }
                setOnClickListener { connectCurrent() }
            })
            addView(plainButton("切断").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener {
                    current?.let { MonitorHub.disconnectMqtt(this@MonitorActivity, it.id) }
                    render()
                }
            })
            addView(plainButton("ログ消去").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(12), dp(6)) }
                setOnClickListener {
                    // Clear the logs of everything currently shown.
                    val targets = if (filterAll) profiles else profiles.filter { it.id in filterIds }
                    for (prof in targets) {
                        val s = MonitorHub.sessions["mqtt:" + prof.id]
                        if (s != null) synchronized(s.logEntries) { s.logEntries.clear() }
                    }
                    render()
                }
            })
        })
        logView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.BLACK)
            typeface = BundledFonts.terminalTypeface(context)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        logScroll = ScrollView(this).apply {
            addView(logView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(logScroll)
        setContentView(root)
        render()
    }

    // Incoming messages used to re-render the whole log
    // on EVERY message: on a busy broker that is a full
    // text rebuild hundreds of times a minute, on an
    // e-paper screen that cannot show the difference.
    // Renders coalesce to at most one per 600 ms; the
    // user's own actions still render at once (audit
    // 2026-11-28).
    private val renderHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var renderQueued = false

    private fun scheduleRender() {
        if (renderQueued) return
        renderQueued = true
        renderHandler.postDelayed({
            renderQueued = false
            render()
        }, 600)
    }

    override fun onResume() {
        super.onResume()
        MonitorHub.uiListener = { scheduleRender() }
        render()
    }

    override fun onPause() {
        MonitorHub.uiListener = null
        renderHandler.removeCallbacksAndMessages(null)
        renderQueued = false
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

    private fun plainButton(label: String): Button = Button(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.BLACK)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.BLACK)
        }
    }

    private fun sessionOf(p: MqttProfile): MonitorSession? =
        MonitorHub.sessions["mqtt:" + p.id]

    private fun render() {
        val p = current
        profileView.text = "プロファイル: ${p?.name ?: "（なし）"}（タップで切替・管理）"
        val sb = StringBuilder()
        for (prof in profiles) {
            val s = sessionOf(prof)
            val state = when {
                s == null || !s.wantConnected -> "未接続"
                s.connected -> "接続中"
                else -> "再接続待ち"
            }
            sb.append("${prof.name}: $state")
            if (s != null && s.messageCount > 0) sb.append(" 受信${s.messageCount}件")
            if (s != null && s.hitCount > 0) sb.append(" ルール一致${s.hitCount}件")
            sb.append("\n")
        }
        sb.append(
            "このプロファイル: " +
                (if (p == null || p.host.isEmpty()) "（設定からブローカーを指定）"
                else "${p.host}:${p.port}　トピック ${p.topics.size}件　ルール ${p.rules.count { it.enabled }}件有効")
        )
        sb.append(
            if (filterAll) "表示: ALL（全接続先）"
            else "表示: ${filterIds.size}件の接続先"
        )
        statusView.text = sb.toString()
        val lines = MonitorHub.mergedMqttLog(
            if (filterAll) null else filterIds,
            Prefs.get(this)
                .getBoolean("mqtt_timestamps", true)
        )
        logView.text = lines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // ---- channel filter ----

    private fun showDisplayMenu() {
        AlertDialog.Builder(this)
            .setTitle("表示")
            .setItems(arrayOf("接続先で絞り込む", "タイムスタンプ")) { _, which ->
                if (which == 0) showFilter() else showTimestampDialog()
            }
            .show()
    }

    private fun showTimestampDialog() {
        val prefs = Prefs.get(this)
        val checked = booleanArrayOf(prefs.getBoolean("mqtt_timestamps", true))
        AlertDialog.Builder(this)
            .setTitle("タイムスタンプ")
            .setMultiChoiceItems(arrayOf("受信時刻を表示する"), checked) { _, _, isChecked ->
                checked[0] = isChecked
            }
            .setPositiveButton("適用") { _, _ ->
                prefs.edit().putBoolean("mqtt_timestamps", checked[0]).apply()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showFilter() {
        val labels = arrayOf("ALL（すべて）") + profiles.map { it.name }
        val checked = BooleanArray(labels.size) { i ->
            i == 0 && filterAll || i > 0 && profiles[i - 1].id in filterIds
        }
        AlertDialog.Builder(this)
            .setTitle("表示する接続先")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("適用") { _, _ ->
                filterAll = checked[0]
                filterIds.clear()
                if (!filterAll) {
                    for (i in profiles.indices) {
                        if (checked[i + 1]) filterIds.add(profiles[i].id)
                    }
                }
                Prefs.get(this).edit()
                    .putBoolean("mqtt_filter_all", filterAll)
                    .putStringSet("mqtt_filter_ids", HashSet(filterIds))
                    .apply()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- profiles ----

    private fun showProfiles() {
        val labels = profiles.map { p ->
            val s = sessionOf(p)
            val state = when {
                s == null || !s.wantConnected -> "未接続"
                s.connected -> "接続中"
                else -> "再接続待ち"
            }
            (if (p.id == current?.id) "● " else "○ ") + p.name + "（$state）"
        }
        AlertDialog.Builder(this)
            .setTitle("プロファイルを選ぶ")
            .setItems(labels.toTypedArray()) { _, which ->
                currentId = profiles[which].id
                Prefs.get(this).edit()
                    .putString("mqtt_current_profile", currentId).apply()
                render()
            }
            .setNeutralButton("新規作成") { _, _ -> createProfile() }
            .setPositiveButton("名前変更") { _, _ -> renameProfile() }
            .setNegativeButton("削除") { _, _ -> deleteProfile() }
            .show()
    }

    private fun createProfile() {
        val input = EditText(this).apply {
            hint = "プロファイルの名前"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("プロファイルを作成")
            .setView(input)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                    .ifEmpty { "プロファイル${profiles.size + 1}" }
                val p = MqttProfile(MqttProfiles.newId(), name)
                profiles.add(p)
                MqttProfiles.save(this, profiles)
                currentId = p.id
                render()
                showSettings()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun renameProfile() {
        val p = current ?: return
        val input = EditText(this).apply {
            setText(p.name)
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("名前を変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    p.name = name
                    sessionOf(p)?.title = name
                    MqttProfiles.save(this, profiles)
                    render()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun deleteProfile() {
        val p = current ?: return
        if (profiles.size <= 1) {
            Toast.makeText(this, "最後のプロファイルは削除できません", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setMessage("「${p.name}」を削除しますか？接続中なら切断されます")
            .setPositiveButton("削除する") { _, _ ->
                MonitorHub.disconnectMqtt(this, p.id)
                MonitorHub.sessions.remove("mqtt:" + p.id)
                profiles.remove(p)
                MqttProfiles.save(this, profiles)
                currentId = profiles.first().id
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- connection ----

    private fun connectCurrent() {
        val p = current ?: return
        if (p.host.isEmpty()) {
            Toast.makeText(this, "設定からブローカーを指定してください", Toast.LENGTH_LONG).show()
            showSettings()
            return
        }
        if (p.topics.isEmpty()) {
            Toast.makeText(this, "設定から購読トピックを追加してください", Toast.LENGTH_LONG).show()
            showSettings()
            return
        }
        MonitorHub.connectMqtt(this, p)
        render()
    }

    /** After a settings/rules change, a live session reconnects
     *  so the new configuration applies at once. */
    private fun applyToLiveSession() {
        val p = current ?: return
        MqttProfiles.save(this, profiles)
        val s = sessionOf(p)
        if (s != null && s.wantConnected) {
            MonitorHub.connectMqtt(this, p)
        }
        render()
    }

    // ---- settings ----

    private fun showSettings() {
        val p = current ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(label: String, value: String): EditText {
            layout.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grey)
            })
            val input = EditText(this).apply {
                setText(value)
                setTextColor(Color.BLACK)
            }
            layout.addView(input)
            return input
        }
        val fHost = field("ブローカー（ホスト名）", p.host)
        val fPort = field("ポート", p.port)
        val tlsBox = CheckBox(this).apply {
            text = "TLS（暗号化）を使う"
            isChecked = p.tls
            setTextColor(Color.BLACK)
        }
        layout.addView(tlsBox)
        val fUser = field("ユーザー名（必要な場合）", p.username)
        val fPass = field("パスワード（必要な場合）", p.password)
        val fTopics = field("購読トピック（1行に1つ、+ と # が使えます）", p.topics.joinToString("\n"))
        fTopics.minLines = 3
        AlertDialog.Builder(this)
            .setTitle("「${p.name}」の設定")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                p.host = fHost.text.toString().trim()
                p.port = fPort.text.toString().trim().ifEmpty { "1883" }
                p.tls = tlsBox.isChecked
                p.username = fUser.text.toString().trim()
                p.password = fPass.text.toString()
                p.topics.clear()
                p.topics.addAll(
                    fTopics.text.toString().split("\n")
                        .map { it.trim() }.filter { it.isNotEmpty() }
                )
                applyToLiveSession()
            }
            .setNeutralButton("Meshtastic公開ブローカー") { _, _ ->
                p.host = "mqtt.meshtastic.org"
                p.port = "1883"
                p.tls = false
                if (p.topics.isEmpty()) p.topics.add("msh/JP/#")
                applyToLiveSession()
                Toast.makeText(
                    this,
                    "ホストとトピックを設定しました（認証情報が必要な場合は設定で追加してください）",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- rules ----

    private fun showRules() {
        val p = current ?: return
        val labels = p.rules.map {
            (if (it.enabled) "有効 " else "無効 ") + it.name + " — " + MonitorRules.describe(it)
        } + "ルールを追加"
        AlertDialog.Builder(this)
            .setTitle("ルール（一致したメッセージを記録します）")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == p.rules.size) addRule() else showRuleActions(which)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showRuleActions(index: Int) {
        val p = current ?: return
        val rule = p.rules[index]
        AlertDialog.Builder(this)
            .setTitle(rule.name)
            .setItems(arrayOf(if (rule.enabled) "無効にする" else "有効にする", "削除する")) { _, which ->
                if (which == 0) {
                    rule.enabled = !rule.enabled
                } else {
                    p.rules.removeAt(index)
                }
                applyToLiveSession()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun addRule() {
        val p = current ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(label: String, hint: String): EditText {
            layout.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grey)
            })
            val input = EditText(this).apply {
                this.hint = hint
                setTextColor(Color.BLACK)
            }
            layout.addView(input)
            return input
        }
        val fName = field("ルール名", "例: 温度異常")
        val fTopic = field("トピックパターン", "例: sensors/#、home/+/temp")
        val kindBox = arrayOf("always", "contains", "regex", "json")
        val kindNames = arrayOf("すべて一致", "文字列を含む", "正規表現", "JSONの値で比較")
        var kind = "always"
        val kindButton = Button(this).apply {
            text = "条件: すべて一致"
            setTextColor(Color.BLACK)
            background = null
            setOnClickListener {
                AlertDialog.Builder(this@MonitorActivity)
                    .setTitle("条件の種類")
                    .setItems(kindNames) { _, w ->
                        kind = kindBox[w]
                        text = "条件: ${kindNames[w]}"
                    }
                    .show()
            }
        }
        layout.addView(kindButton)
        val fText = field("文字列 / 正規表現", "contains・regex のとき")
        val fJsonField = field("JSONフィールド", "例: temp、data.value")
        val fJsonOpValue = field("比較（演算子と値）", "例: > 30、= error")
        AlertDialog.Builder(this)
            .setTitle("ルールを追加")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("追加") { _, _ ->
                val name = fName.text.toString().trim()
                val topic = fTopic.text.toString().trim()
                if (name.isEmpty() || topic.isEmpty()) {
                    Toast.makeText(this, "名前とトピックが必要です", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val rule = MonitorRules.Rule(name, topic, kind, fText.text.toString())
                if (kind == "json") {
                    rule.jsonField = fJsonField.text.toString().trim()
                    val ov = fJsonOpValue.text.toString().trim()
                    val opMatch = Regex("""^(>=|<=|<>|=|<|>)\s*(.*)$""").find(ov)
                    if (opMatch != null) {
                        rule.jsonOp = opMatch.groupValues[1]
                        rule.jsonValue = opMatch.groupValues[2]
                    }
                }
                p.rules.add(rule)
                applyToLiveSession()
            }
            .setNegativeButton("やめる", null)
            .show()
    }
}
