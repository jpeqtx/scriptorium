package jp.vwe.editor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Background monitoring (YNGMT's order, 2026-11-26): the MQTT
 * and Meshtastic connections live HERE, in a foreground
 * service, not in the screens. Switching to another app or
 * closing the screen no longer disconnects anything; a dropped
 * connection is retried automatically every 15 seconds while
 * the session is meant to be connected. The screens are only
 * viewers/configurators over MonitorHub's sessions.
 *
 * MQTT supports multiple profiles connected at once; the
 * Meshtastic monitor watches one broker with up to eight
 * channel slots (0-7), each with its own name and key.
 */

// ---- MQTT profiles ----

data class MqttProfile(
    var id: String,
    var name: String,
    var host: String = "",
    var port: String = "1883",
    var tls: Boolean = false,
    var username: String = "",
    var password: String = "",
    val topics: MutableList<String> = ArrayList(),
    val rules: MutableList<MonitorRules.Rule> = ArrayList()
)

object MqttProfiles {

    fun newId(): String = java.util.UUID.randomUUID().toString().substring(0, 8)

    private fun file(context: Context): File = File(context.filesDir, "mqtt-profiles.json")

    fun load(context: Context): MutableList<MqttProfile> {
        val bytes = Storage.stateBytesMigrating(context, "mqtt-profiles.json", file(context))
        if (bytes != null) {
            try {
                val root = JSONObject(bytes.toString(Charsets.UTF_8))
                val arr = root.optJSONArray("profiles") ?: return ArrayList()
                val out = ArrayList<MqttProfile>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(profileFromJson(o))
                }
                if (out.isNotEmpty()) return out
            } catch (e: Exception) {
            }
        }
        // Migrate the pre-multi settings (mqtt_monitor.json).
        val legacy = File(context.filesDir, "mqtt_monitor.json")
        if (legacy.exists()) {
            try {
                val o = JSONObject(legacy.readText(Charsets.UTF_8))
                val p = profileFromJson(o)
                p.id = newId()
                p.name = "プロファイル1"
                val list = arrayListOf(p)
                save(context, list)
                return list
            } catch (e: Exception) {
            }
        }
        val first = MqttProfile(newId(), "プロファイル1")
        val list = arrayListOf(first)
        save(context, list)
        return list
    }

    /** Boolean, like the other stores' saves: the result
     *  used to be dropped inside a catch-all (audit
     *  2026-11-29). */
    fun save(context: Context, profiles: List<MqttProfile>): Boolean {
        return try {
            val root = JSONObject()
            val arr = JSONArray()
            for (p in profiles) arr.put(profileToJson(p))
            root.put("profiles", arr)
            // Internal only: the profiles hold broker
            // passwords, which are never mirrored into
            // the container folder (item 157).
            Storage.writeStateBytesInternalOnly(context, "mqtt-profiles.json", root.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            false
        }
    }

    fun profileToJson(p: MqttProfile): JSONObject {
        val o = JSONObject()
        o.put("id", p.id)
        o.put("name", p.name)
        o.put("host", p.host)
        o.put("port", p.port)
        o.put("tls", p.tls)
        o.put("username", p.username)
        o.put("password", p.password)
        val ta = JSONArray()
        for (t in p.topics) ta.put(t)
        o.put("topics", ta)
        val ra = JSONArray()
        for (r in p.rules) {
            val ro = JSONObject()
            ro.put("name", r.name)
            ro.put("topicPattern", r.topicPattern)
            ro.put("kind", r.kind)
            ro.put("text", r.text)
            ro.put("jsonField", r.jsonField)
            ro.put("jsonOp", r.jsonOp)
            ro.put("jsonValue", r.jsonValue)
            ro.put("enabled", r.enabled)
            ra.put(ro)
        }
        o.put("rules", ra)
        return o
    }

    fun profileFromJson(o: JSONObject): MqttProfile {
        val p = MqttProfile(
            o.optString("id", newId()),
            o.optString("name", "プロファイル"),
            o.optString("host"),
            o.optString("port", "1883"),
            o.optBoolean("tls", false),
            o.optString("username"),
            o.optString("password")
        )
        val ta = o.optJSONArray("topics")
        if (ta != null) for (i in 0 until ta.length()) p.topics.add(ta.optString(i))
        val ra = o.optJSONArray("rules")
        if (ra != null) {
            for (i in 0 until ra.length()) {
                val ro = ra.optJSONObject(i) ?: continue
                p.rules.add(
                    MonitorRules.Rule(
                        ro.optString("name"), ro.optString("topicPattern"),
                        ro.optString("kind", "always"), ro.optString("text"),
                        ro.optString("jsonField"), ro.optString("jsonOp", ">"),
                        ro.optString("jsonValue"), ro.optBoolean("enabled", true)
                    )
                )
            }
        }
        return p
    }
}

// ---- Meshtastic settings with 8 channel slots ----

data class MeshSlot(var name: String = "", var psk: String = "", var enabled: Boolean = false)

data class MeshConfig(
    var host: String = "mqtt.meshtastic.org",
    var port: String = "1883",
    var tls: Boolean = false,
    var username: String = "",
    var password: String = "",
    var topic: String = "msh/JP/#",
    val slots: MutableList<MeshSlot> = ArrayList()
) {
    // The virtual own node (item 202): an identity this
    // device sends AS, configured in the settings. The node
    // number is generated once per install; names default
    // to neutral values derived from it. Sending stays off
    // until the user turns it on.
    var ownNodeNum: Long = 0
    var ownLongName: String = ""
    var ownShortName: String = ""
    var ownSendEnabled: Boolean = false
    var ownNextPacketId: Long = 1
    fun keyOf(slot: MeshSlot): ByteArray {
        if (slot.psk.isEmpty()) return Meshtastic.DEFAULT_KEY
        val raw: ByteArray = try {
            Base64.decode(slot.psk, Base64.DEFAULT) ?: return Meshtastic.DEFAULT_KEY
        } catch (e: Exception) {
            return Meshtastic.DEFAULT_KEY
        }
        return Meshtastic.expandPsk(raw) ?: Meshtastic.DEFAULT_KEY
    }

    fun keysByHash(): Map<Int, ByteArray> {
        val map = HashMap<Int, ByteArray>()
        for (name in Meshtastic.PRESET_NAMES) {
            map[Meshtastic.channelHash(name, Meshtastic.DEFAULT_KEY)] =
                Meshtastic.DEFAULT_KEY
        }
        for (slot in slots) {
            if (slot.enabled && slot.name.isNotEmpty()) {
                val key = keyOf(slot)
                map[Meshtastic.channelHash(slot.name, key)] = key
            }
        }
        return map
    }

    fun labelByHash(): Map<Int, String> {
        val map = HashMap<Int, String>()
        for (name in Meshtastic.PRESET_NAMES) {
            map[Meshtastic.channelHash(name, Meshtastic.DEFAULT_KEY)] = name
        }
        slots.forEachIndexed { index, slot ->
            if (slot.enabled && slot.name.isNotEmpty()) {
                map[Meshtastic.channelHash(slot.name, keyOf(slot))] =
                    slot.name
            }
        }
        return map
    }
}

object MeshSettings {

    private fun file(context: Context): File = File(context.filesDir, "meshtastic.json")

    fun defaultConfig(): MeshConfig {
        val c = MeshConfig()
        repeat(8) { c.slots.add(MeshSlot()) }
        c.slots[0] = MeshSlot("LongFast", "", true)
        return c
    }

    fun load(context: Context): MeshConfig {
        val c = defaultConfig()
        val bytes = Storage.stateBytesMigrating(context, "meshtastic.json", file(context))
            ?: return c
        try {
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            c.host = root.optString("host", c.host)
            c.port = root.optString("port", c.port)
            c.tls = root.optBoolean("tls", false)
            c.username = root.optString("username")
            c.password = root.optString("password")
            c.topic = root.optString("topic", c.topic)
            c.ownNodeNum = root.optLong("ownNodeNum", 0)
            c.ownLongName = root.optString("ownLongName", "")
            c.ownShortName = root.optString("ownShortName", "")
            c.ownSendEnabled = root.optBoolean("ownSendEnabled", false)
            c.ownNextPacketId = root.optLong("ownNextPacketId", 1)
            val sa = root.optJSONArray("slots")
            if (sa != null) {
                for (i in 0 until minOf(sa.length(), 8)) {
                    val o = sa.optJSONObject(i) ?: continue
                    c.slots[i] = MeshSlot(
                        o.optString("name"), o.optString("psk"),
                        o.optBoolean("enabled", false)
                    )
                }
            } else if (root.has("channelName")) {
                // Migrate the single-channel settings.
                c.slots[0] = MeshSlot(
                    root.optString("channelName", "LongFast"),
                    root.optString("psk"), true
                )
            }
        } catch (e: Exception) {
        }
        return c
    }

    fun save(context: Context, c: MeshConfig): Boolean {
        // The packet-id counter must never move backwards:
        // two config copies (the screen's and the live
        // session's) save over each other, and a regressed
        // counter would replay a (sender, id) pair that
        // receivers drop as a duplicate (item 202 audit).
        try {
            val storedBytes = Storage.stateBytesMigrating(
                context, "meshtastic.json", file(context)
            )
            if (storedBytes != null && c.ownNodeNum != 0L) {
                val stored = JSONObject(storedBytes.toString(Charsets.UTF_8))
                if (stored.optLong("ownNodeNum", 0) == c.ownNodeNum) {
                    val storedNext = stored.optLong("ownNextPacketId", 1)
                    if (storedNext > c.ownNextPacketId) {
                        c.ownNextPacketId = storedNext
                    }
                }
            }
        } catch (e: Exception) {
        }
        return try {
            val root = JSONObject()
            root.put("host", c.host)
            root.put("port", c.port)
            root.put("tls", c.tls)
            root.put("username", c.username)
            root.put("password", c.password)
            root.put("topic", c.topic)
            root.put("ownNodeNum", c.ownNodeNum)
            root.put("ownLongName", c.ownLongName)
            root.put("ownShortName", c.ownShortName)
            root.put("ownSendEnabled", c.ownSendEnabled)
            root.put("ownNextPacketId", c.ownNextPacketId)
            val sa = JSONArray()
            for (s in c.slots) {
                val o = JSONObject()
                o.put("name", s.name)
                o.put("psk", s.psk)
                o.put("enabled", s.enabled)
                sa.put(o)
            }
            root.put("slots", sa)
            // Internal only, like the MQTT profiles:
            // the slots hold channel PSKs (item 157).
            Storage.writeStateBytesInternalOnly(context, "meshtastic.json", root.toString().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            false
        }
    }

    /** Generate the virtual node's identity once (item
     *  202): a random node number, a packet-id counter
     *  seeded at random (a reinstalled app must never replay
     *  a (sender, id) pair a receiver still remembers), and
     *  neutral default names from the number — the stock
     *  firmware's convention. Names the user typed are
     *  never overwritten. Persists when anything changed. */
    fun ensureIdentity(context: Context, c: MeshConfig) {
        var changed = false
        if (c.ownNodeNum == 0L) {
            val rnd = java.security.SecureRandom()
            var n = rnd.nextInt(0x7FFFFFFF).toLong()
            if (n == 0L) n = 1
            c.ownNodeNum = n
            c.ownNextPacketId = 1L + rnd.nextInt(0x3FFFFFFF).toLong()
            changed = true
        }
        val suffix = "%04X".format(c.ownNodeNum and 0xFFFF)
        if (c.ownLongName.isEmpty()) {
            c.ownLongName = "SCRIPTORIUM $suffix"
            changed = true
        }
        if (c.ownShortName.isEmpty()) {
            c.ownShortName = suffix
            changed = true
        }
        if (changed) save(context, c)
    }
}

// ---- Sessions and the hub ----

data class MeshRow(
    val timeMs: Long,
    val slot: Int, // channel slot 0-7, or -1 when no slot matches
    // Display kind for the kind switches: text, nodeinfo,
    // position, telemetry, or other (encrypted, gateway
    // state, unparseable, everything else).
    val kind: String = "other",
    // The row's parts, composed into the visible line by
    // the screen, so each part (destination, kind name,
    // timestamp) can be switched off without losing it.
    // Rows that are not packets (gateway state, unparseable
    // data) leave fromText empty and carry the whole line
    // in body.
    val fromText: String = "",
    val toText: String = "",
    val channelText: String = "",
    val kindName: String = "",
    val body: String = "",
    val detail: String = "",
    // Sender's node number, so the screen can resolve the
    // CURRENT name for this sender at display time (names
    // are learned from NODEINFO packets whenever they
    // arrive, and then apply to earlier rows too).
    val fromNum: Long = 0
)

class MonitorSession(val id: String, val kind: String) {
    var title: String = ""
    /** App context for the automatic log file (spec
     *  item 108); set when the session is connected. */
    var appContext: Context? = null
    var client: MqttClient? = null
    var wantConnected = false
    var connected = false
    var reconnectPending = false
    var profile: MqttProfile? = null
    var meshConfig: MeshConfig? = null
    // Timestamped log entries, so several sessions can be
    // merged into one chronological view (the ALL filter).
    val logEntries = ArrayDeque<Pair<Long, String>>()
    var messageCount = 0
    var hitCount = 0
    // Meshtastic only:
    val meshRows = ArrayDeque<MeshRow>()
    var decodedCount = 0
    val nodeNames = LinkedHashMap<Long, String>()
    // Short names beside the long ones, so the screen can
    // show either (item 180).
    val nodeShortNames = LinkedHashMap<Long, String>()
    // Packets already shown, keyed by sender + packet id
    // (the mesh's own deduplication key): hopped copies,
    // copies published by other gateways, and the plaintext
    // JSON copy of a packet are all shown only once.
    val seenPackets = HashMap<String, Long>()
    // Packet id -> sender, so a reply can name its
    // destination (the sender of the packet it answers).
    val packetSenders = LinkedHashMap<Long, Long>()

    /** True when this packet was already shown inside the
     *  window; records it otherwise. Mirrors
     *  tests/mesh_dedup_test.py. */
    fun markSeen(key: String): Boolean {
        synchronized(seenPackets) {
            val now = System.currentTimeMillis()
            val seenAt = seenPackets[key]
            if (seenAt != null && now - seenAt <= 600_000L) return true
            seenPackets[key] = now
            if (seenPackets.size > 400) {
                val cutoff = now - 600_000L
                seenPackets.entries.removeIf { it.value < cutoff }
                if (seenPackets.size > 400) {
                    // Evict only the oldest half. Clearing the
                    // whole map (the old behavior) forgot every
                    // packet inside the window at once, so
                    // hopped copies arriving right after the
                    // clear were shown again (audit 2026-11-28).
                    val sorted = seenPackets.entries.sortedBy { it.value }
                    val drop = sorted.size - 200
                    for (i in 0 until drop) {
                        seenPackets.remove(sorted[i].key)
                    }
                    seenPackets[key] = now
                }
            }
            return false
        }
    }

    /** Records a node name, capping the map (audit
     *  2026-11-28: it grew without bound). Callers hold the
     *  session lock, like the other nodeNames accesses. */
    fun putNodeName(id: Long, name: String) {
        nodeNames[id] = name
        while (nodeNames.size > 2000) {
            val eldest = nodeNames.keys.firstOrNull() ?: break
            nodeNames.remove(eldest)
        }
    }

    /** Same as putNodeName, for the short name. */
    fun putNodeShortName(id: Long, name: String) {
        nodeShortNames[id] = name
        while (nodeShortNames.size > 2000) {
            val eldest = nodeShortNames.keys.firstOrNull() ?: break
            nodeShortNames.remove(eldest)
        }
    }

    fun addLog(line: String) {
        synchronized(logEntries) {
            logEntries.addLast(System.currentTimeMillis() to line)
            while (logEntries.size > 500) logEntries.removeFirst()
        }
    }

    fun addMeshRow(
        slot: Int, kind: String = "other",
        fromText: String = "", toText: String = "",
        channelText: String = "", kindName: String = "",
        body: String = "", detail: String = "",
        fromNum: Long = 0
    ) {
        synchronized(meshRows) {
            meshRows.addFirst(
                MeshRow(
                    System.currentTimeMillis(), slot, kind,
                    fromText, toText, channelText, kindName, body, detail,
                    fromNum
                )
            )
            while (meshRows.size > 200) meshRows.removeLast()
        }
        // Automatic log file (item 108): while connected,
        // every row is also appended to the day's
        // meshtastic log, so the record survives the app.
        val ctx = appContext ?: return
        val timeMs = System.currentTimeMillis()
        val stamp = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
            .format(
                java.time.LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(timeMs),
                    java.time.ZoneId.systemDefault()
                )
            )
        val parts = mutableListOf<String>()
        if (channelText.isNotEmpty()) parts.add("[$channelText]")
        if (fromText.isNotEmpty()) parts.add("$fromText → $toText")
        if (kindName.isNotEmpty()) parts.add(kindName)
        if (body.isNotEmpty()) parts.add(body)
        if (parts.isNotEmpty()) {
            MonitorHub.logMeshLine(ctx, "[$stamp] " + parts.joinToString(" "))
        }
    }
}

/**
 * The monitor log files (spec item 110): one file per
 * monitor per day under Documents/monitor, written so
 * they can never grow without bound — a file part is
 * capped at 10 MB (then the day rolls to _2, _3, ...),
 * files older than 30 days are deleted, and if the
 * folder still passes 500 MB the oldest go first. The
 * sweep runs at most once an hour per process.
 */
object MonitorLogFiles {
    private const val MAX_FILE_BYTES = 10L * 1024 * 1024
    private const val RETENTION_MS = 30L * 24 * 3600 * 1000
    private const val MAX_TOTAL_BYTES = 500L * 1024 * 1024
    private var lastSweepMs = 0L

    fun dir(ctx: Context): File =
        File(Storage.docsDir(ctx), "monitor").apply { mkdirs() }

    /** Append one line to base's current part. */
    fun append(ctx: Context, base: String, line: String) {
        try {
            val d = dir(ctx)
            sweep(d)
            val file = targetFile(d, base)
            file.appendText(line + "\n", Charsets.UTF_8)
        } catch (e: Exception) {
        }
    }

    private fun targetFile(d: File, base: String): File {
        var n = 1
        while (true) {
            val f = if (n == 1) File(d, "$base.log") else File(d, "${base}_$n.log")
            if (!f.exists() || f.length() < MAX_FILE_BYTES) return f
            n++
        }
    }

    private fun sweep(d: File) {
        val now = System.currentTimeMillis()
        if (now - lastSweepMs < 3600_000L) return
        lastSweepMs = now
        try {
            val files = d.listFiles { f -> f.isFile && f.name.endsWith(".log") }
                ?.sortedBy { it.lastModified() } ?: return
            var total = 0L
            val keep = mutableListOf<java.io.File>()
            for (f in files) {
                if (now - f.lastModified() > RETENTION_MS) {
                    f.delete()
                } else {
                    total += f.length()
                    keep.add(f)
                }
            }
            var i = 0
            while (total > MAX_TOTAL_BYTES && i < keep.size) {
                total -= keep[i].length()
                keep[i].delete()
                i++
            }
        } catch (e: Exception) {
        }
    }
}

object MonitorHub {

    val sessions = LinkedHashMap<String, MonitorSession>()

    @Volatile var uiListener: (() -> Unit)? = null

    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    private fun context(context: Context): Context {
        val app = context.applicationContext
        appContext = app
        return app
    }

    fun session(id: String, kind: String): MonitorSession =
        sessions.getOrPut(id) { MonitorSession(id, kind) }

    // The set of sessions that should be live survives process
    // death: if the system kills and restarts the service, the
    // monitoring resumes by itself (see MonitorService.onCreate).
    private fun persistActive(ctx: Context) {
        val ids = sessions.values.filter { it.wantConnected }.map { it.id }
        Prefs.named(ctx, "monitor_active")
            .edit().putStringSet("sessions", HashSet(ids)).apply()
    }

    fun restoreActive(context: Context) {
        val ctx = context.applicationContext
        if (sessions.values.any { it.wantConnected }) return
        val ids = Prefs.named(ctx, "monitor_active")
            .getStringSet("sessions", emptySet()) ?: emptySet()
        if (ids.isEmpty()) return
        if ("mesh" in ids) {
            connectMesh(ctx, MeshSettings.load(ctx))
        }
        val profiles = MqttProfiles.load(ctx)
        for (p in profiles) {
            if (("mqtt:" + p.id) in ids && p.host.isNotEmpty() && p.topics.isNotEmpty()) {
                connectMqtt(ctx, p)
            }
        }
    }

    fun anyActive(): Boolean = sessions.values.any { it.wantConnected }

    fun notifyUi() {
        mainHandler.post {
            MonitorService.refreshNotification()
            uiListener?.invoke()
        }
    }

    // ---- MQTT profiles ----

    fun connectMqtt(context: Context, profile: MqttProfile) {
        val ctx = context(context)
        val s = session("mqtt:" + profile.id, "mqtt")
        s.title = profile.name
        s.profile = profile
        s.wantConnected = true
        startClient(ctx, s)
        MonitorService.start(ctx)
        persistActive(ctx)
        notifyUi()
    }

    fun disconnectMqtt(context: Context, profileId: String) {
        val s = sessions["mqtt:" + profileId] ?: return
        s.wantConnected = false
        s.connected = false
        try { s.client?.disconnect() } catch (e: Exception) {
        }
        s.client = null
        s.addLog("（切断しました）")
        persistActive(context.applicationContext)
        MonitorService.stopIfIdle(context)
        notifyUi()
    }

    // ---- Meshtastic ----

    fun connectMesh(context: Context, config: MeshConfig) {
        val ctx = context(context)
        val s = session("mesh", "mesh")
        s.appContext = ctx
        s.title = "Meshtastic"
        s.meshConfig = config
        s.wantConnected = true
        startClient(ctx, s)
        MonitorService.start(ctx)
        persistActive(ctx)
        notifyUi()
    }

    fun disconnectMesh(context: Context) {
        val s = sessions["mesh"] ?: return
        s.wantConnected = false
        s.connected = false
        try { s.client?.disconnect() } catch (e: Exception) {
        }
        s.client = null
        s.addLog("（切断しました）")
        persistActive(context.applicationContext)
        MonitorService.stopIfIdle(context)
        notifyUi()
    }

    // ---- shared client management ----

    private fun startClient(ctx: Context, s: MonitorSession) {
        try { s.client?.disconnect() } catch (e: Exception) {
        }
        val listener = object : MqttClient.Listener {
            override fun onConnected() {
                s.connected = true
                if (s.kind == "mqtt") {
                    val p = s.profile
                    s.addLog("（接続しました。購読: ${p?.topics?.joinToString(", ")}）")
                } else {
                    s.addLog("（接続しました。購読: ${s.meshConfig?.topic}）")
                }
                if (s.kind == "mesh") announceNodeInfo(s)
                notifyUi()
            }

            override fun onMessage(topic: String, payload: ByteArray) {
                if (s.kind == "mqtt") handleMqttMessage(ctx, s, topic, payload)
                else handleMeshMessage(s, topic, payload)
                notifyUi()
            }

            override fun onError(message: String) {
                s.connected = false
                s.addLog("（$message）")
                scheduleReconnect(ctx, s)
                notifyUi()
            }

            override fun onClosed() {
                val was = s.connected
                s.connected = false
                if (was) s.addLog("（切断されました）")
                scheduleReconnect(ctx, s)
                notifyUi()
            }
        }
        val c = MqttClient(listener)
        s.client = c
        when (s.kind) {
            "mqtt" -> {
                val p = s.profile ?: return
                s.addLog("（接続しています… ${p.host}:${p.port}）")
                c.connect(
                    p.host, p.port.toIntOrNull() ?: 1883, p.tls,
                    "scriptorium-" + (System.currentTimeMillis() % 100000),
                    p.username.ifEmpty { null }, p.password.ifEmpty { null },
                    p.topics.toList()
                )
            }
            else -> {
                val cfg = s.meshConfig ?: return
                s.addLog("（接続しています… ${cfg.host}）")
                c.connect(
                    cfg.host, cfg.port.toIntOrNull() ?: 1883, cfg.tls,
                    "scriptorium-mesh-" + (System.currentTimeMillis() % 100000),
                    cfg.username.ifEmpty { null }, cfg.password.ifEmpty { null },
                    listOf(cfg.topic)
                )
            }
        }
    }

    /** Take the next packet id and persist the advance
     *  BEFORE anything is published with it: an id burned
     *  by a crash is a gap, never a reuse — receivers drop
     *  a repeated (sender, id) pair as a duplicate (the
     *  failure MeshtastiQuest root-caused in 2026-12). */
    private fun takePacketId(ctx: Context, cfg: MeshConfig): Long {
        val id = cfg.ownNextPacketId
        cfg.ownNextPacketId = if (id >= 0xFFFFFFF0L) 1 else id + 1
        MeshSettings.save(ctx, cfg)
        return id
    }

    /** Announce the virtual node on the first configured
     *  channel, so other nodes learn its name (item 202). */
    private fun announceNodeInfo(s: MonitorSession) {
        val cfg = s.meshConfig ?: return
        if (!cfg.ownSendEnabled || cfg.ownNodeNum == 0L) return
        val ctx = appContext ?: return
        val slot = cfg.slots.firstOrNull { it.enabled && it.name.isNotEmpty() }
            ?: return
        val id = takePacketId(ctx, cfg)
        val up = MeshSend.buildNodeInfoUplink(
            MeshSend.regionOf(cfg.topic), slot.name, cfg.keyOf(slot),
            cfg.ownNodeNum, cfg.ownLongName, cfg.ownShortName, id
        )
        if (s.client?.publish(up.topic, up.envelope) == true) {
            s.addLog("（ノード情報を送信しました: ${cfg.ownLongName}）")
        }
    }

    /** Send one text message from the virtual own node
     *  (item 202). Null on success; otherwise the reason,
     *  in words for the screen's toast. */
    fun sendMeshText(context: Context, slotIndex: Int, text: String): String? {
        val ctx = context(context)
        val s = sessions["mesh"] ?: return "未接続です"
        val cfg = s.meshConfig ?: return "未接続です"
        if (!cfg.ownSendEnabled) return "送信が有効になっていません"
        if (!s.connected) return "未接続です"
        val slot = cfg.slots.getOrNull(slotIndex)
        if (slot == null || !slot.enabled || slot.name.isEmpty()) {
            return "送信先のチャンネルが設定されていません"
        }
        MeshSettings.ensureIdentity(ctx, cfg)
        val client = s.client ?: return "未接続です"
        val id = takePacketId(ctx, cfg)
        val up = MeshSend.buildTextUplink(
            MeshSend.regionOf(cfg.topic), slot.name, cfg.keyOf(slot),
            cfg.ownNodeNum, text, id
        ) ?: return "文章が長すぎます（200バイトまで）"
        if (!client.publish(up.topic, up.envelope)) return "送信できませんでした"
        s.addLog("（送信しました → ${slot.name}: $text）")
        notifyUi()
        return null
    }

    private fun scheduleReconnect(ctx: Context, s: MonitorSession) {
        if (!s.wantConnected || s.reconnectPending) return
        s.reconnectPending = true
        mainHandler.postDelayed({
            s.reconnectPending = false
            if (s.wantConnected && !s.connected) {
                s.addLog("（再接続しています…）")
                startClient(ctx, s)
                notifyUi()
            }
        }, 15_000)
    }

    private fun now(): String = LocalDateTime.now().format(timeFmt)

    private fun stampOf(ms: Long): String = LocalDateTime.ofInstant(
        java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault()
    ).format(timeFmt)

    /** Who a reply points at: the sender of the original
     *  packet when this session saw it, else its id. */
    private fun replyLabel(s: MonitorSession, replyId: Long): String {
        val target = synchronized(s) { s.packetSenders[replyId] }
            ?: return "#%08x".format(replyId)
        return synchronized(s) { s.nodeNames[target] }
            ?: Meshtastic.nodeLabel(target)
    }

    private fun noteSender(s: MonitorSession, id: Long, from: Long) {
        if (id == 0L) return
        synchronized(s) {
            // Evict the oldest entries instead of clearing
            // the whole map (audit 2026-11-28).
            while (s.packetSenders.size > 500) {
                val eldest = s.packetSenders.keys.firstOrNull() ?: break
                s.packetSenders.remove(eldest)
            }
            s.packetSenders[id] = from
        }
    }

    private fun decodePayload(payload: ByteArray): String {
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(payload)).toString()
        } catch (e: Exception) {
            // Not text: show the whole payload as hex rather
            // than a cut-off preview.
            val sb = StringBuilder("(binary) ")
            for (i in payload.indices) sb.append("%02X ".format(payload[i]))
            sb.toString().trimEnd()
        }
    }

    private fun handleMqttMessage(ctx: Context, s: MonitorSession, topic: String, payload: ByteArray) {
        val p = s.profile ?: return
        val text = decodePayload(payload)
        val matched = p.rules.filter { MonitorRules.matches(it, topic, text) }
        val stamp = now()
        synchronized(s) {
            s.messageCount++
            if (matched.isEmpty()) {
                s.addLog("$topic $text")
            } else {
                for (rule in matched) {
                    s.hitCount++
                    s.addLog("★ $topic $text")
                    appendToFile(ctx, hitsFile(ctx), "[$stamp] ${rule.name} $topic $text")
                }
            }
        }
        appendToFile(ctx, dailyFile(ctx), "[$stamp] $topic $text")
    }

    /** Append one line to the day's Meshtastic log file
     *  (item 108), beside the MQTT daily logs. */
    fun logMeshLine(ctx: Context, line: String) {
        MonitorLogFiles.append(ctx, "meshtastic_${LocalDate.now()}", line)
    }

    private fun appendToFile(ctx: Context, file: File, line: String) {
        // All monitor log files go through the capped,
        // rotated, pruned writer (item 110). The base
        // name is the file name without ".log".
        MonitorLogFiles.append(ctx, file.name.removeSuffix(".log"), line)
    }

    private fun dailyFile(ctx: Context): File =
        File(MonitorLogFiles.dir(ctx), "mqtt_${LocalDate.now()}.log")

    private fun hitsFile(ctx: Context): File =
        File(MonitorLogFiles.dir(ctx), "rule_hits.log")

    /** Deduplication key for one packet: sender + packet
     *  id; id-less packets fall back to the payload prefix
     *  so distinct ones are not merged. */
    private fun packetKey(from: Long, id: Long, payload: ByteArray): String {
        if (id != 0L) return "$from:$id"
        val sb = StringBuilder()
        sb.append(from).append(":0:")
        for (i in 0 until minOf(16, payload.size)) {
            sb.append("%02x".format(payload[i]))
        }
        return sb.toString()
    }

    private fun handleMeshMessage(s: MonitorSession, topic: String, payload: ByteArray) {
        val cfg = s.meshConfig ?: return
        // Plaintext paths: gateways publish decoded copies
        // as JSON, and their own state as plain text. Both
        // arrive under the same subscription and are NOT
        // protobuf envelopes — show them as what they are.
        val jsonChannel = Meshtastic.jsonChannelName(topic)
        if (jsonChannel != null) {
            handleMeshJson(s, cfg, topic, payload, jsonChannel)
            return
        }
        val statGateway = Meshtastic.statGateway(topic)
        if (statGateway != null) {
            synchronized(s) { s.messageCount++ }
            val state = String(payload, Charsets.UTF_8).trim()
            s.addMeshRow(
                -1,
                body = "$statGateway ゲートウェイ状態: $state",
                detail = "トピック: $topic\n$state"
            )
            return
        }
        val env = try {
            Meshtastic.decodeEnvelope(payload, cfg.keysByHash())
        } catch (e: Exception) {
            null
        }
        synchronized(s) { s.messageCount++ }
        if (env == null) {
            s.addMeshRow(-1, body = "（解析できないデータ ${payload.size} バイト）")
            return
        }
        if (s.markSeen(packetKey(env.packet.from, env.packet.id, payload))) {
            return // a copy of this packet was already shown
        }
        val data = env.data
        if (data != null) {
            synchronized(s) { s.decodedCount++ }
            if (data.portnum == 4) {
                val user = Meshtastic.parseUser(data.payload)
                synchronized(s) {
                    if (user.second.isNotEmpty()) {
                        s.putNodeName(env.packet.from, user.second)
                    }
                    if (user.third.isNotEmpty()) {
                        s.putNodeShortName(env.packet.from, user.third)
                    }
                }
            }
        }
        val fromName = synchronized(s) { s.nodeNames[env.packet.from] }
        val channelLabel = cfg.labelByHash()[env.packet.channel]
        val fromText = fromName ?: Meshtastic.nodeLabel(env.packet.from)
        val toText = if (env.packet.to == 0xFFFFFFFFL) {
            "ALL"
        } else {
            Meshtastic.nodeLabel(env.packet.to)
        }
        val kindName = if (data != null) {
            Meshtastic.portnumName(data.portnum)
        } else {
            "暗号化"
        }
        val body = buildString {
            if (data != null) {
                append(Meshtastic.summarize(data))
                if (data.portnum == 1 && data.replyId != 0L) {
                    append("　↩返信先: ")
                    append(replyLabel(s, data.replyId))
                }
            } else {
                append(env.note)
            }
        }
        val detail = Meshtastic.describe(env, payload, synchronized(s) { HashMap(s.nodeNames) })
        val slotIndex = cfg.slots.indexOfFirst { slot ->
            slot.enabled && slot.name.isNotEmpty() &&
                Meshtastic.channelHash(slot.name, cfg.keyOf(slot)) == env.packet.channel
        }
        noteSender(s, env.packet.id, env.packet.from)
        val kind = when {
            data == null -> "other"
            data.portnum == 1 -> "text"
            data.portnum == 4 -> "nodeinfo"
            data.portnum == 3 -> "position"
            data.portnum == 67 -> "telemetry"
            else -> "other"
        }
        s.addMeshRow(
            slotIndex, kind, fromText, toText,
            channelLabel ?: "", kindName, body, detail,
            fromNum = env.packet.from
        )
    }

    private fun handleMeshJson(
        s: MonitorSession, cfg: MeshConfig,
        topic: String, payload: ByteArray, channelName: String
    ) {
        synchronized(s) { s.messageCount++ }
        val raw = String(payload, Charsets.UTF_8)
        val msg = Meshtastic.parseJsonMessage(topic, payload)
        if (msg == null) {
            // Still plaintext the user should see: show it raw.
            s.addMeshRow(
                -1,
                body = "平文（JSON）　$raw",
                detail = "トピック: $topic\n$raw"
            )
            return
        }
        if (s.markSeen(packetKey(msg.from, msg.id, payload))) {
            return // a copy of this packet was already shown
        }
        if (msg.type == "nodeinfo") {
            synchronized(s) {
                if (msg.longName.isNotEmpty()) s.putNodeName(msg.from, msg.longName)
                if (msg.shortName.isNotEmpty()) s.putNodeShortName(msg.from, msg.shortName)
            }
        }
        synchronized(s) { s.decodedCount++ }
        val fromName = synchronized(s) { s.nodeNames[msg.from] }
        val slotIndex = cfg.slots.indexOfFirst { slot ->
            slot.enabled && slot.name == channelName
        }
        val kindName = when (msg.type) {
            "text" -> "TEXT_MESSAGE_APP"
            "nodeinfo" -> "NODEINFO_APP"
            "position" -> "POSITION_APP"
            else -> msg.type
        }
        val body = buildString {
            append(Meshtastic.summarizeJson(msg))
            if (msg.type == "text" && msg.replyId != 0L) {
                append("　↩返信先: ")
                append(replyLabel(s, msg.replyId))
            }
        }
        noteSender(s, msg.id, msg.from)
        val kind = when (msg.type) {
            "text" -> "text"
            "nodeinfo" -> "nodeinfo"
            "position" -> "position"
            else -> "other"
        }
        s.addMeshRow(
            slotIndex, kind,
            fromName ?: Meshtastic.nodeLabel(msg.from),
            if (msg.to == 0xFFFFFFFFL) "ALL" else Meshtastic.nodeLabel(msg.to),
            "$channelName（平文）", kindName, body,
            "トピック: $topic\n$raw",
            fromNum = msg.from
        )
    }

    /** One chronological log across MQTT sessions: every
     *  session when [profileIds] is null (ALL), otherwise only
     *  the checked ones. */
    fun mergedMqttLog(profileIds: Set<String>?, showTimestamps: Boolean): List<String> {
        val all = ArrayList<Pair<Long, String>>()
        for ((id, s) in sessions) {
            if (s.kind != "mqtt") continue
            if (profileIds != null && id.removePrefix("mqtt:") !in profileIds) continue
            synchronized(s.logEntries) { all.addAll(s.logEntries) }
        }
        all.sortBy { it.first }
        // Timestamps are rendered from the stored entry
        // times, so the switch applies to lines already
        // on screen as well as new ones.
        return all.map { entry ->
            if (showTimestamps) "${stampOf(entry.first)} ${entry.second}" else entry.second
        }
    }
}

