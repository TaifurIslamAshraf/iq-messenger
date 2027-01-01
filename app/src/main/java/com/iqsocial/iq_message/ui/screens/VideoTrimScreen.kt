package com.iqsocial.iq_message.ui.screens

import android.content.Context
import android.net.Uri
import android.view.Window
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.iqsocial.iq_message.data.media.DeviceGallery
import com.iqsocial.iq_message.data.media.FilmStrip
import com.iqsocial.iq_message.data.media.ImageEditorExporter
import com.iqsocial.iq_message.data.media.MediaPreparer
import com.iqsocial.iq_message.data.media.PhotoQuality
import com.iqsocial.iq_message.data.media.VideoTrim
import com.iqsocial.iq_message.data.media.mediaItem
import com.iqsocial.iq_message.ui.components.CircleIconButton
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CallPanelSoft
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqDimens
import com.iqsocial.iq_message.ui.theme.IqTheme
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What is about to be sent, over the whole screen: where a video is cut to length, and a
 * photo drawn on, hidden in part, or cropped - see [ImageEditor].
 *
 * One tap on a tile in the tray opens it, as does anything from the system picker and
 * Next with several chosen. The picture has the screen to itself, and everything there is
 * to press floats over it. Send with nothing done to it sends it as it was picked.
 *
 * It shows all of what was chosen, photos too, because Send here sends all of it: a
 * screen that sent things it did not show would be a trap.
 *
 * It keeps nothing itself. [trims], [muted] and [edits] belong to whoever opened it, by address, so
 * moving from one to the next leaves every one as it was.
 */
