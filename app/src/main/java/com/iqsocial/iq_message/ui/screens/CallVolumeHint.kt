package com.iqsocial.iq_message.ui.screens

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.iqsocial.iq_message.data.call.CallAudio
import com.iqsocial.iq_message.data.call.CallCenter
import com.iqsocial.iq_message.data.call.CallEngine
import com.iqsocial.iq_message.data.remote.CallStatus
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.IqTheme
import kotlinx.coroutines.delay

/**
 * A word that the call volume is turned down, when it is.
 *
 * The call has a volume of its own, apart from media and the ringer - and on the
 * earpiece and the loudspeaker apart from each other - so somebody whose music is
 * loud can still have a call they can barely hear, and nothing on the call screen
 * says why. Said, never fixed: the volume is the person's, and turning it up for
 * them in a quiet room or at their ear would be the app shouting.
 *
 * Looked at when the call is answered and whenever the sound moves between the
 * earpiece and the speaker, a moment after, once the move has taken. Gone by
 * itself after a few seconds, or as soon as the volume is turned up, or on a tap -
 * and a tap means "I know", so it is not offered again on this screen. Not on a
 * headset, which has a volume of its own that the phone does not read here.
 */
@Composable
fun LowCallVolumeHint(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val answered = CallEngine.connected && CallCenter.call?.status == CallStatus.ONGOING
    val route = CallAudio.route
    var low by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(answered, route) {
        low = false
        if (!answered || dismissed || route == CallAudio.Route.BLUETOOTH) return@LaunchedEffect
        // The volume read is the current device's; give a route change time to land.
        delay(SETTLE_MS)
        if (!callVolumeLow(context)) return@LaunchedEffect
        low = true
        var shown = 0L
        while (shown < SHOWN_MS) {
            delay(RECHECK_MS)
            shown += RECHECK_MS
            if (!callVolumeLow(context)) break
        }
        low = false
    }

    val d = IqTheme.dimens
    AnimatedVisibility(
        visible = low,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 72.dp, start = d.gapMd, end = d.gapMd)
    ) {
        Row(
            Modifier
                .widthIn(max = d.contentMaxWidth)
                .clip(RoundedCornerShape(d.radiusXl))
                .background(Color.Black.copy(alpha = 0.7f))
                .clickable {
                    low = false
                    dismissed = true
                }
                .padding(horizontal = d.gapMd, vertical = d.gapSm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(IqIcons.Speaker, null, Modifier.size(d.icon), tint = Color.White)
            Spacer(Modifier.width(d.gapSm))
            Text(
                "Call volume is low - turn it up with the volume buttons",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White
            )
            Spacer(Modifier.width(d.gapSm))
            Icon(IqIcons.Close, "Dismiss", Modifier.size(d.icon), tint = Color.White.copy(alpha = 0.7f))
        }
    }
}

/** Whether the call stream is below [LOW_FRACTION] of its range on the current device. */
private fun callVolumeLow(context: Context): Boolean {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    val max = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(0)
    if (max <= 0) return false
    val now = runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrDefault(max)
    return now < max * LOW_FRACTION
}

/** Below this share of the call volume's range is "low". */
private const val LOW_FRACTION = 0.3f

/** How long after the call is answered, or the sound moves, before the volume is read. */
private const val SETTLE_MS = 600L

/** How long the hint stays if nothing is done about it. */
private const val SHOWN_MS = 6_000L

/** How often, while it is up, the volume is read again to see if it was turned up. */
private const val RECHECK_MS = 500L
