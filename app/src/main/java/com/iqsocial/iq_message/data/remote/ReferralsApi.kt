package com.iqsocial.iq_message.data.remote

import androidx.compose.runtime.Immutable
import org.json.JSONObject

/**
 * The shares and length the server runs referrals with. Read, never assumed: they are
 * deployment settings, and each referral keeps the ones it started with.
 */
@Immutable
data class ReferralRules(
    val level1Percent: Double,
    val level2Percent: Double,
    /** 0 when a referral never ends. */
    val durationDays: Int
) {
    companion object {
        fun from(json: JSONObject): ReferralRules = ReferralRules(
            level1Percent = json.optDouble("level1_percent", 0.0),
            level2Percent = json.optDouble("level2_percent", 0.0),
            durationDays = json.optInt("duration_days")
        )
    }
}

/** One level: everyone ever on it, those still paying, and the stars it has paid. */
@Immutable
data class LevelTotals(val people: Int, val active: Int, val commission: Int) {
    companion object {
        fun from(json: JSONObject?): LevelTotals = LevelTotals(
            people = json?.optInt("people") ?: 0,
            active = json?.optInt("active") ?: 0,
            commission = json?.optInt("commission") ?: 0
        )
    }
}

/** Whose code this account used, and when. */
@Immutable
data class ReferredBy(val person: ChatPerson, val appliedAt: Long) {
    companion object {
        fun from(json: JSONObject): ReferredBy = ReferredBy(
            person = ChatPerson.from(json.optJSONObject("person") ?: JSONObject()),
            appliedAt = json.optLong("applied_at")
        )
    }
}

/** Everything `GET /v1/referrals` says: the head of the Refer & Earn screen. */
@Immutable
data class ReferralSummary(
    val refCode: String,
    /** Null until a code is used; then the box to enter one goes away. */
    val referredBy: ReferredBy?,
    val rules: ReferralRules,
    val level1: LevelTotals,
    val level2: LevelTotals,
    val totalCommission: Int
) {
    companion object {
        fun from(json: JSONObject): ReferralSummary = ReferralSummary(
            refCode = json.string("ref_code"),
            referredBy = json.optJSONObject("referred_by")?.let(ReferredBy::from),
            rules = ReferralRules.from(json.optJSONObject("rules") ?: JSONObject()),
            level1 = LevelTotals.from(json.optJSONObject("level1")),
            level2 = LevelTotals.from(json.optJSONObject("level2")),
            totalCommission = json.optInt("total_commission")
        )
    }
}

/**
 * Someone this account is paid on: level 1 used its code, level 2 used the code of
 * someone who did ([via]).
 */
@Immutable
data class ReferredPerson(
    val person: ChatPerson,
    val level: Int,
    val via: ChatPerson?,
    val percent: Double,
    val startedAt: Long,
    /** Server time it stops paying; 0 when it never does. */
    val expiresAt: Long,
    val active: Boolean,
    /** Stars they collected while it was paying. */
    val earned: Int,
    /** Stars it paid this account. */
    val commission: Int,
    /** Stars they still have to collect for the next commission star; null once it has ended. */
    val nextStarIn: Int?
) {
    /**
     * How far they are towards the next star, for its bar. One star takes
     * `100 / percent` of theirs, so at 5% the bar fills every 20.
     */
    val towardNextStar: Float
        get() {
            val left = nextStarIn ?: return 0f
            if (percent <= 0.0) return 0f
            val perStar = 100.0 / percent
            return (1.0 - left / perStar).toFloat().coerceIn(0f, 1f)
        }

    companion object {
        fun from(json: JSONObject): ReferredPerson = ReferredPerson(
            person = ChatPerson.from(json.optJSONObject("person") ?: JSONObject()),
            level = json.optInt("level", 1),
            via = json.optJSONObject("via")?.let(ChatPerson::from),
            percent = json.optDouble("percent", 0.0),
            startedAt = json.optLong("started_at"),
            expiresAt = json.optLong("expires_at"),
            active = json.string("status") != "expired",
            earned = json.optInt("earned"),
            commission = json.optInt("commission"),
            nextStarIn = if (json.isNull("next_star_in")) null else json.optInt("next_star_in")
        )
    }
}

@Immutable
data class ReferralPage(val items: List<ReferredPerson>, val nextCursor: String?) {
    companion object {
        fun from(json: JSONObject): ReferralPage = ReferralPage(
            items = json.optJSONArray("items").mapObjects(ReferredPerson::from),
            nextCursor = json.string("next_cursor").ifBlank { null }
        )
    }
}

/**
 * A referral code as it is being typed: the messenger's own codes are "IQ-" and then letters
 * and digits ("IQ-7KQ2M9XA"), so anything else - spaces, other symbols - is dropped and lower
 * case raised as it goes. The server takes it with or without "IQ-", and reads O as 0 and
 * I or L as 1 itself.
 */
fun typedReferralCode(raw: String): String =
    raw.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it == '-' }.take(MAX_REFERRAL_CODE)

/** The server's codes are 11 long with the prefix; a little room so a longer one later still fits. */
private const val MAX_REFERRAL_CODE = 20

/**
 * `/v1/referrals`.
 *
 * Someone who joins with this account's code pays it a share of the stars they
 * collect, and so does everyone they bring in, one level further. The commission
 * lands in the same stars balance as the Rewards screen.
 */
object ReferralsApi {

    suspend fun summary(token: String): ApiResult<ReferralSummary> =
        ApiClient.get("/v1/referrals", token, MessengerConfig.BASE_URL)
            .mapTo(ReferralSummary::from)

    /** One page of [level] (1 or 2), newest first. Pass the last page's cursor for the next. */
    suspend fun people(token: String, level: Int, cursor: String? = null): ApiResult<ReferralPage> {
        val after = cursor?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
        return ApiClient.get("/v1/referrals/people?level=$level$after", token, MessengerConfig.BASE_URL)
            .mapTo(ReferralPage::from)
    }

    /**
     * Uses someone's code, once per account. The refusals are the server's own
     * sentences - an unknown code, this account's own, a code already used - and
     * are shown as they come.
     */
    suspend fun apply(token: String, code: String): ApiResult<ReferredBy> =
        ApiClient.post(
            path = "/v1/referrals/apply",
            body = JSONObject().put("ref_code", code.trim()),
            token = token,
            baseUrl = MessengerConfig.BASE_URL
        ).mapTo(ReferredBy::from)
}
