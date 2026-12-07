package com.iqsocial.iq_message.data.remote

import androidx.compose.runtime.Immutable
import org.json.JSONObject

/**
 * Why something is being reported: the server's twelve reasons, in the order the
 * sheet shows them.
 *
 * The two child-safety reasons come first and are kept apart from the rest, because
 * they are the ones that must never be hard to find. The server puts them at the top
 * of the review queue and hides a reported message from the reporter at once.
 */
enum class ReportReason(val wire: String, val label: String, val childSafety: Boolean = false) {
    CSAE_CONTENT("csae_content", "Sexual content involving a child", childSafety = true),
    CSAE_GROOMING("csae_grooming", "Grooming, sextortion or sexual contact with a child", childSafety = true),
    NUDITY("nudity", "Nudity or sexual content"),
    HARASSMENT("harassment", "Harassment or bullying"),
    HATE("hate", "Hate speech"),
    VIOLENCE("violence", "Violence or threats"),
    SELF_HARM("self_harm", "Suicide or self-harm"),
    SCAM("scam", "Scam or fraud"),
    SPAM("spam", "Spam"),
    IMPERSONATION("impersonation", "Pretending to be someone else"),
    ILLEGAL_GOODS("illegal_goods", "Drugs, weapons or other illegal goods"),
    OTHER("other", "Something else");

    companion object {
        fun from(wire: String): ReportReason? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * What the server answers a report with.
 *
 * [hiddenMessageId] and [conversation] are only set for a child-safety report about
 * a message: the server has hidden that message from this account, as delete for me
 * does, and the thread and the chat list should follow.
 */
@Immutable
data class ReportReceipt(
    val id: String,
    val reason: ReportReason?,
    val childSafety: Boolean,
    /** This account had already reported it; nothing new was filed. */
    val alreadyReported: Boolean,
    val hiddenMessageId: String?,
    val conversation: ChatConversation?
) {
    companion object {
        fun from(json: JSONObject): ReportReceipt = ReportReceipt(
            id = json.string("id"),
            reason = ReportReason.from(json.string("reason")),
            childSafety = json.optBoolean("child_safety"),
            alreadyReported = json.optBoolean("already_reported"),
            hiddenMessageId = json.string("hidden_message_id").ifBlank { null },
            conversation = json.optJSONObject("conversation")?.let(ChatConversation::from)
        )
    }
}

/**
 * `POST /v1/reports`: reporting a message, or a person, to IQ Message.
 *
 * Asked for by Google Play's child safety and user-generated content rules: a
 * report is made from inside the app, about the message or the person, without
 * leaving it. The server keeps a copy of the evidence (the message and the ten
 * before it, or the last twenty of the chat) and never tells the reported person.
 *
 * Reporting the same message twice is not an error: the server answers with the
 * first report and moves it up if the new reason is more urgent.
 */
object ReportsApi {

    /** Longest note the server accepts. */
    const val NOTE_LIMIT = 1000

    suspend fun reportMessage(
        token: String,
        messageId: String,
        reason: ReportReason,
        note: String
    ): ApiResult<ReportReceipt> = send(
        token,
        JSONObject().put("type", "message").put("message_id", messageId),
        reason,
        note
    )

    suspend fun reportPerson(
        token: String,
        uid: String,
        reason: ReportReason,
        note: String
    ): ApiResult<ReportReceipt> = send(
        token,
        JSONObject().put("type", "person").put("uid", uid),
        reason,
        note
    )

    private suspend fun send(
        token: String,
        body: JSONObject,
        reason: ReportReason,
        note: String
    ): ApiResult<ReportReceipt> =
        ApiClient.post(
            "/v1/reports",
            body.put("reason", reason.wire).put("note", note.trim().take(NOTE_LIMIT)),
            token,
            MessengerConfig.BASE_URL
        ).mapTo(ReportReceipt::from)
}
