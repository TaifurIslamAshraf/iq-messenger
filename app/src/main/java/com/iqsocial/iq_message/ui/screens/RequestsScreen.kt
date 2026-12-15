package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.chat.Invites
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ChatInvite
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CanvasGrey
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.FieldGrey
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.Paper
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * The Requests box: people chatting with this account in IQ Social who asked to
 * chat here. Accept opens messages both ways and goes to the chat; Decline takes
 * the request away, and the sender is never told.
 */
@Composable
fun RequestsScreen(onBack: () -> Unit, onOpenChat: (String) -> Unit) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context) }.token
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(token, Invites.version) { Invites.refresh(token) }

    LaunchedEffect(token) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (last >= info.totalItemsCount - 3) Invites.items.size else -1
        }
            .distinctUntilChanged()
            .filter { it >= 0 }
            .collect { if (Invites.canLoadMore) Invites.loadMore(token) }
    }

    fun accept(invite: ChatInvite) {
        val auth = token ?: return
        error = null
        scope.launch {
            when (val result = Invites.accept(auth, invite)) {
                is ApiResult.Success -> onOpenChat(result.data.id)
                is ApiResult.Failure -> error = result.message.ifBlank { "Couldn't accept the request." }
            }
        }
    }

    fun decline(invite: ChatInvite) {
        val auth = token ?: return
        error = null
        scope.launch {
            val result = Invites.decline(auth, invite)
            if (result is ApiResult.Failure && result.code != 404) {
                error = result.message.ifBlank { "Couldn't decline the request." }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(CanvasGrey)
    ) {
        ScreenHeader(title = "Requests", onBack = onBack)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = d.gutterTight,
                end = d.gutterTight,
                top = d.gapMd,
                bottom = d.gapXl
            )
        ) {
            item(key = "intro") {
                Text(
                    "People from IQ Social who want to chat with you here. Accept to let " +
                        "you both message each other. If you decline, they aren't told.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted
                )
                Spacer(Modifier.height(d.gapMd))
            }
            error?.let { message ->
                item(key = "error") {
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = Crimson)
                    Spacer(Modifier.height(d.gapSm))
                }
            }
            if (Invites.items.isEmpty()) {
                item(key = "empty") {
                    if (Invites.loaded) NoRequests() else RequestsLoading()
                }
            }
            items(Invites.items, key = { it.id }) { invite ->
                RequestCard(
                    invite = invite,
                    busy = Invites.answering == invite.id,
                    onAccept = { accept(invite) },
                    onDecline = { decline(invite) }
                )
                Spacer(Modifier.height(d.gapSm))
            }
            item(key = "end") { Spacer(Modifier.navigationBarsPadding()) }
        }
    }
}

@Composable
private fun RequestCard(invite: ChatInvite, busy: Boolean, onAccept: () -> Unit, onDecline: () -> Unit) {
    val d = IqTheme.dimens
    val from = invite.from
    val person = remember(from) {
        Person(id = from.uid, name = from.fullname.ifBlank { "IQ Social user" }, handle = "", photo = from.profilePicture)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(d.radiusLg))
            .background(Paper)
            .padding(d.gapMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(person = person, size = d.avatarLg)
            Spacer(Modifier.width(d.gapMd))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        person.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (from.isVerified) {
                        Spacer(Modifier.width(d.gapXs))
                        Icon(IqIcons.Verified, "Verified", Modifier.size(d.iconSm), tint = Crimson)
                    }
                }
                Text(
                    "From IQ Social · " + chatTimestamp(invite.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.height(d.gapMd))
        Row(horizontalArrangement = Arrangement.spacedBy(d.gapSm)) {
            AnswerButton("Decline", FieldGrey, Ink, busy, Modifier.weight(1f), onDecline)
            AnswerButton("Accept", Crimson, Color.White, busy, Modifier.weight(1f), onAccept)
        }
    }
}

@Composable
private fun AnswerButton(
    label: String,
    background: Color,
    content: Color,
    busy: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    Box(
        modifier
            .height(d.buttonHeight)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(background)
            .clickable(enabled = !busy, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(d.iconSm), color = content, strokeWidth = d.scaled(2))
        } else {
            Text(label, style = MaterialTheme.typography.labelLarge, color = content, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun NoRequests() {
    val d = IqTheme.dimens
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = d.gapXl),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(IqIcons.PersonAdd, null, Modifier.size(d.avatarSm), tint = InkMuted)
        Spacer(Modifier.height(d.gapSm))
        Text(
            "No requests right now",
            style = MaterialTheme.typography.bodyLarge,
            color = InkMuted,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun RequestsLoading() {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = d.gapXl),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(Modifier.size(d.icon), color = Crimson, strokeWidth = d.scaled(2))
    }
}
