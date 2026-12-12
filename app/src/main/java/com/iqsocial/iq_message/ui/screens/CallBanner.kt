package com.iqsocial.iq_message.ui.screens

import android.app.KeyguardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.iqsocial.iq_message.BuildConfig
import kotlinx.coroutines.delay

/** The banner's own size: AdMob's medium rectangle, 300 by 250. */
val CALL_BANNER_WIDTH = 300.dp
val CALL_BANNER_HEIGHT = 250.dp

/**
 * A 300x250 banner on a voice call, and a new ad in it every minute.
 *
 * Shown only where AdMob allows it and someone can see it:
 *
 * - **Not over the lock screen.** A call answered on a locked phone draws its screen
 *   over the lock screen, and ads there are against AdMob's rules. The banner is
 *   taken away while the phone is locked and comes back once it is unlocked.
 * - **Not with the screen off.** Held to the ear, the proximity sensor blanks the
 *   screen; an ad asked for then is one nobody sees, so the next one waits for the
 *   screen to come back on.
 * - **Not while the app is in the background**, for the same reason.
 *
 * The minute is counted here rather than set in AdMob, so the ad unit's own
 * refresh in the AdMob console should be off: both at once would refresh twice.
 */
@Composable
fun CallBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val inFront = state.isAtLeast(Lifecycle.State.RESUMED)

    // Asked of the system once a second: neither the lock nor the display says
    // when it changes in a way a composable can follow.
    var unlocked by remember { mutableStateOf(!locked(context)) }
    var screenOn by remember { mutableStateOf(displayOn(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            unlocked = !locked(context)
            screenOn = displayOn(context)
            delay(1_000)
        }
    }
    if (!unlocked) return

    val view = remember {
        AdView(context).apply {
            setAdSize(AdSize.MEDIUM_RECTANGLE)
            adUnitId = BuildConfig.ADMOB_BANNER_ID
            adListener = object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    Log.w(TAG, "No call banner: ${error.code} ${error.message}")
                }
            }
        }
    }
    DisposableEffect(view) { onDispose { view.destroy() } }

    // Paused with the app, as the SDK asks, so nothing is counted while away.
    LaunchedEffect(view, inFront) { if (inFront) view.resume() else view.pause() }

    // The first ad as soon as it can be seen, then a fresh one each minute after
    // the last - but only into a screen that is on and in front of somebody. A
    // minute that runs out while the phone is at an ear waits for it to come away.
    var lastAt by remember { mutableStateOf(0L) }
    LaunchedEffect(view) {
        while (true) {
            val due = lastAt == 0L || SystemClock.elapsedRealtime() - lastAt >= REFRESH_MS
            if (due && screenOn && inFrontNow(lifecycle) && !locked(context)) {
                runCatching { view.loadAd(AdRequest.Builder().build()) }
                    .onFailure { Log.w(TAG, "Could not ask for a call banner", it) }
                lastAt = SystemClock.elapsedRealtime()
            }
            delay(1_000)
        }
    }

    Box(modifier.size(CALL_BANNER_WIDTH, CALL_BANNER_HEIGHT)) {
        AndroidView(
            factory = { view },
            modifier = Modifier.size(CALL_BANNER_WIDTH, CALL_BANNER_HEIGHT)
        )
    }
}

private fun inFrontNow(lifecycle: Lifecycle) = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

private fun locked(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

private fun displayOn(context: Context): Boolean =
    context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON

private const val TAG = "CallBanner"

/** A new ad every minute. */
private const val REFRESH_MS = 60_000L
