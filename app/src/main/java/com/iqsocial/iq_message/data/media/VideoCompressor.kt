package com.iqsocial.iq_message.data.media

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Brings a picked video down to the standard size before it is sent.
 *
 * The standard is 720p (the short side at most [SHORT_SIDE]), H.264 at
 * [VIDEO_BITRATE], AAC audio, at most [MAX_FRAME_RATE] frames a second: about 15 MB
 * a minute, and a format every phone that receives it can play. A phone camera
 * records 1080p or 4K at 15 to 50 Mbps, so a minute of it is 100 to 400 MB, which
 * the sender pays for in data and every recipient pays for again.
 *
 * Re-encoding runs on the phone's hardware encoder through Media3 Transformer,
 * the same Media3 the player uses.
 */
@OptIn(UnstableApi::class)
object VideoCompressor {

    /** The short side of a standard video: 720 for 1280x720 and 720x1280 alike. */
    const val SHORT_SIDE = 720

    /** Video bits per second at the standard size. */
    const val VIDEO_BITRATE = 2_000_000

    /** A 60 fps clip is brought down to this. Below it, frames are kept as they are. */
    const val MAX_FRAME_RATE = 30f

    /** What the audio track and the container add on top of the video, per second. */
    private const val AUDIO_ALLOWANCE = 192_000

    /**
     * How far over the standard a video may be and still go as it is.
     *
     * Re-encoding costs quality every time. A video only a little over the standard
     * would lose quality and save only a few megabytes.
     */
    private const val SLACK = 1.25

    /**
     * Whether a video is bigger than the standard, and so worth re-encoding.
     *
     * Two ways to be bigger: more pixels than 720p, or 720p or less at a much higher
     * bitrate, which is how a phone records 720p. A video whose length is unknown
     * is judged on its pixels alone, because its bitrate cannot be worked out.
     */
    fun needsCompressing(width: Int, height: Int, durationMs: Long, size: Long): Boolean {
        if (minOf(width, height) > SHORT_SIDE) return true
        if (durationMs <= 0L || size <= 0L) return false
        val bitsPerSecond = size * 8.0 * 1000 / durationMs
        return bitsPerSecond > (VIDEO_BITRATE + AUDIO_ALLOWANCE) * SLACK
    }

    /**
     * One video at a time.
     *
     * A phone has only a few hardware encoders, and picking several videos at once
     * would start as many exports. The ones that found no encoder would fail and
     * their originals would be sent instead, so they wait their turn here.
     */
    private val oneAtATime = Mutex()

    /**
     * Re-encodes [source] into [target] at the standard size.
     *
     * [shortSide] is the source's own, so a video already at or below 720p keeps
     * its size and only its bitrate changes. Scaling it up to 720 would add bytes
     * and no detail.
     *
     * [onProgress] gets 0..1, on the main thread.
     *
     * False on any failure, with nothing left at [target]. That is not an error for
     * the caller: it sends the original instead.
     */
    suspend fun compress(
        context: Context,
        source: Uri,
        target: File,
        shortSide: Int,
        onProgress: (Float) -> Unit
    ): Boolean = oneAtATime.withLock {
        val app = context.applicationContext
        target.parentFile?.mkdirs()
        target.delete()

        // A Transformer belongs to the thread it is built on and reports to that
        // thread's Looper. The main thread always has one, a pool thread does not.
        val ok = withContext(Dispatchers.Main) {
            val finished = CompletableDeferred<Boolean>()
            val transformer = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(app)
                        // Asking for a bitrate is also what makes Transformer
                        // re-encode a 720p H.264 file. Without it, a file already
                        // in the output format is copied as it is.
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(VIDEO_BITRATE)
                                .build()
                        )
                        // An encoder that cannot do exactly this gets the nearest
                        // thing it can, rather than the export failing.
                        .setEnableFallback(true)
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        finished.complete(true)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        Log.w(TAG, "Could not compress the video, sending the original", exportException)
                        finished.complete(false)
                    }
                })
                .build()

            val effects = buildList {
                if (shortSide > SHORT_SIDE) add(Presentation.createForShortSide(SHORT_SIDE))
                add(FrameDropEffect.createDefaultFrameDropEffect(MAX_FRAME_RATE))
            }
            val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(Effects(emptyList(), effects))
                .build()
            // HDR comes out as ordinary SDR. An H.264 encoder cannot carry HDR, and
            // most phones that receive the video could not show it anyway.
            val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()

            val ticker = launch {
                val holder = ProgressHolder()
                var last = -1
                while (isActive) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE &&
                        holder.progress != last
                    ) {
                        last = holder.progress
                        onProgress(last / 100f)
                    }
                    delay(PROGRESS_EVERY_MS)
                }
            }

            try {
                transformer.start(composition, target.absolutePath)
                finished.await()
            } catch (e: Exception) {
                // Cancelled, or start() refused the file. Either way the export
                // must not go on writing a file nobody will read.
                runCatching { transformer.cancel() }
                if (e is CancellationException) {
                    target.delete()
                    throw e
                }
                Log.w(TAG, "Could not start compressing the video", e)
                false
            } finally {
                ticker.cancel()
            }
        }

        if (!ok || target.length() <= 0L) {
            target.delete()
            false
        } else {
            true
        }
    }

    private const val PROGRESS_EVERY_MS = 250L
    private const val TAG = "VideoCompressor"
}

