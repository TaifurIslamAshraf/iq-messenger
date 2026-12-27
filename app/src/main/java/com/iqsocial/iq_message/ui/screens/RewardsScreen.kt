package com.iqsocial.iq_message.ui.screens

import com.iqsocial.iq_message.data.analytics.Telemetry
import com.iqsocial.iq_message.data.ads.RewardedAds
import com.iqsocial.iq_message.ui.theme.Paper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.AppliesFrom
import com.iqsocial.iq_message.data.remote.ChatPerson
import com.iqsocial.iq_message.data.remote.CollectResult
import com.iqsocial.iq_message.data.remote.RewardSlot
import com.iqsocial.iq_message.data.remote.RewardsApi
import com.iqsocial.iq_message.data.remote.RewardsToday
import com.iqsocial.iq_message.data.remote.SlotStatus
import com.iqsocial.iq_message.data.remote.SpecialChange
import com.iqsocial.iq_message.data.remote.SpecialSlot
import com.iqsocial.iq_message.data.remote.TransferOffer
import com.iqsocial.iq_message.data.remote.TransferTotals
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.SkeletonLine
import com.iqsocial.iq_message.ui.components.shimmer
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CanvasGrey
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonTint
import com.iqsocial.iq_message.ui.theme.Hairline
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkFaint
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.OnlineGreen
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Today's rewards: stars, who counts, and how far each has got.
 *
 * The idea the API encodes: a day gives a handful of **slots**, each one a person
 * you can earn stars by talking to, plus one **special** slot whose person you
 * choose. Talk fills a slot; a full slot shows **Collect**, and its stars go in only
 * when that is tapped; everything resets at `resets_at`, and stars not collected by
 * then are lost.
 *
 * Four calls back it: `GET /v1/rewards/today` for all of the above,
 * `POST /v1/rewards/collect` for the button, and `PUT`/`DELETE /v1/rewards/special`
 * to pick or clear the chosen person. Stars leave through one door:
 * `POST /v1/rewards/transfers`, which turns a fixed number of them into IQ Social
 * coins ([TransferSheet]).
 */
