package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.Earning
import com.iqsocial.iq_message.data.remote.EarningKind
import com.iqsocial.iq_message.data.remote.RewardsApi
import com.iqsocial.iq_message.data.remote.StarTransfer
import com.iqsocial.iq_message.data.remote.TransferStatus
import com.iqsocial.iq_message.data.remote.TransferTotals
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.CircleIconButton
import com.iqsocial.iq_message.ui.components.HairlineDivider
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
import com.iqsocial.iq_message.ui.theme.Paper
import com.iqsocial.iq_message.ui.theme.Sunset
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Where the stars came from, and where they went.
 *
 * Two tabs, one list each, a page at a time: **Earnings** is every collect and every
 * referral commission (`GET /v1/rewards/earnings`); **Transfers** is every conversion
 * into IQ Social coins (`GET /v1/rewards/transfers`), drawn like IQ Social's own Coin
 * Transactions - tag, amounts, VAT, time, the short id and Copy ID - so the same
 * transfer reads the same in both apps and its id can be matched.
 *
 * [totals] are what the opener knew about transfers, for the head of that tab.
 */
@Composable
fun RewardsHistoryScreen(
    startOnTransfers: Boolean,
    totals: TransferTotals?,
    onBack: () -> Unit
) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    val scope = rememberCoroutineScope()

    var transfersTab by remember { mutableStateOf(startOnTransfers) }
    var attempt by remember { mutableIntStateOf(0) }
    val earnings = remember { mutableStateListOf<Earning>() }
    val transfers = remember { mutableStateListOf<StarTransfer>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var copiedId by remember { mutableStateOf<String?>(null) }

    /** Which load is the latest: a page for a tab no longer shown must not land in it. */
    val generation = remember { intArrayOf(0) }

    suspend fun loadPage(fresh: Boolean) {
        val auth = token ?: return
        if (!fresh && (loading || cursor == null)) return
        val mine = ++generation[0]
        loading = true
        failure = null
        try {
            if (transfersTab) {
                val r = RewardsApi.transfers(auth, if (fresh) null else cursor)
                if (mine != generation[0]) return
                when (r) {
                    is ApiResult.Success -> {
                        if (fresh) transfers.clear()
                        transfers.addAll(r.data.items.filter { t -> transfers.none { it.id == t.id } })
                        cursor = r.data.nextCursor
                    }
                    is ApiResult.Failure -> failure = r.message
                }
            } else {
                val r = RewardsApi.earnings(auth, if (fresh) null else cursor)
                if (mine != generation[0]) return
                when (r) {
                    is ApiResult.Success -> {
                        if (fresh) earnings.clear()
                        earnings.addAll(r.data.items.filter { e -> earnings.none { it.id == e.id } })
                        cursor = r.data.nextCursor
                    }
                    is ApiResult.Failure -> failure = r.message
                }
            }
        } finally {
            if (mine == generation[0]) loading = false
        }
    }

    LaunchedEffect(token, transfersTab, attempt) {
        cursor = null
        loadPage(fresh = true)
    }

    val list = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= list.layoutInfo.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, cursor) {
        if (nearEnd && cursor != null) loadPage(fresh = false)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Paper)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(start = d.gapXs, end = d.gutter, top = d.gapSm, bottom = d.gapSm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircleIconButton(icon = IqIcons.ArrowBack, contentDescription = "Back", onClick = onBack)
                Spacer(Modifier.width(d.gapXs))
                Text("Rewards history", style = MaterialTheme.typography.headlineSmall, color = Ink, maxLines = 1)
            }
            HairlineDivider()
        }
        Tabs(transfersTab) { if (it != transfersTab) transfersTab = it }

        val shown = if (transfersTab) transfers.size else earnings.size
        PullToRefreshBox(
            isRefreshing = loading && shown > 0,
            onRefresh = { attempt++ },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .background(Paper),
                state = list,
                contentPadding = PaddingValues(top = d.gapXs, bottom = d.gapXl)
            ) {
                if (transfersTab) {
                    if (totals != null && totals.count > 0) item { TransferTotalsCard(totals) }
                    items(transfers, key = { "t:" + it.id }) { t ->
                        TransferRow(
                            transfer = t,
                            copied = copiedId == t.id,
                            onCopy = {
                                copyText(context, "Transaction ID", t.id)
                                copiedId = t.id
                            }
                        )
                    }
                } else {
                    items(earnings, key = { "e:" + it.id }) { EarningRow(it) }
                }

                if (!loading && failure == null && shown == 0) {
                    item {
                        Centred {
                            Text(
                                if (transfersTab) {
                                    "No transfers yet. Once you have enough stars, convert them into " +
                                        "IQ Social coins from the Rewards tab."
                                } else {
                                    "No stars yet. Talk with people on calls to fill your slots, then collect them."
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = InkMuted,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                if (loading) {
                    item {
                        Centred {
                            Text("Loading…", style = MaterialTheme.typography.bodyMedium, color = InkFaint)
                        }
                    }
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
                                    modifier = Modifier.clickable {
                                        scope.launch { loadPage(fresh = shown == 0) }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/* -- the pieces ----------------------------------------------------------- */

@Composable
private fun Tabs(transfers: Boolean, onSelect: (Boolean) -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapXs),
        horizontalArrangement = Arrangement.spacedBy(d.gapXs)
    ) {
        for ((isTransfers, label) in listOf(false to "Earnings", true to "Transfers")) {
            val chosen = isTransfers == transfers
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(d.radiusMd))
                    .background(if (chosen) Paper else Color.Transparent)
                    .clickable { onSelect(isTransfers) }
                    .padding(vertical = d.gapSm),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (chosen) Crimson else InkMuted,
                    maxLines = 1
                )
            }
        }
    }
}

/** Stars that came in: who they came from, why, when, and how many. */
@Composable
private fun EarningRow(earning: Earning) {
    val d = IqTheme.dimens
    val who = earning.person
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (who != null) {
            Avatar(
                person = Person(
                    id = who.uid,
                    name = who.fullname.ifBlank { "Unknown" },
                    handle = "",
                    photo = who.profilePicture
                ),
                size = d.avatarMd
            )
        } else {
            Disc(IqIcons.Star, Crimson, d.avatarMd)
        }
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (label, tint) = when (earning.kind) {
                    EarningKind.SLOT -> "Call slot" to InkMuted
                    EarningKind.SPECIAL -> "Special slot" to Crimson
                    EarningKind.REFERRAL -> "Referral · Level ${earning.level ?: 1}" to Sunset
                }
                Tag(label, tint)
            }
            Spacer(Modifier.height(d.gapXs))
            Text(
                who?.fullname?.ifBlank { null } ?: "Deleted account",
                style = MaterialTheme.typography.titleMedium,
                color = if (who != null) Ink else InkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                historyStamp(earning.at),
                style = MaterialTheme.typography.bodySmall,
                color = InkFaint,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(d.gapSm))
        Text(
            "+${grouped(earning.stars)} ★",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = OnlineGreen,
            maxLines = 1
        )
    }
}

/** All transfers so far, in the opener's figures. */
@Composable
private fun TransferTotalsCard(totals: TransferTotals) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CrimsonTint)
            .padding(d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            CoinAmount(grouped(totals.coins), Crimson)
            Text("Coins received", style = MaterialTheme.typography.bodyMedium, color = InkMuted, maxLines = 1)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(
                "${grouped(totals.stars)} ★",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                maxLines = 1
            )
            Text(
                if (totals.count == 1) "in 1 transfer" else "in ${grouped(totals.count)} transfers",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                maxLines = 1
            )
        }
    }
}

