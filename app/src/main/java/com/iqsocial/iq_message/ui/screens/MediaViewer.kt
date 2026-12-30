package com.iqsocial.iq_message.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.media.GallerySaver
import com.iqsocial.iq_message.data.media.MediaCache
import com.iqsocial.iq_message.data.media.MediaFiles
import com.iqsocial.iq_message.data.media.UploadQueue
import com.iqsocial.iq_message.data.media.mediaItem
import com.iqsocial.iq_message.data.reels.ReelCache
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.IqTheme
import kotlinx.coroutines.launch
import kotlin.math.abs
/**
 * A photo or a video, filling the screen.
 *
 * The bubble shows a preview sized for a conversation - half the column wide, and
 * fetched as a thumbnail so a thread of photos is not a thread of originals. That is
 * right for reading past it and wrong for looking at it, and there was no way to do
 * the second: tapping a picture did nothing at all.
 *
 * Black, and over everything. A picture is judged against what surrounds it, and the
 * surroundings here should be nothing - not the thread it came from, and not the
 * app's own white.
 */
@Composable
fun MediaViewer(
    messageId: String,
    video: Boolean,
    /** What the bubble is already showing, so the screen is never empty first. */
    placeholder: ImageBitmap?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var saving by remember(messageId) { mutableStateOf(false) }

    fun startSave() {
        if (saving) return
        val token = SessionStore(context).token
        if (token.isNullOrBlank()) {
            Toast.makeText(context, "Could not save", Toast.LENGTH_SHORT).show()
            return
        }
        saving = true
        Toast.makeText(
            context,
            if (video) "Downloading video…" else "Saving photo…",
            Toast.LENGTH_SHORT
        ).show()
        // Not the viewer's own scope: closing the photo straight after tapping Save
        // should not cancel the save.
        val app = context.applicationContext
        GallerySaver.scope.launch {
            val ok = GallerySaver.save(app, token, messageId, video)
            saving = false
            Toast.makeText(
                app,
                when {
                    !ok -> if (video) "Could not download video" else "Could not save photo"
                    video -> "Video saved to gallery"
                    else -> "Photo saved to gallery"
                },
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Android 7-9 only; newer phones save through MediaStore without asking.
    val askStorage = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startSave()
        } else {
            Toast.makeText(
                context,
                "Storage permission is needed to save",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun onSave() {
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (GallerySaver.needsPermission &&
            ContextCompat.checkSelfPermission(context, permission) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askStorage.launch(permission)
        } else {
            startSave()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        // The dialog's own width would leave the picture in a box in the middle of a
        // dimmed screen. This is the screen.
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (video) {
                VideoStage(messageId, placeholder)
            } else {
                PhotoStage(messageId, placeholder, onDismiss)
            }

            // Last, so it stays above the picture however far that is zoomed. A soft
            // fade behind it keeps the white buttons readable over a white photo.
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                        )
                    )
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(IqTheme.dimens.gapMd),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ViewerButton(IqIcons.Close, "Close", onClick = onDismiss)
                Spacer(Modifier.weight(1f))
                // On everybody's media, whoever sent it. The sender's screenshot
                // setting blocks screenshots; it does not decide this.
                if (saving) {
                    Box(
                        Modifier.size(IqTheme.dimens.iconButton),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(IqTheme.dimens.icon),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    }
                } else {
                    ViewerButton(
                        IqIcons.Download,
                        if (video) "Download video" else "Save photo",
                        onClick = { onSave() }
                    )
                }
            }
        }
    }
}

/** A round, translucent button over the picture. */
@Composable
private fun ViewerButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(IqTheme.dimens.iconButton)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, label, Modifier.size(IqTheme.dimens.icon), tint = Color.White)
    }
}

/**
 * The photo, zoomable.
 *
 * Two gestures, because people reach for both: a pinch, and a double tap for those
 * who do not want to use two fingers. Double tap toggles rather than steps through
 * magnifications - one tap in and one tap back out is the whole interaction, and a
 * ladder of zoom levels means tapping repeatedly to escape.
 *
 * Panning is bounded to the picture. Without it a zoomed photo can be flung off the
 * screen and left there, with nothing to say which direction it went.
 *
 * It opens on the preview the bubble was drawing, and the photo itself takes its place
 * when it has been read. That one is held here and nowhere else, so it goes with this.
 */
