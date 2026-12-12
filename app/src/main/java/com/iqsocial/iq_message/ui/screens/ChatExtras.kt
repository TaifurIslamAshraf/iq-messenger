package com.iqsocial.iq_message.ui.screens

import com.iqsocial.iq_message.ui.theme.Paper
import androidx.compose.foundation.background
import androidx.compose.runtime.mutableStateMapOf
import com.iqsocial.iq_message.data.remote.MessagePage
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.platform.LocalContext
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.ui.components.CircleIconButton
import com.iqsocial.iq_message.ui.components.ListSkeleton
import com.iqsocial.iq_message.ui.theme.Hairline
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ChatMessage
import com.iqsocial.iq_message.data.remote.ChatPerson
import com.iqsocial.iq_message.data.remote.ConversationAccess
import com.iqsocial.iq_message.data.remote.RequestSide
import com.iqsocial.iq_message.data.remote.MessageInfo
import com.iqsocial.iq_message.data.remote.MessagesApi
import com.iqsocial.iq_message.data.remote.Reaction
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.GridSkeleton
import com.iqsocial.iq_message.ui.components.HairlineDivider
import com.iqsocial.iq_message.ui.components.SheetHandle
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonTint
import com.iqsocial.iq_message.ui.theme.FieldGrey
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.components.SecureScreen
import com.iqsocial.iq_message.ui.components.peerAllowsScreenshot
import com.iqsocial.iq_message.ui.theme.IqTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
/**
 * Picks the conversations to forward into.
 *
 * The server takes at most five, so the list stops offering more rather than
 * letting someone select six and meet a rejection.
 */
@Composable
fun ForwardPicker(
    token: String?,
    exclude: String,
    onDismiss: () -> Unit,
    onSend: (List<String>) -> Unit
) {
    val d = IqTheme.dimens
    var picked by remember { mutableStateOf(setOf<String>()) }
    val options = ChatRepository.conversations.filter { it.id != exclude }
    val atLimit = picked.size >= MAX_FORWARD

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Paper)
                .padding(vertical = d.gapMd)
        ) {
            Text(
                "Forward to",
                style = MaterialTheme.typography.titleLarge,
                color = Ink,
                modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapSm)
            )
            Text(
                "Up to $MAX_FORWARD chats",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                modifier = Modifier.padding(horizontal = d.gutter)
            )
            Spacer(Modifier.height(d.gapSm))
            HairlineDivider()

            if (options.isEmpty()) {
                Text(
                    "No other chats to forward to.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    modifier = Modifier.padding(d.gutter)
                )
            }

            LazyColumn(Modifier.heightIn(max = d.screenHeight * 0.45f)) {
                items(options, key = { it.id }) { conversation ->
                    val name = conversation.peer?.fullname?.ifBlank { "Unknown" } ?: "Unknown"
                    val chosen = conversation.id in picked
                    Row(
                        Modifier
                            .fillMaxWidth()
                            // A sixth pick would be refused, so it is not offered.
                            .clickable(enabled = chosen || !atLimit) {
                                picked = if (chosen) picked - conversation.id
                                else picked + conversation.id
                            }
                            .padding(horizontal = d.gutter, vertical = d.gapMd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(
                            person = Person(
                                id = conversation.id,
                                name = name,
                                handle = "",
                                photo = conversation.peer?.profilePicture.orEmpty()
                            ),
                            size = d.avatarMd
                        )
                        Spacer(Modifier.width(d.gapMd))
                        Text(
                            name,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (chosen || !atLimit) Ink else InkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (chosen) {
                            Icon(IqIcons.Check, null, Modifier.size(d.icon), tint = Crimson)
                        }
                    }
                }
            }

            HairlineDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = d.gutter, vertical = d.gapSm),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Cancel",
                    style = MaterialTheme.typography.titleMedium,
                    color = InkMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(d.radiusSm))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = d.gapMd, vertical = d.gapSm)
                )
                Text(
                    if (picked.isEmpty()) "Send" else "Send (${picked.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (picked.isEmpty()) InkMuted else Crimson,
                    modifier = Modifier
                        .clip(RoundedCornerShape(d.radiusSm))
                        .clickable(enabled = picked.isNotEmpty()) { onSend(picked.toList()) }
                        .padding(horizontal = d.gapMd, vertical = d.gapSm)
                )
            }
        }
    }
}

private const val MAX_FORWARD = 5