@Composable
fun VideoTrimScreen(
    items: List<Uri>,
    trims: Map<Uri, VideoTrim>,
    /** The videos that go without their sound. */
    muted: Set<Uri>,
    edits: ImageEdits,
    /** Who it is going to, said beside the button that sends it. */
    recipient: String,
    onTrim: (Uri, VideoTrim?) -> Unit,
    onMute: (Uri, Boolean) -> Unit,
    /** With the file to send in place of each photo that was edited, by the photo's address. */
    onSend: (Map<Uri, Uri>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(items.first()) }
    val current = if (shown in items) shown else items.first()

    // All of them and not only the one on screen: one that cannot go stops the rest, so
    // it has to be known, and said, before Send is pressed. The one on screen first.
    val kinds by produceState<Map<Uri, Chosen>>(emptyMap(), items) {
        (listOf(shown) + items).forEach { uri ->
            if (uri in items && uri !in value) value = value + (uri to look(context, uri))
        }
    }
    // A handle that is being held has not been let go of, so where it is is not yet the
    // cut. Send pressed with another finger just then would send what was there before.
    var dragging by remember { mutableStateOf(false) }
    val blocked = items.firstOrNull { uri -> kinds[uri]?.video?.refusal(trims[uri], uri in muted) != null }

    DisposableEffect(Unit) { onDispose { FilmStrip.clear() } }

    val editor = remember { ImageEditorState() }
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    /**
     * Sends, once the edited photos have been made into files. With none it is at once.
     *
     * In this screen's own scope: closing it before they are made sends nothing.
     */
    fun send() {
        if (sending) return
        val edited = items.filter { it in edits }
        if (edited.isEmpty()) {
            onSend(emptyMap())
            return
        }
        sending = true
        failure = null
        scope.launch {
            ImageEditorExporter.export(context, edited.associateWith { edits[it].now })
                .onSuccess(onSend)
                .onFailure {
                    // Never the photo as it was: what was painted over is still in it.
                    failure = it.message
                    sending = false
                }
        }
    }

    // The dialog's own window, once it has one.
    val window = remember { mutableStateOf<Window?>(null) }

    Dialog(
        // Back puts down what is in the hand first. While a handle is held it does nothing:
        // it would close this and take the cut being made with it.
        onDismissRequest = { if (!dragging && (sending || !editor.back())) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        LightBarIcons()
        val view = LocalView.current
        SideEffect { window.value = (view.parent as? DialogWindowProvider)?.window }
        val d = IqTheme.dimens
        val density = LocalDensity.current
        val bars = WindowInsets.statusBars.union(WindowInsets.displayCutout).getTop(density)
        var footer by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val chosen = kinds[current]
            val photo = chosen != null && chosen.video == null
            // Out of the way of a sticker being carried, and of the bin it may be going to;
            // and of words being written, which have a row of their own at either end.
            // Not seen but still there, so that the photo keeps its place.
            val chrome = if (editor.carrying || editor.writing) 0f else 1f
            // By its address, so that each has a player, handles and frames of its own,
            // and the last one's are let go.
            key(current) {
                when {
                    // Its picture, for the moment it takes to read what it is.
                    chosen == null -> {
                        Poster(current)
                        TopScrim()
                    }

                    chosen.video == null -> ImageEditor(
                        current, edits, editor,
                        enabled = !sending,
                        top = bars + with(density) { topRow(d).roundToPx() },
                        bottom = footer
                    )

                    else -> VideoTrimmer(
                        current, chosen.video, trims[current],
                        muted = current in muted,
                        onDragging = { dragging = it },
                        onTrim = { onTrim(current, it) },
                        onMute = { onMute(current, it) }
                    )
                }
            }

            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .alpha(chrome)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .height(topRow(d))
                    .padding(horizontal = d.gapSm),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircleIconButton(
                    icon = IqIcons.Close,
                    contentDescription = "Close",
                    onClick = onDismiss,
                    background = Glass,
                    tint = Color.White
                )
                if (photo) ImageEditorTools(current, edits, editor, enabled = !sending)
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { footer = it.height }
                    .alpha(chrome)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                        )
                    )
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    // A photo stops above this, so there is nothing to fade out over.
                    .padding(top = if (photo) d.gapMd else d.gapXxl, bottom = d.gapMd)
            ) {
                // About whichever is being looked at, unless that one is fine and it is
                // another that is in the way.
                val problem = failure ?: kinds[current]?.video?.refusal(trims[current], current in muted)
                    ?: blocked?.let { "Item ${items.indexOf(it) + 1} is too large. Trim it to send" }
                if (problem != null) {
                    Text(
                        problem,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier
                            .padding(horizontal = d.gutterTight)
                            .padding(bottom = d.gapMd)
                            .clip(RoundedCornerShape(d.radiusSm))
                            .background(Glass)
                            .padding(horizontal = d.gapMd, vertical = d.gapSm)
                    )
                }

                if (photo) ImageEditorOptions(editor, enabled = !sending)

                if (items.size > 1) {
                    // Not while a handle is held: leaving takes the handle away before it
                    // has been let go of, and the cut with it.
                    ChosenRow(
                        items, current, trims, muted, edits,
                        enabled = !dragging && !sending && !editor.busy
                    ) { shown = it }
                }

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = d.gutterTight),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f).padding(end = d.gapMd)) {
                        if (recipient.isNotBlank()) {
                            Text(
                                recipient,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Glass)
                                    .padding(horizontal = d.gapLg, vertical = d.gapSm)
                            )
                        }
                    }
                    // Only for a photo. It says how a photo is sent and has no bearing on a
                    // video, where it would be a switch that does nothing.
                    if (photo) {
                        HdButton(enabled = !sending)
                        Spacer(Modifier.width(d.gapSm))
                    }
                    SendButton(
                        count = items.size,
                        blocked = blocked != null,
                        enabled = blocked == null && !dragging && !sending && !editor.busy,
                        busy = sending,
                        onClick = { send() }
                    )
                }
            }

            if (photo) key(current) { ImageEditorOverlay(current, edits, editor) }
        }
    }

    // After the dialog, which from Android 12 sets this back to "nothing" every time it is
    // composed again - and a window that asked for nothing is not told how tall the
    // keyboard is, so what stands on the keyboard would be behind it.
    SideEffect {
        window.value?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}

