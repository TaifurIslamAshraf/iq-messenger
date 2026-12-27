package com.iqsocial.iq_message.data.remote

import androidx.compose.runtime.Immutable
import org.json.JSONObject

/**
 * How far a slot has got.
 *
 * `in_progress` covers two things the server treats alike: talk that has been
 * counted, and a call with that person happening right now. Worth knowing when
 * reading a slot that shows no talk yet still says it is under way.
 */
enum class SlotStatus(val wire: String) {
    NOT_STARTED("not_started"),
    IN_PROGRESS("in_progress"),
    COMPLETED("completed");

    companion object {
        fun from(value: String?): SlotStatus =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: NOT_STARTED
    }
}

/** A normal slot, or the one special slot, which pays differently. */
enum class SlotKind(val wire: String) {
    NORMAL("normal"),
    SPECIAL("special");

    companion object {
        fun from(value: String?): SlotKind =
            if (value.equals(SPECIAL.wire, ignoreCase = true)) SPECIAL else NORMAL
    }
}

/** When a change to the special person starts counting. */
enum class AppliesFrom(val wire: String) {
    TODAY("today"),
    TOMORROW("tomorrow");

    companion object {
        fun from(value: String?): AppliesFrom =
            if (value.equals(TOMORROW.wire, ignoreCase = true)) TOMORROW else TODAY
    }
}

/**
 * One person's slot for today.
 *
 * [talkMs] counts only calls that have **ended**; a call in progress is in
 * [RewardsToday.live] instead, and it is the app's job to add the two together while
 * it is running. The server says as much, and it is why a slot can read
 * `in_progress` with `talk_ms` of zero.
 *
 * A completed slot pays nothing until it is collected: [readyToCollect] is when the
 * Collect button shows. What is not collected by the reset is lost.
 */
@Immutable
data class RewardSlot(
    val kind: SlotKind,
    /** Left out of push payloads to keep them under FCM's size limit, so nullable. */
    val person: ChatPerson?,
    val status: SlotStatus,
    val talkMs: Long,
    val targetMs: Long,
    /** What it pays once completed and collected. The API still calls these `points`. */
    val stars: Int,
    val completedAt: Long,
    /** Server time it was collected; 0 until then. */
    val collectedAt: Long = 0L
) {
    val readyToCollect: Boolean get() = status == SlotStatus.COMPLETED && collectedAt == 0L

    companion object {
        fun from(json: JSONObject): RewardSlot = RewardSlot(
            kind = SlotKind.from(json.string("kind")),
            person = json.optJSONObject("person")?.let(ChatPerson::from),
            status = SlotStatus.from(json.string("status")),
            talkMs = json.optLong("talk_ms"),
            targetMs = json.optLong("target_ms"),
            stars = json.optInt("points"),
            completedAt = json.optLong("completed_at"),
            collectedAt = json.optLong("collected_at")
        )
    }
}

/**
 * The special slot, which is a normal slot plus the right to choose who is in it.
 *
 * [canChangeToday] is the one field with teeth: once today's special slot has talk
 * against it the choice is locked, and a new pick lands tomorrow instead. The server
 * enforces that either way - this is so the screen can say so before the tap rather
 * than after.
 *
 * [lockedUntil] has more: a pick holds for two days, and until then the server
 * refuses both a change and a clear.
 */
@Immutable
data class SpecialSlot(
    /** Null until somebody is picked. */
    val person: ChatPerson?,
    val status: SlotStatus,
    val talkMs: Long,
    val targetMs: Long,
    val stars: Int,
    val completedAt: Long,
    val canChangeToday: Boolean,
    /** Server time until which the pick can be neither changed nor cleared; 0 when it can. */
    val lockedUntil: Long = 0L,
    /** Server time its stars were collected; 0 until then. */
    val collectedAt: Long = 0L
) {
    val readyToCollect: Boolean
        get() = person != null && status == SlotStatus.COMPLETED && collectedAt == 0L

    companion object {
        fun from(json: JSONObject): SpecialSlot = SpecialSlot(
            person = json.optJSONObject("person")?.let(ChatPerson::from),
            status = SlotStatus.from(json.string("status")),
            talkMs = json.optLong("talk_ms"),
            targetMs = json.optLong("target_ms"),
            stars = json.optInt("points"),
            completedAt = json.optLong("completed_at"),
            canChangeToday = json.optBoolean("can_change_today", true),
            lockedUntil = json.optLong("locked_until"),
            collectedAt = json.optLong("collected_at")
        )
    }
}