/** Delivery and read times per member, from `/v1/messages/{id}/info`. */
@Composable
fun MessageInfoSheet(detail: MessageInfo, onDismiss: () -> Unit) {
    val d = IqTheme.dimens
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Paper)
                .padding(d.gutter)
        ) {
            Text("Message info", style = MaterialTheme.typography.titleLarge, color = Ink)
            Spacer(Modifier.height(d.gapSm))
            detail.message?.text?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(d.gapMd))
            }

            if (detail.recipients.isEmpty()) {
                Text(
                    "No one has received this yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted
                )
            }

            detail.recipients.forEach { r ->
                Column(Modifier.padding(vertical = d.gapSm)) {
                    InfoLine("Delivered", r.deliveredAt)
                    Spacer(Modifier.height(d.gapXs))
                    InfoLine("Read", r.readAt)
                }
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, at: Long) {
    val d = IqTheme.dimens
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            IqIcons.DoneAll,
            null,
            Modifier.size(d.iconSm),
            // Grey until it has actually happened - the tick should not imply more
            // than the server reported.
            tint = if (at > 0) Crimson else InkMuted
        )
        Spacer(Modifier.width(d.gapSm))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
        Spacer(Modifier.weight(1f))
        Text(
            if (at > 0) fullStamp(at) else "-",
            style = MaterialTheme.typography.bodyMedium,
            color = InkMuted
        )
    }
}

private fun fullStamp(millis: Long): String =
    SimpleDateFormat("d MMM, h:mm a", Locale.US).format(Date(millis))

/** Searches inside one conversation, newest first. */
@Composable
fun InConversationSearch(token: String?, conversationId: String, onDismiss: () -> Unit) {
    val d = IqTheme.dimens
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }

    LaunchedEffect(query, token) {
        if (token.isNullOrBlank() || query.isBlank()) {
            hits = emptyList()
            searched = false
            return@LaunchedEffect
        }
        delay(300)
        hits = when (val r = MessagesApi.searchIn(token, conversationId, query.trim())) {
            is ApiResult.Success -> r.data.items
            is ApiResult.Failure -> emptyList()
        }
        searched = true
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Paper)
                .padding(vertical = d.gapMd)
        ) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search in this chat",
                modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapSm)
            )
            HairlineDivider()
            if (searched && hits.isEmpty()) {
                Text(
                    "Nothing found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    modifier = Modifier.padding(d.gutter)
                )
            }
            LazyColumn(Modifier.heightIn(max = d.screenHeight * 0.45f)) {
                items(hits, key = { it.id }) { m ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = d.gutter, vertical = d.gapMd)
                    ) {
                        Text(
                            m.text.ifBlank { m.type },
                            style = MaterialTheme.typography.bodyLarge,
                            color = Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            fullStamp(m.createdAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkMuted
                        )
                    }
                    HairlineDivider()
                }
            }
        }
    }
}

/**
 * Media, documents and links shared in a conversation, as a sheet.
 *
 * Kept for the places with no navigation stack - the floating panel and the system
 * bubble. Everywhere else the chat opens [SharedMediaScreen] instead; both draw the
 * same [SharedBrowser].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedItems(
    token: String?,
    conversationId: String,
    onOpen: (ChatMessage) -> Unit,
    onDismiss: () -> Unit
) {
    val d = IqTheme.dimens
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
        Column(Modifier.fillMaxHeight(0.9f)) {
            Text(
                "Shared",
                style = MaterialTheme.typography.headlineMedium,
                color = Ink,
                modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapMd)
            )
            SharedBrowser(
                token = token,
                conversationId = conversationId,
                onPick = { m ->
                    onDismiss()
                    onOpen(m)
                }
            )
        }
    }
}

/**
 * Media, documents and links shared in a conversation, on a screen of its own.
 *
 * Opened from the chat's menu or the person's sheet. Picking anything goes back to
 * the chat and takes the thread to the message it was sent in - however far back,
 * through [com.iqsocial.iq_message.data.chat.ThreadJump] - which is what a list of
 * shared things is for: finding what somebody sent and the talk around it.
 */
