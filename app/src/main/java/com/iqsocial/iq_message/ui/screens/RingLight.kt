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

    /** How much of the screen is light, 0 (a thin rim) to 1 (a small window). */
    var strength by mutableFloatStateOf(DEFAULT_STRENGTH)

    const val DEFAULT_STRENGTH = 0.5f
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
 * The light itself: white everywhere but an oval in the middle.
 *
 * Drawn off-screen and then cut, so the oval is a real hole showing the call
 * beneath rather than a dark shape painted over it. Takes no touches, so a tap on
 * the white still reaches the picture and puts the controls away as usual.
 */
@Composable
fun RingLightOverlay(strength: Float, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    ) {
        val s = strength.coerceIn(0f, 1f)
        drawRect(LIGHT_COLOUR)
        val holeW = size.width * (0.92f - 0.5f * s)
        val holeH = size.height * (0.78f - 0.42f * s)
        // A rounded rectangle rather than an oval. An oval this tall is mostly
        // curve: it cut the call down to a narrow egg and filled its corners
        // with white. Softly rounded corners keep the window the shape of the
        // picture inside it.
        val corner = minOf(holeW, holeH) * HOLE_ROUNDING
        drawRoundRect(
            color = Color.Black,
            topLeft = Offset((size.width - holeW) / 2f, (size.height - holeH) / 2f),
            size = Size(holeW, holeH),
            cornerRadius = CornerRadius(corner, corner),
            blendMode = BlendMode.Clear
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

/** Slightly warm, the way a ring light is: pure white on a face reads cold and blue. */
private val LIGHT_COLOUR = Color(0xFFFFF7EE).copy(alpha = 0.8f)

/** How round the window's corners are, as a share of its shorter side. */
private const val HOLE_ROUNDING = 0.16f

/** Below this the switch is offered. */
private const val DARK_BELOW_LUX = 15f

/** Above this it goes away again - unless the light is already on. */
private const val LIGHT_ABOVE_LUX = 40f
