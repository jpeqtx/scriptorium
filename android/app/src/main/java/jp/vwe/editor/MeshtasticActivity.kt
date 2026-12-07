package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Meshtastic monitoring screen (spec item B12). The connection
 * lives in MonitorService / MonitorHub (background monitoring);
 * this screen configures the broker and the EIGHT channel
 * slots (0-7, each with its own name and key, all active at
 * once) and shows the decoded layered packets. Closing this
 * screen disconnects nothing.
 */
class MeshtasticActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var scroll: ScrollView

    private var config: MeshConfig = MeshConfig()

    // Channel filter: ALL, or the checked slots only (slot -1
    // in the set means "channels matching no slot").
    private var filterAll = true
    private val filterSlots = HashSet<Int>()

    // Packet-kind display switches. Text messages are the
    // default; telemetry and the rest are opt-in.
    private var showText = true
    private var showNodeinfo = false
    private var showPosition = false
    private var showTelemetry = false
    private var showOtherKinds = false
    private var showTimestamps = true
    private var showDestination = true
    private var showKindName = true
    private var showChannel = true
    // Node name style: long (default) or short (item 180).
    private var nameStyleShort = false

    // Virtual own node sending (item 202): the compose row
    // exists only while sending is enabled.
    private lateinit var composeBox: LinearLayout
    private lateinit var sendInput: EditText
    private lateinit var sendChannelButton: Button
    private var sendSlot = 0

    // Monitor-row element order (item 208): the
    // reader's own order of the three header
    // elements; the body is not one of them and
    // always comes last.
    private var elemOrder: List<String> =
        listOf("time", "channel", "sender")

    private val grey = Color.rgb(0x77, 0x77, 0x77)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Monitoring: the device must not sleep while
        // this screen watches (YNGMT, 0.3.51).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        config = MeshSettings.load(this)
        val prefs = Prefs.get(this)
        filterAll = prefs.getBoolean("mesh_filter_all", true)
        filterSlots.addAll(
            (prefs.getStringSet("mesh_filter_slots", emptySet()) ?: emptySet())
                .mapNotNull { it.toIntOrNull() }
        )
        showText = prefs.getBoolean("mesh_show_text", true)
        showNodeinfo = prefs.getBoolean("mesh_show_nodeinfo", false)
        showPosition = prefs.getBoolean("mesh_show_position", false)
        showTelemetry = prefs.getBoolean("mesh_show_telemetry", false)
        showOtherKinds = prefs.getBoolean("mesh_show_other", false)
        showTimestamps = prefs.getBoolean("mesh_timestamps", true)
        showDestination = prefs.getBoolean("mesh_show_dest", true)
        showKindName = prefs.getBoolean("mesh_show_kindname", true)
        showChannel = prefs.getBoolean("mesh_show_channel", true)
        nameStyleShort = prefs.getBoolean("mesh_name_short", false)
        sendSlot = prefs.getInt("mesh_send_slot", 0)
        elemOrder = parseElemOrder(
            prefs.getString("mesh_elem_order", null)
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@MeshtasticActivity).apply {
                text = "Meshtastic\nMQTT"
                textSize = 20f
                setLineSpacing(0f, 0.8f)
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@MeshtasticActivity).apply {
                text = "表示"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showDisplayMenu() }
            })
            addView(Button(this@MeshtasticActivity).apply {
                text = "設定"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSettings() }
            })
            addView(Button(this@MeshtasticActivity).apply {
                text = "チャンネル"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showChannelSlots() }
            })
            addView(Button(this@MeshtasticActivity).apply {
                text = "監視"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener {
                    startActivity(Intent(this@MeshtasticActivity, MonitorActivity::class.java))
                }
            })
            addView(ModeNav.button(this@MeshtasticActivity))
            addView(Button(this@MeshtasticActivity).apply {
                text = "ホーム"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { goHome() }
            })
        })
        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.BLACK)
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        root.addView(statusView)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(plainButton("接続").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), dp(6), dp(6), dp(6)) }
                setOnClickListener {
                    MonitorHub.connectMesh(this@MeshtasticActivity, config)
                    render()
                }
            })
            addView(plainButton("切断").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener {
                    MonitorHub.disconnectMesh(this@MeshtasticActivity)
                    render()
                }
            })
            addView(plainButton("ログ消去").apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(12), dp(6)) }
                setOnClickListener {
                    // View only: dedupe state and node names
                    // are kept, as on the MQTT screen.
                    MonitorHub.sessions["mesh"]?.let { s ->
                        synchronized(s.meshRows) { s.meshRows.clear() }
                        synchronized(s.logEntries) { s.logEntries.clear() }
                    }
                    render()
                }
            })
        })
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll = ScrollView(this).apply {
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(scroll)
        composeBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(6), dp(12), dp(6))
            sendChannelButton = Button(this@MeshtasticActivity).apply {
                setTextColor(Color.BLACK)
                setOnClickListener { showSendChannelPicker() }
            }
            addView(sendChannelButton)
            sendInput = EditText(this@MeshtasticActivity).apply {
                setTextColor(Color.BLACK)
                hint = "メッセージ"
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            addView(sendInput)
            addView(Button(this@MeshtasticActivity).apply {
                text = "送信"
                setTextColor(Color.BLACK)
                setOnClickListener { sendCurrentText() }
            })
        }
        root.addView(composeBox)
        setContentView(root)
        render()
    }

    // Same render coalescing as the MQTT screen: mesh
    // traffic re-renders at most twice a second or so,
    // not per packet (audit 2026-11-28).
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

    private fun render() {
        val s = MonitorHub.sessions["mesh"]
        val connected = s?.connected == true
        val active = s?.wantConnected == true
        val enabledSlots = config.slots.count { it.enabled && it.name.isNotEmpty() }
        statusView.text = buildString {
            append(
                when {
                    connected -> "接続中"
                    active -> "再接続待ち"
                    else -> "未接続"
                }
            )
            append("　${config.host}　購読: ${config.topic}")
            append("　チャンネル ${enabledSlots}枠有効")
            append(
                if (filterAll) "　表示: ALL"
                else "　表示: ${filterSlots.size}枠"
            )
            if (s != null && s.messageCount > 0) {
                append("　受信 ${s.messageCount}件（復号 ${s.decodedCount}件）")
            }
        }
        composeBox.visibility =
            if (config.ownSendEnabled) View.VISIBLE else View.GONE
        if (config.ownSendEnabled) {
            val slotName = config.slots.getOrNull(sendSlot)?.name
                ?.ifEmpty { "未設定" } ?: "未設定"
            sendChannelButton.text = "送信先: $slotName"
        }
        listBox.removeAllViews()
        if (s == null) {
            listBox.addView(note("まだ接続していません"))
            return
        }
        val allRows = synchronized(s.meshRows) { ArrayList(s.meshRows) }
        val names = synchronized(s) { HashMap(s.nodeNames) }
        val shortNames = synchronized(s) { HashMap(s.nodeShortNames) }
        val logs = synchronized(s.logEntries) { s.logEntries.map { it.second } }
        for (line in logs.takeLast(3)) {
            listBox.addView(note(line))
        }
        // Chronological order, oldest first — the same rule as
        // the MQTT view. The deque holds newest first, so the
        // visible rows are its reverse, after filtering.
        val rows = allRows.filter {
            (filterAll || it.slot in filterSlots) && kindVisible(it.kind)
        }.reversed()
        if (rows.isEmpty()) {
            listBox.addView(
                note(if (allRows.isEmpty()) "パケットを待っています" else "表示対象のパケットがありません")
            )
        }
        for (row in rows) {
            listBox.addView(rowView(row, names, shortNames))
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // ---- channel filter ----

    private fun showDisplayMenu() {
        AlertDialog.Builder(this)
            .setTitle("表示")
            .setItems(
                arrayOf(
                    "チャンネルで絞り込む", "表示する種類とタイムスタンプ",
                    "ノード名の表示", "要素の並び順"
                )
            ) { _, which ->
                when (which) {
                    0 -> showFilter()
                    1 -> showKindFilter()
                    2 -> showNameStyleDialog()
                    else -> showOrderDialog()
                }
            }
            .show()
    }

    private fun showNameStyleDialog() {
        AlertDialog.Builder(this)
            .setTitle("ノード名の表示")
            .setSingleChoiceItems(
                arrayOf("ロングネーム", "ショートネーム"),
                if (nameStyleShort) 1 else 0
            ) { dialog, which ->
                nameStyleShort = which == 1
                Prefs.get(this).edit()
                    .putBoolean("mesh_name_short", nameStyleShort)
                    .apply()
                dialog.dismiss()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** Stored-order parser (item 208): unknown
     *  keys are dropped and missing elements are
     *  appended in the default order, so a stored
     *  value can never lose an element. */
    private fun parseElemOrder(stored: String?): List<String> {
        val known = listOf("time", "channel", "sender")
        val picked = (stored ?: "").split(",")
            .map { it.trim() }.filter { it in known }.distinct()
        return picked + known.filter { it !in picked }
    }

    /** The ordering dialog (item 208): the three
     *  header elements in their current order; one
     *  is selected and moved with the up / down
     *  buttons (a drag would not redraw cleanly on
     *  E-Ink). Closing the dialog saves the order
     *  and re-renders the rows. */
    private fun showOrderDialog() {
        val labels = mapOf(
            "time" to "時刻", "channel" to "チャンネル名",
            "sender" to "送信者"
        )
        val order = elemOrder.toMutableList()
        var selected = 0
        val dialog = AlertDialog.Builder(this)
            .setTitle("要素の並び順")
            .setSingleChoiceItems(
                order.map { labels.getValue(it) }
                    .toTypedArray(), 0
            ) { _, which -> selected = which }
            .setNeutralButton("上へ", null)
            .setPositiveButton("下へ", null)
            .setNegativeButton("閉じる") { _, _ ->
                elemOrder = order.toList()
                Prefs.get(this).edit()
                    .putString(
                        "mesh_elem_order",
                        order.joinToString(",")
                    )
                    .apply()
                render()
            }
            .create()
        dialog.show()
        fun refresh() {
            dialog.listView.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_list_item_single_choice,
                order.map { labels.getValue(it) }
            )
            dialog.listView.setItemChecked(selected, true)
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener {
                if (selected > 0) {
                    val moved = order.removeAt(selected)
                    order.add(selected - 1, moved)
                    selected -= 1
                    refresh()
                }
            }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener {
                if (selected < order.size - 1) {
                    val moved = order.removeAt(selected)
                    order.add(selected + 1, moved)
                    selected += 1
                    refresh()
                }
            }
    }

    private fun showKindFilter() {
        val labels = arrayOf(
            "テキストメッセージ", "ノード情報", "位置情報",
            "テレメトリー", "その他（暗号化・状態など）", "タイムスタンプを表示",
            "チャンネルを表示", "宛先を表示", "種類名を表示"
        )
        val checked = booleanArrayOf(
            showText, showNodeinfo, showPosition,
            showTelemetry, showOtherKinds, showTimestamps,
            showChannel, showDestination, showKindName
        )
        AlertDialog.Builder(this)
            .setTitle("表示する種類")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("適用") { _, _ ->
                showText = checked[0]
                showNodeinfo = checked[1]
                showPosition = checked[2]
                showTelemetry = checked[3]
                showOtherKinds = checked[4]
                showTimestamps = checked[5]
                showChannel = checked[6]
                showDestination = checked[7]
                showKindName = checked[8]
                Prefs.get(this).edit()
                    .putBoolean("mesh_show_text", showText)
                    .putBoolean("mesh_show_nodeinfo", showNodeinfo)
                    .putBoolean("mesh_show_position", showPosition)
                    .putBoolean("mesh_show_telemetry", showTelemetry)
                    .putBoolean("mesh_show_other", showOtherKinds)
                    .putBoolean("mesh_timestamps", showTimestamps)
                    .putBoolean("mesh_show_channel", showChannel)
                    .putBoolean("mesh_show_dest", showDestination)
                    .putBoolean("mesh_show_kindname", showKindName)
                    .apply()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private val rowTimeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    // Measures header text at the row's text size, for the
    // line-break decision below.
    // Lazy: a field initializer runs before the activity
    // is attached, when resources are not available yet
    // (that crashed the screen on open in 0.3.48).
    private val rowPaint by lazy {
        android.graphics.Paint().apply {
            textSize = 14f * resources.displayMetrics.scaledDensity
        }
    }

    /** The row's two parts (items 180 + 208): the
     *  header and the body. The header joins its
     *  elements - the timestamp, the [channel] and
     *  the sender (the sender's name, long or short
     *  by the name-style switch, the node id when no
     *  name is known, plus destination and kind name
     *  riding on it) - in the reader's chosen order
     *  (elemOrder). Every element appears only when
     *  its switch is on. The body always comes last. */
    private fun rowParts(
        row: MeshRow, names: Map<Long, String>,
        shortNames: Map<Long, String>
    ): Pair<String, String> {
        // Resolve the sender's name NOW, not as it was when
        // the row arrived: a NODEINFO learned later names
        // every earlier row from that node too.
        val fromDisplay = if (row.fromNum != 0L) {
            if (nameStyleShort) {
                shortNames[row.fromNum] ?: names[row.fromNum] ?: row.fromText
            } else {
                names[row.fromNum] ?: row.fromText
            }
        } else {
            row.fromText
        }
        val timeText = if (showTimestamps) {
            LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(row.timeMs),
                java.time.ZoneId.systemDefault()
            ).format(rowTimeFmt)
        } else {
            ""
        }
        val channelText =
            if (showChannel && row.channelText.isNotEmpty()) {
                "[" + row.channelText + "]"
            } else {
                ""
            }
        val sender = buildString {
            if (fromDisplay.isNotEmpty()) {
                append(fromDisplay)
                if (showDestination && row.toText.isNotEmpty()) {
                    append(" → ")
                    append(row.toText)
                }
                if (showKindName && row.kindName.isNotEmpty()) {
                    append("　")
                    append(row.kindName)
                }
            }
        }
        val elements = mapOf(
            "time" to timeText, "channel" to channelText,
            "sender" to sender
        )
        val header = elemOrder.mapNotNull { elements[it] }
            .filter { it.isNotEmpty() }
            .joinToString("　")
        return Pair(header, row.body)
    }

    /** Build one row's view from its parts, so every
     *  element can be switched off and back on for rows
     *  already shown. The parts keep item 180's order
     *  (timestamp, [channel], sender, body), and item
     *  88's dynamic line breaking decides the shape: the
     *  header - every part before the body - is measured
     *  in pixels on this device, and while it fits in
     *  55% of the width the body flows on from it on the
     *  same line and wraps at the right edge; past that
     *  the body drops below the header at the full
     *  width. Non-packet lines (gateway state and the
     *  like) and rows without a body stay a single
     *  plain line. Mirrors tests/mesh_display_test.py. */
    private fun rowView(
        row: MeshRow, names: Map<Long, String>,
        shortNames: Map<Long, String>
    ): View {
        val (header, body) = rowParts(row, names, shortNames)
        fun cell(text: String) = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.BLACK)
        }
        // Item 88's rule measures the whole header
        // (every element before the body, in the
        // reader's order), not any single element.
        val view: View = when {
            row.fromText.isEmpty() || body.isEmpty() -> cell(
                listOf(header, body).filter { it.isNotEmpty() }
                    .joinToString("　")
            )
            header.isEmpty() -> cell(body)
            rowPaint.measureText(header) >
                (resources.displayMetrics.widthPixels - dp(32)) * 0.55f ->
                // One text block with a plain line
                // break (item 208): two stacked text
                // parts left a full line of white
                // between the header and the body,
                // which read worse, not better.
                cell(header + "\n" + body)
            else -> cell("$header　$body")
        }
        view.setPadding(dp(16), dp(10), dp(16), dp(10))
        if (row.detail.isNotEmpty()) {
            view.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("パケットの階層")
                    .setMessage(row.detail)
                    .setPositiveButton("閉じる", null)
                    .show()
            }
        }
        return view
    }

    private fun kindVisible(kind: String): Boolean = when (kind) {
        "text" -> showText
        "nodeinfo" -> showNodeinfo
        "position" -> showPosition
        "telemetry" -> showTelemetry
        else -> showOtherKinds
    }

    private fun sendCurrentText() {
        val text = sendInput.text.toString().trim()
        if (text.isEmpty()) return
        val err = MonitorHub.sendMeshText(this, sendSlot, text)
        if (err == null) {
            sendInput.text.clear()
            Toast.makeText(this, "送信しました", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, err, Toast.LENGTH_LONG).show()
        }
        render()
    }

    private fun showSendChannelPicker() {
        val choices = config.slots.mapIndexedNotNull { index, slot ->
            if (slot.enabled && slot.name.isNotEmpty()) {
                index to "$index: ${slot.name}"
            } else {
                null
            }
        }
        if (choices.isEmpty()) {
            Toast.makeText(
                this, "有効なチャンネルがありません", Toast.LENGTH_SHORT
            ).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("送信先のチャンネル")
            .setItems(choices.map { it.second }.toTypedArray()) { _, which ->
                sendSlot = choices[which].first
                Prefs.get(this).edit()
                    .putInt("mesh_send_slot", sendSlot).apply()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showFilter() {
        val slotLabels = config.slots.mapIndexed { index, slot ->
            "$index: ${slot.name.ifEmpty { "（未設定）" }}"
        }
        val labels = arrayOf("ALL（すべて）") + slotLabels + "その他（どの枠にも一致しない）"
        val keys = listOf(-2) + (0..7).toList() + listOf(-1)
        val checked = BooleanArray(labels.size) { i ->
            if (keys[i] == -2) filterAll else keys[i] in filterSlots
        }
        AlertDialog.Builder(this)
            .setTitle("表示するチャンネル")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("適用") { _, _ ->
                filterAll = checked[0]
                filterSlots.clear()
                if (!filterAll) {
                    for (i in keys.indices) {
                        if (keys[i] >= -1 && checked[i]) filterSlots.add(keys[i])
                    }
                }
                Prefs.get(this).edit()
                    .putBoolean("mesh_filter_all", filterAll)
                    .putStringSet("mesh_filter_slots", filterSlots.map { it.toString() }.toSet())
                    .apply()
                render()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun note(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(grey)
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    // ---- settings ----

    private fun applyToLiveSession(): Boolean {
        val savedOk = MeshSettings.save(this, config)
        val s = MonitorHub.sessions["mesh"]
        if (s != null && s.wantConnected) {
            MonitorHub.connectMesh(this, config)
        }
        render()
        return savedOk
    }

    private fun showSettings() {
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
        val fHost = field("ブローカー", config.host)
        val fPort = field("ポート", config.port)
        val tlsBox = CheckBox(this).apply {
            text = "TLSを使う"
            isChecked = config.tls
            setTextColor(Color.BLACK)
        }
        layout.addView(tlsBox)
        val fUser = field("ユーザー名（公開ブローカーは通常 mqtt）", config.username)
        val fPass = field("パスワード", config.password)
        val fTopic = field("購読トピック", config.topic)
        layout.addView(plainButton("自ノード設定").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(16), 0, dp(8)) }
            setOnClickListener { showOwnNodeSettings() }
        })
        layout.addView(plainButton("Meshtastic公式サイト").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://meshtastic.org"))
                )
            }
        })
        AlertDialog.Builder(this)
            .setTitle("MeshtasticMQTTの設定")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                config.host = fHost.text.toString().trim().ifEmpty { "mqtt.meshtastic.org" }
                config.port = fPort.text.toString().trim().ifEmpty { "1883" }
                config.tls = tlsBox.isChecked
                config.username = fUser.text.toString().trim()
                config.password = fPass.text.toString()
                config.topic = fTopic.text.toString().trim().ifEmpty { "msh/JP/#" }
                if (applyToLiveSession()) {
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** The virtual own node (item 202): the identity this
     *  device sends AS. The number is generated once and
     *  shown read-only; the names are the user's to set
     *  (short name at most 4 characters); sending stays off
     *  until enabled here. Saving while connected rejoins
     *  with the new identity, which re-announces it. */
    private fun showOwnNodeSettings() {
        MeshSettings.ensureIdentity(this, config)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val sendBox = CheckBox(this).apply {
            text = "この端末から送信する"
            isChecked = config.ownSendEnabled
            setTextColor(Color.BLACK)
        }
        layout.addView(sendBox)
        layout.addView(TextView(this).apply {
            text = "ロングネーム"
            textSize = 14f
            setTextColor(grey)
        })
        val fLong = EditText(this).apply {
            setText(config.ownLongName)
            setTextColor(Color.BLACK)
        }
        layout.addView(fLong)
        layout.addView(TextView(this).apply {
            text = "ショートネーム（4文字まで）"
            textSize = 14f
            setTextColor(grey)
        })
        val fShort = EditText(this).apply {
            setText(config.ownShortName)
            setTextColor(Color.BLACK)
        }
        layout.addView(fShort)
        layout.addView(TextView(this).apply {
            text = "ノードID（実機のIDを入れると、そのノードとして送信します）"
            textSize = 14f
            setTextColor(grey)
        })
        val fNodeId = EditText(this).apply {
            setText(Meshtastic.nodeLabel(config.ownNodeNum))
            setTextColor(Color.BLACK)
        }
        layout.addView(fNodeId)
        layout.addView(TextView(this).apply {
            text = "ノードIDは「!」と16進8桁です。" +
                "空欄にすると、今のIDのままになります。\n" +
                "送信はMQTT経由で、接続中のみ行えます。" +
                "送った文はゲートウェイから無線にも流れます。"
            textSize = 13f
            setTextColor(grey)
            setPadding(0, dp(12), 0, 0)
        })
        AlertDialog.Builder(this)
            .setTitle("自ノード設定")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                val longName = fLong.text.toString().trim()
                val shortName = fShort.text.toString().trim()
                val nodeIdText = fNodeId.text.toString().trim()
                val newNodeNum =
                    if (nodeIdText.isEmpty()) config.ownNodeNum
                    else Meshtastic.parseNodeId(nodeIdText)
                if (newNodeNum == null) {
                    Toast.makeText(
                        this, "ノードIDは「!」と16進8桁で入れてください",
                        Toast.LENGTH_LONG
                    ).show()
                } else if (shortName.length > 4) {
                    Toast.makeText(
                        this, "ショートネームは4文字までです",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    if (newNodeNum != config.ownNodeNum) {
                        // A different identity starts a fresh packet
                        // id sequence, so its ids cannot collide
                        // with ones the previous identity used.
                        config.ownNodeNum = newNodeNum
                        config.ownNextPacketId =
                            1L + java.security.SecureRandom()
                                .nextInt(0x3FFFFFFF).toLong()
                    }
                    config.ownLongName = longName
                    config.ownShortName = shortName
                    config.ownSendEnabled = sendBox.isChecked
                    if (applyToLiveSession()) {
                        Toast.makeText(
                            this, "保存しました", Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this, "保存できませんでした", Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun showChannelSlots() {
        val labels = config.slots.mapIndexed { index, slot ->
            val state = when {
                !slot.enabled -> "無効"
                slot.name.isEmpty() -> "有効（名前なし）"
                else -> "有効"
            }
            "$index: ${slot.name.ifEmpty { "（未設定）" }}（$state）"
        }
        AlertDialog.Builder(this)
            .setTitle("チャンネル（0〜7）")
            .setItems(labels.toTypedArray()) { _, which ->
                editSlot(which)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun editSlot(index: Int) {
        val slot = config.slots[index]
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val enabledBox = CheckBox(this).apply {
            text = "このチャンネルを有効にする"
            isChecked = slot.enabled
            setTextColor(Color.BLACK)
        }
        layout.addView(enabledBox)
        layout.addView(TextView(this).apply {
            text = "チャンネル名（鍵の照合用）"
            textSize = 14f
            setTextColor(grey)
        })
        val fName = EditText(this).apply {
            setText(slot.name)
            setTextColor(Color.BLACK)
        }
        layout.addView(fName)
        layout.addView(TextView(this).apply {
            text = "PSK（Base64、空欄 = 公開の既定鍵）"
            textSize = 14f
            setTextColor(grey)
        })
        val fPsk = EditText(this).apply {
            setText(slot.psk)
            setTextColor(Color.BLACK)
        }
        layout.addView(fPsk)
        AlertDialog.Builder(this)
            .setTitle("チャンネル $index")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                slot.enabled = enabledBox.isChecked
                slot.name = fName.text.toString().trim()
                slot.psk = fPsk.text.toString().trim()
                applyToLiveSession()
                showChannelSlots()
            }
            .setNeutralButton("クリア") { _, _ ->
                slot.enabled = false
                slot.name = ""
                slot.psk = ""
                applyToLiveSession()
                Toast.makeText(this, "チャンネル $index を空にしました", Toast.LENGTH_SHORT).show()
                showChannelSlots()
            }
            .setNegativeButton("やめる") { _, _ -> showChannelSlots() }
            .show()
    }
}
