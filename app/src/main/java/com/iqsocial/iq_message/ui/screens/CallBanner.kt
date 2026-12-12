package com.iqsocial.iq_message.ui.screens

import android.app.KeyguardManager
import android.content.Context
import android.hardware.display.DisplayManager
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
 * A 300x250 banner on a voice call.
 *
 * Shown only where AdMob allows it and someone can see it:
 *
 * - **Not over the lock screen.** A call answered on a locked phone draws its screen
 *   over the lock screen, and ads there are against AdMob's rules. The banner is
 *   taken away while the phone is locked and comes back once it is unlocked.
 * - **Not with the screen off.** Held to the ear, the proximity sensor blanks the
 *   screen; an ad asked for then is one nobody sees, so it waits for the screen to
 *   come back on.
 * - **Not while the app is in the background**, for the same reason.
 *
 * One ad per showing; nothing here asks for another. Whether it changes during the
 * call is the ad unit's refresh setting in the AdMob console, which the SDK runs
 * itself and pauses while the banner cannot be seen.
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

    // Asked for once, as soon as it can be seen: into a screen that is on and in
    // front of somebody. A call answered at the ear waits for the phone to come
    // away from it.
    LaunchedEffect(view) {
        while (!(screenOn && inFrontNow(lifecycle) && !locked(context))) delay(1_000)
        runCatching { view.loadAd(AdRequest.Builder().build()) }
            .onFailure { Log.w(TAG, "Could not ask for a call banner", it) }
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
