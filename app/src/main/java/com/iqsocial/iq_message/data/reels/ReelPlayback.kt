package com.iqsocial.iq_message.data.reels

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.iqsocial.iq_message.data.remote.Reel
import java.io.File

/**
 * Where downloaded reels are kept on the phone.
 *
 * One instance for the life of the process, and that is not a style choice:
 * `SimpleCache` locks its folder, and a second one opened on the same folder throws.
 * So it is made once, here, and never released - the process ending is what closes
 * it.
 *
 * Bounded at 200 MB and trimmed oldest-first. Without a bound a cache of video is a
 * leak that happens to be on disk: every reel ever watched, kept for ever, in a
 * folder the person cannot see in any setting.
 */
@OptIn(UnstableApi::class)
object ReelCache {

    @Volatile
    private var cache: SimpleCache? = null

    fun of(context: Context): SimpleCache =
        cache ?: synchronized(this) {
            cache ?: SimpleCache(
                File(context.applicationContext.cacheDir, "reels"),
                LeastRecentlyUsedCacheEvictor(MAX_BYTES),
                StandaloneDatabaseProvider(context.applicationContext)
            ).also { cache = it }
        }

    private const val MAX_BYTES = 200L * 1024 * 1024
}

/**
 * One viewing of the reels: a small pool of players, and the reels further ahead
 * loaded onto disk.
 *
 * **Three players, not one.** With one player every swipe was a cold start: the
 * player was handed the next reel, and only then brought up a decoder, attached
 * to the new page's surface and decoded a first frame - a few hundred
 * milliseconds of black, however much of the reel was already downloaded. Now the
 * reel before, the one playing and the one after each have a player of their own,
 * attached to their own page, prepared and holding their first frame. A swipe
 * only says "play" to a player that is already showing its picture.
 *
 * Further ahead than that, Media3's `DefaultPreloadManager` loads the start of
 * the next reels - five ahead in all, a few seconds each, see [budgetFor]. The
 * players are built by the same manager and are handed its own preloaded source
 * for a reel, so what was loaded ahead is played straight from memory; it is also
 * written to [ReelCache], which is what a reel come back to reads from.
 */
@OptIn(UnstableApi::class)
class ReelSession(context: Context) {

    private val app = context.applicationContext

    /** Read on the preload thread, written on the main one. */
    @Volatile
    private var current = 0

    @Volatile
    private var budget: List<Long> = emptyList()

    /** When the reel now playing was chosen, for [listenerFor]'s timing line. */
    @Volatile
    private var chosenAt = 0L

    /**
     * How much of a reel to download ahead, by how far ahead of the playing one
     * it is.
     *
     * From the second reel on. The next one is not the preload manager's any more:
     * it has a player of its own, loading it already, and preloading it as well
     * would be downloading it twice. Everything outside the budget answers null,
     * and the preload manager then drops what it had - which keeps memory flat
     * however far somebody swipes.
     */
    private val control =
        TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> { rank ->
            val ahead = rank - current
            if (ahead <= 1) null
            else budget.getOrNull(ahead - 1)
                ?.let { DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(it) }
        }

    /**
     * One for the preload manager and every player: they share its memory, and it
     * knows which player is playing - see [ReelLoadControl].
     */
    private val loadControl = ReelLoadControl {
        (budget.firstOrNull() ?: WAITING_FALLBACK_MS) * 1_000
    }