/** What floats over the picture is drawn on: dark enough to read white on, not solid. */
internal val Glass = Color.Black.copy(alpha = 0.5f)

/** The strip the round buttons at the top stand in. The timeline starts under it. */
internal fun topRow(d: IqDimens): Dp = d.touchTarget + d.gapSm

/**
 * White clock and battery, over the black.
 *
 * A dialog has a window of its own, and it comes with the dark icons of the page it was
 * opened from, which cannot be seen here. Nothing to put back: they go with the window.
 */
@Composable
private fun LightBarIcons() {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
}

/** Keeps the clock and the round buttons readable over a white picture. */
@Composable
private fun BoxScope.TopScrim() {
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent))
            )
            .statusBarsPadding()
            .height(topRow(IqTheme.dimens) * 2.6f)
    )
}

@Composable
private fun HdButton(enabled: Boolean) {
    val d = IqTheme.dimens
    val context = LocalContext.current
    LaunchedEffect(Unit) { PhotoQuality.load(context) }
    val on = PhotoQuality.hd
    Box(
        Modifier
            .size(d.touchTarget)
            .clip(CircleShape)
            .toggleable(value = on, enabled = enabled, role = Role.Switch) { PhotoQuality.set(context, it) }
            .semantics { contentDescription = "Send photos in HD" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(d.iconButton)
                .clip(CircleShape)
                .background(if (on) Crimson else Glass),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "HD",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun SendButton(
    count: Int,
    blocked: Boolean,
    enabled: Boolean,
    /** Making the files of the edited photos, which is a moment for each. */
    busy: Boolean,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    Box {
        Box(
            Modifier
                .size(d.fab)
                .clip(CircleShape)
                .background(if (blocked) CallPanelSoft else Crimson)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = if (count > 1) "Send $count items" else "Send" },
            contentAlignment = Alignment.Center
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(d.iconLg), color = Color.White, strokeWidth = d.scaled(3)
                )
            } else {
                Icon(
                    IqIcons.Send, null, Modifier.size(d.iconLg),
                    tint = Color.White.copy(alpha = if (blocked) 0.4f else 1f)
                )
            }
        }
        if (count > 1) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(d.icon)
                    .clip(CircleShape)
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = Crimson,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/** One of the things chosen. [video] is null for a photo. */
private class Chosen(val video: MediaPreparer.VideoInfo?)

private suspend fun look(context: Context, uri: Uri): Chosen =
    Chosen(
        if (MediaPreparer.isVideo(context, uri)) MediaPreparer.videoInfo(context, uri) else null
    )

/**
 * The picture there already is of [uri], at once.
 *
 * The tray has just drawn it, so it is in hand and costs nothing, and a small picture
 * stretched is much the better thing to open on than black.
 */
@Composable
private fun Poster(uri: Uri, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val picture by produceState(DeviceGallery.peekPreview(uri) ?: DeviceGallery.peek(uri), uri) {
        if (value == null) value = DeviceGallery.thumbnail(context, uri)
    }
    picture?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier.fillMaxSize()
        )
    }
}

