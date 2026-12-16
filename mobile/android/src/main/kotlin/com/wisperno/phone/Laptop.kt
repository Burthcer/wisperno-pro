package com.wisperno.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.str
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Whether the laptop can be reached right now, shared by the app, the keyboard and the bubble.
 * Checked when something that shows it appears, when the phone's network changes, after every
 * dictation, and once a minute while the bubble is on screen.
 */
object Laptop {
    enum class Status { UNKNOWN, CHECKING, READY, LOADING, ASLEEP, OFFLINE, REFUSED }

    @Volatile var status = Status.UNKNOWN
        private set
    /** Why it was refused, when it was. */
    @Volatile var detail = ""
        private set

    /** The "Phone only" switch is on: the laptop is not looked for at all. */
    @Volatile var phoneOnly = false
    @Volatile private var offlineAt = 0L
    private const val SKIP_MS = 120_000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    @Volatile private var checking = false
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun forget(l: () -> Unit) { listeners.remove(l) }

    fun set(s: Status, why: String = "") {
        status = s
        detail = why
        main.post { listeners.forEach { it() } }
    }

    /** The most likely reason a laptop can't be reached, in words: the phone's side first, then the laptop's. */
    fun whyUnreachable(context: Context, cause: Throwable?): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm?.activeNetwork == null) return "This phone has no internet connection."
        val host = Prefs(context).let { it.lastHost ?: it.pairing?.hosts?.firstOrNull() }.orEmpty()
        if (host.startsWith("100.") && !tailscaleUp(cm)) return "Tailscale looks off on this phone. Open Tailscale and turn it on."
        val refused = generateSequence(cause) { it.cause }.any { it is ConnectException && it.message?.contains("refused", true) == true }
        return if (refused) "The laptop is on, but Wisperno Pro isn't running there."
        else "The laptop doesn't answer. It may be off or asleep, or Tailscale is off on it."
    }

    private fun tailscaleUp(cm: ConnectivityManager) = cm.allNetworks.any {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    /** Records that the laptop couldn't be reached, with the reason. */
    fun unreachable(context: Context, cause: Throwable?) {
        offlineAt = SystemClock.elapsedRealtime()
        set(Status.OFFLINE, whyUnreachable(context, cause))
    }

    /** True when a dictation should not even try the laptop, so there is no waiting. */
    fun skip(context: Context): Boolean = when (Prefs(context).runOn) {
        "phone" -> true
        "auto" -> status == Status.OFFLINE && SystemClock.elapsedRealtime() - offlineAt < SKIP_MS &&
            Prefs(context).phoneFallback && PhoneFallback.available(context)
        else -> false
    }

    /** Re-checks when the network changes (Wi-Fi to mobile data, Tailscale coming up). */
    fun watch(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { main.postDelayed({ check(app) }, 800) }
            override fun onLost(network: Network) { main.postDelayed({ check(app) }, 800) }
        }
        try { cm.registerDefaultNetworkCallback(cb); callback = cb } catch (_: Exception) {}
    }

    fun check(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        phoneOnly = prefs.runOn == "phone"
        if (phoneOnly) { set(Status.UNKNOWN); return }
        val pairing = prefs.pairing
        if (pairing == null) { set(Status.UNKNOWN); return }
        if (checking || Dictation.busy) return
        checking = true
        if (status == Status.UNKNOWN) set(Status.CHECKING)
        Thread({
            val c = LinkClient(pairing, prefs.deviceName, connectTimeoutMs = 3000)
            try {
                val w = c.connect(prefs.lastHost)
                prefs.lastHost = c.connectedHost
                prefs.pairingConfirmed = true
                set(when (w.str("engine")) { "ready" -> Status.READY; "loading" -> Status.LOADING; else -> Status.ASLEEP })
                try { Transforms.sync(app, c, w) } catch (_: Exception) {} // the next check tries again
            } catch (e: LinkException) {
                set(Status.REFUSED, e.message ?: "The laptop refused this phone.")
            } catch (e: Exception) {
                unreachable(app, e)
            } finally {
                c.close()
                checking = false
            }
        }, "wisperno-status").start()
    }

    fun dotColour(): Int = if (phoneOnly) Ui.PERIWINKLE else when (status) {
        Status.READY, Status.ASLEEP -> Ui.GREEN
        Status.LOADING -> Ui.PERIWINKLE
        Status.OFFLINE, Status.REFUSED -> Ui.AMBER
        else -> Ui.MUTED
    }

    fun short(): String = if (phoneOnly) "Phone only" else when (status) {
        Status.READY, Status.ASLEEP -> "Laptop connected"
        Status.LOADING -> "Laptop loading"
        Status.OFFLINE -> "Can't reach the laptop"
        Status.REFUSED -> "Pair again"
        else -> "Checking the laptop…"
    }

    fun describe(): String = if (phoneOnly) "Phone only: nothing is sent to the laptop" else when (status) {
        Status.READY -> "Connected · speech engine ready"
        Status.LOADING -> "Connected · speech engine loading"
        Status.ASLEEP -> "Connected · engine asleep, wakes on your first dictation"
        Status.OFFLINE -> detail.ifEmpty { "Can't reach it. Laptop on, Wisperno Pro running? Tailscale on (both)?" } + " Tap to try again."
        Status.REFUSED -> detail
        else -> "Checking…"
    }
}
