package com.iqsocial.iq_message.data.media

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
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
import androidx.media3.transformer.InAppMp4Muxer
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

    /**
     * What a video is re-encoded to: the standard, and what is asked for when a phone
     * could not manage that.
     *
     * The second asks less of the encoder in every way at once, because which part of
     * the first it choked on is not something it says.
     */
    enum class Profile(val label: String, val shortSide: Int, val bitrate: Int) {
        STANDARD("720p", SHORT_SIDE, VIDEO_BITRATE),
        SAFE("480p", 480, 1_200_000)
    }

    /**
     * An original over this is never sent whole without being asked about.
     *
     * Below it, a video that could not be made smaller just goes as it is. Above it
     * that would be hundreds of megabytes of somebody's data spent in silence.
     */
    const val LARGE_ORIGINAL = 50L * 1024 * 1024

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
     * has no bitrate to work out, so it is judged on its pixels and its size.
     */
    fun needsCompressing(width: Int, height: Int, durationMs: Long, size: Long): Boolean =
        whyCompress(width, height, durationMs, size) != null

    /** The same question, answered in words for the log. Null when it goes as it is. */
    fun whyCompress(width: Int, height: Int, durationMs: Long, size: Long): String? {
        if (minOf(width, height) > SHORT_SIDE) return "${width}x$height is over 720p"
        if (size <= 0L) return null
        if (durationMs <= 0L) {
            return if (size > LARGE_ORIGINAL) "unknown length and large" else null
        }
        val bitsPerSecond = size * 8.0 * 1000 / durationMs
        return if (bitsPerSecond > (VIDEO_BITRATE + AUDIO_ALLOWANCE) * SLACK) {
            "${width}x$height at ${(bitsPerSecond / 1000).toInt()} kbps"
        } else {
            null
        }
    }

    /**
     * The bitrate asked for when a video is cut, or its sound taken out.
     *
     * Any other is only re-encoded when it is over the standard. One of these always is, however small it was, and asking for more than its picture had would
     * send a part that is bigger than the whole. What its picture had is what the file
     * had, less the sound, which is carried on top of what is asked for here.
     *
     * Not below [LOWEST_BITRATE], where a picture falls apart - unless the whole file had
     * less than that to begin with, and more would only be bytes.
     */
    fun trimmedBitrate(profile: Profile, durationMs: Long, size: Long): Int {
        val had = bitsPerSecond(durationMs, size) ?: return profile.bitrate
        val lowest = minOf(LOWEST_BITRATE.toDouble(), had)
        return (had - AUDIO_ALLOWANCE).coerceIn(lowest, profile.bitrate.toDouble()).toInt()
    }

    /**
     * About how many bytes will be sent, for a person deciding where to cut.
     *
     * Never at a higher rate than the file already has, so a cut is never said to be
     * bigger than the video it is from, and a shorter one is always said to be smaller.
     * So is one that is [muted], by about what the sound took.
     */
    fun estimate(
        width: Int,
        height: Int,
        durationMs: Long,
        size: Long,
        trim: VideoTrim?,
        muted: Boolean = false
    ): Long {
        val whole = trim == null && !muted
        if (whole && whyCompress(width, height, durationMs, size) == null) return size
        // How much of it is sound cannot be said without knowing how long it is.
        if (trim == null && muted && durationMs <= 0L) return size
        val length = trim?.lengthMs ?: durationMs
        val bitrate = if (whole) VIDEO_BITRATE
        else trimmedBitrate(Profile.STANDARD, durationMs, size)
        val asked = (bitrate + AUDIO_ALLOWANCE).toDouble()
        val rate = bitsPerSecond(durationMs, size)?.let { minOf(it, asked) } ?: asked
        // Never more than half: a file with so little in it has little sound as well.
        val sent = if (muted) maxOf(rate - USUAL_AUDIO, rate / 2) else rate
        return (sent * length / 8000).toLong()
    }

    /** Picture and sound together, or null when the length or the size is not known. */
    private fun bitsPerSecond(durationMs: Long, size: Long): Double? =
        if (durationMs <= 0L || size <= 0L) null else size * 8.0 * 1000 / durationMs

    private const val LOWEST_BITRATE = 450_000

    /** What the sound of a video usually takes, per second. */
    private const val USUAL_AUDIO = 128_000

    /**
     * One video at a time.
     *
     * A phone has only a few hardware encoders, and picking several videos at once
     * would start as many exports. The ones that found no encoder would fail and
     * their originals would be sent instead, so they wait their turn here.
     */
    private val oneAtATime = Mutex()

    /**
     * Re-encodes [source] into [target] as [profile] says.
     *
     * [shortSide] is the source's own, so a video already at or below that keeps
     * its size and only its bitrate changes. Scaling it up would add bytes
     * and no detail.
     *
     * With a [trim] only that part is written. The cut and the re-encode are one pass:
     * the exporter starts reading at the last whole frame before the cut and throws away
     * what comes before it, so nothing from outside the cut is in the file.
     *
     * With [muteAudio] the sound is left out in that same pass, and is not in the file at
     * all. A video that never had any comes out the same way.
     *
     * [onProgress] gets 0..1, on the main thread.
     *
     * Null when it worked. Otherwise why it did not, for the log, with nothing left at
     * [target].
     */
    suspend fun compress(
        context: Context,
        source: Uri,
        target: File,
        shortSide: Int,
        profile: Profile = Profile.STANDARD,
        trim: VideoTrim? = null,
        bitrate: Int = profile.bitrate,
        muteAudio: Boolean = false,
        onProgress: (Float) -> Unit
    ): String? = oneAtATime.withLock {
        val app = context.applicationContext
        target.parentFile?.mkdirs()
        target.delete()

        // A Transformer belongs to the thread it is built on and reports to that
        // thread's Looper. The main thread always has one, a pool thread does not.
        val wrong = withContext(Dispatchers.Main) {
            val finished = CompletableDeferred<String?>()
            val transformer = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                // Media3's own muxer rather than the platform's, which always writes
                // the index last. This one keeps room for it in front, so the video
                // plays while it is still arriving. It says it cannot promise that for
                // a long video, and [Mp4FastStart] sees to those afterwards.
                .setMuxerFactory(InAppMp4Muxer.Factory())
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(app)
                        // Asking for a bitrate is also what makes Transformer
                        // re-encode a 720p H.264 file. Without it, a file already
                        // in the output format is copied as it is.
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(bitrate)
                                .build()
                        )
                        // An encoder that cannot do exactly this gets the nearest
                        // thing it can, rather than the export failing.
                        .setEnableFallback(true)
                        .build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        finished.complete(null)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        Log.w(TAG, "Could not compress the video to ${profile.label}", exportException)
                        finished.complete(exportException.errorCodeName)
                    }
                })
                .build()

            val effects = buildList {
                if (shortSide > profile.shortSide) {
                    add(Presentation.createForShortSide(profile.shortSide))
                }
                add(FrameDropEffect.createDefaultFrameDropEffect(MAX_FRAME_RATE))
            }
            val item = EditedMediaItem.Builder(trim.mediaItem(source))
                .setEffects(Effects(emptyList(), effects))
                .setRemoveAudio(muteAudio)
                .build()
            // HDR comes out as ordinary SDR. An H.264 encoder cannot carry HDR, and
            // most phones that receive the video could not show it anyway.
            //
            // The second try has the decoder do it instead of the graphics chip: a phone
            // that cannot do it one way often can the other, and an ordinary video is
            // not touched by either.
            val toneMap =
                if (profile == Profile.SAFE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC
                } else {
                    Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
                }
            val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
                .setHdrMode(toneMap)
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
                "could not start: ${e.javaClass.simpleName}"
            } finally {
                ticker.cancel()
            }
        }

        val failure = wrong ?: "nothing was written".takeIf { target.length() <= 0L }
        if (failure != null) target.delete()
        failure
    }

    private const val PROGRESS_EVERY_MS = 250L
    private const val TAG = "VideoCompressor"
}
