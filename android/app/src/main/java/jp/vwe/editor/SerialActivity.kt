package jp.vwe.editor

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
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
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * USB serial console (spec item B7) — a separate screen from the
 * SSH terminal, per the spec. Drivers come from
 * usb-serial-for-android (CDC ACM / FTDI / CP210x / CH340 /
 * Prolific; Apache License 2.0, vendored AAR in app/libs).
 *
 * Features per the spec: connection settings (baud, data bits,
 * stop bits, parity), a send/receive log, a HEX display mode, a
 * receive filter, and preset sends. On-device verification with
 * real chips is still required (the spec says so too); this screen
 * is built to make that verification easy: everything it does is
 * shown in the log area, including errors.
 */
class SerialActivity : Activity() {

    private lateinit var usbManager: UsbManager
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var statusView: TextView
    private lateinit var sendInput: EditText
    private lateinit var hexSendBox: CheckBox
    private var hexEnabled = false
    private var tsEnabled = false

    private val presetButtons = mutableListOf<Button>()

    private var driver: UsbSerialDriver? = null

    // Item 190: the second pane (2画面 mode, off by
    // default, set in 表示 and recorded) and which pane
    // the input goes to.
    private lateinit var logView2: TextView
    private lateinit var logScroll2: ScrollView
    private lateinit var logLabelA: TextView
    private lateinit var logLabelB: TextView
    private lateinit var paneB: LinearLayout
    private var dualEnabled = false
    private var focusSecond = false

    // Connection settings (persisted).
    private var baud = 115200
    private var dataBits = UsbSerialPort.DATABITS_8
    private var stopBits = UsbSerialPort.STOPBITS_1
    private var parity = UsbSerialPort.PARITY_NONE
    private var lineEnding = "\n" // "" | "\n" | "\r\n" | "\r"

    // The connection and the receive pipeline live in
    // SerialHub (bottom of this file) so they survive
    // this screen; only the line filter is the screen's
    // own, applied when rendering the hub's raw log.
    private var filterText = ""

    private val usbPermissionAction = "jp.vwe.editor.USB_PERMISSION"