/** Everything that is going, to move between, with what was cut, muted or drawn on marked as such. */
@Composable
private fun ChosenRow(
    items: List<Uri>,
    current: Uri,
    trims: Map<Uri, VideoTrim>,
    muted: Set<Uri>,
    edits: ImageEdits,
    enabled: Boolean,
    onOpen: (Uri) -> Unit
) {
    val d = IqTheme.dimens
    val context = LocalContext.current
    LazyRow(
        Modifier.fillMaxWidth().padding(bottom = d.gapMd),
        contentPadding = PaddingValues(horizontal = d.gutterTight),
        horizontalArrangement = Arrangement.spacedBy(d.gapSm)
    ) {
        items(items, key = { it.toString() }) { uri ->
            val thumb by produceState(DeviceGallery.peek(uri), uri) {
                if (value == null) value = DeviceGallery.thumbnail(context, uri)
            }
            val shape = RoundedCornerShape(d.radiusSm)
            Box(
                Modifier
                    .size(d.iconButtonLg)
                    .clip(shape)
                    .background(CallPanelSoft)
                    .then(
                        if (uri == current) Modifier.border(d.scaled(2), Crimson, shape) else Modifier
                    )
                    .clickable(enabled = enabled) { onOpen(uri) },
                contentAlignment = Alignment.BottomEnd
            ) {
                thumb?.let {
                    Image(
                        bitmap = it,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(if (uri == current) d.scaled(2) else d.scaled(0))
                    )
                }
                val marks = listOfNotNull(
                    (IqIcons.SpeakerOff to "Muted").takeIf { uri in muted },
                    (IqIcons.Trim to "Trimmed").takeIf { uri in trims },
                    (IqIcons.Edit to "Edited").takeIf { uri in edits }
                )
                if (marks.isNotEmpty()) {
                    Row(
                        Modifier
                            .padding(d.gapXs)
                            .clip(CircleShape)
                            .background(Crimson)
                            .padding(d.scaled(2))
                    ) {
                        marks.forEach { (icon, what) ->
                            Icon(icon, what, Modifier.size(d.iconXs), tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One video, filling the screen and playing the cut round and round, with its frames and
 * the two handles over the top of it.
 *
 * The handles are held here while they move and handed to [onTrim] when they are let go.
 * Handing over every pixel of a drag would redraw the whole screen for each.
 */
@OptIn(UnstableApi::class)
@Composable
private fun BoxScope.VideoTrimmer(
    uri: Uri,
    info: MediaPreparer.VideoInfo,
    trim: VideoTrim?,
    muted: Boolean,
    onDragging: (Boolean) -> Unit,
    onTrim: (VideoTrim?) -> Unit,
    onMute: (Boolean) -> Unit
) {
    val d = IqTheme.dimens
    val context = LocalContext.current
    val length = info.durationMs

    var start by remember { mutableLongStateOf(trim?.startMs ?: 0L) }
    var end by remember { mutableLongStateOf(trim?.endMs?.takeIf { it >= 0L } ?: length) }
    // In the original's own time, whatever part of it the player has been given.
    val playhead = remember { mutableLongStateOf(start) }

    var playing by remember { mutableStateOf(false) }
    // Stopped by a tap, as opposed to busy getting ready to go on.
    var paused by remember { mutableStateOf(false) }
    var drawn by remember { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }

    val player = remember {
        LoopPlayer(
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true
                )
                repeatMode = Player.REPEAT_MODE_ONE
            },
            uri
        )
    }

    // Heard as it will be sent, from the first moment and whether it is playing or not.
    SideEffect { player.exo.volume = if (muted) 0f else 1f }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                paused = !playWhenReady
            }

            override fun onRenderedFirstFrame() {
                drawn = true
            }

            override fun onPlayerError(error: PlaybackException) {
                broken = true
            }
        }
        player.exo.addListener(listener)
        player.loop(trim)
        onDispose {
            player.exo.removeListener(listener)
            // Released by hand: the encoder that does the cutting may be wanting the
            // very decoder a forgotten player is sitting on.
            player.exo.release()
            onDragging(false)
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.exo.pause()
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }

    LaunchedEffect(playing) {
        while (playing && isActive) {
            withFrameMillis { playhead.longValue = player.position }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = if (paused) "Play" else "Pause"
            ) { player.toggle() },
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player.exo
                    useController = false
                    // A tap is for the box around it.
                    isClickable = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    // Taking hold of a handle and letting go both change what the
                    // player is given. Without this each would flash black.
                    setKeepContentOnPlayerReset(true)
                    keepScreenOn = true
                }
            },
            onRelease = { it.player = null }
        )

        // Over the player and not behind it: until there is a frame, the player is a
        // black sheet. Faded away rather than taken, because the picture is seldom the
        // very frame the video opens on.
        val poster by animateFloatAsState(if (drawn) 0f else 1f, tween(POSTER_FADE_MS), label = "poster")
        if (poster > 0f) Poster(uri, Modifier.graphicsLayer { alpha = poster })

        if (broken) {
            Text(
                "This phone cannot show that video.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(d.radiusSm))
                    .background(Glass)
                    .padding(horizontal = d.gapMd, vertical = d.gapSm)
            )
        } else if (!drawn) {
            // Not for one that is on the phone, which is there before this is. One kept
            // in the cloud has to be fetched, and that should not look like a hang.
            val slow by produceState(false) {
                delay(SLOW_MS)
                value = true
            }
            if (slow) CircularProgressIndicator(color = Color.White.copy(alpha = 0.8f))
        }

        AnimatedVisibility(
            visible = paused && !player.scrubbing && !broken,
            enter = fadeIn(tween(ICON_IN_MS)),
            exit = fadeOut(tween(ICON_OUT_MS))
        ) {
            Box(
                Modifier
                    .size(d.scaled(68))
                    .clip(CircleShape)
                    .background(Glass),
                contentAlignment = Alignment.Center
            ) {
                // What it has just been told to do, on its way out.
                Icon(
                    if (paused) IqIcons.PlayArrow else IqIcons.Pause,
                    null,
                    Modifier.size(d.iconXl),
                    tint = Color.White
                )
            }
        }
    }

    TopScrim()

    Column(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(top = topRow(d))
    ) {
        // Nothing to drag over when the length is not known, or is already the shortest
        // there can be. It can still be looked at, muted and sent.
        val cuttable = length > VideoTrim.MIN_MS
        if (cuttable) {
            val frames by remember { FilmStrip.of(context, uri, length) }
                .let { flow -> produceState<List<ImageBitmap?>>(emptyList(), uri) { flow.collect { value = it } } }

            TrimBar(
                frames = frames,
                durationMs = length,
                start = { start },
                end = { end },
                playhead = { playhead.longValue },
                onStart = {
                    onDragging(true)
                    start = VideoTrim.moveStart(it, end)
                    playhead.longValue = start
                    player.scrubTo(start)
                },
                onEnd = {
                    onDragging(true)
                    end = VideoTrim.moveEnd(it, start, length)
                    playhead.longValue = end
                    // The last frame that is in, not the first one that is out.
                    player.scrubTo((end - LAST_FRAME_MS).coerceAtLeast(start))
                },
                onLetGo = {
                    val cut = VideoTrim.of(start, end, length)
                    onTrim(cut)
                    onDragging(false)
                    player.loop(cut)
                }
            )
        }
        Row(
            Modifier.padding(horizontal = barSide(d)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (cuttable) {
                Text(
                    "${clock(end - start)} • " +
                        megabytes(info.estimate(VideoTrim.of(start, end, length), muted)),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Glass)
                        .padding(horizontal = d.gapMd, vertical = d.gapXs)
                )
            }
            MuteButton(muted, onMute)
        }
    }
}

/** Whether the video goes with its sound. Drawn small, beside the pill, and touched large. */
@Composable
private fun MuteButton(muted: Boolean, onMute: (Boolean) -> Unit) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .size(d.touchTarget)
            .clip(CircleShape)
            .toggleable(value = muted, role = Role.Switch, onValueChange = onMute)
            .semantics { contentDescription = "Send without sound" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(d.scaled(32))
                .clip(CircleShape)
                .background(if (muted) Crimson else Glass),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (muted) IqIcons.SpeakerOff else IqIcons.Speaker,
                null, Modifier.size(d.iconSm), tint = Color.White
            )
        }
    }
}

