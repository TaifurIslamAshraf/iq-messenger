package com.iqsocial.iq_message.chatheads

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IQMessageTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The hint card drawn over Android's "Display over other apps" page: what to find
 * there and which switch to press, with that switch shown turning on.
 *
 * It is an activity of its own, started together with the settings page and on
 * top of it, because an app without this very permission has no other way to put
 * anything over another app's screen. It is see-through apart from the card, and
 * the first touch anywhere puts it away, leaving the settings page to use.
 */
class OverlayGuideActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // See-through bars, so the settings page's own show through unchanged.
        enableEdgeToEdge()
        noWindowAnimation()
        setContent {
            IQMessageTheme {
                OverlayGuide(onDone = { finish() })
            }
        }
    }

    /** Gone for good once out of sight: Home pressed, or the settings page left. */
    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun finish() {
        super.finish()
        noWindowAnimation()
    }

    @Suppress("DEPRECATION")
    private fun noWindowAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        fun intentFor(context: Context): Intent =
            Intent(context, OverlayGuideActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

private val CardDark = Color(0xFF2B2C30)
private val CardText = Color(0xFFF2F2F4)
private val CardMuted = Color(0xFFB9BAC0)
private val StepDot = Color(0xFF45464C)
private val SwitchOff = Color(0xFFD5D6DB)

@Composable
private fun OverlayGuide(onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    // In after the settings page has slid in, out quickly on the first touch.
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(ENTER_DELAY_MS)
        shown.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
    }
    val close: () -> Unit = {
        scope.launch {
            shown.animateTo(0f, tween(160))
            onDone()
        }
    }
    BackHandler { close() }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = close
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = shown.value
                    val grow = 0.92f + 0.08f * shown.value
                    scaleX = grow
                    scaleY = grow
                }
                .shadow(16.dp, RoundedCornerShape(22.dp))
                .clip(RoundedCornerShape(22.dp))
                .background(CardDark)
                .clickable(onClick = close)
                .padding(start = 20.dp, end = 14.dp, top = 14.dp, bottom = 20.dp)
        ) {
            Box(
                Modifier
                    .align(Alignment.End)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(StepDot),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    IqIcons.Close,
                    contentDescription = "Close",
                    tint = CardText,
                    modifier = Modifier.size(13.dp)
                )
            }
            Column(
                Modifier.padding(end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    "Allow IQ Message to display over other apps to show chat heads while using other apps.",
                    color = CardText,
                    fontSize = 18.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Medium
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GuideStep(1, "Find IQ Message")
                    GuideStep(2, "Allow IQ Message to display over other apps")
                }
                Spacer(Modifier.size(2.dp))
                SwitchRow()
            }
        }
    }
}

@Composable
private fun GuideStep(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(StepDot),
            contentAlignment = Alignment.Center
        ) {
            Text(number.toString(), color = CardMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Text(text, color = CardText, fontSize = 15.sp, lineHeight = 20.sp)
    }
}

/**
 * This app's row as the settings page draws it, its switch turning on again and
 * again under a finger.
 */
@Composable
private fun SwitchRow() {
    val loop = rememberInfiniteTransition(label = "guide")
    // 0..1 over one cycle: the finger comes down, the switch slides on, holds, resets.
    val on by loop.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = CYCLE_MS
                0f at 0
                0f at 700 using LinearEasing
                1f at 1000 using FastOutSlowInEasing
                1f at 2100
                0f at 2400
            },
            repeatMode = RepeatMode.Restart
        ),
        label = "on"
    )
    val press by loop.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = CYCLE_MS
                0f at 0
                0f at 350
                1f at 650 using FastOutSlowInEasing
                1f at 900
                0f at 1300 using FastOutSlowInEasing
            },
            repeatMode = RepeatMode.Restart
        ),
        label = "press"
    )

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(30)
        Spacer(Modifier.width(10.dp))
        Text(
            "IQ Message",
            color = Color(0xFF121214),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
        Box(Modifier.size(width = 56.dp, height = 36.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(width = 46.dp, height = 26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(lerp(SwitchOff, Crimson, on))
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .graphicsLayer { translationX = (3 + 20 * on).dp.toPx() }
                        .size(20.dp)
                        .shadow(1.dp, CircleShape)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
            Icon(
                painterResource(R.drawable.ic_tap_hand),
                contentDescription = null,
                tint = Color(0xFF121214),
                modifier = Modifier
                    .offset(x = 12.dp, y = 16.dp)
                    .size(28.dp)
                    .graphicsLayer {
                        alpha = 0.4f + 0.6f * press
                        translationY = (1f - press) * 8.dp.toPx()
                        val squeeze = 1f - 0.08f * press
                        scaleX = squeeze
                        scaleY = squeeze
                    }
            )
        }
    }
}

private const val ENTER_DELAY_MS = 450L
private const val CYCLE_MS = 2800
