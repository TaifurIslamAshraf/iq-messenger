package com.iqsocial.iq_message.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ChatPerson
import com.iqsocial.iq_message.data.remote.ReferralSummary
import com.iqsocial.iq_message.data.remote.ReferralsApi
import com.iqsocial.iq_message.data.remote.ReferredPerson
import com.iqsocial.iq_message.data.remote.typedReferralCode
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
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlinx.coroutines.launch

/** Where a shared code sends people to get the app. */
private const val STORE_LINK = "https://play.google.com/store/apps/details?id=com.iqsocial.iq_message"

private const val DAY_MS = 86_400_000L

/**
 * Refer & Earn: this account's code, whose code it used, and the people it is paid on.
 *
 * Two levels. People who join with this code pay it a share of the stars they
 * collect (level 1), and so do the people *they* bring in (level 2). The shares and
 * how long each one lasts come from the server, so nothing here states a number of
 * its own.
 *
 * Three calls back it: `GET /v1/referrals` for the head, `GET /v1/referrals/people`
 * a page at a time for each level, and `POST /v1/referrals/apply` for the code box,
 * which shows only until a code has been used.
 */
@Composable
fun ReferralsScreen(onBack: () -> Unit) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    val scope = rememberCoroutineScope()

    var summary by remember { mutableStateOf<ReferralSummary?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    var level by remember { mutableIntStateOf(1) }
    val people = remember { mutableStateListOf<ReferredPerson>() }
    var cursor by remember { mutableStateOf<String?>(null) }
    var pageLoading by remember { mutableStateOf(false) }
    var pageFailure by remember { mutableStateOf<String?>(null) }

    var code by remember { mutableStateOf("") }
    var applying by remember { mutableStateOf(false) }
    var applyError by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(token, attempt) {
        loading = true
        failure = null
        if (token.isNullOrBlank()) {
            loading = false
            return@LaunchedEffect
        }
        when (val r = ReferralsApi.summary(token)) {
            is ApiResult.Success -> summary = r.data
            is ApiResult.Failure -> failure = r.message
        }
        loading = false
    }

    /**
     * Which load is the latest. A tab change or a refresh starts a fresh one while an
     * older page may still be on its way; that page belongs to a list no longer shown,
     * and only the latest load may say the list has stopped loading.
     */
    val generation = remember { intArrayOf(0) }

    /** The next page of the level on show; from the top when [fresh]. */
    suspend fun loadPage(fresh: Boolean) {
        val auth = token ?: return
        if (!fresh && (pageLoading || cursor == null)) return
        val mine = ++generation[0]
        pageLoading = true
        pageFailure = null
        try {
            val result = ReferralsApi.people(auth, level, if (fresh) null else cursor)
            if (mine != generation[0]) return
            when (result) {
                is ApiResult.Success -> {
                    if (fresh) people.clear()
                    people.addAll(result.data.items.filter { p -> people.none { it.person.uid == p.person.uid } })
                    cursor = result.data.nextCursor
                }
                is ApiResult.Failure -> pageFailure = result.message
            }
        } finally {
            if (mine == generation[0]) pageLoading = false
        }
    }

    LaunchedEffect(token, level, attempt) {
        people.clear()
        cursor = null
        loadPage(fresh = true)
    }

    // More of the list as its end comes into view, rather than a button to ask for it.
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

    fun reload() {
        attempt++
    }

    fun apply() {
        val auth = token ?: return
        if (applying || code.isBlank()) return
        applying = true
        applyError = null
        scope.launch {
            when (val r = ReferralsApi.apply(auth, code)) {
                is ApiResult.Success -> {
                    code = ""
                    reload()
                }
                is ApiResult.Failure -> applyError = r.message
            }
            applying = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Paper)
            .imePadding()
    ) {
        Header(title = "Refer & Earn", onBack = onBack)
        PullToRefreshBox(
            isRefreshing = loading && summary != null,
            onRefresh = { reload() },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .background(Paper),
                state = list,
                contentPadding = PaddingValues(bottom = d.gapXl)
            ) {
                val state = summary
                if (state != null) {
                    item {
                        CodeCard(
                            state = state,
                            copied = copied,
                            onCopy = {
                                copyCode(context, state.refCode)
                                copied = true
                            },
                            onShare = { shareCode(context, state.refCode) }
                        )
                    }

                    item {
                        val by = state.referredBy
                        if (by == null) {
                            EnterCode(
                                value = code,
                                onValueChange = {
                                    code = typedReferralCode(it)
                                    applyError = null
                                },
                                busy = applying,
                                error = applyError,
                                onApply = ::apply
                            )
                        } else {
                            JoinedWith(by.person)
                        }
                    }

                    item {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = d.gutter, vertical = d.gapSm),
                            horizontalArrangement = Arrangement.spacedBy(d.gapSm)
                        ) {
                            Figure(
                                label = "Stars earned",
                                value = state.totalCommission.toString(),
                                tint = Crimson,
                                icon = IqIcons.Star,
                                modifier = Modifier.weight(1f)
                            )
                            Figure(
                                label = "People",
                                value = (state.level1.people + state.level2.people).toString(),
                                tint = Ink,
                                icon = IqIcons.People,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    item {
                        LevelTabs(
                            level = level,
                            summary = state,
                            onSelect = { if (it != level) level = it }
                        )
                    }

                    items(people, key = { it.person.uid + ":" + it.level }) { person ->
                        ReferredRow(person)
                    }

                    if (!pageLoading && pageFailure == null && people.isEmpty()) {
                        item { EmptyLevel(level, state) }
                    }
                }

                if (pageLoading && summary != null) {
                    item {
                        Centred {
                            Text("Loading…", style = MaterialTheme.typography.bodyMedium, color = InkFaint)
                        }
                    }
                }

                pageFailure?.let { why ->
                    item { Retry(why) { scope.launch { loadPage(fresh = people.isEmpty()) } } }
                }

                if (loading && summary == null) {
                    item {
                        Centred {
                            Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = InkFaint)
                        }
                    }
                }

                failure?.let { why ->
                    if (summary == null) item { Retry(why) { reload() } }
                }
            }
        }
    }
}

