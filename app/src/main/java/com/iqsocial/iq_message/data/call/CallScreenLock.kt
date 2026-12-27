package com.iqsocial.iq_message.data.call

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log

/**
 * Keeps the screen out of the way during a voice call, and awake during a video one.
 *
 * Two opposite problems with one cause - a call is the rare screen nobody is looking
 * at while using it:
 *
 * - **A voice call is held against the face.** With the screen on, a cheek presses
 *   mute, or hangs up, and the display burns through the battery for a call nobody
 *   is watching. Every phone app turns the screen off when the proximity sensor is
 *   covered, and that is what `PROXIMITY_SCREEN_OFF_WAKE_LOCK` is: the system does
 *   the sensing, so nothing here has to read a sensor or guess a threshold.
 * - **A video call is looked at without being touched.** The normal idle timeout has
 *   no idea anyone is there, so it dims and locks mid-conversation.
 *
 * Both locks are released the moment the call ends. A proximity lock left held makes
 * a phone look broken - the screen stays dark and nothing brings it back.
 *
 * Apart from the screen, a running call also keeps the processor and the Wi-Fi radio
 * up - see [holdActive]. Those two follow the call and nothing else: [begin] and
 * [release] come and go with the earpiece, and must never touch them.
 */
object CallScreenLock {

    private var proximity: PowerManager.WakeLock? = null

    /**
     * Starts whichever lock suits the call.
     *
     * Only the voice case is handled here. Keeping the screen awake for video is the
     * window's business, not the power manager's - `FLAG_KEEP_SCREEN_ON` goes away
     * by itself when the window does, where a wake lock held by a process that is
     * killed has to be cleaned up by the system.
     */
    fun begin(context: Context, video: Boolean) {
        release()
        if (video) return

        val power = context.applicationContext
            .getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        // Older phones and a few newer ones simply do not have the sensor, and
        // taking the lock anyway would be asking for a screen that never comes back.
        if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            return
        }
        runCatching {
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(
                PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                "IQMessage:call"
            )
            lock.setReferenceCounted(false)
            lock.acquire(MAX_CALL_MS)
            proximity = lock
        }
    }

    fun release() {
        runCatching { proximity?.takeIf { it.isHeld }?.release() }
        proximity = null
    }

    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    /**
     * Keeps the processor and the Wi-Fi radio up for a call that is running.
     *
     * Not part of [begin]: that is called again on every move between the earpiece
     * and the loudspeaker, and the network must not notice either of those.
     *
     * Safe to repeat - whatever was held is let go first, so there is never a second
     * lock with nobody left holding a reference to it.
     */
    @Synchronized
    fun holdActive(context: Context) {
        releaseActive()
        val app = context.applicationContext

        try {
            val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val lock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iqmessage:call_cpu")
            // Kept before it is taken, so one that throws half way can still be
            // found and released.
            cpu = lock
            lock?.setReferenceCounted(false)
            lock?.acquire(MAX_ACTIVE_MS)
        } catch (e: Throwable) {
            Log.w(TAG, "CPU lock refused; the call goes on without it", e)
        }

        try {
            // The application's own, never an activity's: a WifiManager keeps the
            // context it came from, which would be a screen leaked for the call.
            val manager = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            // Low latency only works with the screen on, and a voice call is held to
            // the ear with it off - so high performance for as long as Android has
            // it. From 14 the system turns that into low latency anyway.
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = manager?.createWifiLock(mode, "iqmessage:call_wifi")
            wifi = lock
            lock?.setReferenceCounted(false)
            lock?.acquire()
        } catch (e: Throwable) {
            Log.w(TAG, "Wi-Fi lock refused; the call goes on without it", e)
        }
    }

    /** Lets both go. Safe to call at any time, held or not, and as often as liked. */
    @Synchronized
    fun releaseActive() {
        // Each on its own, so one that will not go does not keep the other.
        try {
            cpu?.let { if (it.isHeld) it.release() }
        } catch (e: Throwable) {
            Log.w(TAG, "CPU lock release failed", e)
        }
        cpu = null

        try {
            wifi?.let { if (it.isHeld) it.release() }
        } catch (e: Throwable) {
            Log.w(TAG, "Wi-Fi lock release failed", e)
        }
        wifi = null
    }

    private const val TAG = "CallScreenLock"

    /**
     * The same kind of ceiling as [MAX_CALL_MS], for the processor. A Wi-Fi lock has
     * no timeout to give; the system drops that one with the process.
     */
    private const val MAX_ACTIVE_MS = 4 * 60 * 60 * 1000L

    /**
     * A ceiling, not an expectation.
     *
     * `acquire()` with no timeout is a lock that outlives every bug that forgets to
     * release it. Three hours is longer than any call this app will carry and short
     * enough that a leak fixes itself.
     */
    private const val MAX_CALL_MS = 3 * 60 * 60 * 1000L
}
