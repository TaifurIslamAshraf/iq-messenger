package com.iqsocial.iq_message.data.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.iqsocial.iq_message.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The rewarded ad watched before a reward's stars are collected.
 *
 * One ad is kept loaded ahead of time, so the Collect tap shows it at once rather
 * than after a few seconds of nothing. An ad is good for one showing, and the next
 * is not asked for until [COOLDOWN_MS] after it was shown.
 *
 * Everything that touches an ad runs on the main thread, which is where the SDK
 * wants to be called and where it calls back.
 */
object RewardedAds {

    private const val TAG = "RewardedAds"

    /** How long a Collect tap waits for an ad that was not loaded yet. */
    private const val LOAD_TIMEOUT_MS = 10_000L

    /**
     * The least time between one ad being shown and the next being asked of AdMob.
     *
     * Nothing is requested in between - not even loaded ahead - so a run of Collect
     * taps is one ad and then a wait, rather than an ad per tap.
     */
    const val COOLDOWN_MS = 5 * 60_000L

    private const val PREFS = "rewarded_ads"
    private const val KEY_LAST_SHOWN = "last_shown_at"

    /** What came of showing an ad. Only [EARNED] pays out. */
    enum class Outcome {
        /** Watched to the end: the stars can be collected. */
        EARNED,

        /** Closed before the reward. */
        DISMISSED,

        /** No ad could be loaded: offline, or AdMob had none to give. */
        UNAVAILABLE,

        /** Loaded, but the SDK could not put it on screen. */
        FAILED_TO_SHOW,

        /** An ad was shown less than [COOLDOWN_MS] ago; see [cooldownLeftMs]. */
        COOLDOWN
    }

    private var started = false
    private var ad: RewardedAd? = null
    private var loading = false

    /** Collect taps waiting for the ad that is loading. */
    private val waiting = mutableListOf<CompletableDeferred<RewardedAd?>>()

    private val main = Handler(Looper.getMainLooper())
    /** The load put off until the cooldown is over, so it is only ever queued once. */
    private var deferred: Runnable? = null

    /**
     * When an ad was last shown, by the wall clock - kept on disk, so closing the
     * app does not start the five minutes over. A clock set backwards cannot hold
     * the ads back for longer than the cooldown itself: see [cooldownLeftMs].
     */
    private fun lastShownAt(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_SHOWN, 0L)

    private fun markShown(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_SHOWN, System.currentTimeMillis()).apply()
    }

    /** How long until the next ad may be asked for; 0 when it may be now. */
    fun cooldownLeftMs(context: Context): Long {
        val since = System.currentTimeMillis() - lastShownAt(context)
        if (since < 0L) return 0L
        return (COOLDOWN_MS - since).coerceAtLeast(0L)
    }

    /**
     * Starts the SDK, once, off the main thread - its start-up reads from disk and
     * would otherwise stall the first frame.
     */
    fun init(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { MobileAds.initialize(app) {} }
                .onFailure { Log.w(TAG, "AdMob did not start", it) }
        }
    }

    /**
     * Loads an ad if none is held or on its way. Call from the main thread.
     *
     * Inside the cooldown nothing is asked of AdMob: the load is put off until the
     * five minutes are up, and happens then by itself.
     */
    fun preload(context: Context) {
        if (ad != null || loading) return
        val app = context.applicationContext
        val wait = cooldownLeftMs(app)
        if (wait > 0L) {
            if (deferred == null) {
                val later = Runnable {
                    deferred = null
                    preload(app)
                }
                deferred = later
                main.postAtTime(later, SystemClock.uptimeMillis() + wait)
            }
            return
        }
        loading = true
        RewardedAd.load(
            app,
            BuildConfig.ADMOB_REWARDED_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(loaded: RewardedAd) {
                    loading = false
                    ad = loaded
                    handOut(loaded)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                    Log.w(TAG, "No rewarded ad: ${error.code} ${error.message}")
                    handOut(null)
                }
            }
        )
    }

    private fun handOut(result: RewardedAd?) {
        val all = waiting.toList()
        waiting.clear()
        all.forEach { it.complete(result) }
    }

    /**
     * Shows an ad and says how it went.
     *
     * Waits for the ad to **close** before answering, even when the reward was
     * earned part-way through: the stars go in after the person is back on the
     * rewards screen, where they can see them arrive.
     *
     * [userId] and [customData] are passed to AdMob's server-side verification, so
     * the messenger server can be set up to check a reward really came from a
     * watched ad (see the AdMob "Validate server-side verification callbacks" docs).
     * Until it is, they are simply carried along.
     */
    suspend fun show(context: Context, userId: String, customData: String): Outcome =
        withContext(Dispatchers.Main) {
            val activity = context.findActivity() ?: return@withContext Outcome.UNAVAILABLE
            // Not even a held ad is shown inside the cooldown.
            if (cooldownLeftMs(activity) > 0L) return@withContext Outcome.COOLDOWN
            val ready = ad ?: withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                val wait = CompletableDeferred<RewardedAd?>()
                waiting += wait
                preload(activity)
                wait.await()
            }
            if (ready == null) {
                // Ready for the next tap, in case this one failed for want of signal.
                preload(activity)
                return@withContext Outcome.UNAVAILABLE
            }
            // One showing per ad.
            ad = null

            ready.setServerSideVerificationOptions(
                ServerSideVerificationOptions.Builder()
                    .setUserId(userId)
                    .setCustomData(customData)
                    .build()
            )
            suspendCancellableCoroutine { done ->
                var earned = false
                fun finish(outcome: Outcome) {
                    preload(activity)
                    if (done.isActive) done.resume(outcome)
                }
                ready.fullScreenContentCallback = object : FullScreenContentCallback() {
                    // The five minutes count from the ad reaching the screen, whether
                    // or not it is then watched to the end.
                    override fun onAdShowedFullScreenContent() {
                        markShown(activity)
                    }

                    override fun onAdDismissedFullScreenContent() {
                        finish(if (earned) Outcome.EARNED else Outcome.DISMISSED)
                    }

                    override fun onAdFailedToShowFullScreenContent(error: AdError) {
                        Log.w(TAG, "Rewarded ad did not show: ${error.code} ${error.message}")
                        finish(Outcome.FAILED_TO_SHOW)
                    }
                }
                ready.show(activity) { earned = true }
            }
        }

    private fun Context.findActivity(): Activity? {
        var c: Context? = this
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }
}
