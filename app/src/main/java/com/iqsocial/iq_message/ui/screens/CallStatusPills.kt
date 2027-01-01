package com.iqsocial.iq_message.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.iqsocial.iq_message.data.call.LineLevel
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.OnlineGreen
import kotlin.math.roundToInt

/*
 * The small things the call screens say about the line and the picture: how each side's
 * connection is doing (CallNetworkStatus), and HD on good wi-fi (CallHdMode).
 */

/* -- the line --------------------------------------------------------------------- */

/** This phone's line on a video call, in a card of its own beside the timer. */
@Composable
fun YouLineCard(level: LineLevel, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Row(
        modifier
            .glass()
            .padding(horizontal = d.scaled(7), vertical = d.scaled(3)),
        verticalAlignment = Alignment.CenterVertically
    ) { LineText("You: ", level) }
}

/**
 * The other phone's line on a video call: words on the picture with nothing behind
 * them, so they carry a shadow to be read over a bright one.
 */
@Composable
fun OtherLineText(level: LineLevel, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LineText("Other • ", level, shadowed = true)
    }
}

/** Both sides in one pill, for a voice call. Just you when [other] is null: a group. */
@Composable
fun LinePill(you: LineLevel, other: LineLevel?, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Row(
        modifier
            .shrinkToFit()
            .glass()
            .padding(horizontal = d.scaled(11), vertical = d.scaled(4)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LineText("You: ", you)
        if (other != null) {
            Spacer(Modifier.width(d.scaled(9)))
            Box(
                Modifier
                    .width(1.dp)
                    .height(d.scaled(12))
                    .background(Color.White.copy(alpha = 0.22f))
            )
            Spacer(Modifier.width(d.scaled(9)))
            LineText("Other: ", other)
        }
    }
}

@Composable
private fun LineText(who: String, level: LineLevel, shadowed: Boolean = false) {
    val d = IqTheme.dimens
    SignalBars(level, shadowed)
    Spacer(Modifier.width(d.scaled(5)))
    val style = MaterialTheme.typography.labelMedium
    Text(
        buildAnnotatedString {
            append(who)
            withStyle(SpanStyle(color = level.textColour)) { append(level.label) }
        },
        style = if (shadowed) style.copy(shadow = TEXT_SHADOW) else style,
        fontWeight = FontWeight.Medium,
        color = Color.White,
        maxLines = 1,
        softWrap = false
    )
}

/** Four bars, lit by how good the line is. They pulse while it is being put back. */
@Composable
private fun SignalBars(level: LineLevel, shadowed: Boolean) {
    val d = IqTheme.dimens
    // Made only while it is needed: an animation left running redraws for ever.
    val alpha = if (level == LineLevel.RECONNECTING) pulse() else 1f
    Canvas(Modifier.size(d.scaled(13), d.scaled(10))) {
        val gap = size.width * 0.12f
        val bar = (size.width - gap * 3) / 4
        val round = CornerRadius(bar * 0.35f, bar * 0.35f)
        repeat(4) { i ->
            val tall = size.height * (0.4f + 0.2f * i)
            val at = Offset(i * (bar + gap), size.height - tall)
            if (shadowed) {
                drawRoundRect(
                    Color.Black.copy(alpha = 0.45f),
                    at + Offset(0.7.dp.toPx(), 0.9.dp.toPx()), Size(bar, tall), round
                )
            }
            drawRoundRect(
                if (i < level.bars) level.colour.copy(alpha = alpha)
                else Color.White.copy(alpha = 0.3f),
                at, Size(bar, tall), round
            )
        }
    }
}

@Composable
private fun pulse(): Float {
    val alpha by rememberInfiniteTransition(label = "line").animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulse"
    )
    return alpha
}

private val LineLevel.bars: Int
    get() = when (this) {
        LineLevel.CHECKING -> 0
        LineLevel.GOOD, LineLevel.RECONNECTING -> 4
        LineLevel.FAIR -> 3
        LineLevel.WEAK -> 1
    }

