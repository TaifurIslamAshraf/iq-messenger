package com.iqsocial.iq_message.data.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.reels.ReelCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Plays voice messages, one at a time.
 *
 * Only one can be playing: starting another stops the first, which is what a thread
 * of them needs and what every messenger does.
 *
 * Streamed, not downloaded first. A long note used to be fetched whole before a
 * sound came out - a minute of voice was a long wait behind a spinner. Now it starts
 * once the first few seconds are in ([START_AFTER_MS]) and the rest keeps coming
 * while it plays.
 *
 * The media route answers a **302** to a signed link and the token must not follow
 * it, so the first hop is taken by hand ([MediaFiles.stream]) and the player is given
 * the signed link with no token - the way chat videos are played.
 *
 * Read through the media cache, keyed by message: a note played once plays again
 * from disk, without asking the server for a link at all.
 *
 * There are still three states below rather than one: those first seconds can take
 * a moment on a slow connection, and with nothing said in between a pressed play
 * button looks like a button that was never pressed.
 *
 * A note somebody sent is fetched a little way in before it is tapped at all - see
 * [prefetch] - so the tap usually finds its start already on disk and plays at once.
 */
@OptIn(UnstableApi::class)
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

    /** Where notes are fetched ahead of a tap: off the main thread, a few at a time. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warming = Semaphore(WARM_AT_ONCE)

    /** Notes already fetched ahead, or on their way, in this run of the app. */
    private val warmed = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Fetches the start of a received note - its first few seconds - and its last few
     * kilobytes into the media cache, before anybody taps it.
     *
     * The start is what the player waits for before a sound comes out
     * ([START_AFTER_MS]). The end is there because an Ogg note is measured from its
     * last page: the player reads the tail before it plays, and a tail that is not on
     * disk is a trip to the server first. With both in, a tap plays from disk and the
     * rest of the note comes down while it plays.
     *
     * Called when a note arrives - on the socket, or by push with the app closed -
     * and when its bubble is shown, which catches the ones that arrived some other
     * way. Asked twice, it fetches once. A short note is fetched whole.
     */
    fun prefetch(context: Context, token: String?, messageId: String) {
        if (token.isNullOrBlank() || messageId.isBlank()) return
        if (!warmed.add(messageId)) return
        val app = context.applicationContext
        background.launch {
            val done = runCatching { warming.withPermit { warm(app, token, messageId) } }
                .onFailure { android.util.Log.w(TAG, "Could not fetch the start of $messageId", it) }
                .getOrDefault(false)
            // Not kept as fetched, so the next sight of the bubble tries again.
            if (!done) warmed.remove(messageId)
        }
    }

    private fun warm(app: Context, token: String, messageId: String): Boolean {
        val safe = safeName(messageId)
        val old = File(app.cacheDir, "voice_$safe.audio")
        if (old.exists() && old.length() > 0) return true
        val cache = ReelCache.of(app)
        val key = cacheKey(messageId)
        if (warmEnough(cache, key)) return true

        // One source for both reads, so the signed link is asked for once.
        val source = throughCache(app, token, messageId).createDataSource()
        val uri = Uri.parse(placeholder(safe))
        readSome(source, DataSpec.Builder().setUri(uri).setKey(key).build(), HEAD_BYTES)
        // The length is known now - the first read recorded it - so the end can be
        // asked for. A server that does not say how long the file is gets no tail.
        val length = lengthOf(cache, key)
        if (length > HEAD_BYTES) {
            val from = maxOf(HEAD_BYTES, length - TAIL_BYTES)
            readSome(source, DataSpec.Builder().setUri(uri).setKey(key).setPosition(from).build(), length - from)
        }
        return true
    }

    /** Whether the start and the end of the note are both on disk already. */
    private fun warmEnough(cache: Cache, key: String): Boolean {
        val length = lengthOf(cache, key)
        if (length <= 0) return false
        val head = minOf(HEAD_BYTES, length)
        val from = maxOf(0L, length - TAIL_BYTES)
        return runCatching {
            cache.isCached(key, 0, head) && cache.isCached(key, from, length - from)
        }.getOrDefault(false)
    }

    private fun lengthOf(cache: Cache, key: String): Long =
        runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(key)) }
            .getOrDefault(C.LENGTH_UNSET.toLong())

    /** Reads up to [limit] bytes of [spec] through [source] - into the cache - and stops. */
    private fun readSome(source: DataSource, spec: DataSpec, limit: Long) {
        try {
            source.open(spec)
            val buffer = ByteArray(16 * 1024)
            var left = limit
            while (left > 0) {
                val read = source.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read == C.RESULT_END_OF_INPUT) break
                left -= read
            }
        } finally {
            // Closing part way keeps what was written: the cache commits it.
            runCatching { source.close() }
        }
    }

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
        fetch = scope.launch { open(app, cacheDir, token, messageId, at = 0L, retry = true) }
    }

    /**
     * Finds where the note can be read from and starts it there, at [at].
     *
     * [retry] is whether one failure may ask for a fresh link: the signed one
     * expires, and a long note paused or sought late can outlive it.
     */
    private suspend fun open(
        app: Context,
        cacheDir: File,
        token: String,
        messageId: String,
        at: Long,
        retry: Boolean
    ) {
        val source = sourceFor(app, cacheDir, token, messageId)
        if (source == null || !start(app, cacheDir, token, source, messageId, at, retry)) {
            fail(messageId)
        }
    }

    /** Ids that changed while they sounded: an upload's, and the message it became. */
    private val renamed = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun nameOf(messageId: String): String = renamed[messageId] ?: messageId

    /**
     * What was playing under [from] is now message [to].
     *
     * A recording can be played while it is still going up, under the only name it has
     * then. When it lands its bubble answers to another, and without this the sound
     * would go on with no bubble left to stop it.
     */
    fun rename(from: String, to: String) {
        scope.launch {
            if (playingId != from && loadingId != from) return@launch
            renamed[from] = to
            if (playingId == from) playingId = to
            if (loadingId == from) loadingId = to
        }
    }

    /** Nothing will sound: said on the bubble, and the spinner taken away. */
    private fun fail(asked: String) {
        val messageId = nameOf(asked)
        release()
        // Only while it is still ours: the id may already belong to another note.
        if (loadingId == messageId) loadingId = null
        failedId = messageId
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
     * Starts [source], and says whether it could be started.
     *
     * The note counts as playing - [playingId] set, the spinner gone - once the
     * player is ready, which is when the first seconds are in. Until then it is
     * still [loadingId], so the button keeps saying that something is coming.
     *
     * Separate from [stop] because this runs *inside* the fetch, and calling `stop()`
     * from there would cancel the very job that called it.
     */
    private fun start(
        app: Context,
        cacheDir: File,
        token: String,
        source: MediaSource,
        messageId: String,
        at: Long,
        retry: Boolean
    ): Boolean = runCatching {
        val created = ExoPlayer.Builder(app)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // Starts after a few seconds, and keeps loading the rest
                    // while it plays - a voice note is small, so all of it.
                    .setBufferDurationsMs(KEEP_AHEAD_MS, KEEP_AHEAD_MAX_MS, START_AFTER_MS, START_AFTER_MS)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .build()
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
                if (player !== created) return
                when (state) {
                    Player.STATE_READY -> nameOf(messageId).let { id ->
                        if (playingId != id) playingId = id
                        if (loadingId == id) loadingId = null
                    }

                    Player.STATE_ENDED -> stop()
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== created) return
                if (retry) {
                    // Most likely the signed link ran out: a new one, and on from
                    // where it stopped.
                    val from = created.currentPosition
                    val id = nameOf(messageId)
                    release()
                    loadingId = id
                    fetch = scope.launch {
                        open(app, cacheDir, token, id, from, retry = false)
                    }
                } else {
                    stop()
                    failedId = nameOf(messageId)
                }
            }
        })
        created.setMediaSource(source, at)
        created.prepare()
        created.playWhenReady = true
        player = created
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
     * Where the note is read from, in order of what costs least:
     *
     * - the file it was sent from, on the phone that sent it - or is still sending it;
     * - a whole file from before streaming, kept under the message's name;
     * - the media cache, for whatever of the note is in it - all of it once played,
     *   or the start and end that [prefetch] fetched;
     * - the network, for the rest, through the cache so it lands on disk as it plays.
     *
     * The signed link is only asked for when the player reaches a part that is not
     * on disk ([LinkOnOpen]): a note fetched ahead starts without waiting for it.
     */
    private suspend fun sourceFor(
        app: Context,
        cacheDir: File,
        token: String,
        messageId: String
    ): MediaSource? = withContext(Dispatchers.IO) {
        val safe = safeName(messageId)
        val here = UploadQueue.playable(messageId)?.uri
            ?: MediaFiles.sent(cacheDir, messageId)?.let(Uri::fromFile)
            ?: File(cacheDir, "voice_$safe.audio").takeIf { it.exists() && it.length() > 0 }
                ?.let(Uri::fromFile)
        if (here != null) {
            return@withContext DefaultMediaSourceFactory(DefaultDataSource.Factory(app))
                .createMediaSource(MediaItem.fromUri(here))
        }
        DefaultMediaSourceFactory(throughCache(app, token, messageId)).createMediaSource(
            MediaItem.Builder()
                .setUri(placeholder(safe))
                .setCustomCacheKey(cacheKey(messageId))
                .build()
        )
    }

    /** The media cache in front of the network, for one note. */
    private fun throughCache(app: Context, token: String, messageId: String): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(ReelCache.of(app))
            .setUpstreamDataSourceFactory(DataSource.Factory { LinkOnOpen(token, messageId) })
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /**
     * The network, with the signed link fetched only once something is read from it.
     *
     * The cache asks its upstream for nothing while what is wanted is on disk, so a
     * note that is cached - whole, or its start - plays without the first hop at all.
     * Opened on the player's loading thread, never the main one, which is why the
     * blocking wait for the link is fine here. The link is kept for this source's
     * later opens; a new source, as the retry makes, asks for a fresh one.
     */
    private class LinkOnOpen(private val token: String, private val messageId: String) : DataSource {
        private var link: MediaFiles.Stream? = null
        private var open: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            val stream = link
                ?: runBlocking { MediaFiles.stream(token, messageId) }?.also { link = it }
                ?: throw IOException("No link for voice message $messageId")
            val http = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(CONNECT_MS)
                .setReadTimeoutMs(READ_MS)
                .setDefaultRequestProperties(stream.headers)
                .createDataSource()
            open = http
            return http.open(dataSpec.buildUpon().setUri(stream.url).build())
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            open?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = open?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            open?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                open?.close()
            } finally {
                open = null
            }
        }
    }

    private fun safeName(messageId: String): String =
        messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }

    private fun cacheKey(messageId: String): String = "chat_voice_$messageId"

    /** What the player is pointed at; the real link replaces it in [LinkOnOpen]. */
    private fun placeholder(safe: String): String = "https://cached.invalid/voice/$safe"

    /** How much has to be in before the note starts: the first few seconds. */
    private const val START_AFTER_MS = 3_000

    /** Loaded ahead while it plays - more than any note, so the whole of it. */
    private const val KEEP_AHEAD_MS = 60_000
    private const val KEEP_AHEAD_MAX_MS = 15 * 60_000

    private const val CONNECT_MS = 20_000
    private const val READ_MS = 60_000

    /**
     * The start fetched ahead: more than [START_AFTER_MS] of any note - three seconds
     * is 6 KB at the 16 kbps notes are recorded at, 24 KB even at 64 kbps.
     */
    private const val HEAD_BYTES = 32L * 1024

    /** The end fetched ahead: the most an Ogg reader looks back from the end for its last page. */
    private const val TAIL_BYTES = 64L * 1024

    /** Notes fetched ahead at the same time. */
    private const val WARM_AT_ONCE = 2

    private const val TAG = "VoicePlayer"
}