@Composable
fun SharedMediaScreen(
    conversationId: String,
    /** The other person's name, for the heading. */
    peerName: String,
    onBack: () -> Unit,
    onPick: (ChatMessage) -> Unit
) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    Column(
        Modifier
            .fillMaxSize()
            .background(Paper)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = d.gapXs, end = d.gutter, top = d.gapXs, bottom = d.gapSm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleIconButton(
                icon = IqIcons.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
                borderColor = Hairline
            )
            Spacer(Modifier.width(d.gapMd))
            Column(Modifier.weight(1f)) {
                Text(
                    "Shared media",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                    maxLines = 1
                )
                if (peerName.isNotBlank()) {
                    Text(
                        peerName,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        SharedBrowser(
            token = token,
            conversationId = conversationId,
            onPick = onPick,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * Shared media, documents and links as tabs, for a page that already scrolls.
 *
 * The person's profile is one long scrolling page, and a lazy list inside a
 * scrolling page has no height to measure against - so this draws the same tabs
 * and items as plain rows, and pages with a "Show more" button rather than on
 * reaching the end.
 */
@Composable
fun SharedMediaSection(
    conversationId: String,
    onPick: (ChatMessage) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    SharedBrowser(
        token = token,
        conversationId = conversationId,
        onPick = onPick,
        modifier = modifier,
        inScroll = true
    )
}

/**
 * The tabs and the list behind both the sheet and the screen.
 *
 * Three things here were once quietly broken, and all three looked the same from
 * the outside - a list that did nothing: a failed request read as an empty
 * conversation, loading read as empty too, and the rows did nothing when tapped.
 * So failure is said with a way to try again, loading is drawn as tiles, and every
 * item opens its message.
 *
 * Paged by `before_seq`: further items load as the end of the list comes into view.
 */
@Composable
private fun SharedBrowser(
    token: String?,
    conversationId: String,
    onPick: (ChatMessage) -> Unit,
    modifier: Modifier = Modifier,
    /** Drawn inside a page that scrolls: plain rows, and a button for the next page. */
    inScroll: Boolean = false
) {
    val d = IqTheme.dimens
    val scope = rememberCoroutineScope()
    var kind by remember(conversationId) { mutableStateOf(MessagesApi.Shared.MEDIA) }
    // Each tab's list, kept once fetched: going back to a tab shows what it had
    // rather than fetching it all again behind a skeleton.
    val pages = remember(conversationId) { mutableStateMapOf<MessagesApi.Shared, MessagePage>() }
    val failures = remember(conversationId) { mutableStateMapOf<MessagesApi.Shared, String>() }
    var loadingMore by remember(conversationId) { mutableStateOf(false) }
    // Bumped by "Try again". A counter rather than re-setting `kind`, because two
    // writes to the same state in one frame coalesce to the last one.
    var attempt by remember(conversationId) { mutableIntStateOf(0) }

    val items = pages[kind]?.items.orEmpty()
    val next = pages[kind]?.nextSeq
    val failure = failures[kind]
    val loading = pages[kind] == null && failure == null

    LaunchedEffect(kind, token, conversationId, attempt) {
        if (pages[kind] != null || failures[kind] != null) return@LaunchedEffect
        val asked = kind
        if (token.isNullOrBlank()) {
            failures[asked] = "Not signed in"
            return@LaunchedEffect
        }
        when (val r = MessagesApi.shared(token, conversationId, asked)) {
            is ApiResult.Success -> pages[asked] = MessagePage(
                r.data.items.filter { it.id.isNotBlank() }.distinctBy { it.id },
                r.data.nextSeq
            )
            is ApiResult.Failure -> failures[asked] = r.message
        }
    }

    // The next page, once the end of this one is in view. Tied to the tab it was
    // asked for, so a page arriving after the tab changed is dropped.
    suspend fun loadMore() {
        val auth = token ?: return
        val before = next ?: return
        if (loadingMore) return
        val asked = kind
        loadingMore = true
        val r = MessagesApi.shared(auth, conversationId, asked, beforeSeq = before)
        val held = pages[asked]
        if (r is ApiResult.Success && held != null) {
            val seen = held.items.mapTo(HashSet()) { it.id }
            pages[asked] = MessagePage(
                held.items + r.data.items.filter { it.id.isNotBlank() && seen.add(it.id) },
                // The same cursor back again would ask for ever.
                r.data.nextSeq?.takeIf { it != before }
            )
        }
        loadingMore = false
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = d.gutter)
                .padding(bottom = d.gapSm),
            horizontalArrangement = Arrangement.spacedBy(d.gapSm)
        ) {
            MessagesApi.Shared.entries.forEach { option ->
                val on = option == kind
                Text(
                    option.value.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (on) Crimson else InkMuted,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(d.radiusSm))
                        .background(if (on) CrimsonTint else Color.Transparent)
                        .clickable { kind = option }
                        // Taller on the profile, where they are the section's only heading.
                        .padding(horizontal = d.gapMd, vertical = if (inScroll) d.gapSm else d.gapXs)
                )
            }
        }
        HairlineDivider()

        when {
            loading -> GridSkeleton()

            failure != null -> Column(
                Modifier
                    .fillMaxWidth()
                    .padding(d.gutter),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    failure.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Crimson,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(d.gapSm))
                Text(
                    "Try again",
                    style = MaterialTheme.typography.titleSmall,
                    color = Crimson,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(d.radiusSm))
                        .clickable {
                            failures.remove(kind)
                            attempt++
                        }
                        .padding(horizontal = d.gapMd, vertical = d.gapXs)
                )
            }

            items.isEmpty() -> Box(
                Modifier
                    .fillMaxWidth()
                    .padding(d.gutter),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Nothing shared yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    textAlign = TextAlign.Center
                )
            }

            // Inside a scrolling page: the same tiles and rows, drawn plainly.
            inScroll -> Column(Modifier.fillMaxWidth()) {
                if (kind == MessagesApi.Shared.MEDIA) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(d.gapXs),
                        verticalArrangement = Arrangement.spacedBy(d.gapXs)
                    ) {
                        items.chunked(MEDIA_COLUMNS).forEach { line ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(d.gapXs)
                            ) {
                                line.forEach { m ->
                                    Box(Modifier.weight(1f)) {
                                        SharedTile(m, onClick = { onPick(m) })
                                    }
                                }
                                repeat(MEDIA_COLUMNS - line.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    items.forEach { m ->
                        SharedRow(m, onClick = { onPick(m) })
                        HairlineDivider()
                    }
                }
                if (next != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = d.gapSm),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (loadingMore) "Loading…" else "Show more",
                            style = MaterialTheme.typography.titleSmall,
                            color = Crimson,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(d.radiusSm))
                                .clickable(enabled = !loadingMore) { scope.launch { loadMore() } }
                                .padding(horizontal = d.gapMd, vertical = d.gapXs)
                        )
                    }
                }
            }

            // Photos and videos are shown, not listed: a grid puts nine on screen
            // where a list put four, and the thing looked for is the thing drawn.
            // Documents and links keep their rows - there is nothing to show for them.
            kind == MessagesApi.Shared.MEDIA -> LazyVerticalGrid(
                columns = GridCells.Fixed(MEDIA_COLUMNS),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(d.gapXs),
                horizontalArrangement = Arrangement.spacedBy(d.gapXs),
                verticalArrangement = Arrangement.spacedBy(d.gapXs)
            ) {
                items(items, key = { it.id }) { m ->
                    SharedTile(m, onClick = { onPick(m) })
                }
                if (next != null) {
                    item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                        LaunchedEffect(items.size) { loadMore() }
                        GridSkeleton(rows = 1)
                    }
                }
            }

            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(items, key = { it.id }) { m ->
                    SharedRow(m, onClick = { onPick(m) })
                    HairlineDivider()
                }
                if (next != null) {
                    item(key = "more") {
                        LaunchedEffect(items.size) { loadMore() }
                        ListSkeleton(rows = 2, lines = 2)
                    }
                }
            }
        }
    }
}

