package com.iqsocial.iq_message.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iqsocial.iq_message.data.call.CallWindow
import com.iqsocial.iq_message.data.update.AppUpdates
import com.iqsocial.iq_message.ui.theme.Crimson

/**
 * "A new version is ready" with a Restart, once Play has downloaded an update.
 *
 * Above the tab bar and the composer, so it covers neither. Closed with the cross
 * it stays away for this run of the app; the update waits, and is offered again
 * the next time the app comes to the front. Never over a call.
 */
@Composable
fun UpdateReadyBar(modifier: Modifier = Modifier) {
    var dismissed by rememberSaveable { mutableStateOf(false) }
    val show = AppUpdates.ready && !dismissed && !CallWindow.callOnScreen && !CallWindow.inPip
    AnimatedVisibility(
        visible = show,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut()
    ) {
        Row(
            Modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 12.dp, end = 12.dp, bottom = 84.dp)
                .fillMaxWidth()
                .shadow(8.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF232327))
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "A new version of IQ Message is ready",
                color = Color.White,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            Text(
                "Restart",
                color = Crimson,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { AppUpdates.restart() }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { dismissed = true },
                contentAlignment = Alignment.Center
            ) {
                Text("\u2715", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
            }
        }
    }
}
