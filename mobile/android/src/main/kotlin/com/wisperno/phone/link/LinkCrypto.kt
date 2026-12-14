package com.wisperno.phone.link

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wisperno Phone Link wire protocol, version 1. Mirrors mobile/phone_link/link_crypto.py exactly:
 *   TCP framing  [4-byte big-endian length][frame]
 *   frame        [1-byte type][8-byte big-endian counter][AES-256-GCM ciphertext + 16-byte tag]
 *   keys         HKDF-SHA256(pairing key, salt = phone nonce || laptop nonce, info = "wisperno-phone-link v1")
 *                -> 64 bytes: first 32 phone->laptop, last 32 laptop->phone
 *   nonce        4-byte direction tag ("C2S\0" / "S2C\0") + 8-byte counter
 *   AAD          the 9-byte header
 * Counters must go up by exactly one per frame; anything else ends the connection.
 */
object LinkCrypto {
    const val PROTOCOL_VERSION = 1
    const val MAX_FRAME = 4 * 1024 * 1024
    const val T_HANDSHAKE = 0
    const val T_JSON = 1
    const val T_AUDIO = 2
    val INFO = "wisperno-phone-link v1".toByteArray(Charsets.US_ASCII)
    val DIR_C2S = byteArrayOf('C'.code.toByte(), '2'.code.toByte(), 'S'.code.toByte(), 0)
    val DIR_S2C = byteArrayOf('S'.code.toByte(), '2'.code.toByte(), 'C'.code.toByte(), 0)

    private val random = SecureRandom()

    fun b64e(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    fun b64d(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trim().trimEnd('='))

    fun newNonce(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** RFC 5869 HKDF with SHA-256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            t = hmac(prk, t + info + byteArrayOf(counter.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    /** Returns (phone->laptop key, laptop->phone key). */
    fun deriveKeys(pairingKey: ByteArray, clientNonce: ByteArray, serverNonce: ByteArray): Pair<ByteArray, ByteArray> {
        require(pairingKey.size == 32 && clientNonce.size == 16 && serverNonce.size == 16) { "bad key material" }
        val okm = hkdf(pairingKey, clientNonce + serverNonce, INFO, 64)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 64)
    }

    fun header(type: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(9).put(type.toByte()).putLong(counter).array()

    fun encodeHandshake(obj: Map<String, Any?>): ByteArray =
        header(T_HANDSHAKE, 0) + MiniJson.write(obj).toByteArray(Charsets.UTF_8)

    fun decodeHandshake(frame: ByteArray): Map<String, Any?> {
        if (frame.size < 9 || frame[0].toInt() != T_HANDSHAKE) throw LinkException("expected a handshake frame")
        return try {
            MiniJson.parseObject(String(frame, 9, frame.size - 9, Charsets.UTF_8))
        } catch (e: Exception) {
            throw LinkException("bad handshake")
        }
    }
}

class LinkException(message: String) : Exception(message)

/** One encrypted session. [isServer] is false on the phone. */
class LinkSession(c2sKey: ByteArray, s2cKey: ByteArray, isServer: Boolean = false) {
    private val sendKey = SecretKeySpec(if (isServer) s2cKey else c2sKey, "AES")
    private val recvKey = SecretKeySpec(if (isServer) c2sKey else s2cKey, "AES")
    private val sendDir = if (isServer) LinkCrypto.DIR_S2C else LinkCrypto.DIR_C2S
    private val recvDir = if (isServer) LinkCrypto.DIR_C2S else LinkCrypto.DIR_S2C
    private var sendCounter = 0L
    private var recvCounter = 0L

    private fun nonce(dir: ByteArray, counter: Long): ByteArray =
        ByteBuffer.allocate(12).put(dir).putLong(counter).array()

    @Synchronized
    fun seal(type: Int, payload: ByteArray): ByteArray {
        if (type != LinkCrypto.T_JSON && type != LinkCrypto.T_AUDIO) throw LinkException("bad frame type")
        val counter = sendCounter++
        val header = LinkCrypto.header(type, counter)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, sendKey, GCMParameterSpec(128, nonce(sendDir, counter)))
        cipher.updateAAD(header)
        return header + cipher.doFinal(payload)
    }

    fun sealJson(obj: Map<String, Any?>): ByteArray =
        seal(LinkCrypto.T_JSON, MiniJson.write(obj).toByteArray(Charsets.UTF_8))

    /** Returns (type, payload). Throws [LinkException] on tampering, replay or reordering. */
    @Synchronized
    fun open(frame: ByteArray): Pair<Int, ByteArray> {
        if (frame.size < 9 + 16) throw LinkException("frame too short")
        val buf = ByteBuffer.wrap(frame, 0, 9)
        val type = buf.get().toInt() and 0xff
        val counter = buf.getLong()
        if (type != LinkCrypto.T_JSON && type != LinkCrypto.T_AUDIO) throw LinkException("bad frame type")
        if (counter != recvCounter) throw LinkException("out-of-order or replayed frame")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, recvKey, GCMParameterSpec(128, nonce(recvDir, counter)))
        cipher.updateAAD(frame, 0, 9)
        val payload = try {
            cipher.doFinal(frame, 9, frame.size - 9)
        } catch (e: Exception) {
            throw LinkException("frame failed authentication")
        }
        recvCounter++
        return type to payload
    }
}
