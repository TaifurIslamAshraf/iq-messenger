package com.iqsocial.iq_message.chatheads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * "Display over other apps", which a head needs before it can be drawn at all.
 *
 * There is no runtime prompt for it: the only way to get it is to send the reader
 * to the system page for this app and look again when they come back.
 */
object OverlayPermission {

    fun canDraw(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    /**
     * The system page for this app's overlay permission.
     *
     * Opens the general list instead where a phone's settings app has no page for a
     * single app - some do not, and an intent nothing answers would throw.
     */
    fun open(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val opened = runCatching { context.startActivity(forApp(context)) }.isSuccess
        if (!opened) {
            runCatching { context.startActivity(general()) }
        }
    }

    /**
     * The same page with [OverlayGuideActivity]'s hint card over it. Both are
     * started in one go, while this app is still in front: started a moment later
     * from behind the settings page, Android would refuse the card.
     *
     * Returns false where neither page could be opened.
     */
    fun openWithGuide(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val guide = OverlayGuideActivity.intentFor(context)
        for (page in listOf(forApp(context), general())) {
            if (runCatching { context.startActivities(arrayOf(page, guide)) }.isSuccess) return true
        }
        // The card alone failing should still leave the page itself open.
        for (page in listOf(forApp(context), general())) {
            if (runCatching { context.startActivity(page) }.isSuccess) return true
        }
        return false
    }

    private fun forApp(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun general(): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
