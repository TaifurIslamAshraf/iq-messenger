package com.iqsocial.iq_message.data.remote

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * The messenger's own models, named and shaped as the API defines them.
 *
 * Deliberately separate from [com.iqsocial.iq_message.data.Person] and the sample
 * `Conversation`: those exist to drive the mockup, and bending the server's model
 * into them would lose the parts the UI has to honour — `seq`, the delivered/read
 * positions, pinned/muted/archived.
 */

/** A person as the chat API returns them. */
@Immutable
data class ChatPerson(
    val uid: String,
    val fullname: String,
    val profilePicture: String,
    val verified: Int,
    val badgeKey: String,
    /**
     * Whether this person lets other people screenshot them.
     *
     * Read here, where the peer arrives, so that the screens showing them can lock
     * their own window. **The server does not send it yet** - `Person` in the API
     * description carries the name, the picture and the badge and nothing else - so
     * today this is always the default. It is parsed rather than left out because
     * the alternative is finding every peer again later: the day the field appears,
     * the blocking starts working with nothing further to change.
     *
     * Allowed when absent, which is the server's own default and the only honest
     * way round: a block nobody has been told about is not a block.
     */
    val allowScreenshot: Boolean = true
) {
    val isVerified: Boolean get() = verified != 0

    companion object {
        fun from(json: JSONObject): ChatPerson = ChatPerson(
            uid = json.string("uid"),
            fullname = json.string("fullname").trim(),
            profilePicture = json.string("profile_picture"),
            verified = json.optInt("verified"),
            badgeKey = json.string("badge_key"),
            allowScreenshot = json.optBoolean("allow_screenshot", true)
        )
    }
}

/** The preview of a conversation's most recent message. */
@Immutable
data class LastMessage(
    val id: String,
    /** Position in the conversation: 1, 2, 3… */
    val seq: Int,
    val senderUid: String,
    val type: String,
    /** Empty for messages without text. */
    val text: String,
    /** Set when the message was deleted for everyone. */
    val deletedAt: Long,
    val createdAt: Long
) {
    val isDeleted: Boolean get() = deletedAt > 0

    companion object {
        fun from(json: JSONObject): LastMessage = LastMessage(
            id = json.string("id"),
            seq = json.optInt("seq"),
            senderUid = json.string("sender_uid"),
            type = json.string("type"),
            text = json.string("text"),
            deletedAt = json.optLong("deleted_at"),
            createdAt = json.optLong("created_at")
        )
    }
}

/** Which side of a message request the caller is on. */
enum class RequestSide {
    /** Somebody wrote to this account and is waiting for an answer. */
    INCOMING,

    /** This account wrote first and is waiting. Also after a rejection: it is never shown. */
    OUTGOING,

    /** This account rejected theirs. It can still be accepted. */
    REJECTED;

    companion object {
        fun from(wire: String): RequestSide? = when (wire) {
            "incoming" -> INCOMING
            "outgoing" -> OUTGOING
            "rejected" -> REJECTED
            else -> null
        }
    }
}

/**
 * What this account may do in a conversation, from its own side.
 *
 * An absent `access` is [OPEN]: conversations from before per-person permissions
 * carry none, and a field nobody sent is not a restriction.
 */
@Immutable
data class ConversationAccess(
    val request: RequestSide?,
    val canSend: Boolean,
    val canCall: Boolean,
    val peerCanCall: Boolean,
    /** This account lets them message freely: the 'Allow messages' switch. */
    val peerCanSend: Boolean = true,
    /** The latest request to be allowed to call, either way; null once calls are allowed. */
    val callRequest: CallRequest? = null,
    /**
     * This account blocked them. Never true on the other side: the person blocked
     * is not told, and their messages simply never arrive here.
     */
    val blocked: Boolean = false
) {
    companion object {
        val OPEN = ConversationAccess(
            request = null,
            canSend = true,
            canCall = true,
            peerCanCall = true
        )

        fun from(json: JSONObject?): ConversationAccess {
            if (json == null) return OPEN
            return ConversationAccess(
                request = RequestSide.from(json.string("request")),
                canSend = json.optBoolean("can_send", true),
                canCall = json.optBoolean("can_call", true),
                peerCanCall = json.optBoolean("peer_can_call", true),
                peerCanSend = json.optBoolean("peer_can_send", true),
                callRequest = json.optJSONObject("call_request")?.let(CallRequest::from),
                blocked = json.optBoolean("blocked", false)
            )
        }
    }
}

/**
 * Someone asking to be allowed to call. Unlike a message request, a "Not now" is
 * shown to the person who asked, and they may ask again.
 */