/**
 * One transfer, laid out like a row of IQ Social's Coin Transactions: a tag, what
 * happened, when, the short id; and on the right the coins, what they cost in stars,
 * the VAT, and Copy ID.
 */
@Composable
private fun TransferRow(transfer: StarTransfer, copied: Boolean, onCopy: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapXs)
            .clip(RoundedCornerShape(d.radiusMd))
            .border(d.scaled(1), Hairline, RoundedCornerShape(d.radiusMd))
            .background(Paper)
            .padding(d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Disc(IqIcons.Coin, Crimson, d.avatarMd)
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tag("IQ Social", Crimson)
                when (transfer.status) {
                    TransferStatus.COMPLETED -> Unit
                    TransferStatus.PROCESSING -> {
                        Spacer(Modifier.width(d.gapXs))
                        Tag("Processing", Sunset)
                    }
                    TransferStatus.REVIEW -> {
                        Spacer(Modifier.width(d.gapXs))
                        Tag("Under review", InkMuted)
                    }
                }
            }
            Spacer(Modifier.height(d.gapXs))
            Text(
                "Sent to IQ Social",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                historyStamp(transfer.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = InkFaint,
                maxLines = 1
            )
            Text(
                shortId(transfer.id),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = InkFaint,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(d.gapSm))
        Column(horizontalAlignment = Alignment.End) {
            CoinAmount("+" + grouped(transfer.coinsNet), OnlineGreen)
            Text(
                "−${grouped(transfer.stars)} ★",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                maxLines = 1
            )
            if (transfer.vatCoins > 0) {
                Text(
                    "VAT ${grouped(transfer.vatCoins)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkFaint,
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(d.gapXs))
            Box(
                Modifier
                    .clip(RoundedCornerShape(d.radiusSm))
                    .border(d.scaled(1), Hairline, RoundedCornerShape(d.radiusSm))
            ) { CopyIdChip(copied, onCopy) }
        }
    }
}

@Composable
private fun Tag(text: String, tint: Color) {
    val d = IqTheme.dimens
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = tint,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(d.radiusSm))
            .background(tint.copy(alpha = 0.1f))
            .padding(horizontal = d.gapSm, vertical = d.scaled(2))
    )
}

/** An icon in a tinted circle, where a face would be. */
@Composable
private fun Disc(icon: ImageVector, tint: Color, size: androidx.compose.ui.unit.Dp) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) { Icon(icon, null, Modifier.size(d.icon), tint = tint) }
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

/* -- words ---------------------------------------------------------------- */

/** "Today, 3:20 PM", "Yesterday, 3:20 PM", "16 Dec, 3:20 PM", or "16 Dec 2025" from another year. */
internal fun historyStamp(millis: Long): String {
    if (millis <= 0L) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val date = Date(millis)
    if (!sameYear) return SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(date)
    val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
    return when (now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)) {
        0 -> "Today, $time"
        1 -> "Yesterday, $time"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(date) + ", " + time
    }
}
