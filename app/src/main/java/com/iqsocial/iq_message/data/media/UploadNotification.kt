package com.iqsocial.iq_message.data.media

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.iqsocial.iq_message.MainActivity
import com.iqsocial.iq_message.R

/**
 * The quiet line in the shade while files are going up.
 *
 * It is there because Android asks for it: a process that is to go on working after
 * the app is swiped away has to show that it is. A channel of its own, silent, and
 * nothing to do with the ones calls and messages use - so turning this off in the
 * phone's settings touches neither.
 */
internal object UploadNotification {

    private const val CHANNEL = "media_uploads"

    /** Shared with nothing: calls are 3 and 4, messages 1 and 2, heads 7. */
    const val ID = 7401

    fun foreground(context: Context, status: UploadQueue.Status?): ForegroundInfo {
        val notification = build(context, status)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(ID, notification)
        }
    }

    /**
     * Redraws it in place. Only for one that is already up as a foreground service.
     *
     * Without the permission the service runs just the same and there is nothing in
     * the shade to redraw.
     */
    fun update(context: Context, status: UploadQueue.Status) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(context).notify(ID, build(context, status)) }
    }

    /** One redrawn in the instant the service ended would otherwise stay for good. */
    fun clear(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(ID) }
    }

    private fun build(context: Context, status: UploadQueue.Status?): Notification {
        channel(context)
        val open = PendingIntent.getActivity(
            context,
            ID,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val percent = status?.percent ?: 0
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.notification_accent))
            .setContentTitle(status?.let(::title) ?: "Sending")
            .setContentText(if (status == null || status.waiting) "Waiting for a connection" else "$percent%")
            .setProgress(100, percent, status == null || status.waiting)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // A video is worth saying at once. A photo is gone in a second or two, and
            // left to itself Android holds this back ten seconds, so it never shows.
            .setForegroundServiceBehavior(
                if (status?.heavy == true) NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE
                else NotificationCompat.FOREGROUND_SERVICE_DEFERRED
            )
            .build()
    }

    /** What is going, never to whom: this can be read off a locked phone. */
    private fun title(status: UploadQueue.Status): String {
        if (status.count > 1) return "Sending ${status.count} files"
        val what = when (status.kind) {
            "image" -> "photo"
            "video" -> "video"
            "voice" -> "voice message"
            "audio" -> "audio"
            else -> "file"
        }
        return if (status.preparing) "Preparing $what" else "Sending $what"
    }

    private fun channel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Sending files", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while photos, videos and voice messages are being sent"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }
}