@Immutable
data class CallRequest(
    /** True when this account asked. */
    val outgoing: Boolean,
    /** False once answered "Not now". */
    val pending: Boolean,
    val at: Long
) {
    companion object {
        fun from(json: JSONObject): CallRequest = CallRequest(
            outgoing = json.string("side") == "outgoing",
            pending = json.string("status") != "rejected",
            at = json.optLong("at")
        )
    }
}

@Immutable
data class ChatConversation(
    val id: String,
    /** `private` or `group`. */
    val type: String,
    val peer: ChatPerson?,
    val lastMessage: LastMessage?,
    val lastMessageAt: Long,
    val unreadCount: Int,
    /**
     * How far the other person has got with **your** messages. These are what the
     * tick states are drawn from: sent, delivered (✓✓), read (blue ✓✓).
     */
    val peerDeliveredSeq: Int,
    val peerReadSeq: Int,
    val markedUnread: Boolean,
    val pinned: Boolean,
    val archived: Boolean,
    val muted: Boolean,
    /** When a timed mute ends; 0 when not muted, or muted for good. */
    val mutedUntil: Long,
    val createdAt: Long,
    /** Message request and call permissions, as this account sees them. */
    val access: ConversationAccess = ConversationAccess.OPEN,
    /**
     * Messages up to here were deleted for this account - by "delete for me" on any
     * of its phones, or the whole chat deleted for everyone. Copies kept on this
     * phone up to it are dropped.
     */
    val clearedSeq: Int = 0,
    /**
     * The row as the API sends it, kept so the stored copy and the received copy
     * are the same thing - read back by this same parser rather than a second one.
     */
    val raw: String = ""
) {
    /** A conversation reads as unread either by count or because it was marked so. */
    val showsUnread: Boolean get() = unreadCount > 0 || markedUnread

    companion object {
        fun from(json: JSONObject): ChatConversation = ChatConversation(
            id = json.string("id"),
            type = json.string("type"),
            peer = json.optJSONObject("peer")?.let(ChatPerson::from),
            lastMessage = json.optJSONObject("last_message")?.let(LastMessage::from),
            lastMessageAt = json.optLong("last_message_at"),
            unreadCount = json.optInt("unread_count"),
            peerDeliveredSeq = json.optInt("peer_delivered_seq"),
            peerReadSeq = json.optInt("peer_read_seq"),
            markedUnread = json.optBoolean("marked_unread"),
            pinned = json.optBoolean("pinned"),
            archived = json.optBoolean("archived"),
            muted = json.optBoolean("muted"),
            mutedUntil = json.optLong("muted_until"),
            createdAt = json.optLong("created_at"),
            access = ConversationAccess.from(json.optJSONObject("access")),
            clearedSeq = json.optInt("cleared_seq"),
            raw = json.toString()
        )
    }
}

/** One page of the chat list. [nextCursor] is null on the last page. */
@Immutable
data class ConversationPage(
    val items: List<ChatConversation>,
    val nextCursor: String?
) {
    companion object {
        fun from(json: JSONObject): ConversationPage = ConversationPage(
            items = json.optJSONArray("items").mapObjects(ChatConversation::from),
            nextCursor = json.string("next_cursor").takeIf {
                it.isNotBlank() && it != "null"
            }
        )
    }
}

/** `{"conversations": n, "messages": n}` from `/v1/conversations/unread-count`. */
@Immutable
data class UnreadCount(val conversations: Int, val messages: Int)


/** The start of the message being replied to. */
@Immutable
data class Quote(
    val id: String,
    val seq: Int,
    val senderUid: String,
    val type: String,
    val text: String,
    val deletedAt: Long
) {
    companion object {
        fun from(json: JSONObject): Quote = Quote(
            id = json.string("id"),
            seq = json.optInt("seq"),
            senderUid = json.string("sender_uid"),
            type = json.string("type"),
            text = json.string("text"),
            deletedAt = json.optLong("deleted_at")
        )
    }
}

/** At most one per member, so a member's second reaction replaces the first. */
@Immutable
data class Reaction(val uid: String, val emoji: String, val createdAt: Long) {
    companion object {
        fun from(json: JSONObject): Reaction = Reaction(
            uid = json.string("uid"),
            emoji = json.string("emoji"),
            createdAt = json.optLong("created_at")
        )
    }
}