@Composable
private fun PhotoStage(
    messageId: String,
    placeholder: ImageBitmap?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    var preview by remember(messageId) {
        mutableStateOf(MediaCache.peek(messageId) ?: placeholder)
    }
    var full by remember(messageId) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(messageId) { mutableStateOf(true) }

    LaunchedEffect(messageId, token) {
        // Only when there is nothing fit to look at meanwhile: it is far the smaller of
        // the two, and so the first to come.
        val small = if (preview?.let { !MediaCache.isTiny(it) } == true) null else launch {
            MediaCache.load(token, messageId)?.let { preview = it }
        }
        // The full file, not the thumbnail the bubble settled for.
        full = MediaCache.loadFull(token, messageId)
        small?.join()
        loading = false
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    fun clamp() {
        // How far the picture may slide is half of what sticking out past the frame
        // leaves over - beyond that an edge comes inside the screen.
        val slackX = (frame.width * (scale - 1f) / 2f).coerceAtLeast(0f)
        val slackY = (frame.height * (scale - 1f) / 2f).coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(-slackX, slackX)
        offsetY = offsetY.coerceIn(-slackY, slackY)
    }

    val shown = full ?: preview

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { frame = it }
            .pointerInput(messageId) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                    if (scale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                    clamp()
                }
            }
            .pointerInput(messageId) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offsetX = 0f
                            offsetY = 0f
                        } else {
                            scale = DOUBLE_TAP_ZOOM
                        }
                    },
                    // A tap on a picture at rest closes it, the way a full-screen
                    // photo closes everywhere. Only at rest: tapping while zoomed in
                    // is how a picture is examined, not how it is dismissed.
                    onTap = { if (abs(scale - 1f) < 0.01f) onDismiss() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (shown != null) {
            Image(
                bitmap = shown,
                contentDescription = "Photo",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
            )
        }
        if (loading && (shown == null || MediaCache.isTiny(shown))) {
            CircularProgressIndicator(color = Color.White.copy(alpha = 0.8f))
        } else if (shown == null) {
            Text(
                "Could not open that photo.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f)
            )
        }
    }
}

/**
 * The video, streamed through Media3's ExoPlayer, with its controls: play/pause, a
 * seek bar and the time.
 *
 * Streamed, so it starts as soon as the first seconds arrive rather than after the
 * whole file. The token problem that used to force a full download first - the
 * media route redirects to a signed link, and storage refuses a request that carries
 * the bearer token across - is solved before the player sees anything:
 * [MediaFiles.stream] takes the first hop itself and hands over the signed link.
 *
 * Read through [ReelCache], keyed by message rather than by link: the signed link is
 * different every time it is asked for, and keyed by that the cache would never hit.
 * A video watched once plays again from disk. A copy already on the phone - from Save,
 * or because it was sent from here, or is still being sent - is played from the file
 * instead.
 *
 * The signed link expires. If playback fails, the link is asked for once more and
 * the video carries on from where it stopped; only a second failure is shown.
 */
@OptIn(UnstableApi::class)
@Composable
private fun VideoStage(messageId: String, placeholder: ImageBitmap?) {
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    val scope = rememberCoroutineScope()
    var failed by remember(messageId) { mutableStateOf(false) }
    var loading by remember(messageId) { mutableStateOf(true) }
    var firstFrame by remember(messageId) { mutableStateOf(false) }
    var retried by remember(messageId) { mutableStateOf(false) }

    val player = remember(messageId) {
        ExoPlayer.Builder(context).build().apply {
            // Takes audio focus, so a voice note or music elsewhere stops for it.
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            playWhenReady = true
        }
    }

    fun open(at: Long) {
        scope.launch {
            // One that is still to be cut is played as it will be sent, and no more of it.
            val sending = UploadQueue.playable(messageId)
            // Nor heard, when it is going without its sound.
            player.volume = if (sending?.muted == true) 0f else 1f
            val local = sending?.let { it.trim.mediaItem(it.uri) }
                ?: MediaFiles.existing(context.cacheDir, messageId, "video_")
                    ?.let { MediaItem.fromUri(Uri.fromFile(it)) }
            val source = if (local != null) {
                DefaultMediaSourceFactory(DefaultDataSource.Factory(context))
                    .createMediaSource(local)
            } else {
                val stream = token?.let { MediaFiles.stream(it, messageId) }
                if (stream == null) {
                    failed = true
                    return@launch
                }
                val http = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(stream.headers)
                val cached = CacheDataSource.Factory()
                    .setCache(ReelCache.of(context))
                    .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context, http))
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                DefaultMediaSourceFactory(cached).createMediaSource(
                    MediaItem.Builder()
                        .setUri(stream.url)
                        .setCustomCacheKey("chat_video_$messageId")
                        .build()
                )
            }
            player.setMediaSource(source, at)
            player.prepare()
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                loading = state == Player.STATE_BUFFERING
            }

            override fun onRenderedFirstFrame() {
                firstFrame = true
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!retried) {
                    retried = true
                    loading = true
                    open(player.currentPosition)
                } else {
                    failed = true
                    loading = false
                }
            }
        }
        player.addListener(listener)
        open(0L)
        onDispose {
            player.removeListener(listener)
            // Released by hand: a player left behind holds a decoder, and the next
            // video opened is the one that silently fails.
            player.release()
        }
    }

    // Paused when the app goes to the background, not left playing behind it.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowSubtitleButton(false)
                    controllerShowTimeoutMs = CONTROLS_HIDE_MS
                    keepScreenOn = true
                }
            },
            onRelease = { it.player = null }
        )

        // The bubble's thumbnail until the first frame. Over the player, not under
        // it: the player's surface is a hole through the window, and anything drawn
        // beneath it is cut out along with the rest.
        if (!firstFrame && !failed && placeholder != null) {
            Image(
                bitmap = placeholder,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (failed) {
            Text(
                "Could not play that video.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f)
            )
        } else if (loading || !firstFrame) {
            CircularProgressIndicator(color = Color.White.copy(alpha = 0.8f))
        }
    }
}

/** How long the seek bar stays up after a tap. */
private const val CONTROLS_HIDE_MS = 2500

/** Far enough in to read small print in a photographed document. */
private const val MAX_ZOOM = 5f

/** One tap in, one tap back out. */
private const val DOUBLE_TAP_ZOOM = 2.5f
