package com.iqsocial.iq_message.data.call

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.iqsocial.iq_message.MainActivity
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.data.media.RemoteImage
import com.iqsocial.iq_message.data.push.NotificationActions
import com.iqsocial.iq_message.data.remote.CallType
import com.iqsocial.iq_message.data.remote.ChatCall
import androidx.compose.ui.graphics.asAndroidBitmap

/**
 * The ringing, when there is no app on screen to do it.
 *
 * This is what makes a call arrive at all while the app is closed. A push wakes the
 * process and [CallCenter] learns about the call, but in a process with no activity
 * that is a fact nobody can see: there is no composition, no window, nothing drawn.
 * The notification is the only thing that can put a ringing call in front of someone.
 *
 * `CallStyle` with a **full-screen intent**, which is the pair Android reserves for
 * this: on a locked phone it takes the whole screen, and on an unlocked one it is a
 * heads-up with Answer and Decline on it. Built by hand it would be neither - just
 * another banner among the messages.
 */
object RingingNotification {

    /**
     * [silent] posts it without a sound of its own.
     *
     * For when the app is in front and [Ringtone] is doing the ringing. The
     * notification is still wanted - it is how the call is reached from the shade,
     * and on a locked screen it is what takes over - but a channel ringtone on top
     * of an in-app one is two ringtones a moment apart.
     *
     * A second channel rather than a flag on the notification, because a channel's
     * sound is fixed once it exists: `setSilent` on the builder is ignored for
     * anything the channel has already decided to play.
     */
    fun show(context: Context, call: ChatCall, silent: Boolean = false) {
        if (!allowed(context)) return
        ensureChannel(context)

        val app = context.applicationContext
        val name = call.peer?.fullname?.takeIf { it.isNotBlank() } ?: "Unknown"
        // The server's own deadline, so the notice and the call agree about when it
        // stops being a call; a minute when there is none, which is longer than any
        // ring and short enough not to be a leftover.
        val now = System.currentTimeMillis()
        val until = call.ringExpiresAt.takeIf { it > now } ?: (now + DEFAULT_RING_MS)
        val caller = Person.Builder()
            .setName(name)
            .setKey(call.peer?.uid.orEmpty())
            .setImportant(true)
            // Cut round, and handed over as a plain bitmap rather than an adaptive
            // one: an adaptive icon is masked into whatever shape the phone gives an
            // app icon, which on a good many of them is a rounded square - so the
            // caller arrived as a tile while every other picture of them is a circle.
            .apply { CallFace.icon(app, face(call), name)?.let(::setIcon) }
            .build()

        val notification = NotificationCompat.Builder(app, if (silent) CHANNEL_QUIET else CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(app, R.color.notification_accent))
            .setContentTitle(name)
            .setContentText(
                if (call.type == CallType.VIDEO) "Incoming video call" else "Incoming voice call"
            )
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    caller,
                    action(app, NotificationActions.ACTION_DECLINE, call.id),
                    answer(app, call.copy(ringExpiresAt = until))
                )
            )
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            // Not swipeable: a ringing call is answered or declined, and letting it
            // be brushed away would leave the caller listening to nothing.
            .setOngoing(true)
            .setAutoCancel(false)
            // The whole screen when the phone is locked; a heads-up when it is not.
            .setFullScreenIntent(answerScreen(app), true)
            // **It takes itself down.** Everything else that removes this - the call
            // being answered, declined, cancelled or rung out - is this app doing
            // the removing, and all of it needs the process to still be alive. A
            // process killed while the phone was ringing left a call notification
            // on the lock screen for ever: ongoing, so it could not be swiped away,
            // for a call that had been over for hours, with an Answer button that
            // answered nothing. The system removing it on time needs nobody alive.
            .setTimeoutAfter(until - now)
            .build()

        // Asked before posting rather than only caught afterwards. The catch stays -
        // a refused notification must never take a call down - but without the check
        // the one thing standing between a ringing phone and a crash was an
        // exception handler, and that is a thin place to keep a guarantee.
        val mayPost = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!mayPost) return

        runCatching { NotificationManagerCompat.from(app).notify(ID, notification) }
    }

    fun hide(context: Context) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(ID) }
    }

    /**
     * The caller's face, if it has already been fetched.
     *
     * Only from the cache, never over the network: this runs while the phone is
     * ringing and a round trip would hold the notification back. A call is late by
     * however long it takes to show, and a missing picture costs nothing by
     * comparison.
     */
    private fun face(call: ChatCall) =
        call.peer?.profilePicture?.takeIf { it.isNotBlank() }
            ?.let { RemoteImage.peek(it) }
            ?.let { runCatching { it.asAndroidBitmap() }.getOrNull() }

    private fun action(
        context: Context,
        what: String,
        callId: String
    ): PendingIntent {
        val intent = Intent(context, NotificationActions::class.java).apply {
            action = what
            putExtra(NotificationActions.EXTRA_CALL, callId)
        }
        return PendingIntent.getBroadcast(
            context,
            (what + callId).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * The Answer button: the app itself, told to answer as it opens.
     *
     * An activity, not a broadcast. It used to go through [NotificationActions],
     * which then started the app - a "trampoline", and Android 12 and up refuses an
     * activity start from a receiver behind a notification. Opened directly, the
     * press answers at once and lands on the call screen, while a press anywhere
     * else on the notification still opens the ringing screen through
     * [answerScreen].
     *
     * It carries the whole call, not just its id. Nothing keeps the process alive
     * behind a heads-up, and one killed while the phone rang takes the call with it:
     * the press then starts a new process, which has only this to answer from.
     */
    private fun answer(context: Context, call: ChatCall): PendingIntent {
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = NotificationActions.ACTION_ANSWER
            putExtra(NotificationActions.EXTRA_ANSWER, true)
            putExtra(NotificationActions.EXTRA_CALL, call.toJson().toString())
        }
        return PendingIntent.getActivity(
            context,
            ANSWER_ACTION_REQUEST,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** What the full-screen intent opens: the app, which then shows the call. */
    private fun answerScreen(context: Context): PendingIntent {
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            // Its own code, so this and the ongoing call's "back to the call" are
            // two PendingIntents rather than one that the other overwrites.
            ANSWER_REQUEST,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Its own channel, and it rings.
     *
     * The ringtone and the vibration are the channel's, not the notification's, so
     * the phone's own rules apply: silent means silent, and anyone who wants a
     * different tone for calls can set one without touching messages.
     */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        // The same notification without the sound, for when the app is ringing
        // itself. Still IMPORTANCE_HIGH: it has to arrive as a heads-up and take a
        // locked screen; it is only the tone that is not wanted twice.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_QUIET,
                "Incoming calls (app open)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shown while the app is already on screen"
                setSound(null, null)
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )

        val channel = NotificationChannel(
            CHANNEL,
            "Incoming calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Rings when somebody calls"
            setSound(
                com.iqsocial.iq_message.data.media.Tones.ringtone(context),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 800)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
        // Every earlier ringing channel: the first, "calls_incoming_v2", and any
        // named after a ringtone number this build no longer has. Not the quiet one.
        runCatching {
            manager.notificationChannels
                .map { it.id }
                .filter { it.startsWith(CHANNEL_OLD) && it != CHANNEL && it != CHANNEL_QUIET }
                .forEach { runCatching { manager.deleteNotificationChannel(it) } }
        }
    }

    /** Longer than any ring the server sets, short enough not to be a leftover. */
    private const val DEFAULT_RING_MS = 60_000L

    private const val ANSWER_REQUEST = 7302
    private const val ANSWER_ACTION_REQUEST = 7303
    /**
     * Version two of the channel, because the ring changed.
     *
     * A channel's sound is fixed the moment Android first sees it: later calls to
     * `createNotificationChannel` with the same id keep whatever the person has
     * set - which is the right rule, and it means a new sound needs a new id. The
     * old one is deleted alongside, or it would sit in the phone's settings as a
     * second "Incoming calls" that no longer rings for anything.
     */
    private val CHANNEL: String
        get() = CHANNEL_OLD + "_" + com.iqsocial.iq_message.data.media.Tones.ringTag
    private const val CHANNEL_OLD = "calls_incoming"
    private const val CHANNEL_QUIET = "calls_incoming_quiet"
    private const val ID = 4
}