@Immutable
data class MessageMedia(
    val id: String,
    /** `image`, `video`, `voice`, `audio` or `document`. */
    val kind: String,
    val mimeType: String,
    val size: Long,
    val fileName: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    /** BlurHash to show while the file loads. */
    val placeholder: String,
    /** Voice only: 0-100 per bar. */
    val waveform: List<Int>,
    val url: String,
    val thumbnailUrl: String
) {
    companion object {
        fun from(json: JSONObject): MessageMedia {
            val bars = json.optJSONArray("waveform")
            return MessageMedia(
                id = json.string("id"),
                kind = json.string("kind"),
                mimeType = json.string("mime_type"),
                size = json.optLong("size"),
                fileName = json.string("file_name"),
                width = json.optInt("width"),
                height = json.optInt("height"),
                durationMs = json.optLong("duration_ms"),
                placeholder = json.string("placeholder"),
                waveform = if (bars == null) emptyList()
                else (0 until bars.length()).map { bars.optInt(it) },
                url = json.string("url"),
                thumbnailUrl = json.string("thumbnail_url")
            )
        }
    }
}

/**
 * The call a `voice_call` or `video_call` message is about.
 *
 * Written by the server when the call **ended**, so every field here is final: this
 * is the record of a call, not a call in progress. One of these is the whole content
 * of its message - a call message carries no text, which is why a thread that did
 * not read this drew an empty bubble for every call ever placed.
 *
 * [missed] is wider than it sounds. The server sets it when the person called never
 * picked up, which covers no answer, a cancelled ring and a busy line alike;
 * [endReason] is what tells those apart for anyone who needs to.
 */
@Immutable
data class MessageCall(
    val id: String,
    val video: Boolean,
    val endReason: CallEnd?,
    val missed: Boolean,
    val answeredAt: Long,
    val endedAt: Long,
    /** Seconds talked, and zero when it was never answered. */
    val duration: Int
) {
    /**
     * The one line a bubble, a chat row or a notification shows for it.
     *
     * Said the same way in all four places on purpose: they are describing the same
     * event, and a call that reads "Missed voice call" in the shade and something
     * else in the thread is two facts where there is one.
     */
    val label: String
        get() {
            val kind = if (video) "video call" else "audio call"
            val titled = kind.replaceFirstChar { it.uppercase() }
            return when {
                missed -> "Missed $kind"
                duration > 0 -> titled + " \u00b7 " + spanOf(duration)
                else -> titled
            }
        }

    companion object {
        fun from(json: JSONObject): MessageCall = MessageCall(
            id = json.string("id"),
            video = json.string("type") == "video",
            endReason = CallEnd.of(json.string("end_reason").takeIf { it.isNotBlank() }),
            missed = json.optBoolean("missed"),
            answeredAt = json.optLong("answered_at"),
            endedAt = json.optLong("ended_at"),
            duration = json.optInt("duration")
        )
    }
}

/** How long it lasted: minutes and seconds, and hours when there were any. */
private fun spanOf(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs)
    else "%d:%02d".format(minutes, secs)
}

/**
 * A message as the API defines it.
 *
 * [clientId] is the id this app gave it, and the reason sending is safe to retry:
 * the server returns the already-stored message when it sees a `client_id` twice.
 * A locally-created message that has not been acknowledged yet has a blank [id].
 */
@Immutable
data class ChatMessage(
    val id: String,
    val conversationId: String,
    /** Position in the conversation: 1, 2, 3… 0 while still pending. */
    val seq: Int,
    val senderUid: String,
    val clientId: String,
    /**
     * text, image, video, voice, audio, document, location, contact, voice_call,
     * video_call.
     */
    val type: String,
    val text: String,
    val replyTo: Quote?,
    val forwarded: Boolean,
    val reactions: List<Reaction>,
    val media: MessageMedia?,
    /** Set on `voice_call` and `video_call`, and the only content those carry. */
    val call: MessageCall?,
    /**
     * Filled by the server *after* the message is sent, not by the sender.
     *
     * It fetches the page itself and tells everyone over the socket as
     * `message:updated`, which is why a link looks bare for a moment and then grows
     * a card. The compose box asks for its own through `GET /v1/link-preview`; this
     * is the one that belongs to the sent message.
     */
    val linkPreview: LinkPreview?,
    val editedAt: Long,
    val deletedAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
    /** Local only: set when this app created the message and is waiting on the server. */
    val pending: Boolean = false,
    /** Local only: the send failed and can be retried. */
    val failed: Boolean = false,
    /**
     * The JSON this was parsed from, kept so it can be stored and parsed again.
     *
     * The nested halves of a message - a quote, a media object, reactions, a link
     * preview - have no columns of their own in the local store, and giving them
     * some would mean a second serialiser drifting away from this parser. Keeping
     * what arrived means the stored message and the received message are the same
     * thing, read by the same code.
     *
     * Blank for a message this app made itself, which has nothing nested in it.
     */
    val raw: String = ""
) {
    val isDeleted: Boolean get() = deletedAt > 0
    val isEdited: Boolean get() = editedAt > 0

    companion object {
        fun from(json: JSONObject): ChatMessage = ChatMessage(
            id = json.string("id"),
            conversationId = json.string("conversation_id"),
            seq = json.optInt("seq"),
            senderUid = json.string("sender_uid"),
            clientId = json.string("client_id"),
            type = json.string("type"),
            text = json.string("text"),
            replyTo = json.optJSONObject("reply_to")?.let(Quote::from),
            forwarded = json.optBoolean("forwarded"),
            reactions = json.optJSONArray("reactions").mapObjects(Reaction::from),
            media = json.optJSONObject("media")?.let(MessageMedia::from),
            call = json.optJSONObject("call")?.let(MessageCall::from),
            linkPreview = json.optJSONObject("link_preview")?.let(LinkPreview::from),
            editedAt = json.optLong("edited_at"),
            deletedAt = json.optLong("deleted_at"),
            createdAt = json.optLong("created_at"),
            updatedAt = json.optLong("updated_at"),
            raw = json.toString()
        )

        /** The optimistic copy shown the instant Send is tapped. */
        fun pending(
            conversationId: String,
            clientId: String,
            senderUid: String,
            text: String
        ): ChatMessage = ChatMessage(
            id = "",
            conversationId = conversationId,
            seq = 0,
            senderUid = senderUid,
            clientId = clientId,
            type = "text",
            text = text,
            replyTo = null,
            forwarded = false,
            reactions = emptyList(),
            media = null,
            linkPreview = null,
            call = null,
            editedAt = 0,
            deletedAt = 0,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            pending = true
        )
    }
}

