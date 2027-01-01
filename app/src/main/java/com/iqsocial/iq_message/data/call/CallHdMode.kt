package com.iqsocial.iq_message.data.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.livekit.android.room.participant.ConnectionQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * A sharper picture for a video call between two people on good wi-fi.
 *
 * The camera already captures 720p. What HD adds is the bits to send it cleanly: a
 * higher ceiling on the encoder ([CallEngine.setHdVideo]) and nothing else. Off, the
 * call is exactly the call it was.
 *
 * Both phones have to agree, since each only decides what it sends itself. They tell
 * each other over the call's own data channel, on [TOPIC]. A phone that never says
 * anything - an older version - is taken not to be on wi-fi, so HD never comes up.
 *
 * This is the part that touches Android: the network, the battery, the clock. What to
 * do about it is decided in [HdDecider].
 */
object CallHdMode {

    /** Sending at the higher ceiling, by agreement with the other phone. */
    var on by mutableStateOf(false)
        private set

    /** The one offer of a call is due. */
    var offered by mutableStateOf(false)
        private set

    /** Whether the small HD button has a place on the screen, lit or not. */
    var toggleShown by mutableStateOf(false)
        private set

    /** HD has just been taken back; said for [NOTICE_MS]. */
    var notice by mutableStateOf(false)
        private set

    const val TOPIC = "iq.hd.v1"

    private const val TAG = "CallHdMode"
    private const val TICK_MS = 1_000L

    /** How many ticks between looks at the battery and the temperature. */
    private const val DEVICE_EVERY = 5
    private const val NOTICE_MS = 2_500L
    private const val MIN_BATTERY = 16

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Both null outside a call, which is what makes everything below do nothing then. */
    private var app: Context? = null
    private var decider: HdDecider? = null

    private var line = HdLine()
    private var watching: ConnectivityManager.NetworkCallback? = null
    private var ticking: Job? = null
    private var noticing: Job? = null
    private var noticesSeen = 0

    @Synchronized
    internal fun begin(context: Context) {
        end()
        app = context.applicationContext
        decider = HdDecider()
    }

    @Synchronized
    internal fun end() {
        stopWatching()
        noticing?.cancel()
        noticing = null
        noticesSeen = 0
        app = null
        decider = null
        line = HdLine()
        on = false
        offered = false
        toggleShown = false
        notice = false
    }

    /**
     * How the call stands. [active] is two people, both with their cameras on. The
     * network is only watched while that is so.
     */
    @Synchronized
    internal fun update(
        active: Boolean,
        local: ConnectionQuality,
        remote: ConnectionQuality,
        reconnecting: Boolean
    ) {
        if (decider == null) return
        line = line.copy(active = active, local = local, remote = remote, reconnecting = reconnecting)
        if (active) startWatching() else if (!reconnecting) stopWatching()
        step()
    }

    /** Somebody came or went, so whatever was known of the other phone is out of date. */
    @Synchronized
    internal fun peerChanged() {
        decider?.peerChanged()
    }

    /** Our line is back: what we last said may not have arrived. */
    @Synchronized
    internal fun resend() {
        decider?.resend()
    }

    @Synchronized
    internal fun receive(topic: String?, data: ByteArray) {
        if (topic != TOPIC) return
        val d = decider ?: return
        val message = HdMessage.decode(data) ?: return
        d.receive(SystemClock.elapsedRealtime(), message)
        step()
    }

    /** The offer is on screen, so it has been made. */
    @Synchronized
    fun offerSeen() {
        decider?.offerSeen()
    }

    @Synchronized
    fun dismiss() {
        decider?.dismiss()
        step()
    }

    @Synchronized
    fun turnOn() {
        decider?.turnOn(SystemClock.elapsedRealtime())
        step()
    }

    @Synchronized
    fun turnOff() {
        decider?.turnOff()
        step()
    }

    private fun step() {
        val d = decider ?: return
        line = line.copy(
            shownGood = CallNetworkStatus.you == LineLevel.GOOD &&
                CallNetworkStatus.other == LineLevel.GOOD
        )
        d.step(SystemClock.elapsedRealtime(), line)
        on = d.on
        offered = d.offered
        toggleShown = d.toggleShown
        CallEngine.setHdVideo(d.boosted)
        d.takeOutbox().forEach { CallEngine.sendHd(it.encode()) }
        if (d.notices != noticesSeen) {
            noticesSeen = d.notices
            notice = true
            noticing?.cancel()
            noticing = scope.launch {
                delay(NOTICE_MS)
                notice = false
            }
        }
    }

    /* -- what this phone is on, and how it is doing ------------------------------- */