/**
 * A player that goes round and round the cut, or stands still on a frame.
 *
 * Going round, it is given the cut alone and told to repeat, which is what makes the
 * join seamless: the next time round is made ready before this one has ended. Stood on a
 * frame it has the whole video, because a handle being dragged outwards is asking to see
 * what is not in the cut.
 */
@OptIn(UnstableApi::class)
private class LoopPlayer(val exo: ExoPlayer, private val uri: Uri) {

    /** Where in the original what the player has been given begins. */
    private var from = 0L
    private var whole = false

    var scrubbing by mutableStateOf(false)
        private set

    /** In the original's own time. */
    val position: Long get() = from + exo.currentPosition

    fun loop(trim: VideoTrim?) {
        exo.setScrubbingModeEnabled(false)
        scrubbing = false
        if (trim == null && whole) {
            exo.seekTo(0L)
        } else {
            exo.setMediaItem(trim.mediaItem(uri), 0L)
            exo.prepare()
            whole = trim == null
            from = trim?.startMs ?: 0L
        }
        exo.play()
    }

    fun scrubTo(ms: Long) {
        if (!whole) {
            exo.setMediaItem(null.mediaItem(uri), ms)
            exo.prepare()
            whole = true
            from = 0L
        }
        if (!scrubbing) {
            scrubbing = true
            // Seeks that come faster than they can be drawn are dropped in favour of the
            // newest. Without it a slow phone shows nothing until the finger stops.
            exo.setScrubbingModeEnabled(true)
        }
        exo.seekTo(ms)
    }