/* -- the pieces ----------------------------------------------------------- */

@Composable
private fun Header(title: String, onBack: () -> Unit) {
    val d = IqTheme.dimens
    Column(
        Modifier
            .fillMaxWidth()
            .background(Paper)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = d.gapXs, end = d.gutter, top = d.gapSm, bottom = d.gapSm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleIconButton(icon = IqIcons.ArrowBack, contentDescription = "Back", onClick = onBack)
            Spacer(Modifier.width(d.gapXs))
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Ink, maxLines = 1)
        }
        HairlineDivider()
    }
}

/**
 * The code, and the deal in one sentence.
 *
 * Copy and Share both, because they are different errands: Share is for sending it
 * to somebody now; Copy is for pasting it into a post or a message already open.
 */
@Composable
private fun CodeCard(state: ReferralSummary, copied: Boolean, onCopy: () -> Unit, onShare: () -> Unit) {
    val d = IqTheme.dimens
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapMd)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CrimsonTint)
            .padding(d.gapLg)
    ) {
        Text("Your code", style = MaterialTheme.typography.bodyMedium, color = InkMuted)
        Spacer(Modifier.height(d.gapXs))
        Text(
            state.refCode.ifBlank { "—" },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = Crimson,
            maxLines = 1
        )
        Spacer(Modifier.height(d.gapSm))
        Text(dealText(state), style = MaterialTheme.typography.bodyMedium, color = Ink)
        Spacer(Modifier.height(d.gapMd))
        Row(horizontalArrangement = Arrangement.spacedBy(d.gapSm)) {
            Pill(
                icon = if (copied) IqIcons.Check else IqIcons.Copy,
                text = if (copied) "Copied" else "Copy",
                filled = false,
                enabled = state.refCode.isNotBlank(),
                onClick = onCopy
            )
            Pill(
                icon = IqIcons.Send,
                text = "Share",
                filled = true,
                enabled = state.refCode.isNotBlank(),
                onClick = onShare
            )
        }
    }
}

@Composable
private fun Pill(icon: ImageVector, text: String, filled: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val d = IqTheme.dimens
    val fg = if (filled) Color.White else Crimson
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (filled) Crimson else Paper)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = d.gapLg, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(d.iconSm), tint = fg)
        Spacer(Modifier.width(d.gapXs))
        Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

/** The box for a code someone gave this account. Gone once one is used: a code is used once. */
@Composable
private fun EnterCode(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    error: String?,
    onApply: () -> Unit
) {
    val d = IqTheme.dimens
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
    ) {
        Text(
            "Got a code from a friend?",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink
        )
        Spacer(Modifier.height(d.gapXs))
        Text(
            "Enter it once. It can't be changed later.",
            style = MaterialTheme.typography.bodyMedium,
            color = InkMuted
        )
        Spacer(Modifier.height(d.gapMd))
        AuthField(
            label = "Referral code",
            value = value,
            onValueChange = onValueChange,
            placeholder = "IQ-7KQ2M9XA",
            enabled = !busy
        )
        if (error != null) {
            Spacer(Modifier.height(d.gapSm))
            AuthError(error)
        }
        Spacer(Modifier.height(d.gapMd))
        AuthButton(text = "Apply code", onClick = onApply, loading = busy, enabled = value.isNotBlank())
    }
}

@Composable
private fun JoinedWith(person: ChatPerson) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PersonAvatar(person)
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Text("You joined with the code of", style = MaterialTheme.typography.bodyMedium, color = InkMuted)
            Text(
                person.fullname.ifBlank { "Unknown" },
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun Figure(label: String, value: String, tint: Color, icon: ImageVector, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Column(
        modifier
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(d.icon), tint = tint)
            Spacer(Modifier.width(d.gapXs))
            Text(
                value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1
            )
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, color = InkMuted, maxLines = 1)
    }
}