@Composable
fun RewardsScreen(
    onOpenChat: (String) -> Unit = {},
    /** Refer & Earn, where commission from referred people comes from. */
    onReferrals: () -> Unit = {},
    /** The history: stars in, or (when true) transfers out, with the transfer totals known here. */
    onHistory: (transfers: Boolean, totals: TransferTotals?) -> Unit = { _, _ -> }
) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    val scope = rememberCoroutineScope()

    // Shown at once from what was last fetched - coming back from a chat rebuilds
    // the home screen, and this tab used to start again from a spinner - then
    // asked again quietly, since stars and slots move all day.
    val cached = remember { RewardsCache.of(token) }
    var today by remember { mutableStateOf(cached) }
    var loading by remember { mutableStateOf(cached == null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    /** Whose slot is being collected right now, so its button can say so. */
    var collecting by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var converting by remember { mutableStateOf(false) }

    LaunchedEffect(token, attempt) {
        failure = null
        if (token.isNullOrBlank()) {
            loading = false
            return@LaunchedEffect
        }
        // The first ask behind a kept answer is silent; a pull, or a reload after
        // collecting, shows that it is working as before.
        val quiet = attempt == 0 && today != null
        if (!quiet) loading = true
        when (val r = RewardsApi.today(token)) {
            is ApiResult.Success -> {
                today = r.data
                RewardsCache.keep(token, r.data)
            }
            is ApiResult.Failure -> if (!quiet) failure = r.message
        }
        loading = false
    }

    /**
     * The call happening right now, counted here rather than waited for.
     *
     * The server adds a call to `talk_ms` only once it **ends**, and says so. While
     * one is running the figures would sit still for the length of the call - the
     * one time someone is most likely to be watching them - so the live call's
     * elapsed time is added on this side.
     *
     * Measured against `server_now`, never this phone's clock: `since` is the
     * server's time, and the two can be minutes apart. A timer that opens at "4:12"
     * because the handset runs fast is worse than no timer.
     */
    var liveMs by remember { mutableLongStateOf(0L) }
    val state = today
    LaunchedEffect(state?.live?.callId, state?.serverNow) {
        val live = state?.live
        if (live == null || live.since <= 0L) {
            liveMs = 0L
            return@LaunchedEffect
        }
        val drift = System.currentTimeMillis() - state.serverNow
        while (true) {
            liveMs = (System.currentTimeMillis() - drift - live.since).coerceAtLeast(0L)
            delay(1000)
        }
    }

    /**
     * How long the special pick still holds, counted down here. Against `server_now`
     * like the call timer, so a phone whose clock is off neither unlocks early - the
     * server would refuse - nor late.
     */
    var lockLeftMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state?.special?.lockedUntil, state?.serverNow) {
        val until = state?.special?.lockedUntil ?: 0L
        val serverNow = state?.serverNow ?: 0L
        if (until <= 0L || serverNow <= 0L) {
            lockLeftMs = 0L
            return@LaunchedEffect
        }
        val drift = System.currentTimeMillis() - serverNow
        while (true) {
            lockLeftMs = (until - (System.currentTimeMillis() - drift)).coerceAtLeast(0L)
            if (lockLeftMs == 0L) break
            delay(1000)
        }
    }

    fun reload() {
        attempt++
    }

    // An ad loaded while the screen is being read, so a Collect tap can show it at
    // once instead of after a few seconds of loading.
    LaunchedEffect(Unit) { RewardedAds.preload(context) }

    /**
     * How long until stars can be collected again, counted down on the buttons.
     *
     * Five minutes from the last ad shown - which is also the moment of the last
     * claim, since a claim needs a watched ad. Kept by [RewardedAds] on disk, so
     * leaving the screen or the app does not reset it. [waitKey] restarts the count
     * once a collect has been through an ad.
     */
    var waitMs by remember { mutableLongStateOf(RewardedAds.cooldownLeftMs(context)) }
    var waitKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(waitKey) {
        while (true) {
            waitMs = RewardedAds.cooldownLeftMs(context)
            if (waitMs == 0L) break
            delay(1000)
        }
    }

    /**
     * Puts one completed slot's stars into the balance - after a rewarded ad.
     *
     * The ad comes first and has to be watched to the end; only then is the server
     * asked to collect. Closed early, or with no ad to be had, nothing is collected
     * and the button stays, so it can be tried again. The slot keeps until the
     * day resets either way.
     */
    fun collect(uid: String) {
        val auth = token ?: return
        if (collecting != null) return
        collecting = uid
        note = null
        scope.launch {
            val me = SessionStore(context).load()?.uid.orEmpty()
            val outcome = RewardedAds.show(context, userId = me, customData = uid)
            Telemetry.event("reward_ad_" + outcome.name.lowercase())
            when (outcome) {
                RewardedAds.Outcome.EARNED -> {
                    note = when (val result = RewardsApi.collect(auth, uid)) {
                        is ApiResult.Failure -> result.message
                        is ApiResult.Success -> collectedNote(result.data)
                    }
                    reload()
                }
                RewardedAds.Outcome.DISMISSED ->
                    note = "Watch the ad to the end to collect your stars."
                RewardedAds.Outcome.UNAVAILABLE ->
                    note = "No ad is available right now. Check your connection and try again."
                RewardedAds.Outcome.FAILED_TO_SHOW ->
                    note = "The ad could not be shown. Please try again."
                RewardedAds.Outcome.COOLDOWN -> {
                    // Rounded up, so it never says "0 minutes" while still waiting.
                    val left = RewardedAds.cooldownLeftMs(context)
                    val minutes = ((left + 59_999L) / 60_000L).coerceAtLeast(1L)
                    note = "The next ad will be ready in about " +
                        (if (minutes == 1L) "1 minute" else "$minutes minutes") +
                        ". Collect your stars then."
                }
            }
            collecting = null
            // An ad was (or may have been) shown: the countdown starts from it.
            waitKey++
        }
    }

    /**
     * What the server made of a pick or a clear.
     *
     * `applies_from` is the part worth repeating back. The server takes the change
     * either way, but puts it off to tomorrow when today's special slot already has
     * talk against it - so a tap that looked like it did nothing actually did
     * something, just not yet, and saying so is the difference between the two.
     */
    fun applySpecial(result: ApiResult<SpecialChange>, picked: Boolean) {
        changing = false
        when (result) {
            is ApiResult.Success -> {
                note = if (result.data.appliesFrom == AppliesFrom.TOMORROW) {
                    if (picked) {
                        "Today's special slot is already under way, so this starts tomorrow."
                    } else {
                        "Today's special slot is already under way, so this clears tomorrow."
                    }
                } else {
                    null
                }
                reload()
            }
            is ApiResult.Failure -> {
                note = result.message
                // Refused because the pick still holds, perhaps from another phone:
                // fetching again brings its countdown.
                reload()
            }
        }
    }

    // The title bar stays put; only the list under it scrolls.
    Column(
        Modifier
            .fillMaxSize()
            .background(Paper)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = d.gutter, end = d.gutter, top = d.gapSm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Rewards",
                style = MaterialTheme.typography.headlineLarge,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            ReferPill(onClick = onReferrals)
        }
        PullToRefreshBox(
            isRefreshing = loading && today != null,
            onRefresh = { reload() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .background(Paper),
                contentPadding = PaddingValues(bottom = d.gapXl)
            ) {

                if (state != null) {
                    item { Summary(state, liveMs, onHistory = { onHistory(false, state.transfer?.totals) }) }

                    state.transfer?.let { offer ->
                        item {
                            TransferCard(
                                offer = offer,
                                balance = state.stars,
                                onOpen = { converting = true },
                                onHistory = { onHistory(true, offer.totals) }
                            )
                        }
                    }

                    item {
                        SpecialCard(
                            special = state.special,
                            liveMs = liveMs,
                            livePeer = state.live?.peerUid,
                            busy = changing,
                            lockLeftMs = lockLeftMs,
                            collecting = collecting != null &&
                                collecting == state.special.person?.uid,
                            waitMs = waitMs,
                            onCollect = { state.special.person?.uid?.let(::collect) },
                            onPick = { picking = true },
                            onClear = {
                                val auth = token ?: return@SpecialCard
                                changing = true
                                scope.launch {
                                    applySpecial(RewardsApi.clearSpecial(auth), picked = false)
                                }
                            }
                        )
                    }

                    item {
                        SectionLabel(
                            "Today's people",
                            "${state.slotsUsed} of ${state.slotsTotal} slots used"
                        )
                    }
                    // Only slots with somebody in them, and each person-and-kind
                    // once. The key is built from those two, and a lazy list given
                    // the same key twice does not skip the second: it throws.
                    val filled = state.slots
                        .filter { it.person?.uid?.isNotBlank() == true }
                        .distinctBy { it.person?.uid + it.kind.wire }
                    items(filled, key = { it.person?.uid.orEmpty() + it.kind.wire }) { slot ->
                        val uid = slot.person?.uid.orEmpty()
                        SlotRow(
                            slot = slot,
                            liveMs = liveMs,
                            livePeer = state.live?.peerUid,
                            collecting = collecting == uid,
                            waitMs = waitMs,
                            onCollect = { collect(uid) },
                            onClick = { onOpenChat(uid) }
                        )
                    }
                    // The rest fill by themselves with the next calls to someone new,
                    // so they are only places, with nothing to press.
                    items(state.normalFree, key = { "free-$it" }) { EmptySlot() }
                }

                note?.let { why ->
                    item { Note(why) { note = null } }
                }

                if (loading && today == null) {
                    item { RewardsSkeleton() }
                }

                failure?.let { why ->
                    item {
                        Centred {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    why,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = InkMuted,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(d.gapMd))
                                Text(
                                    "Try again",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Crimson,
                                    modifier = Modifier.clickable { reload() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        SpecialPicker(
            token = token,
            already = state?.special?.person?.uid,
            scanToPick = true,
            onPick = { uid ->
                picking = false
                val auth = token ?: return@SpecialPicker
                changing = true
                scope.launch { applySpecial(RewardsApi.setSpecial(auth, uid), picked = true) }
            },
            onDismiss = { picking = false }
        )
    }

    val offer = state?.transfer
    if (converting && state != null && offer != null) {
        TransferSheet(
            offer = offer,
            balance = state.stars,
            token = token,
            onTransferred = { reload() },
            onHistory = { totals ->
                converting = false
                onHistory(true, totals)
            },
            onDismiss = { asked ->
                converting = false
                // Closed while a transfer was on its way: whatever it did, show it.
                if (asked) reload()
            }
        )
    }
}

/* -- the pieces ----------------------------------------------------------- */

/** The way to Refer & Earn: stars from people this account brings in land in the same balance. */
@Composable
private fun ReferPill(onClick: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .clip(CircleShape)
            .background(CrimsonTint)
            .clickable(onClick = onClick)
            .padding(horizontal = d.gapMd, vertical = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(IqIcons.PersonAdd, null, Modifier.size(d.iconSm), tint = Crimson)
        Spacer(Modifier.width(d.gapXs))
        Text(
            "Refer & Earn",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = Crimson,
            maxLines = 1
        )
    }
}

/**
 * This page before it has arrived, in this page's own shape.
 *
 * A column of name-and-line rows would have been wrong here, and wrong in the way
 * a placeholder most hurts: the rewards page is not a list. It opens with two
 * figures side by side, then a card for the special person, then a heading, and
 * only then rows - and each of those rows carries a progress bar that the generic
 * row does not have. Standing in with the wrong shape means everything jumps into
 * a different place the moment the real page lands, which is the one thing a
 * placeholder exists to prevent.
 *
 * So it is built from the same pieces as the page itself, at the same sizes and
 * with the same padding: [Figure]'s two tiles, [SpecialCard]'s tinted block,
 * [SectionLabel]'s heading, and [SlotRow]'s person-and-bar.
 */
@Composable
private fun RewardsSkeleton() {
    val d = IqTheme.dimens
    Column(Modifier.fillMaxWidth()) {
        // The two figures, as wide and as tall as the real tiles.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = d.gutter, vertical = d.gapMd),
            horizontalArrangement = Arrangement.spacedBy(d.gapSm)
        ) {
            repeat(2) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(d.radiusMd))
                        .background(CanvasGrey)
                        .padding(d.gapMd),
                    verticalArrangement = Arrangement.spacedBy(d.gapSm)
                ) {
                    SkeletonLine(0.55f, d.scaled(22))
                    SkeletonLine(0.8f, d.scaled(11))
                }
            }
        }
        SkeletonLine(
            0.4f,
            d.scaled(11),
            Modifier.padding(horizontal = d.gutter)
        )

        // The special person's card, tinted as it will be.
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = d.gutter, vertical = d.gapSm)
                .clip(RoundedCornerShape(d.radiusMd))
                .background(CrimsonTint)
                .padding(d.gapMd),
            verticalArrangement = Arrangement.spacedBy(d.gapMd)
        ) {
            SkeletonLine(0.45f, d.scaled(13))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(d.avatarMd).shimmer(CircleShape))
                Spacer(Modifier.width(d.gapSm))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(d.gapSm)
                ) {
                    SkeletonLine(0.5f, d.scaled(13))
                    SkeletonLine(0.3f, d.scaled(11))
                }
            }
        }

        // "Today's people", and what it says on the right.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = d.gutter, vertical = d.gapMd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SkeletonLine(0.35f, d.scaled(13), Modifier.weight(1f))
            Spacer(Modifier.width(d.gapMd))
            Box(Modifier.size(d.scaled(74), d.scaled(11)).shimmer())
        }

        // The slots: a face, a name, what it is worth, and how far along it is.
        repeat(4) { index ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = d.gutter, vertical = d.gapSm),
                verticalArrangement = Arrangement.spacedBy(d.gapSm)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(d.avatarMd).shimmer(CircleShape))
                    Spacer(Modifier.width(d.gapSm))
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(d.gapSm)
                    ) {
                        SkeletonLine(SLOT_NAMES[index % SLOT_NAMES.size], d.scaled(13))
                        SkeletonLine(SLOT_SUBS[index % SLOT_SUBS.size], d.scaled(10))
                    }
                    Spacer(Modifier.width(d.gapSm))
                    Box(Modifier.size(d.scaled(26), d.scaled(12)).shimmer())
                }
                // The bar, at the height the real one is drawn.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(d.scaled(6))
                        .shimmer(CircleShape)
                )
            }
        }
    }
}

