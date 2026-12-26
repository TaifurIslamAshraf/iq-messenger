package com.iqsocial.iq_message.chatheads

import android.content.Context
import android.util.Log
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.chat.OpenChat

/**
 * The one call the message paths make. Everything about whether a head appears is
 * decided here.
 *
 * - No head while chat heads are off, for a muted chat, for the chat on screen,
 *   or while the app is in front on its home tab (the chat list shows it already).
 * - A head never stands in for the notification: both come, and the sound is the
 *   notification's own.
 */
object ChatHeadHooks {

    private const val TAG = "ChatHeadHooks"

    /**
     * A message arrived. Returns true when a head was shown **instead** of the
     * notification, so the caller must not show one - which is never now: the
     * notification always comes too. Never throws.
     */
    fun onIncoming(
        context: Context,
        conversationId: String,
        title: String,
        avatarUrl: String?,
        text: String?,
        /** Who wrote, for the online dot. */
        peerUid: String? = null
    ): Boolean {
        try {
            if (!shouldShowHead(context, conversationId)) return false
            ChatHeadStateManager.onMessage(
                conversationId = conversationId,
                title = title,
                avatarUrl = avatarUrl?.takeIf { it.isNotBlank() },
                text = text,
                peerUid = peerUid
            )
            ChatHeadService.start(context)
        } catch (t: Throwable) {
            Log.w(TAG, "Chat head skipped", t)
        }
        return false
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
}
