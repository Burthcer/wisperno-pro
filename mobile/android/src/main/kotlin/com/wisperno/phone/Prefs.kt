package com.wisperno.phone

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.wisperno.phone.link.LinkCrypto
import com.wisperno.phone.link.PairingInfo
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Everything the app remembers. The pairing key is wrapped with a key that lives in the phone's
 * hardware keystore, so it can't be copied off the phone from a backup or a file dump.
 */
class Prefs(context: Context) {
    private val app = context.applicationContext
    private val sp: SharedPreferences = app.getSharedPreferences("wisperno", Context.MODE_PRIVATE)

    // --- pairing ---------------------------------------------------------------------------------------------

    var pairing: PairingInfo?
        get() {
            val laptop = sp.getString("laptop", null) ?: return null
            val wrapped = sp.getString("key", null) ?: return null
            return try {
                PairingInfo(
                    laptopName = laptop,
                    hosts = sp.getString("hosts", "")!!.split("\n").filter { it.isNotBlank() },
                    port = sp.getInt("port", 47130),
                    deviceId = sp.getString("device", "")!!,
                    key = unwrap(wrapped),
                )
            } catch (e: Exception) {
                null
            }
        }
        set(v) {
            val e = sp.edit()
            if (v == null) {
                listOf("laptop", "hosts", "port", "device", "key", "lastHost", "paired").forEach { e.remove(it) }
            } else {
                e.putString("laptop", v.laptopName).putString("hosts", v.hosts.joinToString("\n"))
                    .putInt("port", v.port).putString("device", v.deviceId).putString("key", wrap(v.key))
                    .remove("lastHost").putBoolean("paired", false)
            }
            e.apply()
        }

    /** True once the laptop has accepted this phone at least once. */
    var pairingConfirmed: Boolean
        get() = sp.getBoolean("paired", false)
        set(v) = sp.edit().putBoolean("paired", v).apply()

    var lastHost: String?
        get() = sp.getString("lastHost", null)
        set(v) = sp.edit().putString("lastHost", v).apply()

    var lastLatencyMs: Long
        get() = sp.getLong("lastLatency", -1)
        set(v) = sp.edit().putLong("lastLatency", v).apply()

    // --- settings --------------------------------------------------------------------------------------------

    /** "clean" (tidy up, offline rules), "polish" (laptop's AI clean-up when it has room), "raw". */
    var mode: String
        get() = sp.getString("mode", "clean")!!
        set(v) = sp.edit().putString("mode", v).apply()

    var keepOnLaptop: Boolean
        get() = sp.getBoolean("keepOnLaptop", false)
        set(v) = sp.edit().putBoolean("keepOnLaptop", v).apply()

    var phoneFallback: Boolean
        get() = sp.getBoolean("fallback", true)
        set(v) = sp.edit().putBoolean("fallback", v).apply()

    var saveHistory: Boolean
        get() = sp.getBoolean("history", true)
        set(v) = sp.edit().putBoolean("history", v).apply()

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()

    var smartSpacing: Boolean
        get() = sp.getBoolean("smartSpacing", true)
        set(v) = sp.edit().putBoolean("smartSpacing", v).apply()

    var bubbleOn: Boolean
        get() = sp.getBoolean("bubbleOn", false)
        set(v) = sp.edit().putBoolean("bubbleOn", v).apply()

    /** Bubble diameter in dp. */
    var bubbleSize: Int
        get() = sp.getInt("bubbleSize", 56)
        set(v) = sp.edit().putInt("bubbleSize", v).apply()

    var bubbleColor: Int
        get() = sp.getInt("bubbleColor", Ui.COBALT)
        set(v) = sp.edit().putInt("bubbleColor", v).apply()

    /** 30..100 (%) while idle. It's always fully visible while listening. */
    var bubbleOpacity: Int
        get() = sp.getInt("bubbleOpacity", 85)
        set(v) = sp.edit().putInt("bubbleOpacity", v).apply()

    var bubbleX: Int
        get() = sp.getInt("bubbleX", -1)
        set(v) = sp.edit().putInt("bubbleX", v).apply()

    var bubbleY: Int
        get() = sp.getInt("bubbleY", -1)
        set(v) = sp.edit().putInt("bubbleY", v).apply()

    /** Hold the keyboard mic to talk (release to send) instead of tap-to-start, tap-to-stop. */
    var holdToTalk: Boolean
        get() = sp.getBoolean("holdToTalk", false)
        set(v) = sp.edit().putBoolean("holdToTalk", v).apply()

    val deviceName: String
        get() {
            val n = try { Settings.Global.getString(app.contentResolver, "device_name") } catch (e: Exception) { null }
            return (n ?: "${Build.MANUFACTURER} ${Build.MODEL}").take(40)
        }

    // --- hardware-backed wrapping of the pairing key -----------------------------------------------------------

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun wrap(plain: ByteArray): String {
        if (screenshotMode) return "plain." + LinkCrypto.b64e(plain)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, keystoreKey())
        return LinkCrypto.b64e(c.iv) + "." + LinkCrypto.b64e(c.doFinal(plain))
    }

    private fun unwrap(text: String): ByteArray {
        val (iv, ct) = text.split(".")
        if (screenshotMode && iv == "plain") return LinkCrypto.b64d(ct)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, LinkCrypto.b64d(iv)))
        return c.doFinal(LinkCrypto.b64d(ct))
    }

    companion object {
        private const val ALIAS = "wisperno-pairing-wrap"

        /** Only the screenshot renderer (Robolectric, which has no hardware keystore) sets this. */
        @JvmStatic var screenshotMode = false
    }
}
