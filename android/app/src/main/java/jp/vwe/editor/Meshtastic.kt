package jp.vwe.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
* Meshtastic layered decode (spec item B12). A direct port of
* tests/meshtastic_test.py, whose battery passes against real
* captured traffic (a public-mesh ServiceEnvelope decrypted with
* the default key into the expected TRACEROUTE Data message).
*
* Layers: MQTT payload = ServiceEnvelope -> MeshPacket -> Data
* (cleartext or AES-CTR channel-encrypted) -> app payload by
* portnum. The transmit mirror lives in MeshSend.kt
* (item 202) and is gated by the own-node switch.
*
* Protocol facts (verified 2026-11-26 against the official
* Meshtastic security documentation and firmware descriptions):
* channel encryption is AES-CTR; the nonce is packet id (u64 LE)
* || sender node (u32 LE) || block counter (u32, from 0); the
* default key (PSK shorthand 1, written "AQ==") is
* d4f1bb3a20290759f0bcffabcf4e6901; the channel hash is
* xor(name bytes) ^ xor(key bytes).
*/

/** Minimal protobuf reader: (field, wire, value) triples. */
object Proto {
class Field(val number: Int, val wire: Int, val value: Any)

fun parse(buf: ByteArray): List<Field> {
val out = ArrayList<Field>()
var pos = 0
fun varint(): Long {
var result = 0L
var shift = 0
while (pos < buf.size) {
val b = buf[pos].toInt() and 0xFF
pos++
// A varint is at most 10 bytes; past 64 bits of shift
// the value is garbage anyway, so stop accumulating
// instead of wrapping the shift around.
if (shift < 64) {
result = result or ((b and 0x7F).toLong() shl shift)
}
if (b and 0x80 == 0) return result
shift += 7
}
return result
}
while (pos < buf.size) {
val tag = varint()
val number = (tag shr 3).toInt()
when (val wire = (tag and 7).toInt()) {
0 -> out.add(Field(number, wire, varint()))
2 -> {
val rawLen = varint()
// A corrupt or hostile length (negative once squeezed
// into an Int, or past the end of the buffer) clamps
// to what actually remains instead of throwing out of
// the parser (audit 2026-11-28).
val avail = buf.size - pos
val len = if (rawLen < 0 || rawLen > avail) avail else rawLen.toInt()
out.add(Field(number, wire, buf.copyOfRange(pos, pos + len)))
pos += len
}
5 -> {
val end = minOf(pos + 4, buf.size)
out.add(Field(number, wire, buf.copyOfRange(pos, end)))
pos = end
}
1 -> {
val end = minOf(pos + 8, buf.size)
out.add(Field(number, wire, buf.copyOfRange(pos, end)))
pos = end
}
else -> return out
}
}
return out
}

fun bytes(fields: List<Field>, number: Int): ByteArray? =
fields.firstOrNull { it.number == number}?.value as? ByteArray

fun varint(fields: List<Field>, number: Int, default: Long = 0): Long =
(fields.firstOrNull { it.number == number}?.value as? Long)?: default

fun fixed32(fields: List<Field>, number: Int, default: Long = 0): Long {
val b = bytes(fields, number)?: return default
if (b.size < 4) return default
return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
}

fun fixed32Signed(fields: List<Field>, number: Int, default: Int = 0): Int {
val b = bytes(fields, number)?: return default
if (b.size < 4) return default
return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
}

fun fixed32Float(fields: List<Field>, number: Int, default: Float = 0f): Float {
val b = bytes(fields, number)?: return default
if (b.size < 4) return default
return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).float
}

fun signedVarint(fields: List<Field>, number: Int, default: Int = 0): Int =
varint(fields, number, default.toLong()).toInt()
}

