package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ReportReason
import com.iqsocial.iq_message.data.remote.ReportReceipt
import com.iqsocial.iq_message.data.remote.ReportsApi
import com.iqsocial.iq_message.ui.components.HairlineDivider
import com.iqsocial.iq_message.ui.components.SheetHandle
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonTint
import com.iqsocial.iq_message.ui.theme.FieldGrey
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkFaint
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.Paper
import kotlinx.coroutines.launch

/** What is being reported: one message, or a person. [name] is the person either way. */
sealed interface ReportSubject {
    val name: String

    data class Message(val messageId: String, override val name: String) : ReportSubject
    data class Person(val uid: String, override val name: String) : ReportSubject
}

/**
 * Reporting a message or a person, without leaving the app.
 *
 * Three steps in one sheet: why, a few words and what will be shared, then the
 * receipt. Child safety comes first in the list and says what to do if a child is
 * in danger now, because a report is reviewed later and an emergency cannot wait
 * for that.
 *
 * [onReported] runs as soon as the server accepts, while the receipt is still on
 * screen, so a message the server hid is gone from the thread behind it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportSheet(
    subject: ReportSubject,
    token: String?,
    onReported: (ReportReceipt) -> Unit,
    onDismiss: () -> Unit
) {
    val d = IqTheme.dimens
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var note by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<ReportReceipt?>(null) }

    fun send(chosen: ReportReason) {
        val auth = token ?: return
        sending = true
        error = null
        scope.launch {
            val result = when (subject) {
                is ReportSubject.Message -> ReportsApi.reportMessage(auth, subject.messageId, chosen, note)
                is ReportSubject.Person -> ReportsApi.reportPerson(auth, subject.uid, chosen, note)
            }
            when (result) {
                is ApiResult.Success -> {
                    receipt = result.data
                    onReported(result.data)
                }
                is ApiResult.Failure ->
                    error = if (result.offline) "No connection. Your report wasn't sent; try again." else result.message
            }
            sending = false
        }
    }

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
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = d.gapXl)
        ) {
            val done = receipt
            val chosen = reason
            when {
                done != null -> ReportDone(subject, done, onDismiss)
                chosen == null -> ReasonList(subject) { reason = it }
                else -> ReportForm(
                    subject = subject,
                    reason = chosen,
                    note = note,
                    onNote = { note = it.take(ReportsApi.NOTE_LIMIT) },
                    sending = sending,
                    error = error,
                    onBack = {
                        reason = null
                        error = null
                    },
                    onSend = { send(chosen) }
                )
            }
        }
    }
}

@Composable
private fun ReasonList(subject: ReportSubject, onPick: (ReportReason) -> Unit) {
    val d = IqTheme.dimens
    SheetTitle(
        when (subject) {
            is ReportSubject.Message -> "Report message"
            is ReportSubject.Person -> "Report ${subject.name}"
        }
    )
    Text(
        "Why are you reporting this?",
        style = MaterialTheme.typography.bodyMedium,
        color = InkMuted,
        modifier = Modifier.padding(horizontal = d.gutter)
    )
    Spacer(Modifier.height(d.gapMd))
    SectionLabel("Child safety")
    ReportReason.entries.filter { it.childSafety }.forEach { ReasonRow(it, onPick) }
    Spacer(Modifier.height(d.gapSm))
    SectionLabel("Other problems")
    ReportReason.entries.filterNot { it.childSafety }.forEach { ReasonRow(it, onPick) }
}

@Composable
private fun ReportForm(
    subject: ReportSubject,
    reason: ReportReason,
    note: String,
    onNote: (String) -> Unit,
    sending: Boolean,
    error: String?,
    onBack: () -> Unit,
    onSend: () -> Unit
) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = d.gapXs, end = d.gutter, top = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(d.radiusMd))
                .clickable(enabled = !sending, onClick = onBack)
                .padding(d.gapSm)
        ) { Icon(IqIcons.ArrowBack, "Back to reasons", Modifier.size(d.icon), tint = Ink) }
        Text(
            reason.label,
            style = MaterialTheme.typography.titleLarge,
            color = Ink,
            modifier = Modifier.weight(1f)
        )
    }
    Spacer(Modifier.height(d.gapMd))
    if (reason.childSafety) EmergencyNote()

    Column(Modifier.padding(horizontal = d.gutter)) {
        NoteField(note, onNote, enabled = !sending)
        Spacer(Modifier.height(d.gapMd))
        Text(sharedWith(subject), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
        if (reason.childSafety && subject is ReportSubject.Message) {
            Spacer(Modifier.height(d.gapSm))
            Text(
                "We'll also hide this message from your chat.",
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted
            )
        }
        error?.let {
            Spacer(Modifier.height(d.gapMd))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Crimson)
        }
        Spacer(Modifier.height(d.gapLg))
        SheetButton("Send report", enabled = !sending, busy = sending, onClick = onSend)
    }
}

@Composable
private fun ReportDone(subject: ReportSubject, receipt: ReportReceipt, onDone: () -> Unit) {
    val d = IqTheme.dimens
    SheetTitle(if (receipt.alreadyReported) "You've already reported this" else "Thanks for telling us")
    Column(Modifier.padding(horizontal = d.gutter)) {
        Text(
            if (receipt.alreadyReported) "We're reviewing it. ${subject.name} won't know you reported them."
            else "We'll review your report. ${subject.name} won't know you reported them.",
            style = MaterialTheme.typography.bodyLarge,
            color = Ink
        )
        if (receipt.hiddenMessageId != null) {
            Spacer(Modifier.height(d.gapSm))
            Text("The message has been hidden from your chat.", style = MaterialTheme.typography.bodyLarge, color = Ink)
        }
    }
    Spacer(Modifier.height(d.gapMd))
    if (receipt.childSafety) EmergencyNote()
    Column(Modifier.padding(horizontal = d.gutter)) {
        Spacer(Modifier.height(d.gapSm))
        SheetButton("Done", enabled = true, busy = false, onClick = onDone)
    }
}

/** The one thing a report can't do: help a child who is in danger right now. */
@Composable
private fun EmergencyNote() {
    val d = IqTheme.dimens
    Row(
        Modifier
            .padding(horizontal = d.gutter)
            .padding(bottom = d.gapMd)
            .fillMaxWidth()
            .clip(RoundedCornerShape(d.radiusLg))
            .background(CrimsonTint)
            .padding(d.gapMd),
        verticalAlignment = Alignment.Top
    ) {
        Icon(IqIcons.Shield, null, Modifier.size(d.iconSm), tint = Crimson)
        Spacer(Modifier.width(d.gapSm))
        Text(
            "If a child is in immediate danger, contact your local emergency services now.",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun NoteField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = d.scaled(96))
            .clip(RoundedCornerShape(d.radiusLg))
            .background(FieldGrey)
            .padding(d.gapMd)
    ) {
        if (value.isEmpty()) {
            Text("Tell us more (optional)", style = MaterialTheme.typography.bodyLarge, color = InkFaint)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
            cursorBrush = SolidColor(Crimson),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SheetTitle(text: String) {
    val d = IqTheme.dimens
    Text(
        text,
        style = MaterialTheme.typography.headlineMedium,
        color = Ink,
        modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapMd)
    )
}

@Composable
private fun SectionLabel(text: String) {
    val d = IqTheme.dimens
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = InkMuted,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapSm)
    )
}

@Composable
private fun ReasonRow(reason: ReportReason, onPick: (ReportReason) -> Unit) {
    val d = IqTheme.dimens
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onPick(reason) }
            .padding(horizontal = d.gutter, vertical = d.gapMd),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(d.gapMd)
    ) {
        Text(reason.label, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
        Icon(IqIcons.ChevronRight, null, Modifier.size(d.iconSm), tint = InkFaint)
    }
    HairlineDivider()
}

@Composable
private fun SheetButton(label: String, enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(if (enabled || busy) Crimson else InkFaint)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = d.gapMd),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(d.iconSm), color = Color.White, strokeWidth = d.scaled(2))
        } else {
            Text(label, style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** What the server keeps, said before the report is sent rather than after. */
private fun sharedWith(subject: ReportSubject): String = when (subject) {
    is ReportSubject.Message ->
        "IQ Message will receive this message and the 10 before it, including photos and files, " +
            "so we can review it. ${subject.name} won't know you reported them."
    is ReportSubject.Person ->
        "IQ Message will receive your last 20 messages with ${subject.name}, including photos and files, " +
            "so we can review them. ${subject.name} won't know you reported them."
}
