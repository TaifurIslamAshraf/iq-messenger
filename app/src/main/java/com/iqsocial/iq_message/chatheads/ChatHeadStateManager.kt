package com.iqsocial.iq_message.chatheads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One conversation floating as a head. */
data class ChatHead(
    val conversationId: String,
    val title: String,
    val avatarUrl: String? = null,
    val unread: Int = 0,
    val lastText: String? = null,
    /** When it last had news, so the newest can sit at the front. */
    val updatedAt: Long = System.currentTimeMillis(),
    /**
     * The person who wrote, for the online dot - carried with the head because the
     * chat list it could be looked up in is not loaded when a push brings a head
     * up with the app closed.
     */
    val peerUid: String? = null
)

/**
 * The single place that knows which heads are up.
 *
 * The service draws from [heads], the floating chat window reads [active], and the
 * message hooks write through the functions below. Nothing else keeps its own
 * copy, so the bubble, the window's bar and the service can never disagree about
 * what is on screen.
 *
 * Safe from any thread: every change goes through [MutableStateFlow.update].
 */
object ChatHeadStateManager {

    /** At most this many heads; the oldest goes when another arrives. */
    const val MAX_HEADS = 5

    private val _heads = MutableStateFlow<List<ChatHead>>(emptyList())

    /** Newest first. */
    val heads: StateFlow<List<ChatHead>> = _heads.asStateFlow()

    private val _active = MutableStateFlow<String?>(null)

    /** The conversation open in the floating window, or null while it is closed. */
    val active: StateFlow<String?> = _active.asStateFlow()

    /** One message just in, for the speech bubble beside the head. */
    data class Arrival(val conversationId: String, val text: String, val at: Long)

    private val _lastArrival = MutableStateFlow<Arrival?>(null)

    /**
     * The newest message that made a head, with what it said. A state rather than an
     * event, so the service, started by that very message, still sees it when it
     * comes up a moment later.
     */
    val lastArrival: StateFlow<Arrival?> = _lastArrival.asStateFlow()

    /** Whether any head is up. */
    val isEmpty: Boolean get() = _heads.value.isEmpty()

    /**
     * A message arrived for [conversationId]: bring its head to the front, adding it
     * if it was not up, and count it as unread unless that chat is open right now.
     */
    fun onMessage(
        conversationId: String,
        title: String,
        avatarUrl: String? = null,
        text: String? = null,
        peerUid: String? = null
    ) {
        val reading = _active.value == conversationId
        _heads.update { now ->
            val old = now.firstOrNull { it.conversationId == conversationId }
            val head = ChatHead(
                conversationId = conversationId,
                title = title.ifBlank { old?.title.orEmpty() },
                avatarUrl = avatarUrl ?: old?.avatarUrl,
                unread = if (reading) 0 else (old?.unread ?: 0) + 1,
                lastText = text ?: old?.lastText,
                peerUid = peerUid?.takeIf { it.isNotBlank() } ?: old?.peerUid
            )
            (listOf(head) + now.filter { it.conversationId != conversationId })
                .take(MAX_HEADS)
        }
        if (!reading && !text.isNullOrBlank()) {
            _lastArrival.value = Arrival(conversationId, text, System.currentTimeMillis())
        }
    }

    /**
     * A chat opened from the floating window's list: it gets a head too, as a tab
     * to come back to, without counting anything as unread. Left where it is if it
     * is already up.
     */
    fun ensure(conversationId: String, title: String, avatarUrl: String? = null) {
        _heads.update { now ->
            if (now.any { it.conversationId == conversationId }) return@update now
            (listOf(ChatHead(conversationId, title, avatarUrl)) + now).take(MAX_HEADS)
        }
    }

    /**
     * The head last looked at goes to the front, so the bubble left behind when
     * the floating window closes is the one it closed into.
     */
    fun bringToFront(conversationId: String) {
        _heads.update { now ->
            val head = now.firstOrNull { it.conversationId == conversationId } ?: return@update now
            listOf(head) + now.filter { it.conversationId != conversationId }
        }
    }

    /** The chat was read: its count goes, the head stays. */
    fun markRead(conversationId: String) {
        _heads.update { now ->
            now.map { if (it.conversationId == conversationId && it.unread != 0) it.copy(unread = 0) else it }
        }
    }

    /** The floating window opened [conversationId], or closed when null. */
    fun setActive(conversationId: String?) {
        _active.value = conversationId
        if (conversationId != null) markRead(conversationId)
    }

    /** One head dropped on the X, or its conversation went away. */
    fun remove(conversationId: String) {
        _heads.update { now -> now.filter { it.conversationId != conversationId } }
        if (_active.value == conversationId) _active.value = null
    }

    /** Every head gone: the switch turned off, or signing out. */
    fun clear() {
        _heads.value = emptyList()
        _active.value = null
    }
}
