package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.ProfileApi
import com.iqsocial.iq_message.data.remote.ScheduledDeletion
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CanvasGrey
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.Paper
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Deleting the account: what it means, the password again, and a last "are you sure".
 *
 * `POST /v1/me/deletion`. The account is not removed on the spot - it is scheduled
 * for fifteen days later, hidden from everyone at once, and every device including
 * this one is signed out. Logging in again before the date keeps it. All of that is
 * said here before the button, because it is the one setting in the app that cannot
 * be taken back by pressing it again.
 *
 * The password is asked for even though the phone is signed in: a phone left
 * unlocked on a table should not be enough to lose somebody's account.
 *
 * Once the server has accepted it, this phone's token no longer works anyway, so
 * the screen says when the account will go and then hands over to [onDeleted],
 * which signs out properly - wiping what this account left on the phone.
 */
@Composable
fun DeleteAccountScreen(onBack: () -> Unit, onDeleted: () -> Unit) {
    SystemBarIcons(darkIcons = true)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    val scope = rememberCoroutineScope()

    var password by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var scheduled by remember { mutableStateOf<ScheduledDeletion?>(null) }

    fun send() {
        val auth = token
        if (auth.isNullOrBlank()) {
            error = "You're not signed in."
            return
        }
        sending = true
        error = null
        scope.launch {
            when (val r = ProfileApi.requestDeletion(auth, password)) {
                is ApiResult.Success -> scheduled = r.data
                is ApiResult.Failure -> error = when {
                    r.offline -> "No connection. Your account has not been deleted."
                    else -> r.message.ifBlank { "Your account could not be deleted. Try again." }
                }
            }
            sending = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(CanvasGrey)
            .imePadding()
    ) {
        ScreenHeader(title = "Delete account", onBack = onBack)

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = d.gutterTight)
                .padding(top = d.gapMd, bottom = d.gapXl)
                .navigationBarsPadding()
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(d.radiusLg))
                    .background(Paper)
                    .padding(d.gapLg)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(IqIcons.Trash, null, Modifier.size(d.icon), tint = Crimson)
                    Spacer(Modifier.width(d.gapSm))
                    Text(
                        "IQ Social & IQ Message",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink
                    )
                }
                Spacer(Modifier.height(d.gapMd))
                listOf(
                    "Your account will be permanently deleted after 15 days across both IQ Social and IQ Message.",
                    "Right away, you'll be signed out on all devices and nobody can find or see your profile.",
                    "Changed your mind? Log back in with your phone number and password within 15 days to keep your account.",
                    "After 15 days, your name, phone number, photos, password, and all unused Reward Points will be permanently erased. Messages you've already sent will stay in other people's chats as \"Deleted account\"."
                ).forEach { line ->
                    Row(Modifier.padding(vertical = d.gapXs)) {
                        Text("•", style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                        Spacer(Modifier.width(d.gapSm))
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                    }
                }
            }

            Spacer(Modifier.height(d.gapLg))
            AuthField(
                label = "Password",
                value = password,
                onValueChange = {
                    password = it.take(128)
                    error = null
                },
                placeholder = "Your password, to confirm",
                isPassword = true,
                enabled = !sending
            )
            Spacer(Modifier.height(d.gapMd))
            AuthError(error)
            Spacer(Modifier.height(d.gapMd))
            AuthButton(
                text = "Delete my account",
                onClick = { asking = true },
                loading = sending,
                enabled = password.isNotBlank()
            )
        }
    }

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Delete your account?") },
            text = {
                Text(
                    "You'll be signed out everywhere and your account will be deleted on " +
                        dateOf(System.currentTimeMillis() + GRACE_MS) +
                        ". Log in again before then to keep it."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    send()
                }) { Text("Delete", color = Crimson, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }) { Text("Cancel") }
            }
        )
    }

    scheduled?.let { done ->
        // Not dismissable by tapping outside: this phone is already signed out on
        // the server, and the only way on is through the sign-out below.
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Account scheduled for deletion") },
            text = {
                Text(
                    "Your account will be deleted on ${dateOf(done.deleteAt)}. " +
                        "You've been signed out on every device. Log in again with your " +
                        "password before then if you want to keep it."
                )
            },
            confirmButton = {
                TextButton(onClick = onDeleted) {
                    Text("OK", color = Crimson, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

private fun dateOf(millis: Long): String =
    SimpleDateFormat("d MMMM yyyy", Locale.US).format(Date(millis))

/** The server's grace period, for the confirmation before it has answered. */
private const val GRACE_MS = 15L * 24 * 60 * 60 * 1000