private val LineLevel.colour: Color
    get() = when (this) {
        LineLevel.CHECKING -> Color.White
        LineLevel.GOOD -> OnlineGreen
        LineLevel.FAIR -> Color(0xFFFFC53D)
        LineLevel.WEAK -> Color(0xFFFF6B3D)
        LineLevel.RECONNECTING -> Color(0xFFFF4545)
    }

/** The word itself stays white until there is something to point at. */
private val LineLevel.textColour: Color
    get() = when (this) {
        LineLevel.CHECKING, LineLevel.GOOD -> Color.White
        LineLevel.FAIR -> Color(0xFFFFDC8A)
        LineLevel.WEAK -> Color(0xFFFFA98A)
        LineLevel.RECONNECTING -> Color(0xFFFF9C9C)
    }

private val TEXT_SHADOW = Shadow(Color.Black.copy(alpha = 0.75f), Offset(0f, 1.5f), 5f)

/* -- HD --------------------------------------------------------------------------- */

/** The one offer of HD in a call. */
@Composable
fun HdOffer(onAccept: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Row(
        modifier
            .shrinkToFit()
            .glass()
            .padding(start = d.gapMd, end = d.gapXs, top = d.gapXs, bottom = d.gapXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(IqIcons.Sparkle, null, Modifier.size(d.iconSm), tint = Crimson)
        Spacer(Modifier.width(d.gapSm))
        Text(
            "Good Wi-Fi • HD 720p",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            maxLines = 1,
            softWrap = false
        )
        Spacer(Modifier.width(d.gapMd))
        Box(
            Modifier
                .clip(CircleShape)
                .background(Crimson)
                .clickable(role = Role.Button, onClick = onAccept)
                .padding(horizontal = d.gapMd, vertical = d.scaled(7))
        ) {
            Text(
                "HD On",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                softWrap = false
            )
        }
        Box(
            Modifier
                .size(d.iconButtonSm)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                IqIcons.Close, "Dismiss",
                Modifier.size(d.iconXs), tint = Color.White.copy(alpha = 0.7f)
            )
        }
    }
}

/** HD, lit while it is on and quiet while it could be. */
@Composable
fun HdToggle(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Box(
        modifier
            .then(
                if (on) Modifier.shadow(
                    d.scaled(8), CircleShape,
                    ambientColor = Crimson, spotColor = Crimson
                ) else Modifier
            )
            .clip(CircleShape)
            .background(if (on) Crimson else Color.Black.copy(alpha = 0.45f))
            .border(1.dp, Color.White.copy(alpha = if (on) 0.45f else 0.2f), CircleShape)
            .clickable(
                onClickLabel = if (on) "Turn off HD video" else "Turn on HD video",
                role = Role.Switch,
                onClick = onClick
            )
            .padding(horizontal = d.gapMd, vertical = d.scaled(5))
    ) {
        Text(
            "HD",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = if (on) 1f else 0.65f),
            maxLines = 1
        )
    }
}

/** A word that HD has gone off by itself. */
@Composable
fun HdNotice(modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Box(
        modifier
            .glass()
            .padding(horizontal = d.gapMd, vertical = d.gapSm)
    ) {
        Text(
            "Back to standard video",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            maxLines = 1
        )
    }
}

/* -- shared ----------------------------------------------------------------------- */

/** Dark, see-through, with a hairline edge. */
private fun Modifier.glass(): Modifier = this
    .clip(CircleShape)
    .background(Color.Black.copy(alpha = 0.5f))
    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)

/**
 * As wide as it likes, drawn smaller when there is not the room.
 *
 * For one-line labels beside the self-view on a small phone, or with the system's text
 * turned up: a slightly smaller "Reconnecting..." says more than one cut off half way.
 */
internal fun Modifier.shrinkToFit(): Modifier = layout { measurable, limits ->
    val placed = measurable.measure(Constraints())
    val scale =
        if (!limits.hasBoundedWidth || placed.width <= limits.maxWidth || placed.width == 0) 1f
        else limits.maxWidth.toFloat() / placed.width
    layout((placed.width * scale).roundToInt(), (placed.height * scale).roundToInt()) {
        placed.placeWithLayer(0, 0) {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}