/**
 * The one-to-one call happening right now, for the screen to tick.
 *
 * [since] is server time, not this phone's, and [RewardsToday.serverNow] is what it
 * should be measured against - the two clocks can differ by minutes, and a timer
 * that starts at "4 minutes ago" because the phone is fast is worse than none.
 */
@Immutable
data class LiveTalk(
    val callId: String,
    val peerUid: String,
    val since: Long
) {
    companion object {
        fun from(json: JSONObject): LiveTalk = LiveTalk(
            callId = json.string("call_id"),
            peerUid = json.string("peer_uid"),
            since = json.optLong("since")
        )
    }
}

/**
 * The one transfer on offer: exactly [stars] become [coinsNet] coins in the user's
 * IQ Social wallet, after [vatCoins] of VAT. Never more or less than [stars] - the
 * server takes no amount - so every figure here is for showing, not choosing.
 */
@Immutable
data class TransferOffer(
    val stars: Int,
    val coinsGross: Int,
    val vatPercent: Double,
    val vatCoins: Int,
    val coinsNet: Int,
    /** "1,000 ★ = 500 coins". */
    val rateStars: Int,
    val rateCoins: Int,
    val canTransfer: Boolean,
    val starsNeeded: Int,
    /** Transfers made ever, the stars they took and the coins they paid (after VAT). */
    val totals: TransferTotals
) {
    companion object {
        fun from(json: JSONObject): TransferOffer {
            val rate = json.optJSONObject("rate") ?: JSONObject()
            return TransferOffer(
                stars = json.optInt("stars"),
                coinsGross = json.optInt("coins_gross"),
                vatPercent = json.optDouble("vat_percent", 0.0),
                vatCoins = json.optInt("vat_coins"),
                coinsNet = json.optInt("coins_net"),
                rateStars = rate.optInt("stars"),
                rateCoins = rate.optInt("coins"),
                canTransfer = json.optBoolean("can_transfer"),
                starsNeeded = json.optInt("stars_needed"),
                totals = TransferTotals.from(json.optJSONObject("totals") ?: JSONObject())
            )
        }
    }
}

@Immutable
data class TransferTotals(val count: Int, val stars: Int, val coins: Int) {
    companion object {
        fun from(json: JSONObject): TransferTotals =
            TransferTotals(json.optInt("count"), json.optInt("stars"), json.optInt("coins"))
    }
}

/**
 * The person's success rate: the IQ Social one, the same number the IQ Social app shows and
 * its coin redeem checks, not one of the messenger's own. Each Collect adds [perCollect]
 * to it, up to 100; [perCollect] is 0 while that is turned off.
 */
@Immutable
data class SuccessRate(
    /** 0 to 100, to two decimals. */
    val percentage: Double,
    val perCollect: Double
) {
    companion object {
        fun from(json: JSONObject): SuccessRate = SuccessRate(
            percentage = json.optDouble("percentage", 0.0),
            perCollect = json.optDouble("per_collect", 0.0)
        )
    }
}

/**
 * What a Collect did: the stars it added and, while collecting adds any, what the success
 * rate gained. [rateGained] is less than the usual gain on the way to 100%, and 0 there.
 */
@Immutable
data class CollectResult(
    val stars: Int,
    /** Null while collecting adds no success rate. */
    val rateGained: Double?,
    /** The success rate after it; null with [rateGained]. */
    val ratePercent: Double?
) {
    companion object {
        fun from(json: JSONObject): CollectResult {
            val rate = json.optJSONObject("success_rate")
            return CollectResult(
                stars = json.optInt("points"),
                rateGained = rate?.optDouble("gained", 0.0),
                ratePercent = rate?.optDouble("percentage", 0.0)
            )
        }
    }
}

