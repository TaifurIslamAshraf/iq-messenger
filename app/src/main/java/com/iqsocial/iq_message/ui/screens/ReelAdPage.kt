package com.iqsocial.iq_message.ui.screens

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.ui.theme.IqTheme

/**
 * An ad with a page of its own among the reels, swiped past like any other.
 *
 * Clear of the status bar, of the back button's strip at the top, and of the
 * navigation bar: an ad with anything of ours lying over it breaks AdMob's rules,
 * and a back button over an ad is one that gets pressed by mistake.
 */
@Composable
internal fun ReelAdPage(ad: NativeAd) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .padding(top = d.iconButtonLg + d.gapSm * 2)
            .navigationBarsPadding()
    ) {
        key(ad) {
            AndroidView(
                factory = { context ->
                    (LayoutInflater.from(context).inflate(R.layout.reel_ad, null) as NativeAdView)
                        .also { fill(it, ad) }
                },
                // The view only. The ad itself is kept until the reels are left, so
                // that swiping back to this page finds it.
                onRelease = { it.destroy() },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Puts [ad] into [view], telling the SDK which part is which. */
private fun fill(view: NativeAdView, ad: NativeAd) {
    val headline = view.findViewById<TextView>(R.id.reel_ad_headline)
    headline.text = ad.headline.orEmpty()
    view.headlineView = headline

    val media = view.findViewById<MediaView>(R.id.reel_ad_media)
    ad.mediaContent?.let { media.mediaContent = it }
    media.setImageScaleType(ImageView.ScaleType.FIT_CENTER)
    view.mediaView = media

    val icon = view.findViewById<ImageView>(R.id.reel_ad_icon)
    val picture = ad.icon?.drawable
    icon.setImageDrawable(picture)
    icon.visibility = if (picture == null) View.GONE else View.VISIBLE
    view.iconView = icon

    // Whoever is named: the advertiser, or for an app the store it is in.
    val from = view.findViewById<TextView>(R.id.reel_ad_advertiser)
    val advertiser = ad.advertiser.orEmpty()
    if (advertiser.isNotBlank()) {
        from.text = advertiser
        view.advertiserView = from
    } else {
        from.text = ad.store.orEmpty()
        view.storeView = from
    }

    val body = view.findViewById<TextView>(R.id.reel_ad_body)
    val words = ad.body.orEmpty()
    body.text = words
    body.visibility = if (words.isBlank()) View.GONE else View.VISIBLE
    view.bodyView = body

    val action = view.findViewById<TextView>(R.id.reel_ad_action)
    val label = ad.callToAction.orEmpty()
    action.text = label
    action.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
    view.callToActionView = action

    // Last: this is what starts the ad counting what is above.
    view.setNativeAd(ad)
}