private val SLOT_NAMES = listOf(0.46f, 0.58f, 0.38f, 0.52f)
private val SLOT_SUBS = listOf(0.3f, 0.24f, 0.34f, 0.27f)

@Composable
private fun Summary(state: RewardsToday, liveMs: Long, onHistory: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapMd),
        horizontalArrangement = Arrangement.spacedBy(d.gapSm)
    ) {
        Figure(
            label = "Stars",
            value = grouped(state.stars),
            tint = Crimson,
            icon = true,
            link = "History",
            onLink = onHistory,
            modifier = Modifier.weight(1f)
        )
        Figure(
            label = "Talked today",
            // The live call is added here for the same reason it is added to a
            // slot: the server counts a call only once it has ended.
            value = spanOf(state.usedMs + liveMs),
            tint = Ink,
            modifier = Modifier.weight(1f)
        )
    }
    state.successRate?.let { rate ->
        Figure(
            label = if (rate.perCollect > 0.0) {
                "Success rate · +${percentOf(rate.perCollect)} each collect"
            } else {
                "Success rate"
            },
            value = percentOf(rate.percentage),
            tint = Ink,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = d.gutter, end = d.gutter, bottom = d.gapMd)
        )
    }
    if (state.resetsAt > 0L) {
        Text(
            "Resets at " + clockOf(state.resetsAt),
            style = MaterialTheme.typography.bodyMedium,
            color = InkFaint,
            modifier = Modifier.padding(horizontal = d.gutter)
        )
    }
}

