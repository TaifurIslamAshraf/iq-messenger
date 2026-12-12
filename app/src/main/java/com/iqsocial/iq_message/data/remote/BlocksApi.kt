package com.iqsocial.iq_message.data.remote

import android.net.Uri
import org.json.JSONObject

/**
 * Blocking people in IQ Message.
 *
 * The list is the messenger's own: blocking here does not block anyone in IQ
 * Social. The person blocked is never told - what they send looks sent and never
 * arrives, neither of you can call the other, and they stop seeing when this
 * account is online.
 */
object BlocksApi {

    /** Everyone this account blocked, most recent first. */
    suspend fun list(token: String): ApiResult<List<ChatPerson>> =
        ApiClient.get("/v1/blocks", token, MessengerConfig.BASE_URL)
            .mapTo { json -> json.optJSONArray("items").mapObjects(ChatPerson::from) }

    /**
     * Blocks [uid]. The answer is the private conversation with them - opened if
     * there was none - with [ConversationAccess.blocked] set.
     */
    suspend fun block(token: String, uid: String): ApiResult<ChatConversation> =
        ApiClient.put("/v1/blocks/${Uri.encode(uid)}", JSONObject(), token, MessengerConfig.BASE_URL)
            .mapTo(ChatConversation::from)

    /** Unblocks [uid]. What they sent while blocked stays away. */
    suspend fun unblock(token: String, uid: String): ApiResult<ChatConversation> =
        ApiClient.delete("/v1/blocks/${Uri.encode(uid)}", token, MessengerConfig.BASE_URL)
            .mapTo(ChatConversation::from)
}
