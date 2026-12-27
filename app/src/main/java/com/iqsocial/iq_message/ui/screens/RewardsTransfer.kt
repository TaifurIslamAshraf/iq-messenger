package com.iqsocial.iq_message.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.iqsocial.iq_message.data.analytics.Telemetry
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.RewardsApi
import com.iqsocial.iq_message.data.remote.StarTransfer
import com.iqsocial.iq_message.data.remote.TransferOffer
import com.iqsocial.iq_message.data.remote.TransferStatus
import com.iqsocial.iq_message.data.remote.TransferTotals
import com.iqsocial.iq_message.ui.components.HairlineDivider
import com.iqsocial.iq_message.ui.components.SheetHandle
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CanvasGrey
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonTint
import com.iqsocial.iq_message.ui.theme.FieldGrey
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkFaint
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.OnlineGreen
import com.iqsocial.iq_message.ui.theme.Paper
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Stars into IQ Social coins, in one step: the sheet shows what the offer gives and
 * one button makes the transfer. No amount to choose - every transfer is exactly the
 * offer's stars, so the field shows it and cannot be changed.
 *
 * [onDismiss] says whether a transfer was asked for, so the screen under it refetches
 * the balance only when it may have moved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransferSheet(
    offer: TransferOffer,
    balance: Int,
    token: String?,
    /** A transfer went through: refetch the balance. */
    onTransferred: () -> Unit,
    /** "View history", with the totals as they now stand. */
    onHistory: (TransferTotals) -> Unit,
    onDismiss: (asked: Boolean) -> Unit
) {
    val d = IqTheme.dimens
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    // Hidden mid-request would leave the answer with nobody to show it to.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !sending }
    )
    // One key per tap, kept for retrying that tap: a repeated key is answered with the
    // transfer it already made, so a retry after a timeout cannot move the stars twice.
    var requestKey by remember { mutableStateOf(RewardsApi.newRequestKey()) }
    var asked by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf<StarTransfer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun send() {
        val auth = token ?: return
        if (sending) return
        sending = true
        asked = true
        error = null
        scope.launch {
            when (val r = RewardsApi.transfer(auth, requestKey)) {
                is ApiResult.Success -> {
                    sent = r.data
                    Telemetry.event("reward_transfer_" + r.data.status.wire)
                    onTransferred()
                }
                is ApiResult.Failure -> {
                    error = r.message
                    // Refused outright, so that key moved nothing and is spent. A
                    // timeout or a 5xx keeps it: the transfer may have gone through.
                    if (r.code in 400..499) requestKey = RewardsApi.newRequestKey()
                    if (r.code == 409) onTransferred()
                }
            }
            sending = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { onDismiss(asked) },
        sheetState = sheetState,
        containerColor = Paper,
        dragHandle = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = d.gapMd),
                contentAlignment = Alignment.Center
            ) { SheetHandle() }
        }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = d.gutter, end = d.gutter, top = d.gapMd, bottom = d.gapLg)
        ) {
            val done = sent
            if (done == null) {
                Offer(
                    offer = offer,
                    balance = balance,
                    sending = sending,
                    error = error,
                    onSend = ::send
                )
            } else {
                Sent(
                    transfer = done,
                    count = offer.totals.count + 1,
                    onCopy = { copyText(context, "Transaction ID", done.id) },
                    onHistory = {
                        onHistory(
                            TransferTotals(
                                count = offer.totals.count + 1,
                                stars = offer.totals.stars + done.stars,
                                coins = offer.totals.coins + done.coinsNet
                            )
                        )
                    },
                    onDone = { onDismiss(true) }
                )
            }
        }
    }
}