    private fun startWatching() {
        val context = app ?: return
        if (watching != null) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                wifiIs(
                    this,
                    hdWorthyWifi(
                        wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                        notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    )
                )

            override fun onLost(network: Network) = wifiIs(this, false)
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { watching = callback }
            .onFailure { Log.w(TAG, "Could not watch the network; HD stays off", it) }
        if (watching == null) return
        readDevice(context)
        ticking = scope.launch {
            var ticks = 0
            while (true) {
                delay(TICK_MS)
                tick(readDevice = ++ticks % DEVICE_EVERY == 0)
            }
        }
    }

    private fun stopWatching() {
        ticking?.cancel()
        ticking = null
        val callback = watching ?: return
        watching = null
        line = line.copy(wifi = false)
        runCatching {
            app?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        }.onFailure { Log.w(TAG, "Could not stop watching the network", it) }
    }

    /** On the system's own thread, and possibly a moment after it was told to stop. */
    @Synchronized
    private fun wifiIs(from: ConnectivityManager.NetworkCallback, good: Boolean) {
        if (watching !== from || line.wifi == good) return
        line = line.copy(wifi = good)
        step()
    }

    @Synchronized
    private fun tick(readDevice: Boolean) {
        val context = app ?: return
        if (watching == null) return
        if (readDevice) readDevice(context)
        step()
    }

    /** A phone that cannot say how its battery is doing is not offered HD. */
    private fun readDevice(context: Context) {
        val battery = runCatching {
            context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull() ?: 0
        val cool = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            power == null || power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE
        }.getOrDefault(true)
        line = line.copy(batteryOk = battery in MIN_BATTERY..100, cool = cool)
    }
}

/** Real wi-fi: not mobile data, and not a hotspot, which Android marks as metered. */
internal fun hdWorthyWifi(wifi: Boolean, notMetered: Boolean): Boolean = wifi && notMetered

/** Everything [HdDecider] goes by that this phone knows for itself. */
internal data class HdLine(
    val active: Boolean = false,
    val wifi: Boolean = false,
    val local: ConnectionQuality = ConnectionQuality.UNKNOWN,
    val remote: ConnectionQuality = ConnectionQuality.UNKNOWN,
    val reconnecting: Boolean = false,
    /** The screen says "Good" of both sides, which it is slower to say than LiveKit is. */
    val shownGood: Boolean = false,
    val batteryOk: Boolean = false,
    val cool: Boolean = true
)

/** What the two phones say to each other on [CallHdMode.TOPIC]. */
internal sealed interface HdMessage {

    /** [good]: this phone's line, battery and temperature are all up to HD. */
    data class State(val wifi: Boolean, val good: Boolean, val hd: Boolean) : HdMessage
    data class Toggle(val hd: Boolean) : HdMessage

    fun encode(): ByteArray = when (this) {
        is State -> JSONObject().put("t", "state").put("wifi", wifi).put("good", good).put("hd", hd)
        is Toggle -> JSONObject().put("t", "toggle").put("hd", hd)
    }.toString().toByteArray()

    companion object {
        private const val MAX_BYTES = 1_024

        /** Null for anything that is not one of ours, which is then ignored. */
        fun decode(data: ByteArray): HdMessage? {
            if (data.size > MAX_BYTES) return null
            return runCatching {
                val json = JSONObject(String(data))
                when (json.optString("t")) {
                    "state" -> State(
                        wifi = json.optBoolean("wifi"),
                        good = json.optBoolean("good"),
                        hd = json.optBoolean("hd")
                    )
                    "toggle" -> if (json.has("hd")) Toggle(json.getBoolean("hd")) else null
                    else -> null
                }
            }.getOrNull()
        }
    }
}

/**
 * When HD is offered, when it is on, and when it is taken back.
 *
 * - **Offered** once everything has been right for [STEADY_MS], and once in a call.
 *   After that there is only the small button, there while everything is right.
 *   Neither shows while the screen says anything but "Good" of either side.
 * - **Taken back at once** when either phone is off wi-fi; after [BAD_MS] of a poor or
 *   lost line; and when this phone overheats.
 * - **Never comes back by itself.** Somebody has to press it.
 * - **Sent at the lower ceiling during any bad moment**, before that is long enough to
 *   take HD back. The sender's own estimate measures its upload, not the other phone's
 *   download, so a picture too big for the other side is this end's to shrink.
 *
 * Times are passed in rather than read, so the rules can be tested.
 */
internal class HdDecider {

    var on = false
        private set
    var offered = false
        private set
    var toggleShown = false
        private set

