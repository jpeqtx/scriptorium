package jp.vwe.editor

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A minimal MQTT 3.1.1 client for the monitor: CONNECT,
 * SUBSCRIBE, incoming PUBLISH (QoS 0/1, PUBACK sent), PINGREQ
 * keep-alive, DISCONNECT, and outgoing PUBLISH (QoS 0) for
 * the Meshtastic virtual own node (item 202). The packet
 * codec mirrors tests/mqtt_test.py.
 */
class MqttClient(
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onMessage(topic: String, payload: ByteArray)
        fun onError(message: String)
        fun onClosed()
    }

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private var input: InputStream? = null
    @Volatile private var running = false
    @Volatile private var terminalNotified = false
    private val writeLock = Any()
    private var nextPacketId = 1
    private var subscribePid = -1

    fun isConnected(): Boolean = running

    fun connect(
        host: String, port: Int, tls: Boolean, clientId: String,
        username: String?, password: String?, topics: List<String>,
        keepAliveSec: Int = 60
    ) {
        terminalNotified = false
        Thread {
            try {
                // Bounded connect (audit 2026-11-28: an
                // unresponsive broker used to hang the connect
                // forever), TLS hostname verification on, and a
                // read timeout at 1.5x the keep-alive so a
                // silently dead connection is noticed.
                val s = if (tls) {
                    val raw = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                    raw.connect(InetSocketAddress(host, port), 15_000)
                    raw.sslParameters = raw.sslParameters.apply {
                        endpointIdentificationAlgorithm = "HTTPS"
                    }
                    raw
                } else {
                    Socket().apply {
                        connect(InetSocketAddress(host, port), 15_000)
                    }
                }
                s.soTimeout = keepAliveSec * 1500
                socket = s
                out = s.getOutputStream()
                input = s.getInputStream()
                writePacket(buildConnect(clientId, username, password, keepAliveSec))
                val connack = readPacket()
                if (connack == null || connack.first != 2) {
                    listener.onError("ブローカーが応答しません")
                    close()
                    return@Thread
                }
                val rc = connack.third.getOrNull(1)?.toInt() ?: -1
                if (rc != 0) {
                    listener.onError("接続を拒否されました（コード $rc）")
                    close()
                    return@Thread
                }
                running = true
                listener.onConnected()
                if (topics.isNotEmpty()) {
                    writePacket(buildSubscribe(topics))
                }
                startPing(keepAliveSec)
                readLoop()
            } catch (e: Exception) {
                // Exactly one terminal notification: reporting
                // the error here suppresses the onClosed that
                // close() would otherwise add (audit 2026-11-28).
                terminalNotified = true
                if (running) {
                    listener.onError("接続エラー: ${e.message}")
                } else {
                    listener.onError("接続できません: ${e.message}")
                }
                close()
            }
        }.start()
    }

    /** Publish one message (QoS 0, not retained). False
     *  when not connected or the write failed. */
    fun publish(topic: String, payload: ByteArray): Boolean {
        if (!running) return false
        return try {
            writePacket(buildPublish(topic, payload))
            true
        } catch (e: Exception) {
            false
        }
    }

    fun disconnect() {
        try {
            writePacket(byteArrayOf(0xE0.toByte(), 0x00))
        } catch (e: Exception) {
        }
        close()
    }

    private fun close() {
        val wasRunning = running
        running = false
        try { socket?.close() } catch (e: Exception) {}
        socket = null
        out = null
        input = null
        if (wasRunning && !terminalNotified) listener.onClosed()
    }

    private fun startPing(keepAliveSec: Int) {
        Thread {
            while (running) {
                try {
                    Thread.sleep(keepAliveSec * 500L)
                    if (running) writePacket(byteArrayOf(0xC0.toByte(), 0x00))
                } catch (e: Exception) {
                    break
                }
            }
        }.start()
    }

    private fun readLoop() {
        while (running) {
            val packet = readPacket() ?: break
            when (packet.first) {
                3 -> { // PUBLISH
                    val parsed = parsePublish(packet.second, packet.third)
                    if (parsed != null) {
                        if (parsed.qos == 1 && parsed.packetId != null) {
                            try {
                                writePacket(buildPuback(parsed.packetId))
                            } catch (e: Exception) {
                            }
                        }
                        listener.onMessage(parsed.topic, parsed.payload)
                    }
                }
                9 -> { // SUBACK: a refused subscription (0x80)
                    // used to pass silently — the screen said
                    // 購読中 while nothing could ever arrive.
                    val body = packet.third
                    if (body.size > 2) {
                        val pid = ((body[0].toInt() and 0xFF) shl 8) or
                            (body[1].toInt() and 0xFF)
                        val refused = (2 until body.size).any {
                            (body[it].toInt() and 0xFF) == 0x80
                        }
                        if (pid == subscribePid && refused) {
                            listener.onError("購読を拒否されました")
                        }
                    }
                }
                // 13 PINGRESP: nothing to do.
            }
        }
        close()
    }

    // ---- codec (mirrors tests/mqtt_test.py) ----

    data class ParsedPublish(
        val topic: String, val payload: ByteArray, val qos: Int, val packetId: Int?
    )

    private fun parsePublish(flags: Int, body: ByteArray): ParsedPublish? {
        if (body.size < 2) return null
        val tlen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        if (body.size < 2 + tlen) return null
        val topic = String(body, 2, tlen, Charsets.UTF_8)
        var p = 2 + tlen
        val qos = (flags shr 1) and 0x03
        var pid: Int? = null
        if (qos > 0) {
            if (body.size < p + 2) return null
            pid = ((body[p].toInt() and 0xFF) shl 8) or (body[p + 1].toInt() and 0xFF)
            p += 2
        }
        return ParsedPublish(topic, body.copyOfRange(p, body.size), qos, pid)
    }

    private fun buildConnect(
        clientId: String, username: String?, password: String?, keepAliveSec: Int
    ): ByteArray {
        var flags = 0x02
        val payload = java.io.ByteArrayOutputStream()
        payload.write(encStr(clientId))
        if (username != null) {
            flags = flags or 0x80
            payload.write(encStr(username))
            if (password != null) {
                flags = flags or 0x40
                payload.write(encStr(password))
            }
        }
        val variable = java.io.ByteArrayOutputStream()
        variable.write(encStr("MQTT"))
        variable.write(4)
        variable.write(flags)
        variable.write((keepAliveSec shr 8) and 0xFF)
        variable.write(keepAliveSec and 0xFF)
        val body = variable.toByteArray() + payload.toByteArray()
        return byteArrayOf(0x10) + encLen(body.size) + body
    }

    private fun buildSubscribe(topics: List<String>): ByteArray {
        val pid = nextPacketId++
        subscribePid = pid
        val payload = java.io.ByteArrayOutputStream()
        for (t in topics) {
            payload.write(encStr(t))
            payload.write(0) // QoS 0
        }
        val variable = byteArrayOf(
            ((pid shr 8) and 0xFF).toByte(), (pid and 0xFF).toByte()
        )
        val body = variable + payload.toByteArray()
        return byteArrayOf(0x82.toByte()) + encLen(body.size) + body
    }

    private fun buildPublish(topic: String, payload: ByteArray): ByteArray {
        val body = java.io.ByteArrayOutputStream()
        body.write(encStr(topic))
        body.write(payload)
        val b = body.toByteArray()
        return byteArrayOf(0x30) + encLen(b.size) + b
    }

    private fun buildPuback(packetId: Int): ByteArray {
        return byteArrayOf(
            0x40, 0x02,
            ((packetId shr 8) and 0xFF).toByte(), (packetId and 0xFF).toByte()
        )
    }

    private fun encStr(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(
            ((b.size shr 8) and 0xFF).toByte(), (b.size and 0xFF).toByte()
        ) + b
    }

    private fun encLen(n: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var v = n
        while (true) {
            var d = v % 128
            v /= 128
            if (v > 0) d = d or 0x80
            out.add(d.toByte())
            if (v == 0) break
        }
        return out.toByteArray()
    }

    private fun writePacket(packet: ByteArray) {
        synchronized(writeLock) {
            val o = out ?: throw IllegalStateException("not connected")
            o.write(packet)
            o.flush()
        }
    }

    /** Returns (type, flags, body) or null at end of stream. */
    private fun readPacket(): Triple<Int, Int, ByteArray>? {
        val inp = input ?: return null
        val first = inp.read()
        if (first < 0) return null
        var mult = 1
        var length = 0
        var lenBytes = 0
        while (true) {
            val b = inp.read()
            if (b < 0) return null
            length += (b and 0x7F) * mult
            lenBytes++
            if (b and 0x80 == 0) break
            if (lenBytes >= 4) return null
            mult *= 128
        }
        // A hostile or broken broker can declare an enormous
        // packet; allocating it verbatim was an OOM path on a
        // 256 MB device (audit 2026-11-28). Monitor payloads
        // are small; 1 MB is generous.
        if (length > 1_048_576) return null
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val r = inp.read(body, read, length - read)
            if (r < 0) return null
            read += r
        }
        return Triple(first shr 4, first and 0x0F, body)
    }
}