@Composable
private fun Figure(
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier,
    /** A star before the figure, for the one that counts stars. */
    icon: Boolean = false,
    /** Words that make the whole tile a way somewhere, said in its label row. */
    link: String? = null,
    onLink: () -> Unit = {}
) {
    val d = IqTheme.dimens
    Column(
        modifier
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .clickable(enabled = link != null, onClick = onLink)
            .padding(d.gapMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon) {
                Icon(IqIcons.Star, null, Modifier.size(d.icon), tint = tint)
                Spacer(Modifier.width(d.gapXs))
            }
            Text(
                value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (link != null) {
                Text(link, style = MaterialTheme.typography.titleSmall, color = Crimson, maxLines = 1)
                Icon(IqIcons.ChevronRight, null, Modifier.size(d.iconXs), tint = Crimson)
            }
        }
    }
}

/**
 * Stars into IQ Social coins: what one transfer gives, how near the balance is, and
 * the way into [TransferSheet]. The button opens the sheet even while short, so the
 * deal can be read before it can be done; the sheet's own button says what is missing.
 */
@Composable
private fun TransferCard(offer: TransferOffer, balance: Int, onOpen: () -> Unit, onHistory: () -> Unit) {
    val d = IqTheme.dimens
    val fraction = if (offer.stars > 0) (balance.toFloat() / offer.stars).coerceIn(0f, 1f) else 0f
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(d.avatarSm)
                    .clip(CircleShape)
                    .background(CrimsonTint),
                contentAlignment = Alignment.Center
            ) { Icon(IqIcons.Coin, null, Modifier.size(d.iconSm), tint = Crimson) }
            Spacer(Modifier.width(d.gapSm))
            Column(Modifier.weight(1f)) {
                Text(
                    "Convert to IQ Social coins",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${grouped(offer.stars)} ★ → ${grouped(offer.coinsNet)} coins after " +
                        vatPercentText(offer.vatPercent) + " VAT",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    maxLines = 2
                )
            }
        }
        Spacer(Modifier.height(d.gapMd))
        Bar(fraction = fraction, done = offer.canTransfer)
        Spacer(Modifier.height(d.gapXs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${grouped(minOf(balance, offer.stars))} / ${grouped(offer.stars)} ★",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                modifier = Modifier.weight(1f)
            )
            if (offer.totals.count > 0) {
                Text(
                    "${grouped(offer.totals.coins)} coins received",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Crimson,
                    maxLines = 1,
                    modifier = Modifier.clickable(onClick = onHistory)
                )
            }
        }
        Spacer(Modifier.height(d.gapMd))
        RewardButton(
            label = if (offer.canTransfer) "Convert ${grouped(offer.stars)} ★" else "Need ${grouped(offer.starsNeeded)} more ★",
            filled = offer.canTransfer,
            enabled = true,
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth(),
            icon = if (offer.canTransfer) IqIcons.Coin else IqIcons.Lock
        )
    }
}

