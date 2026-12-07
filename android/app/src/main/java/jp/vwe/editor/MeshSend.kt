package jp.vwe.editor

import java.io.ByteArrayOutputStream

/**
 * Transmit side of the Meshtastic monitor (spec item 202): a
 * virtual own node that builds ServiceEnvelope uplinks. The
 * exact inverse of Meshtastic.kt's decode path, mirroring
 * tests/meshsend_test.py, whose battery round-trips through
 * the independent receive mirror, and the proven C++
 * implementation in MeshtastiQuest (meshsend.cpp):
 *
 * MeshPacket: 1 from (fixed32), 2 to (fixed32), 3 channel
 * hash (varint), 5 encrypted (bytes), 6 id (fixed32),
 * 9 hop_limit = 3, 15 hop_start = 3. ServiceEnvelope:
 * 1 packet, 2 channel_id = the channel NAME, 3 gateway_id =
 * the own node label. Topic: msh/<region>/2/e/<name>/<label>.
 *
 * Nothing here sends by itself: MonitorHub publishes, and
 * only while the own-node switch in the settings is on.
 */
object MeshSend {

    const val BROADCAST: Long = 0xFFFFFFFFL
    const val TEXT_MESSAGE_APP = 1
    const val NODEINFO_APP = 4

    /** LoRa payloads are small; the text budget leaves room
     *  for the protobuf overhead inside the frame. Counted
     *  in UTF-8 BYTES, not characters. */
    const val MAX_TEXT_BYTES = 200

    class Uplink(val topic: String, val envelope: ByteArray, val packetId: Long)

    // ---- minimal protobuf writer ----

    private fun putVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(b or 0x80)
            } else {
                out.write(b)
                return
            }
        }
    }

    private fun putTag(out: ByteArrayOutputStream, field: Int, wire: Int) {
        putVarint(out, ((field shl 3) or (wire and 7)).toLong())
    }

    private fun putVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
        putTag(out, field, 0)
        putVarint(out, value)
    }

    private fun putFixed32Field(out: ByteArrayOutputStream, field: Int, value: Long) {
        putTag(out, field, 5)
        for (i in 0 until 4) {
            out.write(((value shr (8 * i)) and 0xFF).toInt())
        }
    }

    private fun putBytesField(out: ByteArrayOutputStream, field: Int, data: ByteArray) {
        putTag(out, field, 2)
        putVarint(out, data.size.toLong())
        out.write(data)
    }

    private fun putStringField(out: ByteArrayOutputStream, field: Int, s: String) {
        putBytesField(out, field, s.toByteArray(Charsets.UTF_8))
    }

    // ---- message builders ----

    fun encodeData(portnum: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        putVarintField(out, 1, portnum.toLong())
        putBytesField(out, 2, payload)
        return out.toByteArray()
    }

    fun encodeUser(id: String, longName: String, shortName: String): ByteArray {
        val out = ByteArrayOutputStream()
        putStringField(out, 1, id)
        putStringField(out, 2, longName)
        putStringField(out, 3, shortName)
        return out.toByteArray()
    }

    fun buildUplink(
        region: String, channelName: String, key: ByteArray,
        from: Long, data: ByteArray, packetId: Long
    ): Uplink {
        val cipher = Meshtastic.encryptData(data, packetId, from, key)
        val hash = Meshtastic.channelHash(channelName, key) and 0xFF
        val packet = ByteArrayOutputStream()
        putFixed32Field(packet, 1, from)
        putFixed32Field(packet, 2, BROADCAST)
        putVarintField(packet, 3, hash.toLong())
        putBytesField(packet, 5, cipher)
        putFixed32Field(packet, 6, packetId)
        putVarintField(packet, 9, 3) // hop_limit
        putVarintField(packet, 15, 3) // hop_start
        val label = Meshtastic.nodeLabel(from)
        val envelope = ByteArrayOutputStream()
        putBytesField(envelope, 1, packet.toByteArray())
        putStringField(envelope, 2, channelName)
        putStringField(envelope, 3, label)
        return Uplink(
            "msh/$region/2/e/$channelName/$label",
            envelope.toByteArray(), packetId
        )
    }

    /** A text message uplink, or null when the text exceeds
     *  the byte budget. */
    fun buildTextUplink(
        region: String, channelName: String, key: ByteArray,
        from: Long, text: String, packetId: Long
    ): Uplink? {
        val raw = text.toByteArray(Charsets.UTF_8)
        if (raw.size > MAX_TEXT_BYTES) return null
        return buildUplink(
            region, channelName, key, from,
            encodeData(TEXT_MESSAGE_APP, raw), packetId
        )
    }

    fun buildNodeInfoUplink(
        region: String, channelName: String, key: ByteArray,
        from: Long, longName: String, shortName: String, packetId: Long
    ): Uplink {
        val user = encodeUser(Meshtastic.nodeLabel(from), longName, shortName)
        return buildUplink(
            region, channelName, key, from,
            encodeData(NODEINFO_APP, user), packetId
        )
    }

    /** The region segment of the subscription topic
     *  (msh/JP/# -> JP); JP when the topic names none. */
    fun regionOf(topic: String): String {
        val parts = topic.split('/')
        return if (parts.size >= 2 && parts[0] == "msh" && parts[1].isNotEmpty()) {
            parts[1]
        } else {
            "JP"
        }
    }
}