/** Everything `/v1/rewards/today` has to say. */
@Immutable
data class RewardsToday(
    val day: String,
    val serverNow: Long,
    val dayStartsAt: Long,
    val resetsAt: Long,
    /** Stars collected so far: the API's `points.balance`. */
    val stars: Int,
    val usedMs: Long,
    val live: LiveTalk?,
    val slotsUsed: Int,
    val slotsTotal: Int,
    /** Normal slots nobody has yet: the next calls with someone new fill them. */
    val normalFree: Int,
    val slots: List<RewardSlot>,
    val special: SpecialSlot,
    /** Null from a server that has no transfers yet: the screen then leaves them out. */
    val transfer: TransferOffer? = null,
    /** Null from a server older than the success rate: the screen then leaves it out. */
    val successRate: SuccessRate? = null
) {
    companion object {
        fun from(json: JSONObject): RewardsToday {
            val slots = json.optJSONObject("slots") ?: JSONObject()
            return RewardsToday(
                day = json.string("day"),
                serverNow = json.optLong("server_now"),
                dayStartsAt = json.optLong("day_starts_at"),
                resetsAt = json.optLong("resets_at"),
                stars = json.optJSONObject("points")?.optInt("balance") ?: 0,
                usedMs = json.optJSONObject("talk")?.optLong("used_ms") ?: 0L,
                live = json.optJSONObject("live")?.let(LiveTalk::from),
                slotsUsed = slots.optInt("used"),
                slotsTotal = slots.optInt("total"),
                normalFree = slots.optInt("normal_free"),
                slots = slots.optJSONArray("items").mapObjects(RewardSlot::from),
                special = SpecialSlot.from(json.optJSONObject("special") ?: JSONObject()),
                transfer = json.optJSONObject("transfer")?.let(TransferOffer::from),
                successRate = json.optJSONObject("success_rate")?.let(SuccessRate::from)
            )
        }
    }
}

/** What picking or clearing the special person answers with. */
@Immutable
data class SpecialChange(
    val appliesFrom: AppliesFrom,
    /** Who it now is, or null after clearing. */
    val person: ChatPerson?
) {
    companion object {
        fun from(json: JSONObject): SpecialChange = SpecialChange(
            appliesFrom = AppliesFrom.from(json.string("applies_from")),
            person = json.optJSONObject("person")?.let(ChatPerson::from)
        )
    }
}

/** Where a row of stars came from. */
enum class EarningKind(val wire: String) {
    SLOT("slot"),
    SPECIAL("special"),
    REFERRAL("referral");

    companion object {
        fun from(value: String?): EarningKind =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: SLOT
    }
}

/** Stars that came in: a collected slot, or commission from someone referred. */
@Immutable
data class Earning(
    val id: String,
    val kind: EarningKind,
    val stars: Int,
    /** Who the slot was for, or who paid the commission; null once that account is gone. */
    val person: ChatPerson?,
    /** Referral only: 1 or 2. */
    val level: Int?,
    /** Slots only: the reward day, `YYYY-MM-DD`. */
    val day: String?,
    val at: Long
) {
    companion object {
        fun from(json: JSONObject): Earning = Earning(
            id = json.string("id"),
            kind = EarningKind.from(json.string("kind")),
            stars = json.optInt("stars"),
            person = json.optJSONObject("person")?.let(ChatPerson::from),
            level = if (json.isNull("level")) null else json.optInt("level"),
            day = json.string("day").ifBlank { null },
            at = json.optLong("at")
        )
    }
}

@Immutable
data class EarningPage(val items: List<Earning>, val nextCursor: String?) {
    companion object {
        fun from(json: JSONObject): EarningPage = EarningPage(
            items = json.optJSONArray("items").mapObjects(Earning::from),
            nextCursor = json.string("next_cursor").ifBlank { null }
        )
    }
}

/** A transfer as the server last saw it; anything not finished yet is [PROCESSING]. */
enum class TransferStatus(val wire: String) {
    COMPLETED("completed"),
    PROCESSING("processing"),
    /** The stars left but the server could not confirm the coins arrived: support settles it. */
    REVIEW("review");

    companion object {
        fun from(value: String?): TransferStatus =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: PROCESSING
    }
}

