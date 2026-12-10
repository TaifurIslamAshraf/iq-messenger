package com.iqsocial.iq_message.data.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.remote.MessengerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Plays voice messages, one at a time.
 *
 * Only one can be playing: starting another stops the first, which is what a thread
 * of them needs and what every messenger does.
 *
 * The bytes are fetched to the cache first rather than streamed, because the media
 * route answers a **302** to a signed link and the token must not follow it —
 * `MediaPlayer` given the original URL would carry the header across.
 *
 * Fetching first is also why there are three states below rather than one. A note
 * that is not on this phone yet does not begin at the first tap; it begins when it
 * has arrived, and on a slow connection those are seconds apart. With nothing said
 * in between, a pressed play button looks like a button that was never pressed.
 */
object VoicePlayer {

    /** The message currently playing, so its bubble can show a stop control. */
    var playingId by mutableStateOf<String?>(null)
        private set

    /**
     * The message whose audio is on its way down.
     *
     * Read by the bubble to put a spinner where the play button was. Held here and
     * not in the bubble for the same reason [playingId] is: the row is recomposed,
     * recycled and scrolled away while the fetch is still running, and a flag that
     * lived in the row would go with it.
     */
    var loadingId by mutableStateOf<String?>(null)
        private set

    /**
     * The message whose last tap did not end in sound.
     *
     * A fetch that fails is otherwise completely silent — the spinner stops and
     * nothing plays, which from the outside is the same as a tap that never
     * registered. Cleared by the next tap, so the mark answers one attempt rather
     * than standing as a permanent verdict on the message.
     */
    var failedId by mutableStateOf<String?>(null)
        private set

    /**
     * How far through the playing message, from 0 to 1.
     *
     * Kept here with [playingId] and for the same reason: the bubble it belongs to
     * is a row in a list that is recomposed and recycled while the sound carries
     * on. Zero whenever nothing is playing, so a bubble has nothing to remember
     * when the message stops.
     *
     * Polled rather than reported, because `MediaPlayer` has no callback for it.
     * Twenty times a second is smooth at this size - the wave is a row of 3dp bars,
     * and the cursor only has to land on the right one.
     */
    var progress by mutableFloatStateOf(0f)
        private set

    /**
     * ExoPlayer, not `MediaPlayer`. Voice notes are Opus in Ogg now, and the
     * platform player only reads that from Android 10 on - a note sent from a new
     * phone was silence on an Android 9 one. ExoPlayer brings its own Ogg reader,
     * so every note plays on every phone, the older AAC ones included.
     */
    private var player: ExoPlayer? = null

    /** The poll, which lives exactly as long as the sound does. */
    private var ticker: Job? = null

    /**
     * The fetch runs here, in the player's own scope, not the caller's.
     *
     * The bubble that asks for it is a row in a `LazyColumn`, and its
     * `rememberCoroutineScope` is cancelled the moment that row leaves the viewport:
     * a download started and then scrolled past died halfway, with nothing to say so.
     * What has to outlive the row is owned by what outlives the row.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fetch: Job? = null

    /**
     * One control, so one tap means whichever of its three things applies: stop what
     * is playing, abandon what is being fetched, or start this one.
     *
     * The middle case is deliberately a cancel and not a second attempt. Two taps on
     * a slow note used to start two downloads of the same message into the same path,
     * each writing over the other.
     */
    fun toggle(context: Context, token: String?, messageId: String) {
        val app = context.applicationContext
        val cacheDir = app.cacheDir
        if (playingId == messageId || loadingId == messageId) {
            stop()
            return
        }
        stop()
        // No token is a reason it cannot play, so it is shown as one rather than
        // swallowed — this is where a tap lands after the session has gone.
        if (token.isNullOrBlank()) {
            failedId = messageId
            return
        }

        failedId = null
        loadingId = messageId
        fetch = scope.launch {
            try {
                val file = cache(cacheDir, token, messageId)
                if (file == null || !start(app, file, messageId)) failedId = messageId
            } finally {
                // Only while it is still ours: by the time a cancelled fetch reaches
                // here, the id may already belong to the note tapped instead.
                if (loadingId == messageId) loadingId = null
            }
        }
    }