    fun toggle() {
        if (exo.playWhenReady) exo.pause() else exo.play()
    }
}

/** How far the timeline stands in from the sides, clear of where the back swipe begins. */
private fun barSide(d: IqDimens): Dp = d.gapXl.coerceIn(24.dp, 28.dp)

/**
 * The frames, what is outside the cut dimmed, a frame round what is in it with a handle at
 * either end, and a line where the video is.
 *
 * White, and in the brand's colour for as long as a handle is held.
 *
 * The handles stand outside the part they mark, so that at the shortest cut, where the
 * two ends are a hair apart, they are still side by side and either can be taken hold of.
 *
 * Positions are read while drawing and not while composing: they change with every frame
 * of the video, and only the lines have to be drawn again for that.
 */
@Composable
private fun TrimBar(
    frames: List<ImageBitmap?>,
    durationMs: Long,
    start: () -> Long,
    end: () -> Long,
    playhead: () -> Long,
    onStart: (Long) -> Unit,
    onEnd: (Long) -> Unit,
    onLetGo: () -> Unit
) {
    val d = IqTheme.dimens
    val handle = d.scaled(16)
    val setStart by rememberUpdatedState(onStart)
    val setEnd by rememberUpdatedState(onEnd)
    val letGo by rememberUpdatedState(onLetGo)
    var held by remember { mutableStateOf(false) }
    val side = barSide(d)
    val scope = rememberCoroutineScope()

    Box(
        Modifier
            .fillMaxWidth()
            .height(d.touchTarget)
            // From one edge of the screen to the other, and not only over the bar: a finger
            // that comes down beside a handle is after the handle, not the way back.
            .systemGestureExclusion()
            .semantics {
                contentDescription = "Trim, drag the ends to choose what is sent"
                stateDescription = "From ${clock(start())} to ${clock(end())}"
            }
            .pointerInput(durationMs) {
                val grip = handle.toPx()
                val reach = d.touchTarget.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val inset = side.toPx() + grip
                    val track = size.width - 2 * inset
                    if (track <= 0f) return@awaitEachGesture
                    fun xOf(ms: Long) = inset + track * ms / durationMs
                    // The middle of each handle, and which of the two is nearer.
                    val left = xOf(start()) - grip / 2
                    val right = xOf(end()) + grip / 2
                    val toLeft = abs(down.position.x - left)
                    val toRight = abs(down.position.x - right)
                    if (minOf(toLeft, toRight) > reach / 2 + grip / 2) return@awaitEachGesture
                    val isStart = toLeft < toRight
                    // Held by where it was touched, so it does not jump to the finger.
                    val offset = down.position.x - if (isStart) xOf(start()) else xOf(end())
                    down.consume()
                    held = true
                    var moved = false
                    try {
                        // This finger and no other. A second one, as of the hand holding the
                        // phone, would have the handle jump to it when the first is lifted.
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            // Lifted, or taken over by the system. Where it was last is where
                            // it stays: this event is not a place it was dragged to.
                            if (change == null || !change.pressed) break
                            if (!change.positionChanged()) continue
                            change.consume()
                            moved = true
                            val ms = ((change.position.x - offset - inset) / track * durationMs).toLong()
                            if (isStart) setStart(ms) else setEnd(ms)
                        }
                    } catch (e: CancellationException) {
                        // Started over in the middle of a drag, and where it got to is kept
                        // as well. Not at once: when it is the screen that is going, this
                        // goes with it, and the cut is not left behind for the next time.
                        if (moved) scope.launch { letGo() }
                        throw e
                    } finally {
                        held = false
                    }
                    if (moved) letGo()
                }
            }
            // Inside the touch area, so the bar can be slim and still be easy to take hold of.
            .padding(horizontal = side, vertical = d.scaled(3))
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = handle, vertical = d.scaled(2))
                .clip(RoundedCornerShape(d.scaled(4)))
                .background(CallPanelSoft)
        ) {
            repeat(FilmStrip.FRAMES) { i ->
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    frames.getOrNull(i)?.let {
                        Image(
                            bitmap = it,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
        // One for as long as the bar is there: it is drawn again with every video frame.
        val frame = remember { Path().apply { fillType = PathFillType.EvenOdd } }
        Canvas(Modifier.fillMaxSize()) {
            val grip = handle.toPx()
            val rail = d.scaled(2).toPx()
            val track = size.width - 2 * grip
            fun xOf(ms: Long) = grip + track * (ms.toFloat() / durationMs).coerceIn(0f, 1f)
            val left = xOf(start())
            val right = xOf(end())

            val dim = Color.Black.copy(alpha = 0.6f)
            drawRect(dim, Offset(grip, rail), Size(left - grip, size.height - 2 * rail))
            drawRect(dim, Offset(right, rail), Size(size.width - grip - right, size.height - 2 * rail))

            // Under the frame, which is as white as it is.
            val at = xOf(playhead()).coerceIn(left, right.coerceAtLeast(left))
            listOf(d.scaled(4) to Color.Black.copy(alpha = 0.35f), d.scaled(2) to Color.White)
                .forEach { (width, color) ->
                    drawLine(
                        color, Offset(at, rail), Offset(at, size.height - rail),
                        strokeWidth = width.toPx()
                    )
                }

            // The handles and the two rails are one shape: a rounded block with the part
            // that is kept cut out of the middle.
            val colour = if (held) Crimson else Color.White
            frame.rewind()
            frame.fillType = PathFillType.EvenOdd
            frame.addRoundRect(
                RoundRect(left - grip, 0f, right + grip, size.height, CornerRadius(grip / 2))
            )
            frame.addRect(Rect(left, rail, right, size.height - rail))
            drawPath(frame, colour)
            listOf(left - grip / 2, right + grip / 2).forEach { x ->
                drawLine(
                    if (held) Color.White else Color.Black.copy(alpha = 0.55f),
                    Offset(x, size.height * 0.34f),
                    Offset(x, size.height * 0.66f),
                    strokeWidth = grip / 6,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

/** `~4.5 MB`. With the wave always: how well a video packs is not known until it is done. */
internal fun megabytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024)
    return if (mb < 0.1) "~0.1 MB" else String.format(Locale.US, if (mb < 10) "~%.1f MB" else "~%.0f MB", mb)
}

/** About one frame of a 30 fps video. */
private const val LAST_FRAME_MS = 34L

private const val POSTER_FADE_MS = 140
private const val ICON_IN_MS = 120
private const val ICON_OUT_MS = 350

/** How long a video may take to show itself before it is said to be on its way. */
private const val SLOW_MS = 1_200L
