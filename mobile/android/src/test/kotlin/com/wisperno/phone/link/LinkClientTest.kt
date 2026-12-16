package com.wisperno.phone.link

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The Android app's protocol code against the REAL laptop Phone Link server (Python), with only
 * Whisper replaced by a stand-in. Proves the two implementations agree byte for byte.
 */
class LinkClientTest {
    private lateinit var proc: Process
    private lateinit var cfg: Map<String, Any?>

    @BeforeTest
    fun startServer() {
        val dir = File(System.getProperty("phoneLinkDir"))
        val python = System.getProperty("python")
        proc = ProcessBuilder(python, File(dir, "tests/jvm_peer.py").absolutePath)
            .directory(dir).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val line = BufferedReader(InputStreamReader(proc.inputStream)).readLine()
            ?: error("jvm_peer.py printed nothing")
        cfg = MiniJson.parseObject(line)
    }

    @AfterTest
    fun stopServer() {
        proc.outputStream.close()
        proc.waitFor()
    }

    private fun tone(seconds: Double): ByteArray {
        val n = (16000 * seconds).toInt()
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (sin(2 * PI * 220 * i / 16000.0) * 8000).toInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    @Test
    fun pairingCodeParses() {
        val info = PairingInfo.parse(cfg.str("payload"))
        assertEquals("Test Laptop", info.laptopName)
        assertEquals(listOf("10.255.255.1", "127.0.0.1"), info.hosts)
        assertEquals(32, info.key.size)
        assertFailsWith<IllegalArgumentException> { PairingInfo.parse("hello") }
        assertFailsWith<IllegalArgumentException> { PairingInfo.parse("WPL1:!!!!") }
    }

    @Test
    fun dictationRoundTripWithStreamingAudio() {
        val info = PairingInfo.parse(cfg.str("payload"))
        // first address is unreachable on purpose: the client must fall through to the next one
        val client = LinkClient(info, "Test Phone", connectTimeoutMs = 800)
        val welcome = client.connect()
        assertEquals("ok", welcome.str("op"))
        assertEquals("127.0.0.1", client.connectedHost)
        assertEquals("ready", welcome.str("engine"))

        client.start("d1", "clean", "default", keepOnPc = false, app = "com.example.notes")
        val audio = tone(2.0)
        var off = 0
        while (off < audio.size) {               // 100 ms chunks, like the recorder
            val n = minOf(3200, audio.size - off)
            client.sendAudio(audio, off, n)
            off += n
        }
        val res = client.end()
        assertEquals("result", res.str("op"))
        assertEquals("d1", res.str("id"))
        val text = res.str("text")
        assertFalse(text.lowercase().split(" ").contains("um"), text)
        assertTrue(text.first().isUpperCase() && text.endsWith("."), text)
        assertEquals(2.0, res.num("seconds"), 0.05)

        // a second dictation on the same connection, chat style
        client.start("d2", "clean", "messaging", keepOnPc = false, app = "com.whatsapp")
        client.sendAudio(tone(1.0))
        val chat = client.end()
        assertFalse(chat.str("text").endsWith("."), chat.str("text"))

        // raw mode keeps Whisper's words untouched
        client.start("d3", "raw", "default", keepOnPc = false, app = "")
        client.sendAudio(tone(1.0))
        assertEquals("um so so we need to to buy milk and eggs tomorrow", client.end().str("text"))
        assertEquals("pong", client.ping().str("op"))
        client.close()

        // pairing is now complete: reconnecting works
        val again = LinkClient(info, "Test Phone")
        assertEquals("ok", again.connect(preferredHost = "127.0.0.1").str("op"))
        again.close()
    }

    @Test
    fun wrongKeyIsRefused() {
        val info = PairingInfo.parse(cfg.str("payload"))
        val bad = info.copy(key = ByteArray(32) { 7 }, hosts = listOf("127.0.0.1"))
        assertFailsWith<LinkException> { LinkClient(bad, "Thief").connect() }
        // and the real phone can still pair afterwards
        val real = LinkClient(info.copy(hosts = listOf("127.0.0.1")), "Test Phone")
        assertEquals("ok", real.connect().str("op"))
        real.close()
    }

    @Test
    fun unknownAndExpiredPhonesAreRefused() {
        assertFailsWith<LinkException> { LinkClient(PairingInfo.parse(cfg.str("stranger_payload")), "x").connect() }
        assertFailsWith<LinkException> { LinkClient(PairingInfo.parse(cfg.str("expired_payload")), "x").connect() }
    }

    @Test
    fun cryptoRejectsTamperingAndReplay() {
        val key = ByteArray(32) { it.toByte() }
        val cn = ByteArray(16) { 1 }
        val sn = ByteArray(16) { 2 }
        val (c2s, s2c) = LinkCrypto.deriveKeys(key, cn, sn)
        assertNotEquals(c2s.toList(), s2c.toList())
        val phone = LinkSession(c2s, s2c, isServer = false)
        val laptop = LinkSession(c2s, s2c, isServer = true)
        val f1 = phone.sealJson(mapOf("op" to "ping"))
        assertEquals("ping", MiniJson.parseObject(String(laptop.open(f1).second)).str("op"))
        assertFailsWith<LinkException> { laptop.open(f1) }              // replay
        val f2 = phone.seal(LinkCrypto.T_AUDIO, ByteArray(100))
        f2[f2.size - 1] = (f2[f2.size - 1].toInt() xor 1).toByte()
        assertFailsWith<LinkException> { laptop.open(f2) }              // tampered
        // a phone can't decrypt its own frames as if they came from the laptop
        val f3 = phone.sealJson(mapOf("op" to "x"))
        assertFailsWith<LinkException> { LinkSession(c2s, s2c, isServer = false).open(f3) }
    }

    @Test
    fun hkdfMatchesRfc5869() {
        // RFC 5869 test case 1
        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        val okm = LinkCrypto.hkdf(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"),
            hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun jsonRoundTrip() {
        val m = mapOf("a" to "x\"y\n☃", "b" to 3, "c" to listOf(true, null, 1.5), "d" to mapOf("e" to false))
        val back = MiniJson.parseObject(MiniJson.write(m))
        assertEquals("x\"y\n☃", back["a"]); assertEquals(3L, back["b"])
        assertEquals(listOf(true, null, 1.5), back["c"]); assertEquals(mapOf("e" to false), back["d"])
    }
}
