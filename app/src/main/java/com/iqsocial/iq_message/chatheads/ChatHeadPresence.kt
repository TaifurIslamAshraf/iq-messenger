package com.iqsocial.iq_message.chatheads

import android.content.Context
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.profile.PresenceRepository
import com.iqsocial.iq_message.data.remote.ChatSocket

/**
 * Whether the person behind a chat head is online: the green dot on the head, as
 * on their face in the chat list.
 *
 * Read from what the app already knows - [PresenceRepository]. The heads' people
 * are asked about over HTTP and subscribed to on the socket, which is how the chat
 * list keeps its own dots true; without the subscription the server never says
 * when they come and go. A group, or a head whose person is not known, has no dot.
 */
object ChatHeadPresence {

    /**
     * The other person behind a head, or null. The head's own record of who wrote
     * first - it is there even when the chat list has not been loaded - and the
     * chat list otherwise. Never for a group: its dot would be one member's.
     */
    fun peerOf(head: ChatHead): String? {
        val conversation = ChatRepository.conversations.firstOrNull { it.id == head.conversationId }
        if (conversation?.type == "group") return null
        return head.peerUid?.takeIf { it.isNotBlank() }
            ?: conversation?.peer?.uid?.takeIf { it.isNotBlank() }
    }

    /**
     * Online now. Read from Compose this redraws by itself when the answer changes,
     * both stores being snapshot state.
     */
    fun isOnline(head: ChatHead): Boolean {
        val uid = peerOf(head) ?: return false
        return PresenceRepository.of(uid)?.online == true
    }

    /**
     * Asks the server about the people behind these heads, and subscribes to them
     * on the socket so their coming and going is pushed. Quiet on failure.
     */
    suspend fun refresh(context: Context, heads: List<ChatHead>) {
        val uids = heads.mapNotNull { peerOf(it) }.distinct()
        if (uids.isEmpty()) return
        runCatching { ChatSocket.watchPresence(uids) }
        runCatching { PresenceRepository.refresh(SessionStore(context).token, uids) }
    }
}