@Composable
private fun Offer(
    offer: TransferOffer,
    balance: Int,
    sending: Boolean,
    error: String?,
    onSend: () -> Unit
) {
    val d = IqTheme.dimens
    Text(
        "Convert to IQ Social coins",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = Ink
    )
    Spacer(Modifier.height(d.gapXs))
    Text(
        "The coins go straight to your IQ Social wallet.",
        style = MaterialTheme.typography.bodyMedium,
        color = InkMuted
    )
    Spacer(Modifier.height(d.gapMd))
    RatePill(offer)

    Spacer(Modifier.height(d.gapMd))
    // The amount, shown as a field that can't be changed: every transfer is exactly this.
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(d.radiusMd))
            .background(FieldGrey)
            .padding(horizontal = d.gapMd, vertical = d.gapSm)
    ) {
        Text("Stars to convert", style = MaterialTheme.typography.bodySmall, color = InkMuted)
        Spacer(Modifier.height(d.gapXs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IqIcons.Star, null, Modifier.size(d.icon), tint = Crimson)
            Spacer(Modifier.width(d.gapXs))
            Text(
                grouped(offer.stars),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                modifier = Modifier.weight(1f)
            )
            Icon(IqIcons.Lock, "Fixed amount", Modifier.size(d.iconSm), tint = InkFaint)
        }
    }
    Spacer(Modifier.height(d.gapXs))
    Text(
        "Each transfer is exactly ${grouped(offer.stars)} stars.",
        style = MaterialTheme.typography.bodySmall,
        color = InkFaint
    )

    Spacer(Modifier.height(d.gapMd))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapMd),
        verticalArrangement = Arrangement.spacedBy(d.gapSm)
    ) {
        Line("Coins", grouped(offer.coinsGross))
        Line("VAT (${vatPercentText(offer.vatPercent)})", "−" + grouped(offer.vatCoins))
        HairlineDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "You get",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                modifier = Modifier.weight(1f)
            )
            CoinAmount(grouped(offer.coinsNet) + " coins", Crimson)
        }
    }

    Spacer(Modifier.height(d.gapMd))
    Text(
        if (offer.canTransfer) {
            "Your stars: ${grouped(balance)} → ${grouped(balance - offer.stars)}"
        } else {
            "You have ${grouped(balance)} ★. Collect ${grouped(offer.starsNeeded)} more to convert."
        },
        style = MaterialTheme.typography.bodyMedium,
        color = InkMuted
    )

    if (error != null) {
        Spacer(Modifier.height(d.gapSm))
        Text(
            error,
            style = MaterialTheme.typography.bodyMedium,
            color = Crimson,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusMd))
                .background(CrimsonTint)
                .padding(d.gapMd)
        )
    }

    Spacer(Modifier.height(d.gapMd))
    RewardButton(
        label = when {
            !offer.canTransfer -> "Need ${grouped(offer.starsNeeded)} more ★"
            sending -> "Converting…"
            else -> "Transfer ${grouped(offer.coinsNet)} coins to IQ Social"
        },
        filled = true,
        enabled = offer.canTransfer && !sending,
        onClick = onSend,
        modifier = Modifier.fillMaxWidth(),
        icon = if (offer.canTransfer) IqIcons.Coin else IqIcons.Lock
    )
}

