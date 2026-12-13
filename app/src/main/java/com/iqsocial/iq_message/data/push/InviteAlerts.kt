package com.iqsocial.iq_message.data.push

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.iqsocial.iq_message.MainActivity
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.data.media.RemoteImage
import com.iqsocial.iq_message.data.remote.ChatInvite
import org.json.JSONObject

/**
 * The notice of a chat request from IQ Social while the app is open.
 *
 * With the app away, Android draws the push by itself and a tap opens the app with
 * `event` = `invite:new`. In front, the push reaches [IqMessagingService] instead and
 * this draws the same notice, so the request is not missed while someone is reading
 * another chat. Both open the Requests box.
 */
object InviteAlerts {

    private const val TAG = "InviteAlerts"
    private const val ID = 7302
    const val EVENT = "invite:new"
    private const val TEXT = "Wants to chat with you · from IQ Social"

    suspend fun show(context: Context, payload: JSONObject) {
        val invite = payload.optJSONObject("invite")?.let(ChatInvite::from) ?: return
        if (invite.id.isBlank()) return
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        IqMessagingService.ensureChannels(context)
        val face = invite.from.profilePicture.takeIf { it.isNotBlank() }
            ?.let { RemoteImage.load(it) }
            ?.let { image -> runCatching { image.asAndroidBitmap() }.getOrNull() }

        val alert = NotificationCompat.Builder(context, IqMessagingService.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.notification_accent))
            .setContentTitle(invite.from.fullname.ifBlank { "Someone" })
            .setContentText(TEXT)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(openRequests(context, payload, invite.id))
            .apply { face?.let { setLargeIcon(it) } }
            .build()

        runCatching { NotificationManagerCompat.from(context).notify("invite:${invite.id}", ID, alert) }
            .onFailure { Log.w(TAG, "Could not post the request notice", it) }
    }

    /** The same extras a push Android drew puts there, so the activity reads one shape. */
    private fun openRequests(context: Context, payload: JSONObject, id: String): PendingIntent {
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(IqMessagingService.EXTRA_EVENT, EVENT)
            putExtra(IqMessagingService.EXTRA_PAYLOAD, payload.toString())
        }
        return PendingIntent.getActivity(
            context,
            id.hashCode(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