    fun stop() {
        fetch?.cancel()
        fetch = null
        loadingId = null
        release()
    }

    /**
     * Moves to [fraction] of the way through, if this is the note that is sounding.
     *
     * [progress] is set at once rather than left to the next poll, so the wave is
     * already where the finger left it and does not flick back for a moment first.
     */
    fun seek(messageId: String, fraction: Float) {
        if (playingId != messageId) return
        val sound = player ?: return
        val total = sound.duration
        if (total == C.TIME_UNSET || total <= 0) return
        val to = fraction.coerceIn(0f, 1f)
        sound.seekTo((total * to).toLong())
        progress = to
    }

    /**
     * Starts the file, and says whether there is sound.
     *
     * Separate from [stop] because this runs *inside* the fetch, and calling `stop()`
     * from there would cancel the very job that called it.
     */
    private fun start(context: Context, file: File, messageId: String): Boolean = runCatching {
        val created = ExoPlayer.Builder(context).build()
        created.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus = */ true
        )
        // Not inside an `apply` on the player: an unqualified stop() in there
        // would be the player's own, which halts the audio but never clears
        // playingId - and the bubble would keep its stop icon for ever.
        created.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && player === created) stop()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== created) return
                val id = playingId
                stop()
                failedId = id
            }
        })
        created.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        created.prepare()
        created.playWhenReady = true
        player = created
        playingId = messageId
        watch(created)
    }.isSuccess.also { if (!it) release() }

    /**
     * Follows the playing head until the sound ends or is stopped.
     *
     * The duration is read once: it does not change, and asking a `MediaPlayer`
     * twenty times a second for something fixed is twenty needless calls into
     * native code. A file that reports no duration - some recordings do - simply
     * has no progress to show, which is better than dividing by zero.
     */
    private fun watch(sound: ExoPlayer) {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive && player === sound) {
                // Asked each time: ExoPlayer learns the length once it has read
                // the file, a moment after it starts, and answers TIME_UNSET until
                // then. Cheap to ask - it is not a call into native code.
                val total = sound.duration
                if (total != C.TIME_UNSET && total > 0) {
                    progress = (sound.currentPosition.toFloat() / total).coerceIn(0f, 1f)
                }
                delay(50)
            }
        }
    }

    /** Tears down the player alone, leaving the queue of work to its owner. */
    private fun release() {
        ticker?.cancel()
        ticker = null
        progress = 0f
        player?.let { p ->
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        player = null
        playingId = null
    }

    /**
     * Downloads once and keeps it: replaying should not fetch again.
     *
     * Named after the message, not by `createTempFile`, which hands back a *new*
     * random file every call - the existence check below could never pass, so every
     * play re-downloaded and left another copy behind.
     */
    private suspend fun cache(cacheDir: File, token: String, messageId: String): File? =
        withContext(Dispatchers.IO) {
            val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            val target = File(cacheDir, "voice_$safe.audio")
            if (target.exists() && target.length() > 0) return@withContext target

            val attempt = runCatching {
                val first = (URL("${MessengerConfig.BASE_URL}/v1/messages/$messageId/media")
                    .openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false        // the token stops here
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val location = try {
                    when (first.responseCode) {
                        in 300..399 -> first.getHeaderField("Location")
                        in 200..299 -> {
                            first.inputStream.use { input ->
                                target.outputStream().use { out -> input.copyTo(out) }
                            }
                            return@runCatching target
                        }
                        else -> null
                    }
                } finally {
                    first.disconnect()
                }
                if (location.isNullOrBlank()) return@runCatching null

                val second = (URL(location).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                }
                try {
                    if (second.responseCode in 200..299) {
                        second.inputStream.use { input ->
                            target.outputStream().use { out -> input.copyTo(out) }
                        }
                        target
                    } else {
                        null
                    }
                } finally {
                    second.disconnect()
                }
            }

            val got = attempt.getOrNull()
            // A half-written file would be cached as if it were whole.
            if (got == null) target.delete()
            // `runCatching` catches cancellation as well, and a cancelled fetch
            // reported as a plain failure would mark the note unplayable for having
            // been abandoned. The file is dealt with above; this only has to go on.
            (attempt.exceptionOrNull() as? CancellationException)?.let { throw it }
            got
        }
}