// ---- The foreground service ----

class MonitorService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "監視", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, buildNotification())
        // If the process was killed and the system restarted
        // this service, resume whatever was being monitored.
        MonitorHub.restoreActive(this)
        // A sticky restart with nothing left to hold —
        // every connection was ended before the process
        // died — must not linger as an empty service.
        if (!anyConnectionAlive()) {
            try { stopSelf() } catch (e: Exception) {
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        // The notification must die with the service. A
        // copy re-posted through NotificationManager
        // .notify() detaches from the service and would
        // otherwise stay in the shade showing the standby
        // text after the last disconnect (found on the
        // device 2026-11-27: disconnected, app closed,
        // yet the shade still said monitoring).
        try {
            @Suppress("DEPRECATION")
            stopForeground(true)
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    fun buildNotification(): Notification {
        // The notification is about monitoring; tapping it
        // lands on the monitor screen, not Home (audit
        // 2026-11-28).
        val monitorActive = MonitorHub.sessions.values.filter { it.wantConnected }
        val termAlive = TerminalHub.sessions.filter { !it.ended }
        val serialOpen = SerialHub.sessions.filter { it.connected }
        val target = when {
            monitorActive.isNotEmpty() -> MonitorActivity::class.java
            termAlive.isNotEmpty() -> TerminalActivity::class.java
            else -> SerialActivity::class.java
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val parts = mutableListOf<String>()
        parts += monitorActive.map { s ->
            val state = if (s.connected) "接続中" else "再接続待ち"
            "${s.title} $state 受信${s.messageCount}件"
        }
        parts += termAlive.map { s ->
            "ターミナル ${s.label} " +
                if (s.isConnected()) "接続中" else "接続しています"
        }
        parts += serialOpen.map { s -> "シリアル ${s.deviceName} 接続中" }
        val text = if (parts.isEmpty()) "待機中" else parts.joinToString(" / ")
        val title = if (monitorActive.isNotEmpty()) {
            "SCRIPTORIUM 監視中"
        } else {
            "SCRIPTORIUM 接続中"
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "monitor"
        private const val NOTIF_ID = 42

        @Volatile private var instance: MonitorService? = null

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, MonitorService::class.java)
                )
            } catch (e: Exception) {
            }
        }

        /** Any connection this service exists to hold:
         *  monitoring (MQTT / Meshtastic), terminal or
         *  serial. The service runs while at least one
         *  is alive and stops when the last one ends —
         *  connections live until their 切断 is pressed,
         *  not until the app leaves the foreground
         *  (item 215). */
        fun anyConnectionAlive(): Boolean =
            MonitorHub.anyActive() || TerminalHub.anyAlive() ||
                SerialHub.anyOpen()

        /** Called by the terminal and serial hubs when
         *  their connection state changes: start holding
         *  if anything is alive, stop when nothing is. */
        fun syncKeepAlive(context: Context?) {
            val ctx = context ?: return
            if (anyConnectionAlive()) {
                start(ctx)
                refreshNotification()
            } else {
                stopIfIdle(ctx)
            }
        }

        fun stopIfIdle(context: Context) {
            if (!anyConnectionAlive()) {
                try {
                    context.stopService(Intent(context, MonitorService::class.java))
                } catch (e: Exception) {
                }
            }
        }

        fun refreshNotification() {
            val svc = instance ?: return
            // Update through startForeground, never
            // through NotificationManager.notify(): a
            // notification re-posted with notify() is no
            // longer removed when the service stops,
            // which is exactly how a standby notification
            // came to outlive the monitoring.
            try {
                svc.startForeground(NOTIF_ID, svc.buildNotification())
            } catch (e: Exception) {
            }
        }
    }
}