/** One page of a conversation. [nextSeq] feeds `before_seq` or `after_seq`. */
@Immutable
data class MessagePage(val items: List<ChatMessage>, val nextSeq: Int?) {
    companion object {
        fun from(json: JSONObject): MessagePage = MessagePage(
            items = json.optJSONArray("items").mapObjects(ChatMessage::from),
            nextSeq = json.optInt("next_seq").takeIf { json.has("next_seq") && it > 0 }
        )
    }
}

/**
 * The reply from `/messages/changes` - deliberately not a [MessagePage].
 *
 * Changes are cursor-paged rather than seq-paged, because an edit or a reaction
 * does not move a message's position. [syncedAt] is the point to resume from: save
 * it off the last page and send it back as `since`.
 */
@Immutable
data class MessageChanges(
    /** Changed messages, oldest change first. */
    val items: List<ChatMessage>,
    val nextCursor: String?,
    val syncedAt: Long
) {
    companion object {
        fun from(json: JSONObject): MessageChanges = MessageChanges(
            items = json.optJSONArray("items").mapObjects(ChatMessage::from),
            nextCursor = json.string("next_cursor")
                .takeIf { it.isNotBlank() && it != "null" },
            syncedAt = json.optLong("synced_at")
        )
    }
}

/** When one member received a message, and when they read it. */
@Immutable
data class MessageRecipient(val uid: String, val deliveredAt: Long, val readAt: Long) {
    companion object {
        fun from(json: JSONObject): MessageRecipient = MessageRecipient(
            uid = json.string("uid"),
            deliveredAt = json.optLong("delivered_at"),
            readAt = json.optLong("read_at")
        )
    }
}

/** `/messages/{id}/info`: the message, and where it has got to with each member. */
@Immutable
data class MessageInfo(val message: ChatMessage?, val recipients: List<MessageRecipient>) {
    companion object {
        fun from(json: JSONObject): MessageInfo = MessageInfo(
            message = json.optJSONObject("message")?.let(ChatMessage::from),
            recipients = json.optJSONArray("recipients").mapObjects(MessageRecipient::from)
        )
    }
}

/** A global search hit carries the conversation it was found in. */
@Immutable
data class MessageHit(val conversation: ChatConversation?, val message: ChatMessage?) {
    companion object {
        fun from(json: JSONObject): MessageHit = MessageHit(
            conversation = json.optJSONObject("conversation")?.let(ChatConversation::from),
            message = json.optJSONObject("message")?.let(ChatMessage::from)
        )
    }
}

@Immutable
data class MessageSearchResult(val items: List<MessageHit>, val nextCursor: String?) {
    companion object {
        fun from(json: JSONObject): MessageSearchResult = MessageSearchResult(
            items = json.optJSONArray("items").mapObjects(MessageHit::from),
            nextCursor = json.string("next_cursor")
                .takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

/** What `delete-for-me` reports back. */
@Immutable
data class DeletedForMe(val messageIds: List<String>) {
    companion object {
        fun from(json: JSONObject): DeletedForMe {
            val ids = json.optJSONArray("message_ids")
            return DeletedForMe(
                if (ids == null) emptyList()
                else (0 until ids.length()).mapNotNull { ids.string(it).takeIf(String::isNotBlank) }
            )
        }
    }
}

internal fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it)?.let(transform) }
}
