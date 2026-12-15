package com.iqsocial.iq_message.chatheads

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.chat.OpenChat
import com.iqsocial.iq_message.data.media.Tones
import com.iqsocial.iq_message.data.push.IqMessagingService

/**
 * The one call the message paths make. Everything about whether a head appears,
 * and whether it stands in for the notification, is decided here.
 *
 * - No head while chat heads are off, for a muted chat, for the chat on screen,
 *   or while the app is in front on its home tab (the chat list shows it already).
 * - A head shown with the screen on **replaces** the notification, and makes the
 *   notification's sound itself.
 * - With the screen off both come: the notification is what a locked phone shows.
 */
object ChatHeadHooks {

    private const val TAG = "ChatHeadHooks"
    private const val BUZZ_MS = 180L

    /**
     * A message arrived. Returns true when a head was shown **instead** of the
     * notification, so the caller must not show one. Never throws; false on any
     * failure, so the notification is the fallback.
     */
    fun onIncoming(
        context: Context,
        conversationId: String,
        title: String,
        avatarUrl: String?,
        text: String?
    ): Boolean {
        return try {
            if (!shouldShowHead(context, conversationId)) return false
            ChatHeadStateManager.onMessage(
                conversationId = conversationId,
                title = title,
                avatarUrl = avatarUrl?.takeIf { it.isNotBlank() },
                text = text
            )
            ChatHeadService.start(context)

            val screenOn = runCatching {
                context.getSystemService(PowerManager::class.java)?.isInteractive
            }.getOrNull() ?: true
            if (screenOn) {
                playSound(context)
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Chat head skipped", t)
            false
        }
    }

    private fun shouldShowHead(context: Context, conversationId: String): Boolean {
        if (conversationId.isBlank()) return false
        if (!ChatHeadPrefs.canShow(context)) return false
        if (OpenChat.isOpen(conversationId)) return false
        if (AppVisibility.mainInFront.value && InAppScreen.onHome.value) return false
        val muted = ChatRepository.conversations
            .firstOrNull { it.id == conversationId }
            ?.muted == true
        return !muted
    }

    /**
     * The message sound the notification would have made, since there is no
     * notification to make it. Follows what the reader set: the messages channel's
     * own sound and vibration, the ringer mode, and Do Not Disturb.
     */
    private fun playSound(context: Context) {
        val app = context.applicationContext
        val notifications = app.getSystemService(NotificationManager::class.java)
        if (notifications != null &&
            notifications.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        ) return

        val channel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications?.getNotificationChannel(IqMessagingService.CHANNEL_MESSAGES)
        } else {
            null
        }
        if (channel != null && channel.importance < NotificationManager.IMPORTANCE_DEFAULT) return

        val ringer = app.getSystemService(AudioManager::class.java)?.ringerMode
            ?: AudioManager.RINGER_MODE_NORMAL
        val vibrates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            channel?.shouldVibrate() ?: true
        } else {
            true
        }

        if (ringer == AudioManager.RINGER_MODE_NORMAL) {
            val sound = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && channel != null) {
                channel.sound
            } else {
                runCatching { Tones.notification(app) }.getOrNull()
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }
            if (sound != null) {
                runCatching {
                    RingtoneManager.getRingtone(app, sound)?.apply {
                        audioAttributes = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    }?.play()
                }.onFailure { Log.w(TAG, "No sound for the chat head", it) }
            }
        }
        if (vibrates && ringer != AudioManager.RINGER_MODE_SILENT) buzz(app)
    }

    @Suppress("DEPRECATION")
    private fun buzz(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                context.getSystemService(Vibrator::class.java)
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(BUZZ_MS, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(BUZZ_MS)
            }
        }
    }
}