@Composable
private fun SectionLabel(title: String, trailing: String) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = d.gutter, end = d.gutter, top = d.gapLg, bottom = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            modifier = Modifier.weight(1f)
        )
        Text(trailing, style = MaterialTheme.typography.bodyMedium, color = InkMuted, maxLines = 1)
    }
}

/**
 * The special slot, and the only card with buttons.
 *
 * [SpecialSlot.canChangeToday] is said out loud rather than used to disable the
 * button. The pick still works when it is false - it lands tomorrow instead - and a
 * dead button with no explanation is worse than a live one that says what it will do.
 */
@Composable
private fun SpecialCard(
    special: SpecialSlot,
    liveMs: Long,
    livePeer: String?,
    busy: Boolean,
    /** How long the pick still holds; 0 once it can be changed. */
    lockLeftMs: Long,
    collecting: Boolean,
    /** Time left before stars can be collected again; 0 when they can be now. */
    waitMs: Long,
    onCollect: () -> Unit,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    val d = IqTheme.dimens
    val who = special.person
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CrimsonTint)
            .padding(d.gapMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IqIcons.Star, null, Modifier.size(d.iconSm), tint = Crimson)
            Spacer(Modifier.width(d.gapSm))
            Text(
                "Special person",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Crimson,
                modifier = Modifier.weight(1f)
            )
            if (special.stars > 0) {
                StarAmount(special.stars, if (special.collectedAt > 0L) OnlineGreen else Crimson)
            }
        }

        Spacer(Modifier.height(d.gapMd))

        if (who == null) {
            Text(
                "Pick someone to earn more for talking to them.",
                style = MaterialTheme.typography.bodyLarge,
                color = InkMuted
            )
        } else {
            PersonLine(
                person = who,
                slotStatus = special.status,
                talkMs = special.talkMs + if (livePeer == who.uid) liveMs else 0L,
                targetMs = special.targetMs,
                collected = special.collectedAt > 0L
            )
        }

        if (special.readyToCollect) {
            Spacer(Modifier.height(d.gapMd))
            if (waitMs > 0L && !collecting) {
                // The button waits, and says for how long.
                RewardButton(
                    label = "Collect again in " + waitClock(waitMs),
                    filled = true,
                    enabled = false,
                    onClick = {},
                    modifier = Modifier.fillMaxWidth(),
                    icon = IqIcons.Clock
                )
            } else {
                RewardButton(
                    label = if (collecting) "Collecting…" else "Collect ${special.stars} stars",
                    filled = true,
                    enabled = !collecting,
                    onClick = onCollect,
                    modifier = Modifier.fillMaxWidth(),
                    icon = IqIcons.Star
                )
            }
        }

        if (!special.canChangeToday) {
            Spacer(Modifier.height(d.gapSm))
            Text(
                "Today's slot is under way, so a change starts tomorrow.",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted
            )
        }

        Spacer(Modifier.height(d.gapMd))
        if (who != null && lockLeftMs > 0L) {
            // The server refuses a change or a clear until then, so the buttons go
            // and the time left takes their place.
            LockedFor(lockLeftMs)
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(d.gapSm)) {
            RewardButton(
                label = if (who == null) "Pick someone" else "Change",
                filled = true,
                enabled = !busy,
                onClick = onPick,
                modifier = Modifier.weight(1f)
            )
            if (who != null) {
                RewardButton(
                    label = "Clear",
                    filled = false,
                    enabled = !busy,
                    onClick = onClear,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** In place of "Change" and "Clear" while the pick holds: how long until they come back. */
@Composable
private fun LockedFor(leftMs: Long) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .height(d.buttonHeight)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(Paper)
            .padding(horizontal = d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(IqIcons.Clock, null, Modifier.size(d.iconSm), tint = Crimson)
        Spacer(Modifier.width(d.gapSm))
        Text(
            "Change or remove in",
            style = MaterialTheme.typography.bodyLarge,
            color = InkMuted,
            modifier = Modifier.weight(1f)
        )
        Text(
            lockLeft(leftMs),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Crimson,
            maxLines = 1
        )
    }
}

/** "1d 23h 59m" while a day or more is left, then "23h 59m 59s", then "59m 59s". */
internal fun lockLeft(ms: Long): String {
    val total = (ms + 999) / 1000
    val days = total / 86_400
    val hours = total % 86_400 / 3600
    val minutes = total % 3600 / 60
    val seconds = total % 60
    return when {
        days > 0 -> "${days}d ${hours}h ${minutes}m"
        hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
        else -> "${minutes}m ${seconds}s"
    }
}

@Composable
internal fun RewardButton(
    label: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val d = IqTheme.dimens
    val tint = if (!enabled) InkFaint else if (filled) Color.White else Crimson
    Row(
        modifier
            .height(d.buttonHeight)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(if (filled) Crimson else Paper)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = d.gapMd),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(d.iconSm), tint = tint)
            Spacer(Modifier.width(d.gapXs))
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1
        )
    }
}

