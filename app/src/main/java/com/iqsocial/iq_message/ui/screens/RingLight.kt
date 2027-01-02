package com.iqsocial.iq_message.ui.screens

import com.iqsocial.iq_message.data.call.CameraLook
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqTheme
import kotlinx.coroutines.delay

/**
 * A ring light for video calls in the dark.
 *
 * A front camera in a dim room sends a grey face with noise all over it, and the
 * one light source pointed at that face is the screen the person is looking at. So
 * the screen becomes the light: everything around the middle turns white and as
 * bright as the panel goes, and the middle stays clear for the call itself. How
 * much of the screen is light is the person's to choose - more light, less picture.
 *
 * Offered, not imposed: the switch only appears when the light sensor says it is
 * dark, and nothing turns on by itself.
 */
object RingLight {

    /** How much of the screen is light, 0 (a thin rim) to 1 (a small window). Starts thin: the lamp gives much of the light. */
    var strength by mutableFloatStateOf(DEFAULT_STRENGTH)

    const val DEFAULT_STRENGTH = 0f

    /**
     * The call whose "it's dark" card has been seen or sent away, so it is not
     * offered twice in one call. Held here because the call screen comes and goes
     * during a call. The switch stays in the camera look panel either way.
     */
    var dismissedFor by mutableStateOf<String?>(null)
        private set

    fun dismissPrompt(callId: String?) {
        if (callId != null) dismissedFor = callId
    }

    /** How long the card stays if nobody touches it. */
    const val PROMPT_MS = 8_000L
}

/**
 * Whether it is dark around the phone, from the ambient light sensor.
 *
 * Dark only once it has stayed below [DARK_BELOW_LUX] for [DARK_HOLD_MS]: a hand
 * over the sensor, or the phone turned from the light, is one low reading and not
 * a dark room. With a gap between "dark" and "light again", so a reading hovering
 * around one number does not make the switch blink in and out. A phone with no
 * light sensor cannot say, and is not told it is dark.
 */
@Composable
fun rememberDarkSurroundings(active: Boolean): Boolean {
    val context = LocalContext.current
    var dark by remember { mutableStateOf(false) }
    /** The last reading was a dark one. Timed below, not by the next reading: the sensor only speaks on a change. */
    var low by remember { mutableStateOf(false) }
    LaunchedEffect(active, low) {
        if (!active || !low) return@LaunchedEffect
        delay(DARK_HOLD_MS)
        dark = true
    }
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val light = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (sensors == null || light == null) return@DisposableEffect onDispose { }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val lux = event.values.firstOrNull() ?: return
                low = lux < DARK_BELOW_LUX
                if (lux > LIGHT_ABOVE_LUX) dark = false
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose {
            sensors.unregisterListener(listener)
            low = false
            dark = false
        }
    }
    return dark
}

/**
 * Brightens the camera's picture by however dark the room is, for as long as
 * [active] - see [CameraLook.autoLift].
 *
 * By the light sensor's reading, smoothed, on a log scale: light is perceived that
 * way, and a room going from 100 to 50 lux looks about as much darker as one
 * going from 20 to 10. Nothing at [BRIGHT_LUX] and above; the most at [DIM_LUX]
 * and below.
 *
 * The most is small - [MAX_LIFT] - and smaller again, [RING_LIFT_CAP], while the
 * ring light is on: the screen is lighting the face then, and lifting the picture
 * on top of real light only lifts the grain. The cap eases between the two rather
 * than jumping, so switching the light does not flash the picture.
 *
 * A phone with no light sensor gets nothing: guessing would brighten every call
 * in daylight too.
 */
@Composable
fun AutoLowLightLift(active: Boolean, ringOn: Boolean) {
    val context = LocalContext.current
    val cap by animateFloatAsState(
        targetValue = if (ringOn) RING_LIFT_CAP else MAX_LIFT,
        animationSpec = tween(CAP_EASE_MS),
        label = "lift cap"
    )
    /** How dark the room is, 0 (fine) to 1 (very dark); below zero until the sensor speaks. */
    var darkness by remember { mutableFloatStateOf(-1f) }
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val light = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (sensors == null || light == null) return@DisposableEffect onDispose { }
        var smoothed = -1f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val lux = event.values.firstOrNull() ?: return
                smoothed = if (smoothed < 0f) lux else smoothed + (lux - smoothed) * LUX_SMOOTHING
                darkness = darknessFor(smoothed)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose {
            sensors.unregisterListener(listener)
            darkness = -1f
            CameraLook.setAutoLift(0f)
            livekit.org.webrtc.TunedCamera2Capturer.setLowLight(0f)
        }
    }
    // Applied here rather than in the listener, so the cap easing down as the ring
    // light goes on reaches the picture as it eases, not at the sensor's next word.
    LaunchedEffect(active, darkness, cap) {
        if (!active || darkness < 0f) return@LaunchedEffect
        val lift = darkness * cap
        CameraLook.setAutoLift(lift)
        // And the camera itself asked for more exposure, by the same measure: its
        // full ask at MAX_LIFT, about half of it under the ring light.
        livekit.org.webrtc.TunedCamera2Capturer.setLowLight(lift / MAX_LIFT)
    }
}

private fun darknessFor(lux: Float): Float {
    if (lux >= BRIGHT_LUX) return 0f
    if (lux <= DIM_LUX) return 1f
    val span = kotlin.math.ln(BRIGHT_LUX) - kotlin.math.ln(DIM_LUX)
    return (kotlin.math.ln(BRIGHT_LUX) - kotlin.math.ln(lux)) / span
}