/** Level 1 and level 2, each with its share and its head count, one shown at a time. */
@Composable
private fun LevelTabs(level: Int, summary: ReferralSummary, onSelect: (Int) -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = d.gutter, end = d.gutter, top = d.gapLg, bottom = d.gapSm)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CanvasGrey)
            .padding(d.gapXs),
        horizontalArrangement = Arrangement.spacedBy(d.gapXs)
    ) {
        for ((n, totals, percent) in listOf(
            Triple(1, summary.level1, summary.rules.level1Percent),
            Triple(2, summary.level2, summary.rules.level2Percent)
        )) {
            val chosen = n == level
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(d.radiusMd))
                    .background(if (chosen) Paper else Color.Transparent)
                    .clickable { onSelect(n) }
                    .padding(vertical = d.gapSm),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "Level $n · ${percentText(percent)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (chosen) Crimson else InkMuted,
                    maxLines = 1
                )
                Text(
                    peopleText(totals.people) + " · " + totals.commission + " ★",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * One person this account is paid on: what they have collected, what it has paid,
 * and a bar to the next whole star, which is what a share of small collects
 * actually arrives in.
 */
@Composable
private fun ReferredRow(person: ReferredPerson) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PersonAvatar(person.person)
        Spacer(Modifier.width(d.gapSm))
        Column(Modifier.weight(1f)) {
            Text(
                person.person.fullname.ifBlank { "Unknown" },
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(d.gapXs))
            Text(
                rowStatus(person),
                style = MaterialTheme.typography.bodyMedium,
                color = if (person.active) InkMuted else InkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (person.active) {
                Spacer(Modifier.height(d.gapXs))
                Bar(person.towardNextStar)
            }
        }
        Spacer(Modifier.width(d.gapSm))
        Text(
            "+${person.commission} ★",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (person.commission > 0) OnlineGreen else InkFaint,
            maxLines = 1
        )
    }
}

@Composable
private fun PersonAvatar(person: ChatPerson) {
    Avatar(
        person = Person(
            id = person.uid,
            name = person.fullname.ifBlank { "Unknown" },
            handle = "",
            photo = person.profilePicture
        ),
        size = IqTheme.dimens.avatarMd
    )
}

@Composable
private fun Bar(fraction: Float) {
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
                .background(Crimson)
        )
    }
}

@Composable
private fun EmptyLevel(level: Int, summary: ReferralSummary) {
    val text = if (level == 1) {
        "Nobody has joined with your code yet. Share it, and you get " +
            percentText(summary.rules.level1Percent) + " of the stars they collect."
    } else {
        "When people who joined with your code bring their own friends, they show here, and you get " +
            percentText(summary.rules.level2Percent) + " of their stars too."
    }
    Centred {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = InkMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Retry(why: String, onRetry: () -> Unit) {
    val d = IqTheme.dimens
    Centred {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(why, style = MaterialTheme.typography.bodyLarge, color = InkMuted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(d.gapMd))
            Text(
                "Try again",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Crimson,
                modifier = Modifier.clickable(onClick = onRetry)
            )
        }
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

/* -- words ---------------------------------------------------------------- */

/** 10.0 reads "10%", 2.5 reads "2.5%". */
private fun percentText(value: Double): String =
    (if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()) + "%"

private fun peopleText(n: Int): String = if (n == 1) "1 person" else "$n people"

private fun dealText(state: ReferralSummary): String {
    val rules = state.rules
    val length = if (rules.durationDays > 0) " Each one pays for ${rules.durationDays} days." else ""
    return "Get ${percentText(rules.level1Percent)} of the stars friends who join with your code collect, " +
        "and ${percentText(rules.level2Percent)} of what their friends collect.$length"
}

/** "via Rahim · 12 days left · next ★ in 10", or "Ended" once it no longer pays. */
private fun rowStatus(person: ReferredPerson): String {
    val parts = mutableListOf<String>()
    person.via?.let { parts += "via " + it.fullname.ifBlank { "someone" } }
    if (!person.active) {
        parts += "Ended · collected ${person.earned} ★"
        return parts.joinToString(" · ")
    }
    if (person.expiresAt > 0L) {
        val days = ((person.expiresAt - System.currentTimeMillis() + DAY_MS - 1) / DAY_MS).coerceAtLeast(0L)
        parts += if (days == 1L) "1 day left" else "$days days left"
    }
    person.nextStarIn?.let { parts += "next ★ in $it" }
    return parts.joinToString(" · ")
}

private fun copyCode(context: Context, code: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Referral code", code))
}

private fun shareCode(context: Context, code: String) {
    val text = "Join me on IQ Messenger! Use my code $code when you sign up: $STORE_LINK"
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share your code"))
}
