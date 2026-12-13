package com.iqsocial.iq_message.data.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ChatConversation
import com.iqsocial.iq_message.data.remote.ChatInvite
import com.iqsocial.iq_message.data.remote.InvitesApi

/**
 * The Requests box: chat requests sent from IQ Social, waiting for this account.
 *
 * Read from the server each time the chat list or the box comes up, and again when
 * the socket or a push says one arrived or was answered on another phone. Nothing
 * is stored on the phone: the box is short and the server is the one that knows.
 */
object Invites {

    var items by mutableStateOf<List<ChatInvite>>(emptyList())
        private set

    /** How many wait, up to 99. What the row on the chat list shows. */
    var total by mutableIntStateOf(0)
        private set

    var loaded by mutableStateOf(false)
        private set

    var loading by mutableStateOf(false)
        private set

    /** Bumped when the box is out of date; the screens showing it read it again. */
    var version by mutableIntStateOf(0)
        private set

    /** The request being accepted or declined, so its buttons wait. */
    var answering by mutableStateOf<String?>(null)
        private set

    private var nextCursor: String? = null

    val canLoadMore: Boolean get() = nextCursor != null && !loading

    suspend fun refresh(token: String?) {
        if (token.isNullOrBlank() || loading) return
        loading = true
        val result = InvitesApi.list(token)
        loading = false
        if (result !is ApiResult.Success) return
        items = result.data.items
        total = result.data.total
        nextCursor = result.data.nextCursor
        loaded = true
    }

    suspend fun loadMore(token: String?) {
        val cursor = nextCursor
        if (token.isNullOrBlank() || cursor == null || loading) return
        loading = true
        val result = InvitesApi.list(token, cursor)
        loading = false
        if (result !is ApiResult.Success) return
        val known = items.map { it.id }.toSet()
        items = items + result.data.items.filter { it.id !in known }
        nextCursor = result.data.nextCursor
    }

    /** Opens messages both ways. The conversation comes back to be opened. */
    suspend fun accept(token: String, invite: ChatInvite): ApiResult<ChatConversation> =
        answer(invite) { InvitesApi.accept(token, invite.id) }.also {
            if (it is ApiResult.Success) ChatRepository.invalidate()
        }

    /** The sender is never told. */
    suspend fun decline(token: String, invite: ChatInvite): ApiResult<Unit> =
        answer(invite) { InvitesApi.decline(token, invite.id) }

    /**
     * Runs one answer and takes the request out of the box once it lands - or once
     * the server says it no longer waits (404), which is the same thing from here.
     */
    private suspend fun <T> answer(invite: ChatInvite, call: suspend () -> ApiResult<T>): ApiResult<T> {
        answering = invite.id
        val result = call()
        answering = null
        val gone = result is ApiResult.Failure && result.code == 404
        if (result is ApiResult.Success || gone) drop(invite.id)
        return result
    }

    /** Answered on another phone (`invite:answered`). */
    fun answeredElsewhere(id: String) {
        drop(id)
    }

    /** One arrived (`invite:new`, or its push): the box is read again. */
    fun invalidate() {
        version += 1
    }

    private fun drop(id: String) {
        if (items.none { it.id == id }) {
            invalidate()
            return
        }
        items = items.filterNot { it.id == id }
        total = (total - 1).coerceAtLeast(0)
    }

    /** Signing out: none of it is ours any more. */
    fun clear() {
        items = emptyList()
        total = 0
        loaded = false
        loading = false
        answering = null
        nextCursor = null
    }
}
