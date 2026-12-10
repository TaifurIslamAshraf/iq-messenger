package com.iqsocial.iq_message.data.ads

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.iqsocial.iq_message.BuildConfig

/**
 * The native ads between reels, for one viewing of them.
 *
 * Every place an ad is shown gets a request of its own: nothing is kept from one
 * place to show again in the next. What one request answers with is AdMob's to
 * choose, though, and it will happily send the same advertisement twice running -
 * so one that was shown lately is turned away and asked for again, a couple of
 * times, before it is accepted.
 *
 * Main thread only, which is where the SDK wants to be called and where it answers.
 */
class ReelAds(private val context: Context) {

    /** An ad loaded and not yet given a place among the reels. */
    var ready by mutableStateOf<NativeAd?>(null)
        private set

    private var loading = false
    private var released = false

    /** Not before this, after a request that came back with nothing. */
    private var retryAt = 0L

    /** Every ad handed out, to be let go of when the reels are left. */
    private val given = mutableListOf<NativeAd>()

    /** Asks for the next ad, unless one is held or on its way. */
    fun load() {
        if (released || loading || ready != null) return
        if (SystemClock.elapsedRealtime() < retryAt) return
        loading = true
        request(tries = 0)
    }

    private fun request(tries: Int) {
        runCatching {
            AdLoader.Builder(context, BuildConfig.ADMOB_NATIVE_ID)
                .forNativeAd { ad ->
                    when {
                        // Arrived after the reels were closed.
                        released -> ad.destroy()
                        look(ad) in recent && tries < SAME_AD_TRIES -> {
                            ad.destroy()
                            request(tries + 1)
                        }
                        else -> {
                            loading = false
                            ready = ad
                        }
                    }
                }
                .withAdListener(object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        Log.w(TAG, "No native ad: ${error.code} ${error.message}")
                        failed()
                    }
                })
                .withNativeAdOptions(
                    // Upright where there is a choice, as a reel is.
                    NativeAdOptions.Builder()
                        .setMediaAspectRatio(NativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_PORTRAIT)
                        .build()
                )
                .build()
                .loadAd(AdRequest.Builder().build())
        }.onFailure {
            Log.w(TAG, "Could not ask for a native ad", it)
            failed()
        }
    }

    private fun failed() {
        loading = false
        retryAt = SystemClock.elapsedRealtime() + RETRY_MS
    }

    /** The ad that is ready, which is then this place's and no other's. */
    fun take(): NativeAd? {
        val ad = ready ?: return null
        ready = null
        given += ad
        recent.addLast(look(ad))
        while (recent.size > RECENT) recent.removeFirst()
        return ad
    }

    /** The reels were left: every ad is let go of, and a late one is turned away. */
    fun release() {
        released = true
        ready?.destroy()
        ready = null
        given.forEach { runCatching { it.destroy() } }
        given.clear()
    }

    private companion object {
        const val TAG = "ReelAds"

        /** How many times an ad seen lately is turned away before it is taken. */
        const val SAME_AD_TRIES = 2

        /** How many ads back counts as lately. */
        const val RECENT = 8

        /** The wait after a request that failed, so swiping on does not hammer AdMob. */
        const val RETRY_MS = 20_000L

        /** The last few shown, across every viewing while the app is running. */
        val recent = ArrayDeque<String>()

        /** Tells one advertisement from another: the same words are the same ad. */
        fun look(ad: NativeAd): String =
            listOf(ad.advertiser, ad.headline, ad.body).joinToString("|") { it.orEmpty() }
    }
}