/** A star and how many: what a slot pays, or paid. */
@Composable
private fun StarAmount(stars: Int, tint: Color) {
    val d = IqTheme.dimens
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(IqIcons.Star, null, Modifier.size(d.iconSm), tint = tint)
        Spacer(Modifier.width(d.gapXs))
        Text(
            "+$stars",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1
        )
    }
}

/** "87.42%": the success rate, always to two decimals, as IQ Social shows it. */
internal fun percentOf(points: Double): String = String.format(Locale.US, "%.2f%%", points)

/**
 * What a Collect that went through says: the stars, and what the success rate gained.
 * Nothing when it gained nothing (already at 100%, or gains turned off): the stars on
 * the card are said already.
 */
internal fun collectedNote(result: CollectResult): String? {
    val gained = result.rateGained ?: return null
    if (gained <= 0.0) return null
    val now = result.ratePercent?.let { ", now ${percentOf(it)}" }.orEmpty()
    return "+${grouped(result.stars)} ★ collected. Success rate +${percentOf(gained)}$now."
}

/** "4:59" - minutes and seconds, for the short wait between collects. */
private fun waitClock(ms: Long): String {
    val total = (ms + 999) / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

/**
 * The button on a full slot's row. Small, because it shares the row with a name.
 *
 * While collecting has to wait it is a timer instead: a clock and the time left,
 * not pressable.
 */
@Composable
private fun CollectButton(stars: Int, busy: Boolean, waitMs: Long, onClick: () -> Unit) {
    val d = IqTheme.dimens
    if (waitMs > 0L && !busy) {
        Row(
            Modifier
                .height(d.scaled(34))
                .clip(CircleShape)
                .background(Hairline)
                .padding(horizontal = d.gapMd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(IqIcons.Clock, null, Modifier.size(d.iconSm), tint = Crimson)
            Spacer(Modifier.width(d.gapXs))
            Text(
                waitClock(waitMs),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = Crimson,
                maxLines = 1
            )
        }
        return
    }
    Row(
        Modifier
            .height(d.scaled(34))
            .clip(CircleShape)
            .background(if (busy) Hairline else Crimson)
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(IqIcons.Star, null, Modifier.size(d.iconSm), tint = if (busy) InkFaint else Color.White)
        Spacer(Modifier.width(d.gapXs))
        Text(
            if (busy) "Collecting…" else "Collect $stars",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (busy) InkFaint else Color.White,
            maxLines = 1
        )
    }
}

@Composable
private fun SlotRow(
    slot: RewardSlot,
    liveMs: Long,
    livePeer: String?,
    collecting: Boolean,
    waitMs: Long,
    onCollect: () -> Unit,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    val who = slot.person ?: return
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = d.gutter, vertical = d.gapSm)
    ) {
        PersonLine(
            person = who,
            slotStatus = slot.status,
            talkMs = slot.talkMs + if (livePeer == who.uid) liveMs else 0L,
            targetMs = slot.targetMs,
            collected = slot.collectedAt > 0L
        ) {
            when {
                slot.readyToCollect -> CollectButton(slot.stars, collecting, waitMs, onCollect)
                slot.stars > 0 -> StarAmount(
                    slot.stars,
                    if (slot.collectedAt > 0L) OnlineGreen else InkFaint
                )
            }
        }
    }
}

