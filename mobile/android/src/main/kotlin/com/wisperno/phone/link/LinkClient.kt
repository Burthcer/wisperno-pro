package com.wisperno.phone.link

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The phone side of one Phone Link connection. Blocking; use it from a background thread.
 *
 * One dictation:  connect() -> start() -> sendAudio()* -> end() -> close().
 * The app calls connect() the moment you tap the mic, so the handshake happens while you talk.
 */
class LinkClient(
    private val info: PairingInfo,
    private val deviceName: String,
    private val connectTimeoutMs: Int = 4000,
) {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null
    private var session: LinkSession? = null

    /** Which address worked ("100.x.y.z" or the MagicDNS name). */
    var connectedHost: String? = null
        private set

    /** The laptop's welcome: {op:"ok", laptop, engine, ai}. */
    var welcome: Map<String, Any?> = emptyMap()
        private set

    /**
     * Tries each address from the pairing code, [preferredHost] first. Returns the welcome message.
     * Throws [IOException] when the laptop can't be reached and [LinkException] when it refuses us.
     */
    fun connect(preferredHost: String? = null): Map<String, Any?> {
        val hosts = (listOfNotNull(preferredHost) + info.hosts).distinct()
        var last: Exception? = null
        for (host in hosts) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, info.port), connectTimeoutMs)
                s.soTimeout = 15000
                socket = s
                input = DataInputStream(s.getInputStream().buffered())
                output = DataOutputStream(s.getOutputStream().buffered())
                welcome = handshake()
                connectedHost = host
                return welcome
            } catch (e: LinkException) {
                closeQuietly()
                throw e
            } catch (e: Exception) {
                last = e
                closeQuietly()
            }
        }
        throw IOException("Couldn't reach ${info.laptopName}", last)
    }

    private fun handshake(): Map<String, Any?> {
        val cn = LinkCrypto.newNonce()
        writeFrame(LinkCrypto.encodeHandshake(mapOf(
            "v" to LinkCrypto.PROTOCOL_VERSION, "op" to "hello", "d" to info.deviceId, "cn" to LinkCrypto.b64e(cn),
        )))
        flush()
        val challenge = try {
            LinkCrypto.decodeHandshake(readFrame())
        } catch (e: EOFException) {
            // The laptop hangs up on phones it doesn't know (unpaired, forgotten, or code expired).
            throw LinkException("${info.laptopName} didn't recognise this phone. Pair again.")
        }
        if (challenge.str("op") != "challenge") throw LinkException("unexpected reply from laptop")
        val (c2s, s2c) = LinkCrypto.deriveKeys(info.key, cn, LinkCrypto.b64d(challenge.str("sn")))
        val sess = LinkSession(c2s, s2c, isServer = false)
        session = sess
        writeFrame(sess.sealJson(mapOf("op" to "auth", "name" to deviceName)))
        flush()
        val ok = try {
            recv()
        } catch (e: EOFException) {
            throw LinkException("${info.laptopName} didn't accept this phone's key. Pair again.")
        }
        if (ok.str("op") != "ok") throw LinkException("laptop refused the connection")
        return ok
    }

    fun ping(): Map<String, Any?> {
        send(mapOf("op" to "ping"))
        return recv()
    }

    /**
     * [careful] asks the laptop for its slower method (re-transcribe). [mode] "x:<id>" writes it with that
     * transform. Older laptops ignore both and do their usual clean-up.
     */
    fun start(id: String, mode: String, style: String, keepOnPc: Boolean, app: String, careful: Boolean = false,
              profanity: String = "") {
        val transform = if (mode.startsWith("x:")) mode.substring(2) else ""
        val message = mutableMapOf<String, Any?>("op" to "start", "id" to id, "mode" to if (transform.isEmpty()) mode else "polish",
            "style" to style, "keep_on_pc" to keepOnPc, "app" to app)
        if (transform.isNotEmpty()) message["transform"] = transform
        if (careful) message["careful"] = true
        if (profanity.isNotEmpty()) message["profanity"] = profanity // "soften", "mask" or "remove"; older laptops ignore it
        send(message)
    }

    /** One question, one answer (the transform requests). Throws [LinkException] with the laptop's reason. */
    fun ask(message: Map<String, Any?>, timeoutMs: Int = 15000): Map<String, Any?> {
        send(message)
        socket?.soTimeout = timeoutMs
        val reply = recv()
        if (reply.str("op") == "error") throw LinkException(reply.str("message", "The laptop couldn't do that."))
        return reply
    }

    /** PCM 16-bit little-endian, 16 kHz, mono. */
    fun sendAudio(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size) {
        val s = session ?: throw IOException("not connected")
        val chunk = if (offset == 0 && length == pcm.size) pcm else pcm.copyOfRange(offset, offset + length)
        writeFrame(s.seal(LinkCrypto.T_AUDIO, chunk))
        flush()
    }

    /**
     * Tells the laptop you stopped and waits for the text. [onStatus] gets "loading" etc. if the
     * laptop's speech engine is still warming up. Returns the result message (op "result").
     */
    fun end(timeoutMs: Int = 60000, onStatus: (Map<String, Any?>) -> Unit = {}): Map<String, Any?> {
        send(mapOf("op" to "end"))
        socket?.soTimeout = timeoutMs
        while (true) {
            val msg = recv()
            when (msg.str("op")) {
                "result" -> return msg
                "error" -> throw LinkException(msg.str("message", "The laptop couldn't transcribe that."))
                "status" -> onStatus(msg)
                else -> {}
            }
        }
    }

    fun cancel() = send(mapOf("op" to "cancel"))

    fun close() {
        try {
            if (session != null && socket?.isConnected == true) send(mapOf("op" to "bye"))
        } catch (_: Exception) {
        }
        closeQuietly()
    }

    // --- framing ------------------------------------------------------------------------------------------

    fun send(obj: Map<String, Any?>) {
        val s = session ?: throw IOException("not connected")
        writeFrame(s.sealJson(obj))
        flush()
    }

    /** Next JSON message. Drains a leftover "status" before a reply where needed. */
    fun recv(): Map<String, Any?> {
        val s = session ?: throw IOException("not connected")
        val (type, payload) = s.open(readFrame())
        if (type != LinkCrypto.T_JSON) throw LinkException("unexpected audio from laptop")
        return MiniJson.parseObject(String(payload, Charsets.UTF_8))
    }

    @Synchronized
    private fun writeFrame(frame: ByteArray) {
        val out = output ?: throw IOException("not connected")
        out.writeInt(frame.size)
        out.write(frame)
    }

    private fun flush() = output?.flush()

    private fun readFrame(): ByteArray {
        val inp = input ?: throw IOException("not connected")
        val len = inp.readInt()
        if (len <= 0 || len > LinkCrypto.MAX_FRAME) throw LinkException("bad frame length")
        val buf = ByteArray(len)
        inp.readFully(buf)
        return buf
    }

    private fun closeQuietly() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null; input = null; output = null; session = null
    }
}
