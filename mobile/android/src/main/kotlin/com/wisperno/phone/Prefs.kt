package com.wisperno.phone

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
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
            sp.edit {
                if (v == null) {
                    listOf("laptop", "hosts", "port", "device", "key", "lastHost", "paired", "transforms", "transformsRev", "favourites").forEach { remove(it) }
                } else {
                    putString("laptop", v.laptopName).putString("hosts", v.hosts.joinToString("\n"))
                        .putInt("port", v.port).putString("device", v.deviceId).putString("key", wrap(v.key))
                        .remove("lastHost").remove("transformsRev").putBoolean("paired", false)
                }
            }
        }

    /** True once the laptop has accepted this phone at least once. */
    var pairingConfirmed: Boolean
        get() = sp.getBoolean("paired", false)
        set(v) = sp.edit {putBoolean("paired", v)}

    var lastHost: String?
        get() = sp.getString("lastHost", null)
        set(v) = sp.edit {putString("lastHost", v)}

    var lastLatencyMs: Long
        get() = sp.getLong("lastLatency", -1)
        set(v) = sp.edit {putLong("lastLatency", v)}

    // --- settings --------------------------------------------------------------------------------------------

    /**
     * Where dictation is worked out: "auto" (the laptop, but straight to the phone if it just failed), "laptop"
     * (always try the laptop first) or "phone" (never touch the laptop).
     */
    var runOn: String
        get() = sp.getString("runOn", "auto")!!
        set(v) {
            sp.edit { putString("runOn", v) }
            Laptop.phoneOnly = v == "phone"
            Laptop.set(Laptop.Status.UNKNOWN)
        }

    /** "clean" (tidy up, offline rules), "polish" (laptop's AI clean-up when it has room), "raw", "x:<transform id>" or "r:<phone rule>". */
    var mode: String
        get() = sp.getString("mode", "clean")!!
        set(v) { sp.edit {putString("mode", v)}; Widgets.refresh(app) }

    /** The laptop's transforms as JSON, and which version of the list that is. */
    var transforms: String
        get() = sp.getString("transforms", "[]")!!
        set(v) = sp.edit {putString("transforms", v)}

    var transformsRev: String
        get() = sp.getString("transformsRev", "")!!
        set(v) = sp.edit {putString("transformsRev", v)}

    /** Ids of the transforms you starred: they come first in every picker. */
    var favourites: Set<String>
        get() = sp.getString("favourites", "")!!.split(",").filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit {putString("favourites", v.joinToString(","))}

    /** How often the bubble asks the laptop if it's there: "quick" (every minute), "balanced" (5 min), "saver" (never on its own). */
    var checkMode: String
        get() = sp.getString("checkMode", "quick")!!
        set(v) = sp.edit {putString("checkMode", v)}

    /** Milliseconds between the bubble's own checks; 0 = only when something else asks. */
    val checkEveryMs: Long
        get() = when (checkMode) { "balanced" -> 300_000L; "saver" -> 0L; else -> 60_000L }

    /** What to do with swearing: "keep" (as said), "soften" (neutral wording) or "mask" (f***). An old "remove" means soften. */
    var swearing: String
        get() = sp.getString("swearing", "keep")!!.let { if (it == "remove") "soften" else it }
        set(v) = sp.edit {putString("swearing", v)}

    /** Dictated text is typed straight into the box. When this is on it is also left on the clipboard. */
    var copyDictation: Boolean
        get() = sp.getBoolean("copyDictation", false)
        set(v) = sp.edit {putBoolean("copyDictation", v)}

    var keepOnLaptop: Boolean
        get() = sp.getBoolean("keepOnLaptop", true)
        set(v) = sp.edit {putBoolean("keepOnLaptop", v)}

    var phoneFallback: Boolean
        get() = sp.getBoolean("fallback", true)
        set(v) = sp.edit {putBoolean("fallback", v)}

    var saveHistory: Boolean
        get() = sp.getBoolean("history", true)
        set(v) = sp.edit {putBoolean("history", v)}

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit {putBoolean("haptics", v)}

    var smartSpacing: Boolean
        get() = sp.getBoolean("smartSpacing", true)
        set(v) = sp.edit {putBoolean("smartSpacing", v)}

    /** How many of the newest recordings keep their audio (pinned and favourite ones always do). 0 = none. */
    var keepRecordings: Int
        get() = sp.getInt("keepRecordings", 5)
        set(v) = sp.edit {putInt("keepRecordings", v)}

    /** While this is in the future the bubble is hidden. */
    var snoozeUntil: Long
        get() = sp.getLong("snoozeUntil", 0)
        set(v) = sp.edit {putLong("snoozeUntil", v)}

    /** Wisperno's on/off switch: the floating mic and its background service. */
    var bubbleOn: Boolean
        get() = sp.getBoolean("bubbleOn", false)
        set(v) { sp.edit {putBoolean("bubbleOn", v)}; Widgets.refresh(app) }

    /** Bubble diameter in dp. */
    var bubbleSize: Int
        get() = sp.getInt("bubbleSize", 56)
        set(v) = sp.edit {putInt("bubbleSize", v)}

    var bubbleColor: Int
        get() = sp.getInt("bubbleColor", Ui.PERIWINKLE).let { if (it == Ui.COBALT) Ui.PERIWINKLE else it } // 0.1.0 default
        set(v) = sp.edit {putInt("bubbleColor", v)}

    /** 30..100 (%) while idle. It's always fully visible while listening. */
    var bubbleOpacity: Int
        get() = sp.getInt("bubbleOpacity", 85)
        set(v) = sp.edit {putInt("bubbleOpacity", v)}

    var bubbleX: Int
        get() = sp.getInt("bubbleX", -1)
        set(v) = sp.edit {putInt("bubbleX", v)}

    var bubbleY: Int
        get() = sp.getInt("bubbleY", -1)
        set(v) = sp.edit {putInt("bubbleY", v)}

    /** Hold the keyboard mic to talk (release to send) instead of tap-to-start, tap-to-stop. */
    var holdToTalk: Boolean
        get() = sp.getBoolean("holdToTalk", false)
        set(v) = sp.edit {putBoolean("holdToTalk", v)}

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
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, keystoreKey())
        return LinkCrypto.b64e(c.iv) + "." + LinkCrypto.b64e(c.doFinal(plain))
    }

    private fun unwrap(text: String): ByteArray {
        val (iv, ct) = text.split(".")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, LinkCrypto.b64d(iv)))
        return c.doFinal(LinkCrypto.b64d(ct))
    }

    companion object {
        private const val ALIAS = "wisperno-pairing-wrap"
    }
}
