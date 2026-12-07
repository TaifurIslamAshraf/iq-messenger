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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqTheme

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
}

/**
 * Whether it is dark around the phone, from the ambient light sensor.
 *
 * With a gap between "dark" and "light again", so a reading hovering around one
 * number does not make the switch blink in and out. A phone with no light sensor
 * cannot say, and is treated as dark: the switch is offered rather than withheld.
 */
@Composable
fun rememberDarkSurroundings(active: Boolean): Boolean {
    val context = LocalContext.current
    var dark by remember { mutableStateOf(false) }
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val light = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (sensors == null || light == null) {
            dark = true
            return@DisposableEffect onDispose { }
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val lux = event.values.firstOrNull() ?: return
                if (!dark && lux < DARK_BELOW_LUX) dark = true
                else if (dark && lux > LIGHT_ABOVE_LUX) dark = false
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { sensors.unregisterListener(listener) }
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
 * and below. The ring light raises the reading itself, so with it on, this backs
 * off by itself rather than lifting a face that is already lit.
 *
 * A phone with no light sensor gets nothing: guessing would brighten every call
 * in daylight too.
 */
@Composable
fun AutoLowLightLift(active: Boolean) {
    val context = LocalContext.current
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
                val lift = liftFor(smoothed)
                if (kotlin.math.abs(lift - CameraLook.autoLift) > 0.02f) CameraLook.setAutoLift(lift)
                // And the camera itself asked for more exposure, by the same measure.
                livekit.org.webrtc.TunedCamera2Capturer.setLowLight(lift / MAX_LIFT)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose {
            sensors.unregisterListener(listener)
            CameraLook.setAutoLift(0f)
            livekit.org.webrtc.TunedCamera2Capturer.setLowLight(0f)
        }
    }
}

private fun liftFor(lux: Float): Float {
    if (lux >= BRIGHT_LUX) return 0f
    if (lux <= DIM_LUX) return MAX_LIFT
    val span = kotlin.math.ln(BRIGHT_LUX) - kotlin.math.ln(DIM_LUX)
    return MAX_LIFT * ((kotlin.math.ln(BRIGHT_LUX) - kotlin.math.ln(lux)) / span)
}

/** At and above this, the camera needs no help. */
private const val BRIGHT_LUX = 150f

/** At and below this, the most help there is. */
private const val DIM_LUX = 8f

/** As far as the picture is lifted, which is where the old slider was usually left. */
private const val MAX_LIFT = 0.42f

/** How quickly the lift follows the sensor: slowly, so a passing hand is not a flicker. */
private const val LUX_SMOOTHING = 0.15f

/**
 * The light itself: a lit frame round the call, and a lamp at the top of it.
 *
 * Drawn to read as light rather than as white paint. Paint stops at a hard edge;
 * light spills. So the frame is solid white, and from its inner edge a soft glow
 * runs into the picture and fades. A lamp bar sits at the top of the window, as
 * bright as white goes, with a halo round it and a faint cone of light falling
 * from it - the shape a real light in front of a face would make.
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

        // Light spilling in from the frame: rings stepping inwards, each fainter
        // than the last. Rings rather than a blur, which not every phone can draw.
        val step = EDGE_GLOW_STEP.toPx()
        for (i in 0 until EDGE_GLOW_RINGS) {
            val fade = 1f - i / EDGE_GLOW_RINGS.toFloat()
            val inset = i * step + step / 2f
            val r = (corner - inset).coerceAtLeast(0f)
            drawRoundRect(
                color = GLOW_COLOUR.copy(alpha = EDGE_GLOW_ALPHA * fade * fade),
                topLeft = Offset(left + inset, top + inset),
                size = Size(holeW - 2 * inset, holeH - 2 * inset),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = step)
            )
        }

        // The lamp, its halo and the light it throws.
        // Across the whole window, short of a margin at each end.
        val barW = holeW - 2 * LAMP_MARGIN.toPx()
        val barH = LAMP_HEIGHT.toPx()
        val barTop = top + LAMP_GAP.toPx()
        val cx = size.width / 2f
        val barMid = Offset(cx, barTop + barH / 2f)

        // The light it throws: straight down from the whole bar, fading to nothing.
        val coneDepth = holeH * CONE_DEPTH
        val cone = Path().apply {
            moveTo(cx - barW / 2f, barMid.y)
            lineTo(cx + barW / 2f, barMid.y)
            lineTo(cx + barW / 2f, barMid.y + coneDepth)
            lineTo(cx - barW / 2f, barMid.y + coneDepth)
            close()
        }
        drawPath(
            cone,
            Brush.verticalGradient(
                0f to GLOW_COLOUR.copy(alpha = CONE_ALPHA),
                1f to Color.Transparent,
                startY = barMid.y,
                endY = barMid.y + coneDepth
            )
        )

        // The halo: wide and flat, the way light round a bar falls off.
        val haloR = barW * 0.6f
        withTransform({ scale(1f, HALO_FLATTEN, pivot = barMid) }) {
            drawCircle(
                Brush.radialGradient(
                    0f to GLOW_COLOUR.copy(alpha = 0.75f),
                    0.35f to GLOW_COLOUR.copy(alpha = 0.32f),
                    1f to Color.Transparent,
                    center = barMid,
                    radius = haloR
                ),
                radius = haloR,
                center = barMid
            )
        }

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

/** The light that spills from the frame and the lamp: the same white. */
private val GLOW_COLOUR = Color.White

/** How round the window's corners are. */
private val WINDOW_CORNER = 28.dp

/** The glow along the window's edge: how many rings, how wide each, how bright. */
private const val EDGE_GLOW_RINGS = 14
private val EDGE_GLOW_STEP = 2.dp
private const val EDGE_GLOW_ALPHA = 0.55f

/** The lamp: its margin at each end of the window, its thickness, and its gap from the top. */
private val LAMP_MARGIN = 20.dp
private val LAMP_HEIGHT = 9.dp
private val LAMP_GAP = 8.dp

/** How much flatter than round the lamp's halo is. */
private const val HALO_FLATTEN = 0.32f

/** The cone of light under the lamp: how far down it reaches, and how bright it starts. */
private const val CONE_DEPTH = 0.45f
private const val CONE_ALPHA = 0.16f

/** Below this the switch is offered. */
private const val DARK_BELOW_LUX = 15f

/** Above this it goes away again - unless the light is already on. */
private const val LIGHT_ABOVE_LUX = 40f