/** A photo or video in the grid: square, whatever shape the picture is. */
@Composable
private fun SharedTile(m: ChatMessage, onClick: () -> Unit) {
    val d = IqTheme.dimens
    val isVideo = (m.media?.kind ?: m.type) == "video"
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(d.radiusSm))
            .background(CrimsonTint)
            .clickable(onClick = onClick)
    ) {
        MediaThumb(
            m.id,
            size = GRID_CELL,
            video = isVideo,
            modifier = Modifier.fillMaxSize()
        )
        if (isVideo) {
            // A still frame from a video looks exactly like a photo, so the mark is
            // the only thing that says which it is - and the length says how much.
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(d.scaled(28))
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    IqIcons.PlayArrow,
                    "Video",
                    Modifier.size(d.iconSm),
                    tint = Color.White
                )
            }
            clockOf(m)?.let { length ->
                Text(
                    length,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(d.gapXs)
                        .clip(RoundedCornerShape(d.radiusSm))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = d.gapXs)
                )
            }
        }
    }
}

/** A document or a link: what it is, its name, and when it was sent. */
@Composable
private fun SharedRow(m: ChatMessage, onClick: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val shape = m.media?.kind
        if (shape == "image" || shape == "video") {
            MediaThumb(m.id, d.avatarMd, video = shape == "video")
        } else {
            Box(
                Modifier
                    .size(d.avatarMd)
                    .clip(CircleShape)
                    .background(CrimsonTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    sharedIcon(m),
                    null,
                    Modifier.size(d.iconSm),
                    tint = Crimson
                )
            }
        }
        Spacer(Modifier.width(d.gapMd))
        Column(Modifier.weight(1f)) {
            Text(
                sharedLabel(m),
                style = MaterialTheme.typography.titleSmall,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                fullStamp(m.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = InkMuted
            )
        }
    }
}