    /**
     * Builds the preload manager and the players alike, so they share a playback
     * thread, a bandwidth estimate and track selection - which is what lets a
     * player take over a reel the manager preloaded, at the same quality, instead
     * of starting it again.
     */
    private val builder =
        DefaultPreloadManager.Builder(app, control)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cachedSource(app)))
            .setLoadControl(loadControl)

    private val preload: DefaultPreloadManager = builder.build()

    /** A player and the reel it holds, if any. */
    private class Slot(val player: ExoPlayer) {
        var reel: String? = null
        var index: Int = -1

        /** Stopped by [startNow] mid-swipe; put back to its start once at rest. */
        var rewind = false
    }

    /**
     * Which player holds which reel, for the pages to attach to.
     *
     * State, so a page recomposes onto its player the moment one is given to it.
     */
    val players = mutableStateMapOf<String, ExoPlayer>()

    /**
     * Reels whose own first frame is on their player's surface.
     *
     * A page keeps its video hidden until its reel is here. Each player now draws
     * only its own reel, so there is no other reel's frame to hide any more - but
     * a player just given a reel has nothing on its surface yet, and a hidden view
     * over black is the same black, without a flash of a stale surface first.
     */
    val ready = mutableStateMapOf<String, Boolean>()

    /**
     * Each reel's real shape - width over height, as the decoder reports it - by
     * reel id. The page sizes the video's frame from this, so the frame is the
     * reel's own shape before its first picture is drawn into it.
     */
    val ratios = mutableStateMapOf<String, Float>()

    private val slots: List<Slot> = List(POOL) { Slot(newPlayer()) }

    private fun newPlayer(): ExoPlayer =
        // The manager's builder sets the source factory and the load control too.
        builder.buildExoPlayer()
            .apply {
                // Reels loop until swiped away, which is what a reel is.
                repeatMode = Player.REPEAT_MODE_ONE
                // Takes audio focus when it plays, so a ringing call or a voice note
                // pauses it instead of playing over the top of it. Only the playing
                // player ever asks; the others are paused.
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                playWhenReady = false
                addAnalyticsListener(listenerFor(this))
                addListener(errorsFor(this))
            }

    /** Which reel a player's event is about, as its playback thread saw it. */
    private fun reelOf(eventTime: AnalyticsListener.EventTime, window: Timeline.Window): String? {
        val timeline = eventTime.timeline
        if (timeline.isEmpty || eventTime.windowIndex >= timeline.windowCount) return null
        return timeline.getWindow(eventTime.windowIndex, window).mediaItem.mediaId
    }

    private fun listenerFor(player: ExoPlayer) = object : AnalyticsListener {
        private val window = Timeline.Window()

        // Credited to the reel the frame came from, and only if this player still
        // holds that reel: a slot can be handed on while its last frame is in
        // flight.
        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long
        ) {
            val drawn = reelOf(eventTime, window) ?: return
            if (slots.any { it.player === player && it.reel == drawn }) ready[drawn] = true
        }

        /**
         * How long a reel took to start once it was swiped to, in the log as
         * `ReelTiming`: the number to look at when a reel feels slow, and whether
         * its first frame was already up when it was chosen.
         */
        override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
            if (!isPlaying || chosenAt == 0L) return
            val reel = reelOf(eventTime, window) ?: return
            val took = SystemClock.elapsedRealtime() - chosenAt
            chosenAt = 0L
            Log.i("ReelTiming", "reel $reel playing ${took}ms after it was chosen")
        }

        override fun onVideoSizeChanged(
            eventTime: AnalyticsListener.EventTime,
            videoSize: VideoSize
        ) {
            val reel = reelOf(eventTime, window) ?: return
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            ratios[reel] = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
        }
    }

    /**
     * A player that cannot get a decoder, or fails some other way.
     *
     * Three decoders at once is more than some phones have. A neighbour that fails
     * is simply stopped - it plays from cold when it is reached, as every reel used
     * to. The playing one that fails gets the neighbours' decoders: they are
     * stopped and it is tried once more.
     */
    private fun errorsFor(player: ExoPlayer) = object : Player.Listener {
        private var retried = false

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val slot = slots.firstOrNull { it.player === player } ?: return
            if (slot.index != current) {
                player.stop()
                return
            }
            if (retried) return
            retried = true
            slots.filter { it !== slot }.forEach { it.player.stop() }
            player.prepare()
        }
    }

    /** One MediaItem per reel, kept: the preload manager finds its sources by item. */
    private val items = HashMap<String, MediaItem>()

    /**
     * Tells the preload manager about every reel it does not know yet, ranked by
     * its place in the feed. Called again when a new page arrives.
     */
    fun sync(reels: List<Reel>) {
        var added = false
        reels.forEachIndexed { index, reel ->
            if (items.containsKey(reel.id)) return@forEachIndexed
            val item = MediaItem.Builder()
                .setMediaId(reel.id)
                .setUri(reel.videoUrl)
                .apply {
                    // Said outright for Cloudflare's manifests, so the player does not
                    // have to guess from the URL; anything else is left to it.
                    if (reel.videoUrl.contains(".m3u8")) setMimeType(MimeTypes.APPLICATION_M3U8)
                }
                .build()
            items[reel.id] = item
            preload.add(item, index)
            added = true
        }
        if (added) preload.invalidate()
    }

    /**
     * Plays the reel at [index], and gets the reels either side of it ready.
     *
     * The players already holding a wanted reel keep it - that is the point: the
     * one swiped to was prepared while the last one played. Only a reel nobody
     * holds is given to a player, and that player is one holding a reel that has
     * fallen out of reach.
     *
     * The reel ahead is only made ready when the data allows: with Data Saver on,
     * nothing ahead is loaded at all, as before.
     */
    fun playAt(index: Int, reels: List<Reel>) {
        val reel = reels.getOrNull(index) ?: return
        current = index
        budget = budgetFor(app)
        preload.setCurrentPlayingIndex(index)

        val wanted = buildList {
            add(index)
            if (budget.isNotEmpty() && index + 1 <= reels.lastIndex) add(index + 1)
            if (index - 1 >= 0) add(index - 1)
        }
        val wantedIds = wanted.mapNotNull { reels.getOrNull(it)?.id }.toSet()

        // Players holding nothing wanted are free to be given something else.
        val free = slots.filter { it.reel == null || it.reel !in wantedIds }.toMutableList()
        wanted.forEach { at ->
            val r = reels.getOrNull(at) ?: return@forEach
            val held = slots.firstOrNull { it.reel == r.id }
            if (held != null) {
                held.index = at
                return@forEach
            }
            val slot = free.removeFirstOrNull() ?: return@forEach
            assign(slot, r, at)
        }

        // The playing one plays; every other one waits at its first frame.
        slots.forEach { slot ->
            val player = slot.player
            if (slot.reel == reel.id) {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = true
            } else if (player.playWhenReady || slot.rewind) {
                player.playWhenReady = false
                // From the start when it is come back to, as a reel is.
                player.seekTo(0)
            }
            slot.rewind = false
        }

        preload.invalidate()
    }

    /**
     * Starts the reel at [index] the moment a swipe is let go of towards it, while
     * its page is still sliding in - if a player already holds it, as the next and
     * the last one's always do. Nothing else: the rest is [playAt]'s, once the page
     * is at rest, so the slide itself has nothing to wait on.
     */
    fun startNow(index: Int, reels: List<Reel>) {
        val reel = reels.getOrNull(index) ?: return
        if (index != timed) {
            timed = index
            chosenAt = SystemClock.elapsedRealtime()
            Log.i("ReelTiming", "reel ${reel.id} chosen, first frame ready: ${ready[reel.id] == true}")
        }
        val slot = slots.firstOrNull { it.reel == reel.id } ?: return
        current = index
        slot.index = index
        slots.forEach { other ->
            if (other !== slot && other.player.playWhenReady) {
                // Only quietened here; seeking it back would decode a frame now.
                other.player.playWhenReady = false
                other.rewind = true
            }
        }
        if (slot.player.playbackState == Player.STATE_IDLE) slot.player.prepare()
        slot.player.playWhenReady = true
    }

    /** The reel last timed, so a reel is timed once per arrival. */
    private var timed = -1

    private fun assign(slot: Slot, reel: Reel, index: Int) {
        val item = items[reel.id] ?: return
        slot.reel?.let { old ->
            players.remove(old)
            ready.remove(old)
        }
        slot.reel = reel.id
        slot.index = index
        slot.player.playWhenReady = false
        // The manager's own source for the reel, with whatever it preloaded: the
        // player takes that over rather than asking the network again.
        val source = runCatching { preload.getMediaSource(item) }.getOrNull()
        if (source != null) slot.player.setMediaSource(source) else slot.player.setMediaItem(item)
        slot.player.prepare()
        players[reel.id] = slot.player
    }

    private fun playing(): ExoPlayer? = slots.firstOrNull { it.index == current && it.reel != null }?.player

    fun pause() {
        playing()?.playWhenReady = false
    }

    fun resume() {
        playing()?.playWhenReady = true
    }

    fun release() {
        players.clear()
        slots.forEach { runCatching { it.player.release() } }
        preload.release()
    }

    private companion object {

        /** Players kept: the reel before, the one playing, and the one after. */
        const val POOL = 3

        /**
         * The download path: through the cache, to the network.
         *
         * Errors in the cache fall through to the network rather than failing the
         * reel - a full or damaged cache should cost a download, not a video.
         */
        fun cachedSource(context: Context): CacheDataSource.Factory =
            CacheDataSource.Factory()
                .setCache(ReelCache.of(context))
                .setUpstreamDataSourceFactory(
                    DefaultDataSource.Factory(
                        context,
                        DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
                    )
                )
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        /**
         * How far ahead to load, decided by what the phone is on: five reels
         * ahead, a few seconds from the start of each. The reels carry no length,
         * so seconds are what can be asked for. A few seconds is what a reel needs
         * to start the instant it is swiped to; the rest loads while it plays.
         *
         * The first entry is the next reel. It is not the preload manager's: it has
         * a player of its own, holding its first frame, and the entry is how much
         * that waiting player loads - see [ReelLoadControl].
         *
         * - **Wi-Fi** (or any unmetered network): 5, 5, 4, 4 and 3 seconds of the
         *   1st to 5th reel ahead.
         * - **Mobile data, or battery saver on**: 4, 4, 3, 3 and 3 seconds.
         * - **Data Saver on**: nothing ahead at all. The person has said what they
         *   want from their data allowance, and a reel that starts a moment late is
         *   the honest price of that.
         */
        fun budgetFor(context: Context): List<Long> {
            val network = context.getSystemService(ConnectivityManager::class.java)
                ?: return SPARING
            if (network.restrictBackgroundStatus ==
                ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            ) return emptyList()

            val saving = context.getSystemService(PowerManager::class.java)
                ?.isPowerSaveMode == true
            return if (network.isActiveNetworkMetered || saving) SPARING else GENEROUS
        }

        val GENEROUS = listOf(5_000L, 5_000L, 4_000L, 4_000L, 3_000L)

        /**
         * Five ahead on mobile data too, each to a little less.
         *
         * With one ahead, a second swipe in quick succession landed on a reel
         * nothing had touched - manifest, playlist, first segment, all from cold -
         * and on a fast 4.5G connection that was still well over a second of
         * nothing.
         */
        val SPARING = listOf(4_000L, 4_000L, 3_000L, 3_000L, 3_000L)

        /** What a waiting player loads if there is no budget to say. */
        const val WAITING_FALLBACK_MS = 4_000L
    }
}