package com.iqsocial.iq_message.data.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * A picked video, re-encoded smaller before it is sent.
 *
 * A phone camera records 1080p or 4K at 16-20 Mbps or more: 100-150 MB a minute, so
 * under the 100 MB limit a video could be well short of a minute long, and every
 * one that did fit cost the sender's data and every recipient's. Brought down to
 * 720p at about 2 Mbps it is around 15 MB a minute - what a phone screen in a
 * conversation can show, and six minutes inside the limit.
 *
 * Media3's Transformer, on the phone's hardware encoder: faster than the video
 * plays on most phones, and far lighter on the battery than a software encoder.
 *
 * Never the reason a video fails to send. Anything that goes wrong here - an encoder
 * that refuses the format, an HDR clip the phone cannot tone-map, a file that would
 * come out no smaller - answers null, and the original goes as it always did.
 */
@OptIn(UnstableApi::class)
object VideoCompressor {

    private const val TAG = "VideoCompressor"

    /** The shorter side of the picture, whichever way the phone was held. */
    private const val SHORT_SIDE = 720

    /** Video, in bits per second. Clear for a face or a scene at 720p. */
    private const val VIDEO_BITRATE = 2_000_000

    private const val AUDIO_BITRATE = 128_000

    /**
     * Below this a video is already about as light as this would make it, and
     * re-encoding it would cost time and quality for almost nothing.
     */
    private const val LIGHT_ENOUGH_BPS = VIDEO_BITRATE * 5 / 4

    /**
     * Writes a smaller copy of [source] to [target].
     *
     * Null - and [target] removed - when the original should be sent instead: it is
     * small enough already, the export failed, or the copy came out no smaller.
     * [onProgress] is called on the main thread with 0..1.
     */
    suspend fun compress(
        context: Context,
        source: File,
        target: File,
        onProgress: (Float) -> Unit
    ): File? {
        val meta = withContext(Dispatchers.IO) { read(source) } ?: return null
        val tall = minOf(meta.width, meta.height) > SHORT_SIDE
        val heavy = meta.bitsPerSecond <= 0L || meta.bitsPerSecond > LIGHT_ENOUGH_BPS
        if (!tall && !heavy) return null

        withContext(Dispatchers.IO) { target.delete() }
        val ok = withContext(Dispatchers.Main) {
            export(context.applicationContext, source, target, scale = tall, onProgress)
        }
        return withContext(Dispatchers.IO) {
            when {
                !ok || !target.exists() || target.length() <= 0L -> {
                    target.delete()
                    null
                }
                // A clip that was already well compressed can come out larger. Then
                // the original is both better and lighter.
                target.length() >= source.length() -> {
                    target.delete()
                    null
                }
                else -> target
            }
        }
    }

    /** Runs the export on the main looper, which is where Transformer wants to be. */
    private suspend fun export(
        context: Context,
        source: File,
        target: File,
        scale: Boolean,
        onProgress: (Float) -> Unit
    ): Boolean = suspendCancellableCoroutine { cont ->
        val handler = Handler(Looper.getMainLooper())
        val holder = ProgressHolder()
        var transformer: Transformer? = null

        val poll = object : Runnable {
            override fun run() {
                val t = transformer ?: return
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress / 100f)
                }
                handler.postDelayed(this, PROGRESS_POLL_MS)
            }
        }

        val encoders = DefaultEncoderFactory.Builder(context)
            // A requested bitrate is also what makes Transformer re-encode at all: with
            // default settings and no effects it copies an H.264 stream through as is.
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(VIDEO_BITRATE)
                    .build()
            )
            .setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder().setBitrate(AUDIO_BITRATE).build()
            )
            // Lets a phone whose encoder will not do exactly this pick the nearest
            // thing it will, rather than failing the export.
            .setEnableFallback(true)
            .build()

        // Only ever down: a video already 720p or smaller keeps its size and is
        // just re-encoded at the lower bitrate.
        val effects: List<Effect> =
            if (scale) listOf(Presentation.createForShortSide(SHORT_SIDE)) else emptyList()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source)))
            .setEffects(Effects(emptyList(), effects))
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
            .apply {
                // HDR clips are shown as SDR on most phones that receive them, and an
                // H.264 encoder will not keep HDR anyway. An SDR clip is untouched.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                }
            }
            .build()

        val built = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoders)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    handler.removeCallbacks(poll)
                    onProgress(1f)
                    if (cont.isActive) cont.resume(true)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    handler.removeCallbacks(poll)
                    Log.w(TAG, "Export failed: ${exportException.errorCodeName}", exportException)
                    if (cont.isActive) cont.resume(false)
                }
            })
            .build()
        transformer = built

        cont.invokeOnCancellation {
            handler.post {
                handler.removeCallbacks(poll)
                runCatching { built.cancel() }
            }
        }

        runCatching { built.start(composition, target.absolutePath) }
            .onSuccess { handler.post(poll) }
            .onFailure {
                Log.w(TAG, "Export did not start", it)
                if (cont.isActive) cont.resume(false)
            }
    }

    private data class Meta(val width: Int, val height: Int, val bitsPerSecond: Long)

    private fun read(file: File): Meta? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            fun num(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
            val w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            if (w <= 0 || h <= 0) return null
            val durationMs = num(MediaMetadataRetriever.METADATA_KEY_DURATION)
            // The container's own figure when it has one; otherwise worked out from
            // the size, which counts the audio too and so errs towards compressing.
            val bps = num(MediaMetadataRetriever.METADATA_KEY_BITRATE).takeIf { it > 0 }
                ?: if (durationMs > 0) file.length() * 8_000 / durationMs else 0L
            Meta(w, h, bps)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private const val PROGRESS_POLL_MS = 250L
}