/** A video's length, when the server sent one. */
private fun clockOf(m: ChatMessage): String? {
    val ms = m.media?.durationMs ?: 0L
    if (ms <= 0L) return null
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

/** Three across: big enough to recognise a face, small enough to scan a month of them. */
private const val MEDIA_COLUMNS = 3

/** What to fetch for a cell. Generous, because a cell is a third of the screen. */
private val GRID_CELL = 160.dp

private fun sharedIcon(m: ChatMessage) = when (m.media?.kind ?: m.type) {
    "image" -> IqIcons.Gallery
    "video" -> IqIcons.Videocam
    "voice", "audio" -> IqIcons.Waveform
    "document" -> IqIcons.DocumentOutline
    else -> IqIcons.AttachFile
}

private fun sharedLabel(m: ChatMessage): String =
    m.media?.fileName?.takeIf { it.isNotBlank() }
        ?: m.text.takeIf { it.isNotBlank() }
        ?: (m.media?.kind ?: m.type).replaceFirstChar { it.uppercase() }

/**
 * Who reacted, and the way to take yours back.
 *
 * A reaction chip is a few millimetres wide and already carries the emoji and the
 * count, so tapping it cannot usefully mean "react" - the tray on long press does
 * that. What it is missing is *who*, which is the only question a chip raises and
 * cannot answer. So the tap opens this.
 *
 * Removing is the same gesture as reading: your own row says "Tap to remove" and
 * does it. There is no separate button, because a list with one actionable row does
 * not need a second control explaining which row that is.
 */
@Composable
fun ReactionSheet(
    reactions: List<Reaction>,
    myUid: String,
    peer: Person,
    me: Person,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val d = IqTheme.dimens
    // Tabs are built from what is actually there rather than from the six offered,
    // so an emoji nobody used never appears.
    val byEmoji = remember(reactions) {
        reactions.groupBy { it.emoji }.toList().sortedByDescending { it.second.size }
    }
    var filter by remember(reactions) { mutableStateOf<String?>(null) }
    val shown = remember(reactions, filter) {
        if (filter == null) reactions else reactions.filter { it.emoji == filter }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(Modifier.fillMaxWidth()) {
            // The thread stays visible above, and a tap there closes. No ripple:
            // this is a dismiss target, not a button.
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = d.radiusXl, topEnd = d.radiusXl))
                    .background(Paper)
                    .padding(vertical = d.gapMd)
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = d.gutter),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Reactions",
                        style = MaterialTheme.typography.titleLarge,
                        color = Ink,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .size(d.iconButtonSm)
                            .clip(CircleShape)
                            .background(FieldGrey)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(IqIcons.Close, "Close", Modifier.size(d.iconSm), tint = InkMuted)
                    }
                }

                Spacer(Modifier.height(d.gapSm))

                LazyColumn(Modifier.heightIn(max = d.screenHeight * 0.4f)) {
                    items(shown, key = { it.uid + it.emoji }) { reaction ->
                        val mine = reaction.uid == myUid
                        ReactorRow(
                            person = if (mine) me else peer,
                            emoji = reaction.emoji,
                            mine = mine,
                            onClick = { if (mine) onRemove() }
                        )
                    }
                }

                // Only worth showing once there is a choice to make.
                if (byEmoji.size > 1) {
                    Spacer(Modifier.height(d.gapSm))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = d.gutter),
                        horizontalArrangement = Arrangement.spacedBy(d.gapSm)
                    ) {
                        FilterPill("ALL", filter == null) { filter = null }
                        byEmoji.forEach { (emoji, list) ->
                            FilterPill(
                                "$emoji  ${list.size}",
                                filter == emoji
                            ) { filter = emoji }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReactorRow(person: Person, emoji: String, mine: Boolean, onClick: () -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = mine, onClick = onClick)
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(person = person, size = d.avatarMd, showPresence = true)
        Spacer(Modifier.width(d.gapMd))
        Column(Modifier.weight(1f)) {
            Text(
                person.name,
                style = MaterialTheme.typography.titleMedium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // Said only on your own row, because it is the only one that can.
            if (mine) {
                Text(
                    "Tap to remove",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted
                )
            }
        }
        Spacer(Modifier.width(d.gapSm))
        Text(emoji, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val d = IqTheme.dimens
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) Crimson else InkMuted,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) CrimsonTint else FieldGrey)
            .clickable(onClick = onClick)
            .padding(horizontal = d.gapMd, vertical = d.gapXs)
    )
}