/**
 * A normal slot nobody has yet: the next call with someone new takes it.
 *
 * Drawn at a real row's size so the list does not jump when one fills, and with
 * nothing to press - there is nothing to do but talk to somebody.
 */
@Composable
private fun EmptySlot() {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(d.avatarMd)
                .clip(CircleShape)
                .background(CanvasGrey)
        )
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Text(
                "Empty slot",
                style = MaterialTheme.typography.titleMedium,
                color = InkFaint,
                maxLines = 1
            )
            Spacer(Modifier.height(d.gapXs))
            Bar(fraction = 0f, done = false)
        }
    }
}

/**
 * One person, how far along they are, and whatever the row puts at its end.
 *
 * The bar is talk against target. A completed slot shows it full and says so rather
 * than showing a bar at 140%: the target is what pays, and talk beyond it is not
 * worth drawing as progress towards anything.
 */
@Composable
private fun PersonLine(
    person: ChatPerson,
    slotStatus: SlotStatus,
    talkMs: Long,
    targetMs: Long,
    collected: Boolean = false,
    trailing: @Composable () -> Unit = {}
) {
    val d = IqTheme.dimens
    val done = slotStatus == SlotStatus.COMPLETED
    val fraction = when {
        done -> 1f
        targetMs <= 0L -> 0f
        else -> (talkMs.toFloat() / targetMs.toFloat()).coerceIn(0f, 1f)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(
            person = Person(
                id = person.uid,
                name = person.fullname.ifBlank { "Unknown" },
                handle = "",
                photo = person.profilePicture
            ),
            size = d.avatarMd
        )
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Text(
                person.fullname.ifBlank { "Unknown" },
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(d.gapXs))
            Text(
                when {
                    done && collected -> "Collected"
                    done -> "Done"
                    targetMs > 0L -> spanOf(talkMs) + " of " + spanOf(targetMs)
                    else -> spanOf(talkMs)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (done) OnlineGreen else InkMuted,
                maxLines = 1
            )
            Spacer(Modifier.height(d.gapXs))
            Bar(fraction = fraction, done = done)
        }
        Spacer(Modifier.width(d.gapSm))
        trailing()
    }
}