    /** Whether the higher ceiling applies this moment. */
    var boosted = false
        private set

    /** Counts the times HD was taken back without this person asking. */
    var notices = 0
        private set

    private var line = HdLine()
    private var peer: HdMessage.State? = null
    private var lastSent: HdMessage.State? = null
    private val outbox = mutableListOf<HdMessage>()

    private var seen = false
    private var offerSpent = false
    private var steadySince: Long? = null
    private var badSince: Long? = null
    private var onSince = 0L

    fun takeOutbox(): List<HdMessage> = outbox.toList().also { outbox.clear() }

    fun step(now: Long, next: HdLine) {
        // While our line is down the room cannot be seen, and an empty-looking one is
        // no reason to say the call stopped being a video call.
        line = if (next.reconnecting) next.copy(active = line.active) else next

        if (!line.active) {
            if (on) takeBack(tell = true, say = false)
            withdrawOffer()
            steadySince = null
            badSince = null
            boosted = false
            toggleShown = false
            // Said again from the start when it is a video call once more.
            lastSent = null
            return
        }

        val bad = line.reconnecting || line.local.isBad() || line.remote.isBad()
        badSince = if (bad) badSince ?: now else null

        if (on) {
            val badFor = badSince?.let { now - it } ?: 0L
            val wifiGone = !line.wifi || peer?.wifi != true
            // Never agreed to, or the two have come apart.
            val alone = peer?.hd != true && now - onSince >= ANSWER_MS
            if (wifiGone || !line.cool || badFor >= BAD_MS || alone) takeBack(tell = true, say = true)
        }

        val right = allRight() && peer?.good == true
        steadySince = if (right) steadySince ?: now else null
        val steady = line.shownGood && steadySince?.let { now - it >= STEADY_MS } ?: false

        if (!right || !line.shownGood) withdrawOffer()
        if (steady && !on && !offerSpent) offered = true
        toggleShown = on || (steady && offerSpent)
        boosted = on && !bad

        val state = HdMessage.State(line.wifi, selfGood(), on)
        if (state != lastSent) {
            lastSent = state
            outbox += state
        }
    }

    fun receive(now: Long, message: HdMessage) {
        when (message) {
            is HdMessage.State -> {
                // The first word from them: they may have missed ours.
                if (peer == null) lastSent = null
                peer = message
            }

            is HdMessage.Toggle -> {
                peer = peer?.copy(hd = message.hd)
                if (message.hd) {
                    if (on) return
                    // Agreed to only if it would do here too; otherwise they are told no.
                    if (line.active && allRight()) switchOn(now) else outbox += HdMessage.Toggle(false)
                } else if (on) {
                    takeBack(tell = false, say = true)
                }
            }
        }
    }

    fun turnOn(now: Long) {
        if (on || !line.active || !(offered || toggleShown) || !allRight()) return
        // Until they answer, they have not agreed.
        peer = peer?.copy(hd = false)
        switchOn(now)
        outbox += HdMessage.Toggle(true)
    }

    fun turnOff() {
        if (!on) return
        on = false
        outbox += HdMessage.Toggle(false)
    }

    fun dismiss() {
        offered = false
        offerSpent = true
    }

    fun offerSeen() {
        if (offered) seen = true
    }

    fun peerChanged() {
        peer = null
        lastSent = null
    }

    fun resend() {
        lastSent = null
    }

    private fun switchOn(now: Long) {
        on = true
        onSince = now
        offered = false
        offerSpent = true
    }

    private fun takeBack(tell: Boolean, say: Boolean) {
        on = false
        // The button comes back only after a fresh steady spell.
        steadySince = null
        if (tell) outbox += HdMessage.Toggle(false)
        if (say) notices++
    }

    /** An offer somebody has seen is not made twice. */
    private fun withdrawOffer() {
        if (offered && seen) offerSpent = true
        offered = false
    }

    private fun allRight(): Boolean =
        line.wifi && peer?.wifi == true && !line.reconnecting && selfGood() && line.remote.isGood()

    private fun selfGood(): Boolean = line.local.isGood() && line.batteryOk && line.cool

    private fun ConnectionQuality.isGood() =
        this == ConnectionQuality.GOOD || this == ConnectionQuality.EXCELLENT

    private fun ConnectionQuality.isBad() =
        this == ConnectionQuality.POOR || this == ConnectionQuality.LOST

    companion object {
        /** How long everything must be right before HD is offered. */
        const val STEADY_MS = 7_000L

        /** How long a bad line is given before HD is taken back. */
        const val BAD_MS = 5_000L

        /** How long the other phone has to agree. */
        const val ANSWER_MS = 5_000L
    }
}