/**
 * The other person, from the chat they are in.
 *
 * Opened by tapping their face or their name in the bar, which is where everyone
 * looks for it and where nothing happened before.
 *
 * **What it can show is what the conversation knows.** The messenger API has no
 * endpoint for somebody else's profile - `/v1/me` is the caller's own, and a people
 * search gives back the same five fields the conversation already carries. So this
 * is a name, a face, a tick and what can be done about the chat, not a profile page
 * with a bio on it. Better that than an empty page waiting on a route that does not
 * exist.
 *
 * The actions are the ones already in the bar's overflow menu, brought to where they
 * are looked for: in Messenger they live behind the person, not behind a menu.
 */
@Composable
fun PeerProfileSheet(
    person: Person,
    peer: ChatPerson?,
    conversationId: String,
    muted: Boolean,
    token: String?,
    onAudioCall: () -> Unit,
    onVideoCall: () -> Unit,
    onSearch: () -> Unit,
    onShared: () -> Unit,
    /** Null while who they are is unknown. */
    onReport: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val d = IqTheme.dimens
    val scope = rememberCoroutineScope()

    // Someone else's profile, which is the case the setting is written for - the
    // server's own words are "read this before showing a person's profile".
    SecureScreen(!peerAllowsScreenshot(peer?.uid, conversationId))

    // Held here and not read back from the conversation: the mute call returns
    // nothing to re-read, and waiting for the list to be fetched again would leave
    // the switch showing the old answer for as long as that took.
    var quiet by remember(conversationId) { mutableStateOf(muted) }
    var busy by remember(conversationId) { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Paper)
                .padding(vertical = d.gapLg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Avatar(person = person, size = d.avatarXl)

            Spacer(Modifier.height(d.gapMd))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    person.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = d.gapSm)
                )
                if (peer?.isVerified == true) {
                    Icon(
                        IqIcons.Verified,
                        contentDescription = "Verified",
                        modifier = Modifier.size(d.iconSm),
                        tint = Crimson
                    )
                }
            }

            peer?.badgeKey?.takeIf { it.isNotBlank() }?.let { badge ->
                Spacer(Modifier.height(d.gapXs))
                Text(
                    badge.replace('_', ' ').trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(d.gapLg))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                QuickAction(IqIcons.Phone, "Audio") {
                    onDismiss()
                    onAudioCall()
                }
                QuickAction(IqIcons.Videocam, "Video") {
                    onDismiss()
                    onVideoCall()
                }
                QuickAction(
                    icon = if (quiet) IqIcons.BellOff else IqIcons.Bell,
                    label = if (quiet) "Muted" else "Mute",
                    enabled = !busy
                ) {
                    val next = !quiet
                    busy = true
                    scope.launch {
                        // Null is the unmute: the repository reads it as "no
                        // duration" and calls the other route.
                        val failed = ChatRepository.setMuted(
                            token,
                            conversationId,
                            if (next) "forever" else null
                        )
                        if (failed == null) {
                            quiet = next
                            // The chat list draws a bell on a muted row, so it is
                            // out of date now.
                            ChatRepository.invalidate()
                        }
                        busy = false
                    }
                }
            }

            Spacer(Modifier.height(d.gapLg))
            HairlineDivider()
            PeerAction(IqIcons.Search, "Search in chat") {
                onDismiss()
                onSearch()
            }
            HairlineDivider()
            PeerAction(IqIcons.Gallery, "Shared media") {
                onDismiss()
                onShared()
            }
            onReport?.let { report ->
                HairlineDivider()
                PeerAction(IqIcons.ShieldOutline, "Report ${person.name}", report)
            }
        }
    }
}