object Meshtastic {

val DEFAULT_KEY: ByteArray = byteArrayOf(
0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a,
0x20, 0x29, 0x07, 0x59,
0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(),
0xcf.toByte(), 0x4e, 0x69, 0x01
)

/** Preset names that share the default key on public meshes. */
val PRESET_NAMES = listOf(
"LongFast", "LongSlow", "LongModerate", "MediumFast",
"MediumSlow", "ShortFast", "ShortSlow", "ShortTurbo",
"SFNarrow", "SFLong", "VLongSlow"
)

fun channelHash(name: String, key: ByteArray): Int {
var h = 0
for (b in name.toByteArray(Charsets.UTF_8)) h = h xor (b.toInt() and 0xFF)
for (b in key) h = h xor (b.toInt() and 0xFF)
return h
}

/** ChannelSettings psk semantics: empty = no encryption;
* 1 byte = shorthand (0 none, 1 default, n = default with
* last byte += n-1); otherwise the raw key. */
fun expandPsk(psk: ByteArray): ByteArray? {
if (psk.isEmpty()) return null
if (psk.size == 1) {
val n = psk[0].toInt() and 0xFF
if (n == 0) return null
val key = DEFAULT_KEY.copyOf()
key[key.size - 1] = ((key[key.size - 1].toInt() and 0xFF) + (n - 1)).toByte()
return key
}
return psk
}

fun aesCtr(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
val cipher = Cipher.getInstance("AES/CTR/NoPadding")
cipher.init(
Cipher.ENCRYPT_MODE,
SecretKeySpec(key, "AES"),
IvParameterSpec(nonce)
)
return cipher.doFinal(data)
}

/** AES-CTR is symmetric: one routine encrypts and
 *  decrypts. The nonce is packet id (u64 LE) || sender
 *  node (u32 LE) || block counter (u32, from 0). */
private fun cryptData(data: ByteArray, packetId: Long, fromNode: Long, key: ByteArray): ByteArray {
val nonce = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
.putLong(packetId).putInt(fromNode.toInt()).putInt(0).array()
return aesCtr(key, nonce, data)
}

fun decryptData(encrypted: ByteArray, packetId: Long, fromNode: Long, key: ByteArray): ByteArray =
cryptData(encrypted, packetId, fromNode, key)

fun encryptData(plain: ByteArray, packetId: Long, fromNode: Long, key: ByteArray): ByteArray =
cryptData(plain, packetId, fromNode, key)

// ---- message structures ----

class DataMsg(
val portnum: Int,
val payload: ByteArray,
val wantResponse: Boolean,
val requestId: Long,
val replyId: Long
)

class Packet(
val from: Long, val to: Long, val channel: Int,
val decoded: ByteArray?, val encrypted: ByteArray?,
val id: Long, val rxTime: Long, val rxSnr: Float,
val hopLimit: Int, val wantAck: Boolean, val rxRssi: Int,
val viaMqtt: Boolean, val hopStart: Int,
val pkiEncrypted: Boolean, val relayNode: Int
)

class Envelope(
val packet: Packet,
val channelId: String,
val gatewayId: String,
var data: DataMsg? = null,
var note: String = ""
)

fun parseData(buf: ByteArray): DataMsg {
val f = Proto.parse(buf)
return DataMsg(
Proto.varint(f, 1).toInt(),
Proto.bytes(f, 2)?: ByteArray(0),
Proto.varint(f, 3)!= 0L,
Proto.varint(f, 6),
Proto.varint(f, 7)
)
}

fun parsePacket(buf: ByteArray): Packet {
val f = Proto.parse(buf)
return Packet(
Proto.fixed32(f, 1),
Proto.fixed32(f, 2),
Proto.varint(f, 3).toInt(),
Proto.bytes(f, 4),
Proto.bytes(f, 5),
Proto.fixed32(f, 6),
Proto.fixed32(f, 7),
Proto.fixed32Float(f, 8),
Proto.varint(f, 9).toInt(),
Proto.varint(f, 10)!= 0L,
Proto.signedVarint(f, 12),
Proto.varint(f, 14)!= 0L,
Proto.varint(f, 15).toInt(),
Proto.varint(f, 17)!= 0L,
Proto.varint(f, 19).toInt()
)
}

fun decodeEnvelope(buf: ByteArray, keysByHash: Map<Int, ByteArray>): Envelope {
val f = Proto.parse(buf)
val packet = parsePacket(Proto.bytes(f, 1)?: ByteArray(0))
val env = Envelope(
packet,
String(Proto.bytes(f, 2)?: ByteArray(0), Charsets.UTF_8),
String(Proto.bytes(f, 3)?: ByteArray(0), Charsets.UTF_8)
)
if (packet.decoded!= null) {
env.data = try {
parseData(packet.decoded)
} catch (e: Exception) {
env.note = "Dataとして読めませんでした"
null
}
} else if (packet.encrypted!= null) {
if (packet.pkiEncrypted) {
env.note = "PKI暗号化（復号できません）"
} else {
val key = keysByHash[packet.channel]
if (key == null) {
env.note = "チャンネルハッシュ ${packet.channel} の鍵がありません"
} else {
val plain = decryptData(packet.encrypted, packet.id, packet.from, key)
env.data = try {
parseData(plain)
} catch (e: Exception) {
env.note = "復号結果がDataとして読めませんでした"
null
}
}
}
}
return env
}

// ---- app payloads ----

fun parseUser(buf: ByteArray): Triple<String, String, String> {
val f = Proto.parse(buf)
fun s(n: Int) = String(Proto.bytes(f, n)?: ByteArray(0), Charsets.UTF_8)
return Triple(s(1), s(2), s(3))
}

fun parsePosition(buf: ByteArray): Triple<Double?, Double?, Int?> {
val f = Proto.parse(buf)
val lat = if (Proto.bytes(f, 1)!= null) Proto.fixed32Signed(f, 1) / 1e7 else null
val lon = if (Proto.bytes(f, 2)!= null) Proto.fixed32Signed(f, 2) / 1e7 else null
val alt = if (f.any { it.number == 3}) Proto.varint(f, 3).toInt() else null
return Triple(lat, lon, alt)
}

fun portnumName(portnum: Int): String = when (portnum) {
0 -> "UNKNOWN_APP"
1 -> "TEXT_MESSAGE_APP"
2 -> "REMOTE_HARDWARE_APP"
3 -> "POSITION_APP"
4 -> "NODEINFO_APP"
5 -> "WAYPOINT_APP"
6 -> "WAYPOINT_REPLY_APP"
7 -> "DETECTION_SENSOR_APP"
8 -> "ALERT_APP"
9 -> "REPLY_APP"
10 -> "IP_TUNNEL_APP"
11 -> "PAXCOUNTER_APP"
32 -> "ROUTING_APP"
33 -> "ADMIN_APP"
34 -> "AUDIO_APP"
64 -> "SERIAL_APP"
65 -> "STORE_FORWARD_APP"
66 -> "RANGE_TEST_APP"
67 -> "TELEMETRY_APP"
68 -> "ZPS_APP"
69 -> "SIMULATOR_APP"
70 -> "TRACEROUTE_APP"
71 -> "NEIGHBORINFO_APP"
72 -> "ATAK_PLUGIN"
73 -> "MAP_REPORT_APP"
74 -> "POWERSTRESS_APP"
75 -> "RETICULUM_TUNNEL_APP"
76 -> "CAYENNE_APP"
77 -> "PRIVATE_APP"
else -> "PORT_$portnum"
}

fun nodeLabel(nodeNum: Long): String = "!%08x".format(nodeNum)

/** Parse a node id typed by the user (item 206): "!" plus 8
 *  hex digits, the "!" optional. Returns the unsigned 32-bit
 *  node number, or null when the text is not a node id. */
fun parseNodeId(text: String): Long? {
var s = text.trim()
if (s.startsWith("!")) s = s.substring(1)
if (s.length != 8) return null
if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
val v = s.toLongOrNull(16) ?: return null
return if (v in 1..0xFFFFFFFFL) v else null
}

// ---- plaintext (JSON topic) messages ----

/** A decoded, plaintext copy of a packet, published by a
 *  gateway as JSON on msh/<region>/2/json/<channel>/<gw>.
 *  Mirrors tests/meshtastic_json_test.py. */
data class JsonMsg(
    val channelName: String, val from: Long, val to: Long, val id: Long,
    val type: String, val text: String, val longName: String,
    val shortName: String, val latitude: Double?, val longitude: Double?,
    val replyId: Long = 0
)

/** The channel name of a /2/json/ topic, or null. */
fun jsonChannelName(topic: String): String? {
    val parts = topic.split('/')
    for (i in parts.indices) {
        if (parts[i] == "json" && i + 1 < parts.size) return parts[i + 1]
    }
    return null
}

/** The gateway id of a /2/stat/ topic, or null. */
fun statGateway(topic: String): String? {
    val parts = topic.split('/')
    for (i in parts.indices) {
        if (parts[i] == "stat" && i + 1 < parts.size) return parts[i + 1]
    }
    return null
}

fun parseJsonMessage(topic: String, payload: ByteArray): JsonMsg? {
    val channel = jsonChannelName(topic) ?: return null
    val root = try {
        org.json.JSONObject(String(payload, Charsets.UTF_8))
    } catch (e: Exception) {
        return null
    }
    val sender = root.optString("sender", "")
    var fromNum = if (root.has("from")) root.optLong("from", 0) else -1L
    if (fromNum < 0) {
        fromNum = if (sender.startsWith("!")) {
            sender.substring(1).toLongOrNull(16) ?: 0L
        } else {
            0L
        }
    }
    val p = root.optJSONObject("payload")
    fun ps(name: String): String = p?.optString(name, "") ?: ""
    var lat: Double? = null
    var lon: Double? = null
    if (p != null && p.has("latitude_i") && p.has("longitude_i")) {
        lat = p.optLong("latitude_i", 0) / 1e7
        lon = p.optLong("longitude_i", 0) / 1e7
    } else if (p != null && p.has("latitude") && p.has("longitude")) {
        lat = p.optDouble("latitude", Double.NaN).takeUnless { it.isNaN() }
        lon = p.optDouble("longitude", Double.NaN).takeUnless { it.isNaN() }
    }
    return JsonMsg(
        channel,
        fromNum,
        if (root.has("to")) root.optLong("to", 0xFFFFFFFFL) else 0xFFFFFFFFL,
        if (root.has("id")) root.optLong("id", 0) else 0L,
        root.optString("type", ""),
        ps("text"), ps("longname"), ps("shortname"),
        lat, lon,
        p?.optLong("reply_id", 0) ?: 0
    )
}

/** One-line content summary for a plaintext message. */
fun summarizeJson(msg: JsonMsg): String = when (msg.type) {
    "text" -> msg.text
    "nodeinfo" -> "ノード情報: ${msg.longName}（${msg.shortName}）"
    "position" -> if (msg.latitude != null && msg.longitude != null) {
        "位置: %.5f, %.5f".format(msg.latitude, msg.longitude)
    } else {
        "位置: 座標なし"
    }
    else -> msg.type
}

/** One-line content summary for a decoded Data message. */
fun summarize(data: DataMsg): String {
return when (data.portnum) {
1 -> String(data.payload, Charsets.UTF_8)
4 -> {
val user = parseUser(data.payload)
"ノード情報: ${user.second}（${user.third}） ${user.first}"
}
3 -> {
val pos = parsePosition(data.payload)
if (pos.first!= null && pos.second!= null) {
"位置: %.5f, %.5f".format(pos.first, pos.second) +
(pos.third?.let { " 高度 ${it}m"}?: "")
} else {
"位置: 座標なし"
}
}
else -> "${data.payload.size} バイト"
}
}

/** The full layered view for one envelope. */
fun describe(env: Envelope, raw: ByteArray, nodeNames: Map<Long, String>): String {
val p = env.packet
fun node(num: Long): String {
val name = nodeNames[num]
return if (name!= null) "$name（${nodeLabel(num)}）" else nodeLabel(num)
}
val sb = StringBuilder()
sb.append("\n")
sb.append("チャンネルID: ${env.channelId}\n")
sb.append("ゲートウェイ: ${env.gatewayId}\n\n")
sb.append("\n")
sb.append("送信元: ${node(p.from)}\n")
sb.append("宛先: ${if (p.to == 0xFFFFFFFFL) "全ノード（ブロードキャスト）" else node(p.to)}\n")
sb.append("パケットID: ${p.id}\n")
sb.append("チャンネルハッシュ: ${p.channel}\n")
if (p.hopStart > 0) sb.append("ホップ: ${p.hopStart - p.hopLimit} / ${p.hopStart}\n")
if (p.rxTime > 0) sb.append("受信時刻（ゲートウェイ）: ${p.rxTime}\n")
if (p.rxRssi!= 0) sb.append("RSSI: ${p.rxRssi} dBm　SNR: ${p.rxSnr} dB\n")
if (p.viaMqtt) sb.append("MQTT経由\n")
sb.append("\n\n")
val data = env.data
if (data!= null) {
sb.append("種類: ${portnumName(data.portnum)}（${data.portnum}）\n")
sb.append("内容: ${summarize(data)}\n")
if (data.payload.size > 0 && data.portnum!= 1) {
sb.append("ペイロード: ${toHex(data.payload, 32)}\n")
}
} else {
sb.append(env.note.ifEmpty { "（復号できません）"}).append("\n")
if (p.encrypted!= null) {
sb.append("暗号文: ${toHex(p.encrypted, 32)}\n")
}
}
sb.append("\n\n${toHex(raw, 96)}")
return sb.toString()
}

fun toHex(bytes: ByteArray, limit: Int): String {
val sb = StringBuilder()
val n = minOf(bytes.size, limit)
for (i in 0 until n) sb.append("%02x".format(bytes[i]))
if (bytes.size > n) sb.append(" …（全 ${bytes.size} バイト）")
return sb.toString()
}
}
