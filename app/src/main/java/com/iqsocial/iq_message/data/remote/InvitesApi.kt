package com.iqsocial.iq_message.data.remote

import android.net.Uri
import org.json.JSONObject

/** A chat request someone sent from IQ Social, waiting in this account's Requests box. */
data class ChatInvite(
    val id: String,
    val from: ChatPerson,
    val createdAt: Long
) {
    companion object {
        fun from(json: JSONObject): ChatInvite = ChatInvite(
            id = json.string("id"),
            from = ChatPerson.from(json.optJSONObject("from") ?: JSONObject()),
            createdAt = json.optLong("created_at")
        )
    }
}

/** One page of the Requests box. [total] counts what waits, up to 99. */
data class InvitesPage(val items: List<ChatInvite>, val nextCursor: String?, val total: Int)

/**
 * Chat requests from IQ Social (`/v1/invites`).
 *
 * Someone chatting with this account in IQ Social asked to chat here. Accepting
 * opens messages both ways in the two people's conversation; calls keep their usual
 * rule. Declining is never shown to the sender. Sending a request is IQ Social's
 * side and not here.
 */
object InvitesApi {

    suspend fun list(token: String, cursor: String? = null, limit: Int = 20): ApiResult<InvitesPage> {
        val path = buildString {
            append("/v1/invites?limit=").append(limit.coerceIn(1, 50))
            cursor?.takeIf { it.isNotBlank() }?.let { append("&cursor=").append(Uri.encode(it)) }
        }
        return ApiClient.get(path, token, MessengerConfig.BASE_URL).mapTo { page ->
            InvitesPage(
                items = page.optJSONArray("items").mapObjects(ChatInvite::from),
                nextCursor = page.string("next_cursor").ifBlank { null },
                total = page.optInt("total")
            )
        }
    }

    /** The conversation, now open for messages both ways, with the accepted note in it. */
    suspend fun accept(token: String, id: String): ApiResult<ChatConversation> =
        ApiClient.post("/v1/invites/${Uri.encode(id)}/accept", JSONObject(), token, MessengerConfig.BASE_URL)
            .mapTo(ChatConversation::from)

    suspend fun decline(token: String, id: String): ApiResult<Unit> =
        ApiClient.post("/v1/invites/${Uri.encode(id)}/decline", JSONObject(), token, MessengerConfig.BASE_URL)
            .mapTo { }
}