/** One of the round buttons under the name. */
@Composable
private fun QuickAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(d.radiusMd))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = d.gapMd, vertical = d.gapSm)
    ) {
        Box(
            Modifier
                .size(d.iconButton)
                .clip(CircleShape)
                .background(CrimsonTint),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(d.icon), tint = Crimson)
        }
        Spacer(Modifier.height(d.gapXs))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
    }
}

/** One of the rows under the divider. */
@Composable
private fun PeerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = d.gutter, vertical = d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(d.icon), tint = InkMuted)
        Spacer(Modifier.width(d.gapMd))
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
    }
}

/**
 * What this one person may do: the chat's three-dot "Permissions".
 *
 * Both are per person. A chat between people (contacts or QR) starts with both
 * on; with anyone else it starts with both off. Settings > Permissions chooses
 * only that start - from then on these switches alone decide. They are this
 * phone's answers for them. The last line is their answer for this phone, which
 * only they can change.
 */
@Composable
fun PermissionsSheet(
    person: Person,
    access: ConversationAccess,
    messagesBusy: Boolean,
    callsBusy: Boolean,
    failed: Boolean,
    onAllowMessages: (Boolean) -> Unit,
    onAllowCalls: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val d = IqTheme.dimens
    val name = person.name
    val theirRequestWaits = access.request == RequestSide.INCOMING || access.request == RequestSide.REJECTED
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Paper)
                .padding(vertical = d.gapLg)
        ) {
            Row(
                Modifier.padding(horizontal = d.gutter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(person = person, size = d.avatarMd)
                Spacer(Modifier.width(d.gapMd))
                Column(Modifier.weight(1f)) {
                    Text("Permissions", style = MaterialTheme.typography.titleLarge, color = Ink)
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.height(d.gapMd))
            HairlineDivider()
            PermissionSwitch(
                icon = IqIcons.ChatOutline,
                title = "Allow messages",
                detail = when {
                    access.peerCanSend -> "$name can message you"
                    theirRequestWaits -> "Turn on to accept their message request"
                    else -> "$name can't message you"
                },
                checked = access.peerCanSend,
                busy = messagesBusy,
                onChange = onAllowMessages
            )
            HairlineDivider()
            PermissionSwitch(
                icon = IqIcons.Phone,
                title = "Allow calls",
                detail = if (access.peerCanCall) "$name can call you, voice and video" else "$name can't call you",
                checked = access.peerCanCall,
                busy = callsBusy,
                onChange = onAllowCalls
            )
            if (failed) {
                Text(
                    "Couldn't save. Check your connection and try again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Crimson,
                    modifier = Modifier.padding(horizontal = d.gutter)
                )
            }

            HairlineDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = d.gutter, vertical = d.gapMd),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PermissionIcon(IqIcons.Videocam)
                Spacer(Modifier.width(d.gapMd))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Calling $name",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (access.canCall) "$name lets you call them"
                        else "$name hasn't allowed you to call yet. Tap call to ask them.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted
                    )
                }
            }

            HairlineDivider()
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = d.gapSm, end = d.gapSm)
            ) {
                Text("Done", color = Crimson, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** One row of the sheet: the whole row is the switch, so a press is handled once. */
@Composable
private fun PermissionSwitch(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    detail: String,
    checked: Boolean,
    busy: Boolean,
    onChange: (Boolean) -> Unit
) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = !busy, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = d.gutter, vertical = d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PermissionIcon(icon)
        Spacer(Modifier.width(d.gapMd))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
        }
        Spacer(Modifier.width(d.gapSm))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = !busy,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Crimson,
                checkedBorderColor = Crimson
            )
        )
    }
}

/**
 * What pressing call says when this person has not allowed calls yet.
 *
 * The press has already asked them - a request in the chat that they Allow or
 * say Not now to - so this says where that stands: sending, sent and waiting,
 * failed, or allowed, which turns it into a Call button.
 */