    /** Shown when the device cannot be taken: on Android a
     *  USB device belongs to one app at a time, and the
     *  official Meshtastic app claims its devices on attach
     *  when it is the default handler. SCRIPTORIUM cannot
     *  seize the device; it has to be released there. */
    private val otherAppHint =
        "（他のアプリがこの機器を使用中の可能性があります。" +
            "Meshtastic公式アプリが接続している場合は、公式アプリ側で切断するか、" +
            "設定→アプリ→Meshtastic→強制終了をしてください。" +
            "挿すたびに公式アプリが自動で開く場合は、同じ画面の" +
            "「デフォルトで開く」→「デフォルト設定をクリア」も必要です。" +
            "解放してから、もう一度「接続」を押してください）\n"
    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != usbPermissionAction) return
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted) {
                openDevice(device)
            } else {
                appendLog("（USBの許可が得られませんでした）\n")
                appendLog(otherAppHint)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Monitoring: the device must not sleep while
        // this screen watches (YNGMT, 0.3.51).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        val prefs = Prefs.named(this, "serial_console")
        baud = prefs.getInt("baud", 115200)
        dataBits = prefs.getInt("data_bits", UsbSerialPort.DATABITS_8)
        stopBits = prefs.getInt("stop_bits", UsbSerialPort.STOPBITS_1)
        parity = prefs.getInt("parity", UsbSerialPort.PARITY_NONE)
        lineEnding = prefs.getString("line_ending", "\n") ?: "\n"
        hexEnabled = prefs.getBoolean("hex_display", false)
        tsEnabled = prefs.getBoolean("timestamps", false)
        dualEnabled = prefs.getBoolean("dual_display", false)
        SerialHub.bind(this)
        SerialHub.hexEnabled = hexEnabled
        SerialHub.tsEnabled = tsEnabled

        ContextCompat.registerReceiver(
            this, permissionReceiver, IntentFilter(usbPermissionAction),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollBar(this).apply {
            addView(TextView(this@SerialActivity).apply {
                text = "USBシリアルコンソール"
                textSize = 20f
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Button(this@SerialActivity).apply {
                text = "表示"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showDisplayOptions() }
            })
            addView(Button(this@SerialActivity).apply {
                text = "設定"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSettings() }
            })
            addView(Button(this@SerialActivity).apply {
                text = "切替"
                setTextColor(Color.BLACK)
                background = null
                setOnClickListener { showSwitcher() }
            })
            addView(ModeNav.button(this@SerialActivity))
            addView(Button(this@SerialActivity).apply {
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
            addView(Button(this@SerialActivity).apply {
                text = "接続"
                textSize = 15f
                setTextColor(Color.BLACK)
                background = outlineBg()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(12), dp(6), dp(6), dp(6)) }
                setOnClickListener { connect() }
            })
            addView(Button(this@SerialActivity).apply {
                text = "切断"
                textSize = 15f
                setTextColor(Color.BLACK)
                background = outlineBg()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener {
                    focusedSession()?.disconnect()
                    onHubUpdate()
                }
            })
            addView(Button(this@SerialActivity).apply {
                text = "ログ消去"
                textSize = 15f
                setTextColor(Color.BLACK)
                background = outlineBg()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(6), dp(6), dp(12), dp(6)) }
                setOnClickListener {
                    focusedSession()?.clearLogs()
                    onHubUpdate()
                }
            })
        })
        // Filter + display mode row.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(2))
            addView(TextView(this@SerialActivity).apply {
                text = "フィルター"
                textSize = 14f
                setTextColor(Color.BLACK)
            })
            addView(EditText(this@SerialActivity).apply {
                hint = "含む行だけ表示"
                textSize = 14f
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        filterText = s?.toString() ?: ""
                        rebuildFilteredLog()
                    }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            })
            // Display options (HEX / timestamps) live behind
            // the header's 表示 button, as on the monitor
            // screens; this row keeps only the text filter.
        })
        logLabelA = paneLabel { focusSecond = false; rebuildFilteredLog() }
        logView = TextView(this).apply {
            textSize = 14f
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
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(logLabelA)
            addView(logScroll)
        })
        // The second device's pane (2画面 mode only).
        logLabelB = paneLabel { focusSecond = true; rebuildFilteredLog() }
        logView2 = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.BLACK)
            typeface = BundledFonts.terminalTypeface(context)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        logScroll2 = ScrollView(this).apply {
            addView(logView2)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        paneB = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            visibility = android.view.View.GONE
            addView(logLabelB)
            addView(logScroll2)
        }
        root.addView(paneB)
        // Preset sends (long-press to edit).
        root.addView(WrapBar(this).apply {
            for (slot in 0 until 3) {
                val button = Button(this@SerialActivity).apply {
                    text = presetLabel(slot)
                    textSize = 14f
                    setTextColor(Color.BLACK)
                    background = outlineBg()
                    minWidth = 0
                    minimumWidth = 0
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(8), dp(4), dp(8), dp(4)) }
                    setOnClickListener {
                        val preset = presetValue(slot)
                        if (preset.isEmpty()) {
                            Toast.makeText(this@SerialActivity, "長押しで定型文を編集できます", Toast.LENGTH_SHORT).show()
                        } else {
                            sendText(preset, withEnding = true)
                        }
                    }
                    setOnLongClickListener {
                        editPreset(slot)
                        true
                    }
                }
                presetButtons.add(button)
                addView(button)
            }
        })
        // Send row.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(10))
            sendInput = EditText(this@SerialActivity).apply {
                hint = "送信する文字列"
                textSize = 16f
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(sendInput)
            hexSendBox = CheckBox(this@SerialActivity).apply {
                text = "HEX送信"
                textSize = 14f
                setTextColor(Color.BLACK)
            }
            addView(hexSendBox)
            addView(Button(this@SerialActivity).apply {
                text = "送信"
                textSize = 16f
                setTextColor(Color.BLACK)
                setOnClickListener {
                    val t = sendInput.text.toString()
                    if (hexSendBox.isChecked) sendHex(t) else sendText(t, withEnding = true)
                }
            })
        })
        setContentView(root)

        // Launched from Android's USB "connect?" popup:
        // go straight to this device's permission request.
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (device != null) {
                val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
                val match = drivers.firstOrNull { it.device.deviceId == device.deviceId }
                if (match != null) {
                    appendLog("（USB機器の接続から起動しました）\n")
                    requestPermission(match)
                }
            }
        }
        refreshStatus()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        SerialHub.uiListener = { onHubUpdate() }
        onHubUpdate()
    }

    override fun onPause() {
        SerialHub.uiListener = null
        super.onPause()
    }

    /** Re-render from the hub's buffers: the log (with
     *  this screen's line filter) and the status line. */
    private fun onHubUpdate() {
        rebuildFilteredLog()
        refreshStatus()
    }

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

    private fun outlineBg(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.WHITE)
        setStroke(dp(1), Color.BLACK)
    }

    private fun prefs() = Prefs.named(this, "serial_console")

    /** A pane's name strip in 2画面 mode: tapping it
     *  moves the input (sends, presets, log clearing)
     *  to that pane's session. */
    private fun paneLabel(onTap: () -> Unit): TextView = TextView(this).apply {
        textSize = 13f
        setTextColor(Color.BLACK)
        setPadding(dp(16), dp(4), dp(16), dp(4))
        visibility = android.view.View.GONE
        setOnClickListener { onTap() }
    }

    private fun paneTitle(sess: SerialSession?, focused: Boolean): String =
        (if (focused) "● " else "○ ") + (sess?.deviceName ?: "")

    /** The session the input goes to: in 2画面 mode the
     *  pane last tapped, otherwise the active session
     *  (the one 切替 selects). */
    private fun focusedSession(): SerialSession? {
        if (dualEnabled && focusSecond) {
            SerialHub.second()?.let { return it }
        }
        return SerialHub.active()
    }

    private fun pkey(key: String, field: String): String =
        "dev_" + key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + "_" + field

    /** Connection settings are kept per device (item
     *  190): a change saves the flat defaults and, when
     *  a session is active, that device's own values,
     *  which its next connection reuses. */
    private fun saveParams() {
        val e = prefs().edit()
        e.putInt("baud", baud)
        e.putInt("data_bits", dataBits)
        e.putInt("stop_bits", stopBits)
        e.putInt("parity", parity)
        val key = SerialHub.active()?.key
        if (key != null) {
            e.putInt(pkey(key, "baud"), baud)
            e.putInt(pkey(key, "data_bits"), dataBits)
            e.putInt(pkey(key, "stop_bits"), stopBits)
            e.putInt(pkey(key, "parity"), parity)
        }
        e.apply()
    }

    private fun loadDeviceParams(key: String) {
        val p = prefs()
        if (p.contains(pkey(key, "baud"))) {
            baud = p.getInt(pkey(key, "baud"), baud)
            dataBits = p.getInt(pkey(key, "data_bits"), dataBits)
            stopBits = p.getInt(pkey(key, "stop_bits"), stopBits)
            parity = p.getInt(pkey(key, "parity"), parity)
        }
    }

    private fun syncParamsFromActive() {
        val sess = SerialHub.active() ?: return
        if (sess.baud != 0) {
            baud = sess.baud
            dataBits = sess.dataBits
            stopBits = sess.stopBits
            parity = sess.parity
        }
    }

    private fun deviceKey(device: UsbDevice): String {
        val serial = try { device.serialNumber ?: "" } catch (e: Exception) { "" }
        return "${device.vendorId}:${device.productId}:$serial"
    }

    /** 切替: choose the active session. Every session
     *  stays connected. */
    private fun showSwitcher() {
        val sessions = SerialHub.sessions
        if (sessions.isEmpty()) {
            Toast.makeText(this, "接続がありません", Toast.LENGTH_SHORT).show()
            return
        }
        val names = sessions.mapIndexed { i, sess ->
            "${i + 1}. ${sess.deviceName}" + if (sess.connected) "" else "（切断）"
        }
        AlertDialog.Builder(this)
            .setTitle("切り替え")
            .setItems(names.toTypedArray()) { _, which ->
                SerialHub.setActive(which)
                syncParamsFromActive()
                focusSecond = false
                onHubUpdate()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** True when this device already has a live
     *  session: it just becomes the active one. */
    private fun activateIfConnected(d: UsbSerialDriver): Boolean {
        val i = SerialHub.sessions.indexOfFirst {
            it.connected && it.deviceName == d.device.deviceName
        }
        if (i < 0) return false
        SerialHub.setActive(i)
        syncParamsFromActive()
        focusSecond = false
        onHubUpdate()
        Toast.makeText(this, "すでに接続しています", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun presetValue(slot: Int): String =
        prefs().getString("preset_$slot", "") ?: ""

    private fun presetLabel(slot: Int): String {
        val v = presetValue(slot)
        return if (v.isEmpty()) "定型${slot + 1}" else "定型${slot + 1}: ${v.take(10)}"
    }

    private fun editPreset(slot: Int) {
        val input = EditText(this).apply {
            setText(presetValue(slot))
            hint = "定型文（空で消去）"
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("定型${slot + 1}を編集")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                prefs().edit().putString("preset_$slot", input.text.toString()).apply()
                // Update the label in place — recreating the screen
                // would drop a live connection.
                presetButtons.getOrNull(slot)?.text = presetLabel(slot)
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    // ---- connection ----

    private fun refreshStatus() {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        val act = SerialHub.active()
        val countSuffix = if (SerialHub.sessions.size > 1) {
            "（${SerialHub.activeIndex + 1}/${SerialHub.sessions.size}）"
        } else {
            ""
        }
        val deviceText = when {
            act != null && act.connected -> "接続中: ${act.deviceName}$countSuffix"
            act != null -> "未接続: ${act.deviceName}$countSuffix"
            drivers.isEmpty() -> "USBシリアル機器が見つかりません"
            else -> "未接続: ${drivers.size}台の機器"
        }
        statusView.text = "$deviceText（$baud baud, $dataBits bit, " +
            "stop $stopBits, parity ${parityName(parity)}, 改行 ${endingName(lineEnding)}）"
    }

    /** Apply the current parameters to a live connection too, so
     *  changing the baud rate (or bits/parity) mid-session takes
     *  effect at once instead of waiting for a reconnect. When not
     *  connected it just refreshes the status line; the values are
     *  used at the next open either way. */
    private fun applyLiveParameters() {
        if (SerialHub.connected) {
            val err = SerialHub.setParameters(baud, dataBits, stopBits, parity)
            if (err == null) {
                appendLog("（設定を変更しました: $baud baud）\n")
            } else {
                appendLog("（設定の適用に失敗しました: $err）\n")
            }
        }
        refreshStatus()
    }

    private fun parityName(p: Int): String = when (p) {
        UsbSerialPort.PARITY_NONE -> "なし"
        UsbSerialPort.PARITY_EVEN -> "偶数"
        UsbSerialPort.PARITY_ODD -> "奇数"
        else -> "?"
    }

    private fun endingName(e: String): String = when (e) {
        "" -> "なし"
        "\n" -> "LF"
        "\r\n" -> "CRLF"
        else -> "CR"
    }

    private fun connect() {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) {
            Toast.makeText(this, "USBシリアル機器が見つかりません", Toast.LENGTH_SHORT).show()
            refreshStatus()
            return
        }
        if (drivers.size == 1) {
            if (!activateIfConnected(drivers[0])) requestPermission(drivers[0])
            return
        }
        val names = drivers.map { "${it.device.deviceName} (VID ${it.device.vendorId} / PID ${it.device.productId})" }
        AlertDialog.Builder(this)
            .setTitle("接続する機器")
            .setItems(names.toTypedArray()) { _, which ->
                if (!activateIfConnected(drivers[which])) requestPermission(drivers[which])
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun requestPermission(chosen: UsbSerialDriver) {
        driver = chosen
        val device = chosen.device
        if (usbManager.hasPermission(device)) {
            openDevice(device)
        } else {
            val intent = PendingIntent.getBroadcast(
                this, 0, Intent(usbPermissionAction),
                PendingIntent.FLAG_IMMUTABLE
            )
            usbManager.requestPermission(device, intent)
            appendLog("（USBの許可を待っています）\n")
        }
    }

    private fun openDevice(device: UsbDevice) {
        val chosen = driver ?: return
        val connection = usbManager.openDevice(device)
        if (connection == null) {
            appendLog("（機器を開けませんでした）\n")
            appendLog(otherAppHint)
            return
        }
        val p = chosen.ports.firstOrNull()
        if (p == null) {
            appendLog("（シリアルポートがありません）\n")
            return
        }
        val key = deviceKey(device)
        loadDeviceParams(key)
        if (!SerialHub.open(
                this, p, connection, baud, dataBits, stopBits, parity,
                chosen.device.deviceName, key
            )
        ) {
            appendLog(otherAppHint)
        }
        refreshStatus()
        rebuildFilteredLog()
    }

    override fun onDestroy() {
        // The connection is NOT dropped here: it lives in
        // SerialHub, like the terminal and monitor
        // sessions, so leaving this screen — or the screen
        // being recreated — no longer kills a live console
        // (audit 2026-11-28). 切断 ends it, explicitly.
        try { unregisterReceiver(permissionReceiver) } catch (e: Exception) {}
        super.onDestroy()
    }

    // ---- send / receive ----

    private fun sendText(text: String, withEnding: Boolean) {
        val sess = focusedSession()
        if (sess == null || !sess.connected) {
            Toast.makeText(this, "接続していません", Toast.LENGTH_SHORT).show()
            return
        }
        val payload = if (withEnding) text + lineEnding else text
        val err = sess.write(payload.toByteArray(Charsets.UTF_8))
        if (err == null) {
            sess.appendLog("→ $text\n")
        } else {
            sess.appendLog("（送信に失敗しました: $err）\n")
        }
    }

    private fun sendHex(text: String) {
        val cleaned = text.replace(Regex("[\\s,]"), "")
        if (cleaned.length % 2 != 0 || !cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            Toast.makeText(this, "HEXの形式が正しくありません", Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = ByteArray(cleaned.length / 2) {
            cleaned.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
        val sess = focusedSession()
        if (sess == null || !sess.connected) {
            Toast.makeText(this, "接続していません", Toast.LENGTH_SHORT).show()
            return
        }
        val err = sess.write(bytes)
        if (err == null) {
            sess.appendLog("→ ${toHex(bytes)}\n")
        } else {
            sess.appendLog("（送信に失敗しました: $err）\n")
        }
    }

    private fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it) }

    // Reception lives in SerialHub: see the bottom of
    // this file.

    /** Display options, behind the header's 表示 button —
     *  the same place as on the MQTT and Meshtastic screens. */
    private fun showDisplayOptions() {
        val labels = arrayOf("HEX表示", "タイムスタンプを表示", "2画面表示")
        val checked = booleanArrayOf(hexEnabled, tsEnabled, dualEnabled)
        AlertDialog.Builder(this)
            .setTitle("表示")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("適用") { _, _ ->
                hexEnabled = checked[0]
                tsEnabled = checked[1]
                dualEnabled = checked[2]
                prefs().edit()
                    .putBoolean("hex_display", hexEnabled)
                    .putBoolean("timestamps", tsEnabled)
                    .putBoolean("dual_display", dualEnabled)
                    .apply()
                SerialHub.hexEnabled = hexEnabled
                SerialHub.tsEnabled = tsEnabled
                if (!dualEnabled) focusSecond = false
                rebuildFilteredLog()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun rebuildFilteredLog() {
        // The view is rendered from the hub's buffers, so
        // it can be rebuilt whole whenever the screen
        // returns or the filter changes. Unfiltered it is
        // the screen log (received text and the console's
        // own messages interleaved, as they happened);
        // filtered it is the received text's matching
        // lines. HEX reception lands in the screen log as
        // hex text, so it renders the same way.
        if (filterText.isEmpty()) {
            logView.text = SerialHub.screenText()
        } else {
            logView.text = SerialHub.rawText().split("\n")
                .filter { it.contains(filterText) }
                .joinToString("\n")
        }
        scrollLogToEnd()
        // Item 190: in 2画面 mode the lower pane shows
        // the next session's log (unfiltered — the
        // filter is the upper pane's), and the pane
        // labels name both sessions and mark the one
        // the input goes to.
        val dualOn = dualEnabled && SerialHub.sessions.size >= 2
        if (!dualOn && focusSecond) focusSecond = false
        logLabelA.visibility =
            if (dualOn) android.view.View.VISIBLE else android.view.View.GONE
        paneB.visibility =
            if (dualOn) android.view.View.VISIBLE else android.view.View.GONE
        if (dualOn) {
            logLabelA.text = paneTitle(SerialHub.active(), !focusSecond)
            logLabelB.text = paneTitle(SerialHub.second(), focusSecond)
            logView2.text = SerialHub.second()?.screenText() ?: ""
            logScroll2.post { logScroll2.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    // The automatic log file (item 108) and the screen
    // log are the hub's: see SerialHub.appendLog /
    // writeFileLog. The screen's own messages go through
    // the hub too, so they survive the screen.
    private fun appendLog(text: String) {
        SerialHub.appendLog(text)
    }

    private fun scrollLogToEnd() {
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // ---- settings ----

    private fun showSettings() {
        val items = arrayOf(
            "ボーレート: $baud",
            "データビット: $dataBits",
            "ストップビット: $stopBits",
            "パリティ: ${parityName(parity)}",
            "送信の改行: ${endingName(lineEnding)}"
        )
        AlertDialog.Builder(this)
            .setTitle("接続設定")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickOne("ボーレート", listOf(9600, 19200, 38400, 57600, 115200, 230400, 460800, 921600), baud) {
                        baud = it
                        saveParams()
                        applyLiveParameters()
                    }
                    1 -> pickOne("データビット", listOf(8, 7, 6, 5), dataBits) {
                        dataBits = it
                        saveParams()
                        applyLiveParameters()
                    }
                    2 -> pickOne("ストップビット", listOf(1, 2), stopBits) {
                        stopBits = it
                        saveParams()
                        applyLiveParameters()
                    }
                    3 -> pickOne(
                        "パリティ",
                        listOf(UsbSerialPort.PARITY_NONE, UsbSerialPort.PARITY_EVEN, UsbSerialPort.PARITY_ODD),
                        parity
                    ) {
                        parity = it
                        saveParams()
                        applyLiveParameters()
                    }
                    4 -> {
                        val endings = listOf("" to "なし", "\n" to "LF", "\r\n" to "CRLF", "\r" to "CR")
                        AlertDialog.Builder(this)
                            .setTitle("送信の改行")
                            .setItems(endings.map { it.second }.toTypedArray()) { _, idx ->
                                lineEnding = endings[idx].first
                                prefs().edit().putString("line_ending", lineEnding).apply()
                                refreshStatus()
                            }
                            .setNegativeButton("やめる", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun pickOne(title: String, values: List<Int>, current: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(values.map { it.toString() }.toTypedArray()) { _, idx -> onPick(values[idx]) }
            .setNegativeButton("やめる", null)
            .show()
    }
}

/**
 * The serial sessions, held independently of the
 * screen (item 157; audit 2026-11-28; several at once,
 * item 190): until 0.3.70 the port lived in the
 * activity, so onDestroy — leaving the screen, a
 * recreation — dropped a live console, unlike the
 * terminal (TerminalHub) and the monitor (MonitorHub),
 * whose sessions survive their screens. Each
 * SerialSession is one device — several can hang off
 * a USB hub at once — with its own receive pipeline:
 * the UTF-8 incremental decode, the HEX display, the
 * line timestamps and the automatic file log. The
 * screen renders from the sessions' buffers and sends
 * through the focused one; 切断 on the screen ends a
 * session explicitly. The hub-level accessors the
 * screen has always used (connected, write,
 * screenText, ...) delegate to the ACTIVE session,
 * the one 切替 selects.
 */
object SerialHub {

    val sessions = mutableListOf<SerialSession>()
    var activeIndex = 0
    var uiListener: (() -> Unit)? = null
    var hexEnabled = false
    var tsEnabled = false

    private var appContext: Context? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Screen messages with nowhere else to go (before
     *  the first connection, or after a failed open).
     *  The first session opened inherits them, so the
     *  sequence of events stays readable in one log. */
    private val orphanLog = StringBuilder()

    fun bind(context: Context) {
        appContext = context.applicationContext
    }

    fun appContext(): Context? = appContext

    fun active(): SerialSession? = sessions.getOrNull(activeIndex)

    /** The session shown in the lower pane in 2画面
     *  mode: the next one after the active session. */
    fun second(): SerialSession? =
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

    /** Any session with its port still open: the
     *  foreground service keeps the process alive
     *  for these (item 215). */
    fun anyOpen(): Boolean = sessions.any { it.connected }

    val connected: Boolean get() = active()?.connected == true

    val deviceName: String get() = active()?.deviceName ?: ""

    fun screenText(): String = active()?.screenText()
        ?: synchronized(orphanLog) { orphanLog.toString() }

    fun rawText(): String = active()?.rawText() ?: ""

    fun clearLogs() {
        active()?.clearLogs()
    }

    fun appendLog(text: String) {
        val sess = active()
        if (sess != null) {
            sess.appendLog(text)
        } else {
            synchronized(orphanLog) {
                orphanLog.append(text)
                if (orphanLog.length > 120_000) {
                    val cut = orphanLog.indexOf("\n", orphanLog.length - 120_000)
                    if (cut >= 0) orphanLog.delete(0, cut + 1)
                }
            }
            notifyUi()
        }
    }

    /** Open a device as a session. A device that
     *  already has a session reuses it (its log
     *  continues, as the single console's always did);
     *  the opened session becomes the active one. */
    fun open(
        context: Context, p: UsbSerialPort,
        connection: android.hardware.usb.UsbDeviceConnection,
        baud: Int, dataBits: Int, stopBits: Int, parity: Int,
        name: String, key: String
    ): Boolean {
        bind(context)
        val existing = sessions.firstOrNull { it.deviceName == name }
        if (existing != null && existing.connected) {
            // Already live (a doubled permission grant
            // can land here): opening it again would
            // fail on the busy port and mark the healthy
            // session disconnected. Just surface it.
            activeIndex = sessions.indexOf(existing)
            notifyUi()
            return true
        }
        val sess = existing ?: SerialSession(key, name)
        val err = sess.tryOpen(p, connection, baud, dataBits, stopBits, parity)
        if (err != null) {
            appendLog("（接続に失敗しました: $err）\n")
            return false
        }
        if (existing == null) {
            synchronized(orphanLog) {
                if (orphanLog.isNotEmpty()) {
                    sess.prependLog(orphanLog.toString())
                    orphanLog.setLength(0)
                }
            }
            sessions.add(sess)
        }
        activeIndex = sessions.indexOf(sess)
        notifyUi()
        return true
    }

    /** Null on success, the failure's message otherwise. */
    fun write(bytes: ByteArray): String? =
        active()?.write(bytes) ?: "未接続"

    /** Null on success, the failure's message otherwise. */
    fun setParameters(baud: Int, dataBits: Int, stopBits: Int, parity: Int): String? =
        active()?.setParameters(baud, dataBits, stopBits, parity) ?: "未接続"
}

/** One USB serial device's session: its port, its
 *  parameters, its logs and its receive pipeline. */
class SerialSession(val key: String, val deviceName: String) :
    SerialInputOutputManager.Listener {

    @Volatile var connected = false

    /** The parameters this session was opened with,
     *  kept current by setParameters; 0 until opened. */
    var baud = 0
    var dataBits = 0
    var stopBits = 0
    var parity = 0

    private var port: UsbSerialPort? = null
    private var ioManager: SerialInputOutputManager? = null

    private val rawLog = StringBuilder()
    private val screenLog = StringBuilder()
    private val pendingBytes = mutableListOf<Byte>()
    private var rxAtLineStart = true
    private val fileLogBuffer = StringBuilder()

    fun screenText(): String = synchronized(screenLog) { screenLog.toString() }

    fun rawText(): String = synchronized(rawLog) { rawLog.toString() }

    fun clearLogs() {
        synchronized(rawLog) { rawLog.setLength(0) }
        synchronized(screenLog) { screenLog.setLength(0) }
        SerialHub.notifyUi()
    }

    fun prependLog(text: String) {
        synchronized(screenLog) { screenLog.insert(0, text) }
    }

    /** Null on success, the failure's message
     *  otherwise. On success this session is live. */
    fun tryOpen(
        p: UsbSerialPort,
        connection: android.hardware.usb.UsbDeviceConnection,
        baud: Int, dataBits: Int, stopBits: Int, parity: Int
    ): String? {
        return try {
            p.open(connection)
            p.setParameters(baud, dataBits, stopBits, parity)
            try {
                p.setDTR(true)
                p.setRTS(true)
            } catch (e: Exception) {
                // Some chips refuse control-line changes; the
                // console still works without them.
            }
            port = p
            this.baud = baud
            this.dataBits = dataBits
            this.stopBits = stopBits
            this.parity = parity
            connected = true
            ioManager = SerialInputOutputManager(p, this)
            ioManager!!.start()
            appendLog("（接続しました: $baud baud）\n")
            null
        } catch (e: Exception) {
            try { p.close() } catch (ignored: Exception) {}
            port = null
            connected = false
            e.message ?: "エラー"
        }
    }

    fun disconnect() {
        try { ioManager?.stop() } catch (e: Exception) {}
        ioManager = null
        try { port?.close() } catch (e: Exception) {}
        port = null
        if (connected) {
            connected = false
            appendLog("（切断しました）\n")
        }
    }

    /** Null on success, the failure's message otherwise. */
    fun write(bytes: ByteArray): String? {
        val p = port
        if (!connected || p == null) return "未接続"
        return try {
            p.write(bytes, 2000)
            null
        } catch (e: Exception) {
            e.message ?: "エラー"
        }
    }

    /** Null on success, the failure's message otherwise. */
    fun setParameters(baud: Int, dataBits: Int, stopBits: Int, parity: Int): String? {
        val p = port
        if (!connected || p == null) return "未接続"
        return try {
            p.setParameters(baud, dataBits, stopBits, parity)
            this.baud = baud
            this.dataBits = dataBits
            this.stopBits = stopBits
            this.parity = parity
            null
        } catch (e: Exception) {
            e.message ?: "エラー"
        }
    }

    override fun onNewData(data: ByteArray) {
        handleReceived(data)
    }

    override fun onRunError(e: Exception) {
        appendLog("（受信エラー: ${e.message}）\n")
        disconnect()
    }

    /** Decode received bytes as UTF-8, holding back a trailing
     *  incomplete sequence so multi-byte characters never split
     *  across chunks. A genuinely invalid byte becomes one
     *  replacement character; valid text around it is NEVER
     *  re-decoded as another charset. (An earlier version fell
     *  back to Latin-1 for the whole buffer on any error, which
     *  garbled every Japanese line in that chunk.)
     *  In HEX mode the raw bytes are shown instead. */
    private fun handleReceived(data: ByteArray) {
        if (SerialHub.hexEnabled) {
            appendLog((if (SerialHub.tsEnabled) "[${timeNow()}] " else "") + toHex(data) + "\n")
            return
        }
        for (b in data) pendingBytes.add(b)
        val bytes = ByteArray(pendingBytes.size) { pendingBytes[it] }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val buffer = ByteBuffer.wrap(bytes)
        val out = java.nio.CharBuffer.allocate(bytes.size + 1)
        decoder.decode(buffer, out, false)
        val consumed = buffer.position()
        pendingBytes.subList(0, consumed).clear()
        out.flip()
        feedText(stampLines(out.toString()))
    }

    private val tsFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    private fun timeNow(): String = LocalTime.now().format(tsFmt)

    /** Prefix each received line with its arrival time
     *  when the timestamp switch is on. Line-start state
     *  carries across chunks, so a line split over several
     *  reads is stamped once, at its head. */
    private fun stampLines(text: String): String {
        if (!SerialHub.tsEnabled) return text
        val sb = StringBuilder()
        var atStart = rxAtLineStart
        for (c in text) {
            if (atStart && c != '\n' && c != '\r') {
                sb.append('[').append(timeNow()).append("] ")
                atStart = false
            }
            sb.append(c)
            if (c == '\n') atStart = true
        }
        rxAtLineStart = atStart
        return sb.toString()
    }

    private fun feedText(text: String) {
        writeFileLog(text)
        synchronized(rawLog) {
            rawLog.append(text)
            if (rawLog.length > 100_000) {
                val cut = rawLog.indexOf("\n", rawLog.length - 100_000)
                if (cut >= 0) rawLog.delete(0, cut + 1)
            }
        }
        appendLog(text, toFile = false)
    }

    // Automatic log file (item 108): the received stream
    // is written in full (the line filter is a display
    // concern only), line by line with a time stamp, to
    // the day's serial log in the monitor folder —
    // whether or not the screen's timestamp switch is
    // on. The ログ消去 button never touches the file: it
    // clears the screen only (item 109). With several
    // sessions live (item 190) each line carries its
    // device's bus address, so the shared file stays
    // attributable.
    private fun writeFileLog(text: String) {
        val ctx = SerialHub.appContext() ?: return
        try {
            fileLogBuffer.append(text)
            while (true) {
                val nl = fileLogBuffer.indexOf("\n")
                if (nl < 0) break
                val line = fileLogBuffer.substring(0, nl).trimEnd('\r')
                fileLogBuffer.delete(0, nl + 1)
                val tag = if (SerialHub.sessions.size > 1) {
                    "[${deviceName.substringAfterLast('/')}] "
                } else {
                    ""
                }
                MonitorLogFiles.append(
                    ctx,
                    "serial_${java.time.LocalDate.now()}",
                    "[${timeNow()}] $tag$line"
                )
            }
        } catch (e: Exception) {
        }
    }

    fun appendLog(text: String, toFile: Boolean = true) {
        synchronized(screenLog) {
            screenLog.append(text)
            if (screenLog.length > 120_000) {
                val cut = screenLog.indexOf("\n", screenLog.length - 120_000)
                if (cut >= 0) screenLog.delete(0, cut + 1)
            }
        }
        if (toFile) writeFileLog(text)
        SerialHub.notifyUi()
    }

    private fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it) }
}