/** At and above this, the camera needs no help. */
private const val BRIGHT_LUX = 120f

/** At and below this, the most help there is. */
private const val DIM_LUX = 8f

/**
 * As far as the picture is lifted. Was 0.42, which lifted the shadows' grain with
 * the face. The same number as the line [CameraLook] holds, so the two cannot part.
 */
private const val MAX_LIFT = CameraLook.MAX_AUTO_LIFT

/** As far as it is lifted while the ring light is lighting the face. */
private const val RING_LIFT_CAP = 0.16f

/** How long the cap takes to ease when the ring light is switched. */
private const val CAP_EASE_MS = 800

/** How quickly the lift follows the sensor: slowly, so a passing hand is not a flicker. */
private const val LUX_SMOOTHING = 0.15f

/**
 * The light itself: a lit frame round the call, and a lamp at the top of it.
 *
 * The light stays on the frame and the lamp, and the call inside stays clean. A
 * glow spilling inward from the edges, a halo and a cone under the lamp were tried
 * and taken out: over the picture they read as a white haze on the video, not as
 * light on the face.
 *
 * Drawn off-screen and then cut, so the window is a real hole showing the call
 * beneath rather than a dark shape painted over it. Takes no touches, so a tap on
 * the light still reaches the picture and puts the controls away as usual.
 */
@Composable
fun RingLightOverlay(strength: Float, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    ) {
        val s = strength.coerceIn(0f, 1f)
        drawRect(FRAME_COLOUR)

        // The window: a thin rim at the bottom of the slider, a small window at
        // the top of it. A little lower than centred, the way the screenshot has
        // it - more frame under the face than over it.
        val holeW = size.width * (0.96f - 0.5f * s)
        val holeH = size.height * (0.90f - 0.42f * s)
        val left = (size.width - holeW) / 2f
        val top = (size.height - holeH) * 0.42f
        val corner = WINDOW_CORNER.toPx()
        drawRoundRect(
            color = Color.Black,
            topLeft = Offset(left, top),
            size = Size(holeW, holeH),
            cornerRadius = CornerRadius(corner, corner),
            blendMode = BlendMode.Clear
        )

        // The lamp: centred, half the window's width.
        val barW = holeW * LAMP_WIDTH
        val barH = LAMP_HEIGHT.toPx()
        val barTop = top + LAMP_GAP.toPx()
        val cx = size.width / 2f
        // The bar: a solid core inside a slightly larger rim, so it reads as lit.
        drawRoundRect(
            color = FRAME_COLOUR,
            topLeft = Offset(cx - barW / 2f - barH * 0.3f, barTop - barH * 0.3f),
            size = Size(barW + barH * 0.6f, barH * 1.6f),
            cornerRadius = CornerRadius(barH, barH)
        )
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(cx - barW / 2f, barTop),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barH / 2f, barH / 2f)
        )
    }
}

/**
 * The screen as bright as it goes, for as long as the light is on.
 *
 * The window's own brightness, which the system puts back by itself when the
 * window goes - and which this puts back when the light is switched off.
 */
@Composable
fun FullBrightness(active: Boolean) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(active, activity) {
        val window = activity?.window
        if (!active || window == null) return@DisposableEffect onDispose { }
        val before = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        onDispose {
            window.attributes = window.attributes.apply {
                screenBrightness = if (before >= 0f) before
                else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }
}

/**
 * The switch, and while it is on, how much light.
 *
 * A dark pill of its own, because it has to be readable both over the call and
 * over the white the light makes.
 */
@Composable
fun RingLightControl(
    on: Boolean,
    onToggle: (Boolean) -> Unit,
    /** Sends the card away for the rest of the call. Only offered while the light is off. */
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val d = IqTheme.dimens
    Column(
        modifier
            .widthIn(max = d.contentMaxWidth)
            .clip(RoundedCornerShape(d.radiusXl))
            .background(Color.Black.copy(alpha = 0.66f))
            .padding(horizontal = d.gapMd, vertical = d.gapSm)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IqIcons.Sparkle, null, Modifier.size(d.icon), tint = Color.White)
            Spacer(Modifier.width(d.gapSm))
            Column(Modifier.weight(1f)) {
                Text(
                    "Light",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Text(
                    if (on) "Your screen is lighting your face" else "It's dark - light your face",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(d.gapSm))
            Switch(
                checked = on,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Crimson,
                    checkedBorderColor = Crimson
                )
            )
            if (!on) {
                Spacer(Modifier.width(d.gapXs))
                Box(
                    Modifier
                        .size(d.iconButtonLg)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        IqIcons.Close, "Dismiss",
                        Modifier.size(d.iconSm),
                        tint = Color.White.copy(alpha = 0.75f)
                    )
                }
            }
        }
        if (on) {
            Spacer(Modifier.height(d.gapXs))
            Slider(
                value = RingLight.strength,
                onValueChange = { RingLight.strength = it },
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Pure white, as bright as the panel goes: a flash, not a tint. */
private val FRAME_COLOUR = Color.White

/** How round the window's corners are. */
private val WINDOW_CORNER = 28.dp

/** The lamp: its share of the window's width, its thickness, and its gap from the top. */
private const val LAMP_WIDTH = 0.5f
private val LAMP_HEIGHT = 9.dp
private val LAMP_GAP = 8.dp

/** Below this, for [DARK_HOLD_MS] without a break, the switch is offered. */
private const val DARK_BELOW_LUX = 12f
private const val DARK_HOLD_MS = 2_500L

/** Above this it goes away again - unless the light is already on. */
private const val LIGHT_ABOVE_LUX = 40f