@Composable
fun CallPermissionDialog(
    name: String,
    video: Boolean,
    access: ConversationAccess,
    busy: Boolean,
    error: String?,
    onAsk: () -> Unit,
    onCall: () -> Unit,
    onDismiss: () -> Unit
) {
    val first = name.substringBefore(" ").ifBlank { name }
    val asked = access.callRequest?.takeIf { it.outgoing }
    val kind = if (video) "video call" else "call"
    val (title, body, action) = when {
        access.canCall -> Triple("$first allowed calls", "You can $kind them now.", "Call")
        busy -> Triple("Asking $first", "Sending your request to $first.", null)
        error != null -> Triple("Couldn't ask $first", error, "Try again")
        !access.canSend -> Triple(
            "Can't ask yet",
            if (access.request == RequestSide.OUTGOING) {
                "You can ask $first to allow calls once they accept your message request."
            } else {
                "You can ask $first to allow calls once they allow your messages."
            },
            null
        )
        asked?.pending == true -> Triple(
            "Request sent",
            "$first hasn't allowed calls yet, so we've asked them in this chat. " +
                "You can $kind them as soon as they allow it.",
            null
        )
        asked != null -> Triple("$first said not now", "You can ask again.", "Ask again")
        else -> Triple(
            "$first hasn't allowed calls",
            "Ask $first to let you $kind them? They'll get your request in this chat.",
            "Ask"
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Paper,
        title = { Text(title, color = Ink) },
        text = { Text(body, color = if (error != null && !access.canCall && !busy) Crimson else InkMuted) },
        confirmButton = {
            when {
                busy -> CircularProgressIndicator(
                    modifier = Modifier.size(IqTheme.dimens.iconSm),
                    color = Crimson,
                    strokeWidth = IqTheme.dimens.scaled(2)
                )
                action != null -> TextButton(onClick = if (access.canCall) onCall else onAsk) {
                    Text(action, color = Crimson)
                }
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Crimson) }
            }
        },
        dismissButton = if (action != null && !busy) {
            { TextButton(onClick = onDismiss) { Text("Cancel", color = InkMuted) } }
        } else {
            null
        }
    )
}

/**
 * Confirms blocking or unblocking [name]. They are never told either way, so the
 * text says what changes for this account and nothing about what they will see.
 */
@Composable
fun BlockDialog(
    name: String,
    blocked: Boolean,
    busy: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val first = name.substringBefore(" ").ifBlank { name }
    val (title, body, action) = if (blocked) {
        Triple(
            "Unblock $first?",
            "$first will be able to message and call you again. What they sent while blocked won't arrive.",
            "Unblock"
        )
    } else {
        Triple(
            "Block $first?",
            "Their messages and calls won't reach you, and they won't see when you're online. " +
                "They won't be told. This only blocks them in IQ Message.",
            "Block"
        )
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Paper,
        title = { Text(title, color = Ink) },
        text = { Text(error ?: body, color = if (error != null) Crimson else InkMuted) },
        confirmButton = {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(IqTheme.dimens.iconSm),
                    color = Crimson,
                    strokeWidth = IqTheme.dimens.scaled(2)
                )
            } else {
                TextButton(onClick = onConfirm) {
                    Text(if (error != null) "Try again" else action, color = Crimson)
                }
            }
        },
        dismissButton = if (busy) null else {
            { TextButton(onClick = onDismiss) { Text("Cancel", color = InkMuted) } }
        }
    )
}

/**
 * "Delete all messages": asks each time whether it is for this account only or
 * for both people. [forEveryone] is null where that is not offered (a group).
 */
@Composable
fun DeleteChatDialog(
    name: String,
    busy: Boolean,
    error: String?,
    onForMe: () -> Unit,
    forEveryone: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val first = name.substringBefore(" ").ifBlank { name }
    val body = buildString {
        append("Delete every message in this chat so far?")
        if (forEveryone != null) {
            append(" \"Delete for me\" removes them only from your phones. ")
            append("\"Delete for everyone\" removes them for $first too, whoever sent them.")
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Paper,
        title = { Text("Delete all messages?", color = Ink) },
        text = { Text(error ?: body, color = if (error != null) Crimson else InkMuted) },
        confirmButton = {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(IqTheme.dimens.iconSm),
                    color = Crimson,
                    strokeWidth = IqTheme.dimens.scaled(2)
                )
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    forEveryone?.let { everyone ->
                        TextButton(onClick = everyone) { Text("Delete for everyone", color = Crimson) }
                    }
                    TextButton(onClick = onForMe) { Text("Delete for me", color = Crimson) }
                    TextButton(onClick = onDismiss) { Text("Cancel", color = InkMuted) }
                }
            }
        }
    )
}

@Composable
private fun PermissionIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .size(d.iconButton)
            .clip(CircleShape)
            .background(CrimsonTint),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.size(d.icon), tint = Crimson)
    }
}
