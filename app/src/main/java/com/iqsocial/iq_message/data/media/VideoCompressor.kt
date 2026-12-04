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