@Composable
private fun Bar(fraction: Float, done: Boolean) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxWidth()
            .height(d.scaled(6))
            .clip(CircleShape)
            .background(Hairline)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(d.scaled(6))
                .clip(CircleShape)
                .background(if (done) OnlineGreen else Crimson)
        )
    }
}

@Composable
private fun Note(text: String, onDismiss: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CrimsonTint)
            .clickable(onClick = onDismiss)
            .padding(d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Crimson)
    }
}

@Composable
private fun Centred(content: @Composable () -> Unit) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxWidth()
            .padding(d.gapXxl),
        contentAlignment = Alignment.Center
    ) { content() }
}

/* -- formatting ----------------------------------------------------------- */

/** Talk time, as a person reads it: minutes until there are hours. */
private fun spanOf(millis: Long): String {
    val total = (millis / 1000L).coerceAtLeast(0L)
    val hours = total / 3600L
    val minutes = (total % 3600L) / 60L
    val seconds = total % 60L
    return when {
        hours > 0L -> "${hours}h ${minutes}m"
        minutes > 0L -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}

private fun clockOf(millis: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))

/**
 * The last rewards answer, for the account that asked. In memory only.
 *
 * Given back with its `server_now` moved on by however long it was kept: the
 * timers on the screen count from that figure, and the old one would have them
 * restart from where they stood when it was fetched.
 */
internal object RewardsCache {

    private var token: String? = null
    private var today: RewardsToday? = null
    private var at = 0L

    fun of(token: String?): RewardsToday? {
        val kept = today ?: return null
        if (token == null || token != this.token) return null
        val age = android.os.SystemClock.elapsedRealtime() - at
        return if (kept.serverNow > 0L) kept.copy(serverNow = kept.serverNow + age) else kept
    }

    fun keep(token: String, today: RewardsToday) {
        this.token = token
        this.today = today
        at = android.os.SystemClock.elapsedRealtime()
    }

    fun clear() {
        token = null
        today = null
    }
}
