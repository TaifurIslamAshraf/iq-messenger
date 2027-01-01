package com.iqsocial.iq_message.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import com.iqsocial.iq_message.data.call.CallEngine
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.track.VideoTrack
// LiveKit ships WebRTC repackaged under its own name, so this is not org.webrtc:
// the platform classes and the SDK's would otherwise clash in one app.
import kotlinx.coroutines.delay
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.VideoSink

/**
 * One video track, drawn.
 *
 * `TextureViewRenderer` from the SDK itself rather than the separate Compose
 * components artifact: this is the only thing that would have been used out of it,
 * and the renderer is the piece that artifact wraps anyway.
 *
 * Two things here are easy to leave out and silent when missing:
 *
 * - **The renderer is initialised against the room**, because it needs the room's
 *   EGL context - the same one the decoder draws into. Without it the view stays
 *   black and nothing is logged.
 * - **The track is attached to the renderer and detached again.** A renderer that is
 *   never attached shows nothing; one that is never detached goes on decoding frames
 *   into a view that has gone.
 */
@Composable
fun CallVideo(
    track: VideoTrack?,
    modifier: Modifier = Modifier,
    /**
     * Fill or fit.
     *
     * Filling, because a call is looked at rather than framed: fitting a portrait
     * picture into a phone leaves two black bars where the person should be.
     */
    fill: Boolean = true,
    /** Your own camera is drawn mirrored, as a mirror would. */
    mirror: Boolean = false,
    /** The first real frame of [track] is being drawn. Called on the main thread. */
    onPicture: () -> Unit = {}
) {
    // Made again whenever the room changes. A renderer is tied to the room it was
    // set up with, and one set up before there was any - the call screen opening
    // on Answer, ahead of the server - stayed black for the whole call.
    key(CallEngine.renderRoom) {
        RoomVideo(track, modifier, fill, mirror, onPicture)
    }
}

/**
 * The other person's camera, full screen, which keeps its last picture through a
 * reconnect.
 *
 * When their phone changes network its track is taken down and a new one comes a second
 * or two later. In between the last frame stays where it was, a little darker, and the
 * next one takes over from it - the picture pauses rather than going away and coming
 * back.
 *
 * Not for a camera that was switched off: a face left on screen after that is one its
 * owner has just put away. [standIn] covers it then, and after [HOLD_MS] of waiting, and
 * stays until there is a new frame, so the old one is never uncovered.
 */
@Composable
fun HeldCallVideo(
    track: VideoTrack?,
    /** They switched it off, as opposed to it having dropped. */
    cameraOff: Boolean,
    standIn: Brush,
    modifier: Modifier = Modifier,
    fill: Boolean = true
) {
    val room = CallEngine.renderRoom
    /** Something has been drawn in this call, so there is a last picture to speak of. */
    var had by remember(room) { mutableStateOf(false) }
    var drawn by remember(room, track) { mutableStateOf(false) }
    var covered by remember(room) { mutableStateOf(false) }
    LaunchedEffect(room, had, drawn, cameraOff) {
        when {
            drawn -> covered = false
            !had || covered -> Unit
            cameraOff -> covered = true
            else -> {
                delay(HOLD_MS)
                covered = true
            }
        }
    }
    val cover by animateFloatAsState(if (covered) 1f else 0f, tween(COVER_MS), label = "cover")
    val dim by animateFloatAsState(
        if (had && !drawn && !covered) HOLD_DIM else 0f, tween(DIM_MS), label = "hold"
    )
    Box(modifier) {
        CallVideo(
            track = track,
            modifier = Modifier.fillMaxSize(),
            fill = fill,
            onPicture = {
                drawn = true
                had = true
            }
        )
        if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
        if (cover > 0f) Box(Modifier.fillMaxSize().alpha(cover).background(standIn))
    }
}

/** How long a dropped picture is held before the stand-in takes its place. */
private const val HOLD_MS = 8_000L
private const val HOLD_DIM = 0.35f
private const val DIM_MS = 400
private const val COVER_MS = 250

/**
 * Passes on real frames only.
 *
 * As the media server lets go of a track it sends a few black frames, 8 pixels by 8, to
 * wipe the receiver's screen. Drawn, they are the black box that flashed up each time the
 * other phone changed network.
 */
private class PictureSink(
    private val renderer: TextureViewRenderer,
    private val onPicture: () -> Unit
) : VideoSink {

    private var seen = false

    override fun onFrame(frame: VideoFrame) {
        if (isBlankFrame(frame.rotatedWidth, frame.rotatedHeight)) return
        renderer.onFrame(frame)
        if (!seen) {
            seen = true
            renderer.post { onPicture() }
        }
    }
}

/** Too small to be a picture of anything: no camera or encoder here goes near this. */
internal fun isBlankFrame(width: Int, height: Int): Boolean =
    width <= BLANK_SIDE && height <= BLANK_SIDE

private const val BLANK_SIDE = 16

@Composable
private fun RoomVideo(
    track: VideoTrack?,
    modifier: Modifier,
    fill: Boolean,
    mirror: Boolean,
    onPicture: () -> Unit
) {
    var view by remember { mutableStateOf<TextureViewRenderer?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureViewRenderer(context).also { renderer ->
                CallEngine.initRenderer(renderer)
                renderer.setScalingType(
                    if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL
                    else RendererCommon.ScalingType.SCALE_ASPECT_FIT
                )
                // The SDK's "hardware scaler" stays off. On this view it scales no
                // buffer; it only squeezes the finished picture to a shape worked out
                // in whole pixels of the frame, and for a small frame that rounding is
                // a strip left bare down each side - 90 pixels for an 8 by 8 one.
                view = renderer
            }
        },
        update = {
            it.setMirror(mirror)
            // Followed, not set once: the same view goes from a face, filled, to
            // a shared screen, fitted, when the other end starts sharing.
            it.setScalingType(
                if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL
                else RendererCommon.ScalingType.SCALE_ASPECT_FIT
            )
        },
        onRelease = { runCatching { it.release() } }
    )

    DisposableEffect(track, view) {
        val renderer = view
        val sink = renderer?.let { PictureSink(it, onPicture) }
        if (track != null && sink != null) {
            runCatching { track.addRenderer(sink) }
        }
        onDispose {
            if (track != null && sink != null) {
                runCatching { track.removeRenderer(sink) }
            }
        }
    }
}