/**
 * When a reel may start, and how much of it is loaded.
 *
 * Media3's defaults are for long-form video: it waits for 2.5 seconds of picture
 * before starting, and buffers up to 50 seconds ahead. For a reel the first is the
 * whole problem - a reel that was not preloaded sat blank while two and a half
 * seconds downloaded, even on a connection that could deliver the first
 * half-second almost at once. Half a second is enough to start on; the reel keeps
 * loading while it plays, 10 to 20 seconds ahead.
 *
 * A player that is not playing - the reel either side, waiting at its first frame
 * - stops at [waitingUs], a few seconds: enough to start the moment it is swiped
 * to, without downloading the whole of a reel that may never be watched. Once it
 * plays it loads on like the rest.
 */
@OptIn(UnstableApi::class)
private class ReelLoadControl(private val waitingUs: () -> Long) : DefaultLoadControl(
    DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    /* minBufferMs = */ 10_000,
    /* maxBufferMs = */ 20_000,
    /* bufferForPlaybackMs = */ 500,
    /* bufferForPlaybackAfterRebufferMs = */ 1_000,
    /* targetBufferBytes = */ C.LENGTH_UNSET,
    /* prioritizeTimeOverSizeThresholds = */ DefaultLoadControl.DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    /* backBufferDurationMs = */ DefaultLoadControl.DEFAULT_BACK_BUFFER_DURATION_MS,
    /* retainBackBufferFromKeyframe = */ DefaultLoadControl.DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (!parameters.playWhenReady && parameters.bufferedDurationUs >= waitingUs()) return false
        return super.shouldContinueLoading(parameters)
    }
}