/** One transfer into IQ Social. [id] is the id IQ Social's Coin Transactions show for it too. */
@Immutable
data class StarTransfer(
    val id: String,
    val status: TransferStatus,
    val stars: Int,
    val coinsGross: Int,
    val vatPercent: Double,
    val vatCoins: Int,
    val coinsNet: Int,
    val createdAt: Long,
    /** 0 until it is complete. */
    val completedAt: Long
) {
    companion object {
        fun from(json: JSONObject): StarTransfer = StarTransfer(
            id = json.string("id"),
            status = TransferStatus.from(json.string("status")),
            stars = json.optInt("stars"),
            coinsGross = json.optInt("coins_gross"),
            vatPercent = json.optDouble("vat_percent", 0.0),
            vatCoins = json.optInt("vat_coins"),
            coinsNet = json.optInt("coins_net"),
            createdAt = json.optLong("created_at"),
            completedAt = json.optLong("completed_at")
        )
    }
}

@Immutable
data class TransferPage(val items: List<StarTransfer>, val nextCursor: String?) {
    companion object {
        fun from(json: JSONObject): TransferPage = TransferPage(
            items = json.optJSONArray("items").mapObjects(StarTransfer::from),
            nextCursor = json.string("next_cursor").ifBlank { null }
        )
    }
}

/**
 * `/v1/rewards`.
 *
 * One idea: talking to people fills slots, and a full slot pays stars once they are
 * collected. Everything is per-day and resets at `resets_at`.
 */
object RewardsApi {

    suspend fun today(token: String): ApiResult<RewardsToday> =
        ApiClient.get("/v1/rewards/today", token, MessengerConfig.BASE_URL)
            .mapTo(RewardsToday::from)

    /**
     * Adds today's completed slot with [uid] - a normal one or the special one - to
     * the balance and its gain to the success rate, and answers with both. 409 when it
     * is not complete yet or was already collected; 404 once the day has reset.
     */
    suspend fun collect(token: String, uid: String): ApiResult<CollectResult> =
        ApiClient.post(
            path = "/v1/rewards/collect",
            body = JSONObject().put("uid", uid),
            token = token,
            baseUrl = MessengerConfig.BASE_URL
        ).mapTo(CollectResult::from)

    /**
     * Picks the special person.
     *
     * **404 is an answer, not a fault.** The server returns it for an account that is
     * gone, banned, or that blocks you - all three being things the person choosing
     * is not entitled to be told apart, so the screen says the pick did not go
     * through and leaves it there.
     */
    suspend fun setSpecial(token: String, uid: String): ApiResult<SpecialChange> =
        ApiClient.put(
            path = "/v1/rewards/special",
            body = JSONObject().put("uid", uid),
            token = token,
            baseUrl = MessengerConfig.BASE_URL
        ).mapTo(SpecialChange::from)

    suspend fun clearSpecial(token: String): ApiResult<SpecialChange> =
        ApiClient.delete("/v1/rewards/special", token, MessengerConfig.BASE_URL)
            .mapTo(SpecialChange::from)

    /** Stars that came in, newest first. Pass the last page's cursor for the next. */
    suspend fun earnings(token: String, cursor: String? = null): ApiResult<EarningPage> =
        ApiClient.get("/v1/rewards/earnings" + cursorQuery(cursor), token, MessengerConfig.BASE_URL)
            .mapTo(EarningPage::from)

    /** Transfers into IQ Social, newest first. */
    suspend fun transfers(token: String, cursor: String? = null): ApiResult<TransferPage> =
        ApiClient.get("/v1/rewards/transfers" + cursorQuery(cursor), token, MessengerConfig.BASE_URL)
            .mapTo(TransferPage::from)

    /**
     * Moves the offer's stars into IQ Social coins, at once.
     *
     * [requestKey] is made once per tap and sent again, unchanged, when that tap is
     * retried after a timeout or a 5xx: the server answers a key it has seen with the
     * transfer it already made, so a retry can never move the stars twice. A 409 -
     * not enough stars - moved nothing, and the key is spent: the next tap needs a
     * new one.
     */
    suspend fun transfer(token: String, requestKey: String): ApiResult<StarTransfer> =
        ApiClient.post(
            path = "/v1/rewards/transfers",
            body = JSONObject().put("request_key", requestKey),
            token = token,
            baseUrl = MessengerConfig.BASE_URL
        ).mapTo(StarTransfer::from)

    /** A fresh [transfer] key. */
    fun newRequestKey(): String = java.util.UUID.randomUUID().toString()

    private fun cursorQuery(cursor: String?): String =
        cursor?.let { "?cursor=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
}