@Composable
private fun Sent(
    transfer: StarTransfer,
    count: Int,
    onCopy: () -> Unit,
    onHistory: () -> Unit,
    onDone: () -> Unit
) {
    val d = IqTheme.dimens
    var copied by remember { mutableStateOf(false) }
    val tint = if (transfer.status == TransferStatus.REVIEW) Crimson else OnlineGreen
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(d.avatarLg)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (transfer.status == TransferStatus.COMPLETED) IqIcons.Check else IqIcons.Clock,
                null,
                Modifier.size(d.iconLg),
                tint = tint
            )
        }
        Spacer(Modifier.height(d.gapMd))
        Text(
            "${grouped(transfer.coinsNet)} coins sent to IQ Social",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(d.gapXs))
        Text(
            when (transfer.status) {
                TransferStatus.COMPLETED ->
                    "They're in your IQ Social wallet now, under Rewards › Coin Transactions."
                TransferStatus.PROCESSING ->
                    "On their way: they reach your IQ Social wallet within a few minutes."
                TransferStatus.REVIEW ->
                    "This one is being checked. Support will settle it; keep the ID below."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = InkMuted,
            textAlign = TextAlign.Center
        )
    }

    Spacer(Modifier.height(d.gapLg))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapMd),
        verticalArrangement = Arrangement.spacedBy(d.gapSm)
    ) {
        Line("Stars", "−" + grouped(transfer.stars) + " ★")
        Line("VAT (${vatPercentText(transfer.vatPercent)})", grouped(transfer.vatCoins) + " coins")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Received", style = MaterialTheme.typography.bodyLarge, color = InkMuted, modifier = Modifier.weight(1f))
            CoinAmount("+" + grouped(transfer.coinsNet), OnlineGreen)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Transaction ID", style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                Text(
                    shortId(transfer.id),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = Ink
                )
            }
            CopyIdChip(copied) {
                onCopy()
                copied = true
            }
        }
    }
    Spacer(Modifier.height(d.gapSm))
    Text(
        if (count == 1) "Your first transfer" else "Transfers so far: $count",
        style = MaterialTheme.typography.bodySmall,
        color = InkFaint,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center
    )

    Spacer(Modifier.height(d.gapMd))
    Row(horizontalArrangement = Arrangement.spacedBy(d.gapSm)) {
        RewardButton(
            label = "View history",
            filled = false,
            enabled = true,
            onClick = onHistory,
            modifier = Modifier
                .weight(1f)
                .border(d.scaled(1), Crimson, RoundedCornerShape(d.radiusMd))
        )
        RewardButton(label = "Done", filled = true, enabled = true, onClick = onDone, modifier = Modifier.weight(1f))
    }
}

/** "1,000 ★ = 500 coins". */
@Composable
private fun RatePill(offer: TransferOffer) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .clip(CircleShape)
            .background(CrimsonTint)
            .padding(horizontal = d.gapMd, vertical = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${grouped(offer.rateStars)} ★ = ${grouped(offer.rateCoins)} coins",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = Crimson,
            maxLines = 1
        )
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = InkMuted, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = Ink, maxLines = 1)
    }
}

/** A coin and an amount of coins. */
@Composable
internal fun CoinAmount(text: String, tint: Color) {
    val d = IqTheme.dimens
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(IqIcons.Coin, null, Modifier.size(d.iconSm), tint = tint)
        Spacer(Modifier.width(d.gapXs))
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1
        )
    }
}

/** "Copy ID", then "Copied" - as IQ Social's Coin Transactions have it. */
@Composable
internal fun CopyIdChip(copied: Boolean, onClick: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .clip(RoundedCornerShape(d.radiusSm))
            .background(Paper)
            .clickable(onClick = onClick)
            .padding(horizontal = d.gapSm, vertical = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (copied) IqIcons.Check else IqIcons.Copy,
            null,
            Modifier.size(d.iconXs),
            tint = if (copied) OnlineGreen else InkMuted
        )
        Spacer(Modifier.width(d.gapXs))
        Text(
            if (copied) "Copied" else "Copy ID",
            style = MaterialTheme.typography.labelMedium,
            color = if (copied) OnlineGreen else InkMuted,
            maxLines = 1
        )
    }
}

/* -- words ---------------------------------------------------------------- */

/** 5000 reads "5,000". */
internal fun grouped(n: Int): String = String.format(Locale.US, "%,d", n)

/** 15.0 reads "15%", 7.5 reads "7.5%". */
internal fun vatPercentText(value: Double): String =
    (if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()) + "%"

/** "6761a3...b9c0", as IQ Social shortens a transaction id. */
internal fun shortId(id: String): String =
    if (id.length <= 12) id else id.take(6) + "..." + id.takeLast(4)

internal fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}
