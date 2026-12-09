package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.BlocksApi
import com.iqsocial.iq_message.data.remote.ChatPerson
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkFaint
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.Paper
import kotlinx.coroutines.launch

/**
 * Everyone this account blocked in IQ Message, each with an Unblock button. Read
 * when the sheet opens; nothing here is kept between openings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedPeopleSheet(token: String?, onDismiss: () -> Unit) {
    val d = IqTheme.dimens
    val scope = rememberCoroutineScope()
    val people = remember { mutableStateListOf<ChatPerson>() }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var unblocking by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(token, attempt) {
        val auth = token ?: run {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        when (val r = BlocksApi.list(auth)) {
            is ApiResult.Success -> {
                people.clear()
                people.addAll(r.data)
            }
            is ApiResult.Failure -> error = r.message.ifBlank { "Couldn't load the people you blocked." }
        }
        loading = false
    }

    fun unblock(person: ChatPerson) {
        val auth = token ?: return
        if (unblocking != null) return
        unblocking = person.uid
        error = null
        scope.launch {
            when (val r = BlocksApi.unblock(auth, person.uid)) {
                is ApiResult.Success -> {
                    people.removeAll { it.uid == person.uid }
                    ChatRepository.invalidate()
                }
                is ApiResult.Failure -> error = r.message.ifBlank { "Couldn't unblock them." }
            }
            unblocking = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Paper
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Text(
                "Blocked people",
                style = MaterialTheme.typography.titleLarge,
                color = Ink,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = d.gutter)
            )
            Spacer(Modifier.size(d.gapXs))
            Text(
                "They can't message or call you here, and they aren't told. This list is only for IQ Message.",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                modifier = Modifier.padding(horizontal = d.gutter)
            )
            Spacer(Modifier.size(d.gapMd))

            error?.let { message ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = d.gutter, vertical = d.gapSm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Crimson,
                        modifier = Modifier.weight(1f)
                    )
                    if (people.isEmpty()) {
                        Text(
                            "Try again",
                            style = MaterialTheme.typography.titleMedium,
                            color = Crimson,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { attempt++ }
                                .padding(horizontal = d.gapMd, vertical = d.gapSm)
                        )
                    }
                }
            }

            when {
                loading && people.isEmpty() -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = d.gapXxl),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(d.icon),
                        color = Crimson,
                        strokeWidth = d.scaled(2)
                    )
                }

                people.isEmpty() && error == null -> Text(
                    "You haven't blocked anyone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = d.gutter, vertical = d.gapXxl)
                )

                else -> LazyColumn(
                    Modifier.heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.Top
                ) {
                    items(people, key = { it.uid }) { person ->
                        BlockedRow(
                            person = person,
                            busy = unblocking == person.uid,
                            enabled = unblocking == null,
                            onUnblock = { unblock(person) }
                        )
                    }
                }
            }
            Spacer(Modifier.size(d.gapLg))
        }
    }
}

@Composable
private fun BlockedRow(person: ChatPerson, busy: Boolean, enabled: Boolean, onUnblock: () -> Unit) {
    val d = IqTheme.dimens
    val avatarPerson = remember(person) {
        Person(
            id = person.uid,
            name = person.fullname.ifBlank { "Unknown" },
            handle = "",
            photo = person.profilePicture
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = d.gutter, vertical = d.gapSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(person = avatarPerson, size = d.avatarMd)
        Spacer(Modifier.width(d.gapMd))
        Text(
            avatarPerson.name,
            style = MaterialTheme.typography.titleMedium,
            color = Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(d.gapSm))
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(d.iconSm),
                color = Crimson,
                strokeWidth = d.scaled(2)
            )
        } else {
            Text(
                "Unblock",
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) Crimson else InkFaint,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onUnblock)
                    .padding(horizontal = d.gapMd, vertical = d.gapSm)
            )
        }
    }
}
