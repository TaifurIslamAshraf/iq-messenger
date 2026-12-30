package com.iqsocial.iq_message.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Turns a picked file into the exact declaration `POST /v1/media` wants.
 *
 * The server presigns for the size and type declared here, so both are read from
 * the file rather than assumed: the size comes from the descriptor, not from a
 * column that may be stale or absent, because a byte's difference makes R2 refuse
 * the upload that follows.
 */
object MediaPreparer {

    /**
     * The spec's five kinds, with the limits it enforces.
     *
     * Video's limit applies to the video as it was picked. Most go up compressed
     * and far smaller (see [VideoCompressor]), but one already at the standard
     * size, or one the phone cannot re-encode, goes as it is.
     */
    enum class Kind(val value: String, val maxBytes: Long) {
        IMAGE("image", 20L * 1024 * 1024),
        VIDEO("video", 300L * 1024 * 1024),
        VOICE("voice", 16L * 1024 * 1024),
        AUDIO("audio", 100L * 1024 * 1024),
        DOCUMENT("document", 100L * 1024 * 1024)
    }

    data class Prepared(
        val uri: Uri,
        val kind: Kind,
        val mimeType: String,
        val size: Long,
        val body: JSONObject,
        /**
         * The preview to upload beside the file, when one was declared.
         *
         * Held as bytes rather than re-made at upload time: the declaration names an
         * exact size and the server presigns for it, so the very bytes that were
         * measured have to be the ones that go.
         */
        val thumbnail: ByteArray? = null,
        /**
         * What to upload, when it is not the file itself.
         *
         * Set only for a photo that was shrunk: the original stays on the phone and
         * these are the bytes that go. Null means stream [uri], which is what every
         * other kind does and what a full-quality photo does too - re-encoding a
         * file that is already going up whole would cost quality for nothing.
         */
        val payload: ByteArray? = null,
        /**
         * The same for a compressed video: a file, because a video does not fit in
         * memory the way a shrunk photo does. The caller takes it over and moves it
         * where the upload will read it from.
         */
        val payloadFile: java.io.File? = null,
        /** What was done to a video's size and why, for [MediaUploadMetrics]. */
        val report: MediaUploadMetrics.Report? = null
    )

    /**
     * A large video this phone could not make smaller.
     *
     * Its own type because it is a question rather than an error: it can still be sent
     * whole, if the person says so.
     */
    class NotShrunk(val size: Long, val report: MediaUploadMetrics.Report) : IllegalStateException(
        "This phone could not make the video smaller. Sending it whole uses ${size / (1024 * 1024)} MB of data"
    )

    /**
     * A cut that could not be made, or a sound that could not be taken out.
     *
     * Never turned into sending the video as it was, and never offered as a choice either:
     * what was taken out was taken out for a reason, and this phone failing at it is not a
     * change of mind.
     */
    class TrimFailed(val report: MediaUploadMetrics.Report) : IllegalStateException(
        if (report.muted && report.trim == null) {
            "This video could not be muted, so nothing was sent. Try again"
        } else {
            "This video could not be trimmed, so nothing was sent. Try again"
        }
    )

    /** Everything the image variant will accept; anything else is a document. */
    private val IMAGE_TYPES = setOf(
        "image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif"
    )
    private val VIDEO_TYPES = setOf(
        "video/mp4", "video/3gpp", "video/quicktime", "video/webm", "video/x-matroska"
    )

    /**
     * Which kind a MIME type declares.
     *
     * Pulled out of [prepare] so it can be checked without a file: the server
     * presigns for the kind named here, so getting it wrong means an upload that is
     * refused after the bytes are already moving.
     *
     * An unrecognised image or video type still has bytes worth sending, so it
     * degrades to a document rather than being refused outright. Audio does not have to:
     * the server takes any type of it, and as audio it can be played in the thread.
     */
    fun kindFor(mimeType: String): Kind {
        val type = mimeType.lowercase().substringBefore(';').trim()
        return when {
            type in IMAGE_TYPES -> Kind.IMAGE
            type in VIDEO_TYPES -> Kind.VIDEO
            type.startsWith("audio/") -> Kind.AUDIO
            else -> Kind.DOCUMENT
        }
    }

    /**
     * What the file itself says it is, when its name says something else.
     *
     * What is prepared is a copy with only an extension to go by, and not every Android
     * knows every extension: a video whose own the system could not name was sent as a
     * document, whole, past everything that would have made it smaller. [expected] is
     * what it was known to be when it was picked.
     */
    private fun lookInside(context: Context, uri: Uri, expected: String): String? = runCatching {
        when (expected) {
            Kind.IMAGE.value -> BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { o ->
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            }.outMimeType

            Kind.VIDEO.value, Kind.AUDIO.value -> withRetriever { r ->
                r.setDataSource(context, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            }

            else -> null
        }
    }.getOrNull()?.takeIf { kindFor(it).value == expected }

    /**
     * What a file's name says it is.
     *
     * The second opinion [prepare] asks for, and on a `file://` path usually the
     * only one. Blank when the extension means nothing to the system, which is the
     * honest answer - a file nobody can name is a document.
     */
    private fun byExtension(uri: Uri): String {
        val name = uri.lastPathSegment.orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension.isBlank() || extension == name.lowercase()) return ""
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension).orEmpty()
    }

    /** The refusal for a file over its kind's limit, or null when it fits. */
    fun overLimit(kind: Kind, size: Long): String? =
        if (size <= kind.maxBytes) null
        else "That ${kind.value} is over the ${kind.maxBytes / (1024 * 1024)} MB limit"

    /**
     * The same check, on a file just picked, before anything is done with it.
     *
     * The queue's first step is copying the file, and a 1 GB video would be
     * copied in full only to be refused once [prepare] measured it. Null when it
     * fits, and also when its size cannot be read here; [prepare] checks again.
     *
     * One that is being cut is not held to the limit, because it is not what is sent.
     * What it does need is room: a copy of it is kept until the cut has been made.
     */
    suspend fun refusal(context: Context, uri: Uri, trim: VideoTrim? = null): String? =
        withContext(Dispatchers.IO) {
            val mime = context.contentResolver.getType(uri).orEmpty().ifBlank { byExtension(uri) }
            val size = sizeOf(context, uri) ?: return@withContext null
            when {
                trim == null -> overLimit(kindFor(mime), size)
                context.filesDir.usableSpace < size + SPARE_BYTES ->
                    "Not enough free space on this phone to trim that video. " +
                        "It needs ${(size + SPARE_BYTES) / (1024 * 1024)} MB"
                else -> null
            }
        }

    private fun sizeOf(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
    }.getOrNull()?.takeIf { it > 0 } ?: queryColumnSize(context, uri)

    /** What the trim screen has to know about a video before it can be cut. */
    data class VideoInfo(
        val width: Int,
        val height: Int,
        /** 0 when the phone cannot read it, and then there is nothing to cut by. */
        val durationMs: Long,
        val size: Long,
        val kind: Kind
    ) {
        /** About what would be sent. A type that goes as a document goes as it is. */
        fun estimate(trim: VideoTrim?, muted: Boolean = false): Long =
            if (trim == null && !muted && kind != Kind.VIDEO) size
            else VideoCompressor.estimate(width, height, durationMs, size, trim, muted)

        /** Why it cannot be sent like this, or null when it can. */
        fun refusal(trim: VideoTrim?, muted: Boolean = false): String? =
            if (trim == null) overLimit(kind, size)?.let { "$it. Trim it to send a part" }
            else overLimit(Kind.VIDEO, estimate(trim, muted))?.let { "Still too long to send. Trim it shorter" }
    }

    /** Whether what was picked is a video. Off the main thread: it asks another app. */
    suspend fun isVideo(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            .ifBlank { byExtension(uri) }.startsWith("video/")
    }

    suspend fun videoInfo(context: Context, uri: Uri): VideoInfo = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri).orEmpty().ifBlank { byExtension(uri) }
        val meta = videoMeta(context, uri)
        VideoInfo(
            meta?.width ?: 0, meta?.height ?: 0, meta?.durationMs ?: 0L,
            sizeOf(context, uri) ?: 0L, kindFor(mime)
        )
    }

    /**
     * Reads [uri] and builds its declaration, or returns a message explaining why
     * it cannot be sent.
     *
     * [hd] sends the picture as it was taken. Off, a photo bigger than
     * [STANDARD_EDGE] on its longest side is shrunk to fit inside it first.
     *
     * Only photos here. A video is made smaller before it reaches this, by
     * [VideoCompressor] in the upload queue, because that is a re-encode with its
     * own progress; a document that is "compressed" is a corrupted document.
     */
    suspend fun prepare(
        context: Context,
        uri: Uri,
        hd: Boolean = true,
        /** The kind it was picked as, for when the copy's name no longer says. */
        expected: String = "",
        /** Send a video as it is, however large: the person was asked and said so. */
        fullSize: Boolean = false,
        /** A preview already made from this file, so that it is not made twice. */
        preview: ByteArray? = null,
        /** The part of a video to send. Nothing outside it leaves the phone. */
        trim: VideoTrim? = null,
        /** Send a video without its sound. None of that leaves the phone either. */
        muteAudio: Boolean = false,
        onCompress: (Float) -> Unit = {}
    ): Result<Prepared> =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            // The name, when the resolver will not say. A `content://` provider
            // answers this itself; a plain file has only its extension, and this is
            // reached with a plain file every time - what is prepared is the copy
            // the queue took, not the picture the person tapped.
            val named = resolver.getType(uri).orEmpty()
                .ifBlank { byExtension(uri) }
                .ifBlank { "application/octet-stream" }
            val mime = if (expected.isBlank() || kindFor(named).value == expected) named
            else lookInside(context, uri, expected) ?: named

            val size = runCatching {
                resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
            }.getOrNull()?.takeIf { it > 0 } ?: queryColumnSize(context, uri)

            if (size == null || size <= 0L) {
                return@withContext Result.failure(IllegalStateException("Could not read that file"))
            }

            // A cut always comes out as an ordinary video, whatever it was made from, and so
            // does one without its sound. One of a type that goes as a document would
            // otherwise go as one: whole.
            val altered = isAltered(trim, muteAudio)
            val kind = if (altered) Kind.VIDEO else kindFor(mime)
            if (trim == null) overLimit(kind, size)?.let {
                return@withContext Result.failure(IllegalStateException(it))
            }

            val body = JSONObject()
                .put("kind", kind.value)
                .put("mime_type", mime)
                .put("size", size)

            var shrunk: ByteArray? = null
            var compressed: java.io.File? = null
            var report: MediaUploadMetrics.Report? = null

            when (kind) {
                Kind.IMAGE -> {
                    val (w, h) = imageSize(resolver.openInputStream(uri))
                    if (w <= 0 || h <= 0) {
                        return@withContext Result.failure(
                            IllegalStateException("Could not read that image")
                        )
                    }
                    val smaller = if (hd) null else shrink(context, uri, size)
                    if (smaller != null) {
                        shrunk = smaller.bytes
                        // The declaration has to describe what is actually sent: the
                        // server presigns for this exact size, and the bubble is
                        // drawn from these dimensions.
                        body.put("mime_type", SHRUNK_MIME)
                            .put("size", smaller.bytes.size.toLong())
                            .put("width", smaller.width)
                            .put("height", smaller.height)
                    } else {
                        // As it is shown: it goes with its note to turn it.
                        val (across, down) = uprightSize(w, h, orientationOf(context, uri))
                        body.put("width", across).put("height", down)
                    }
                }

                Kind.VIDEO -> {
                    val meta = videoMeta(context, uri)
                    if (meta == null) {
                        return@withContext Result.failure(
                            IllegalStateException("Could not read that video")
                        )
                    }
                    val outcome = shrinkVideo(
                        context, uri, meta, size, fullSize, trim, muteAudio, onCompress
                    )
                    report = outcome.report
                    if (altered) {
                        val cut = outcome.made?.file
                            ?: return@withContext Result.failure(TrimFailed(outcome.report))
                        overLimit(kind, cut.length())?.let {
                            cut.delete()
                            return@withContext Result.failure(
                                IllegalStateException(if (trim != null) "$it, even trimmed" else it)
                            )
                        }
                    }
                    if (outcome.failed && size > VideoCompressor.LARGE_ORIGINAL) {
                        return@withContext Result.failure(NotShrunk(size, outcome.report))
                    }
                    val smaller = outcome.made
                    // As with a shrunk photo, the declaration describes the bytes
                    // that are sent, and those are the compressed ones.
                    val sent = smaller?.meta ?: meta
                    if (smaller != null) {
                        compressed = smaller.file
                        body.put("mime_type", COMPRESSED_MIME)
                            .put("size", smaller.file.length())
                    }
                    // What was asked for, when the file is that long give or take a few
                    // frames: the bubble has been saying it, and should not change.
                    val length = trim?.lengthMs
                        ?.takeIf { it > 0L && kotlin.math.abs(it - sent.durationMs) <= TRIM_ROUNDING_MS }
                        ?: sent.durationMs
                    body.put("width", sent.width)
                        .put("height", sent.height)
                        .put("duration_ms", length)
                }

                Kind.DOCUMENT -> body.put("file_name", displayName(context, uri))
                else -> Unit
            }

            // A preview, so a thread of photos is a thread of previews rather than
            // of originals. A phone photo is several megabytes; what a bubble shows
            // is a few score kilobytes of it, and fetching the rest to throw most of
            // it away is the weight behind every stutter while scrolling.
            //
            // Of a cut, from the cut itself: its first frame is the first one that is
            // sent, where the one made beforehand is only the nearest that was quick to
            // read, and can be from a part that was taken out.
            val cut = compressed.takeIf { trim != null }
            val thumbnail = if (cut != null) thumbnailFor(context, Uri.fromFile(cut), kind)
            else preview ?: thumbnailFor(context, uri, kind)
            if (thumbnail != null) {
                body.put(
                    "thumbnail",
                    JSONObject()
                        .put("mime_type", THUMB_MIME)
                        .put("size", thumbnail.size)
                )
            }

            Result.success(
                Prepared(
                    uri = uri,
                    kind = kind,
                    mimeType = when {
                        shrunk != null -> SHRUNK_MIME
                        compressed != null -> COMPRESSED_MIME
                        else -> mime
                    },
                    size = shrunk?.size?.toLong() ?: compressed?.length() ?: size,
                    body = body,
                    thumbnail = thumbnail,
                    payload = shrunk,
                    payloadFile = compressed,
                    report = report
                )
            )
        }

    private class Compressed(val file: java.io.File, val meta: VideoMeta)

    /** [made] is null when the original is what is left to send; [failed] is why it is. */
    private class Shrink(
        val made: Compressed?,
        val report: MediaUploadMetrics.Report,
        val failed: Boolean = false
    )

    /**
     * The video made smaller, where it needs to be and the phone can.
     *
     * A phone that cannot manage the standard is asked once more for less - see
     * [VideoCompressor.Profile]. The original stays the answer when it is small enough
     * already, and when the result came out no smaller than what it replaced. That can
     * happen with a short clip already near the standard, and sending it would spend
     * quality for nothing.
     *
     * A cut is always made, whatever the size, and so is one without its sound.
     * [Shrink.made] is then null only when it could not be: there is no original to fall
     * back on.
     *
     * Written next to the source, under a name made from it, so a retry after a
     * restart writes over the same file rather than leaving another one behind.
     */
    private suspend fun shrinkVideo(
        context: Context,
        uri: Uri,
        meta: VideoMeta,
        original: Long,
        fullSize: Boolean,
        trim: VideoTrim?,
        muteAudio: Boolean,
        onProgress: (Float) -> Unit
    ): Shrink {
        val began = SystemClock.elapsedRealtime()
        fun report(status: String, reason: String) = MediaUploadMetrics.Report(
            status, reason, original, SystemClock.elapsedRealtime() - began, trim, muteAudio
        )

        val large = VideoCompressor.whyCompress(meta.width, meta.height, meta.durationMs, original)
        val why = whyRemake(trim, muteAudio, large)
            ?: return Shrink(
                null,
                report("skipped", "${meta.width}x${meta.height}, ${meta.durationMs} ms is within the standard")
            )
        val altered = isAltered(trim, muteAudio)
        if (fullSize && !altered) return Shrink(null, report("skipped", "the person chose to send it whole"))

        val dir = uri.path?.let { java.io.File(it).parentFile }
            ?.takeIf { uri.scheme == "file" }
            ?: UploadQueue.pendingDir(context)
        val base = uri.lastPathSegment.orEmpty().substringBeforeLast('.').ifBlank { "video" }
        val target = java.io.File(dir, "$base.small.mp4")

        val failures = ArrayList<String>()
        for (profile in VideoCompressor.Profile.entries) {
            val wrong = VideoCompressor.compress(
                context, uri, target, minOf(meta.width, meta.height), profile, trim,
                if (altered) VideoCompressor.trimmedBitrate(profile, meta.durationMs, original)
                else profile.bitrate,
                muteAudio,
                onProgress
            )
            val result = if (wrong == null) videoMeta(context, Uri.fromFile(target)) else null
            // Looked at rather than trusted: a cut that came out longer than it was asked
            // to be has something in it that was meant to be gone.
            val over = result != null && trim != null && trim.lengthMs > 0L &&
                result.durationMs > trim.lengthMs + TRIM_TOLERANCE_MS
            // The same of the sound.
            val heard = result != null && muteAudio && hasSound(context, Uri.fromFile(target))
            if (result == null || over || heard) {
                target.delete()
                failures += "${profile.label}: ${
                    wrong ?: when {
                        over -> "longer than the trim"
                        heard -> "it still has sound"
                        else -> "the result cannot be read"
                    }
                }"
                continue
            }
            if (!altered && target.length() >= original) {
                val size = target.length()
                target.delete()
                return Shrink(null, report("skipped", "$why, but came out at $size bytes, no smaller"))
            }
            return Shrink(
                Compressed(target, result),
                if (failures.isEmpty()) report("compressed", why)
                else report("fallback", why + "; " + failures.joinToString("; ") + "; ${profile.label} worked")
            )
        }
        return Shrink(null, report("failed", why + "; " + failures.joinToString("; ")), failed = true)
    }

    /**
     * Why a video has to be made again before it is sent, or null when it can go as it is.
     *
     * [large] is why its size alone would have it so. One that was cut or muted always is,
     * however small: as it is, it still has in it what was taken out.
     */
    internal fun whyRemake(trim: VideoTrim?, muteAudio: Boolean, large: String?): String? =
        listOfNotNull("trimmed".takeIf { trim != null }, "muted".takeIf { muteAudio }, large)
            .joinToString(", ").ifEmpty { null }

    /** Whether a video has a sound track. One that cannot be asked is taken to. */
    private fun hasSound(context: Context, uri: Uri): Boolean = runCatching {
        withRetriever { r ->
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
        }
    }.getOrNull() ?: true

    /** Just enough to draw a placeholder bubble: what it is and what shape. */
    data class Shape(val kind: String, val aspect: Float)

    /**
     * Reads only the dimensions, before anything is uploaded.
     *
     * Cheap on purpose - the image decoder is asked for bounds only, and the video
     * retriever for two numbers - because this runs to size a bubble that has to
     * appear the moment a photo is picked. Reading the whole file first would be a
     * visible pause before anything showed.
     *
     * Falls back to a square, which is wrong but stable: a bubble that resizes once
     * the real shape is known looks worse than one that was never quite right.
     */
    suspend fun shapeOf(
        context: Context,
        uri: Uri,
        /** Known to be a video, whatever its type says: one that was cut or muted. */
        video: Boolean = false
    ): Shape = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri).orEmpty().ifBlank { byExtension(uri) }
        when (val kind = if (video) Kind.VIDEO else kindFor(mime)) {
            Kind.IMAGE -> {
                val (rawW, rawH) = imageSize(context.contentResolver.openInputStream(uri))
                val (w, h) = uprightSize(rawW, rawH, orientationOf(context, uri))
                Shape("image", if (w > 0 && h > 0) w.toFloat() / h else 1f)
            }

            Kind.VIDEO -> {
                val meta = videoMeta(context, uri)
                Shape(
                    "video",
                    if (meta != null && meta.width > 0 && meta.height > 0) {
                        meta.width.toFloat() / meta.height
                    } else {
                        1f
                    }
                )
            }

            else -> Shape(kind.value, 1f)
        }
    }

    /**
     * The declaration for a finished recording.
     *
     * Built from the file itself rather than from the picker path: the size is the
     * recorder's own output, and the waveform is what was actually sampled while
     * it ran.
     */
    fun voice(file: java.io.File, durationMs: Long, waveform: List<Int>): JSONObject =
        JSONObject()
            .put("kind", Kind.VOICE.value)
            .put("mime_type", voiceMime(file))
            .put("size", file.length())
            .put("duration_ms", durationMs)
            .apply {
                // Left out entirely when nothing was captured. The field is optional,
                // and sending an empty array would record "this clip has no shape" as
                // though that were measured.
                if (waveform.isNotEmpty()) put("waveform", org.json.JSONArray(waveform))
            }

    /**
     * A finished recording, in the same shape a picked file comes out in.
     *
     * So the upload queue has one kind of thing to carry. Everything after the
     * declaration - presign, PUT, complete, send - is identical for a voice note and
     * a photo; only the measuring differs, and that has already happened by the time
     * the recorder hands this over.
     */
    /** Opus in Ogg from Android 10 on, AAC in MP4 before - see VoiceRecorder. */
    private fun voiceMime(file: java.io.File): String =
        if (file.name.endsWith(".ogg", ignoreCase = true)) "audio/ogg" else "audio/mp4"

    fun voiceUpload(file: java.io.File, durationMs: Long, waveform: List<Int>): Prepared =
        Prepared(
            uri = Uri.fromFile(file),
            kind = Kind.VOICE,
            mimeType = voiceMime(file),
            size = file.length(),
            body = voice(file, durationMs, waveform)
        )

    fun open(context: Context, uri: Uri): InputStream? =
        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()

    private fun queryColumnSize(context: Context, uri: Uri): Long? =
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getLong(i) else null
            }
        }.getOrNull()

    private fun displayName(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) c.getString(i) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "file")

    /** Bounds only: the pixels are never decoded, so a large photo costs nothing. */
    /**
     * A JPEG preview of a photo or a video's first frame, or null for anything else.
     * Of a video, from [atMs] into it.
     *
     * Decoded straight to preview size rather than loaded and then shrunk - the
     * original can be twelve megapixels and there is no reason for all of it to be
     * in memory to produce a thumbnail of it.
     *
     * Null on any failure, which is not an error: the upload simply goes without
     * one, and the reader falls back to the file itself.
     */
    private fun thumbnailFor(context: Context, uri: Uri, kind: Kind, atMs: Long = 0L): ByteArray? =
        runCatching {
            val source = when (kind) {
                Kind.IMAGE -> decodeAt(context, uri, THUMB_PX)
                    ?.let { upright(it, orientationOf(context, uri)) }
                Kind.VIDEO -> withRetriever { r ->
                    r.setDataSource(context, uri)
                    r.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }?.let { frame -> scaleTo(frame, THUMB_PX) }

                else -> null
            } ?: return null

            ByteArrayOutputStream().use { out ->
                source.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
                out.toByteArray()
            }.takeIf { it.isNotEmpty() && it.size <= THUMB_MAX_BYTES }
        }.getOrNull()

    /** The same preview, for the bubble: made before anything slow is started. */
    suspend fun thumbnail(context: Context, uri: Uri, kind: String, atMs: Long = 0L): ByteArray? =
        withContext(Dispatchers.IO) {
            Kind.entries.firstOrNull { it.value == kind }?.let { thumbnailFor(context, uri, it, atMs) }
        }

    /** How long a sound lasts, or 0 when it does not say. */
    fun lengthOf(context: Context, uri: Uri): Long = runCatching {
        withRetriever { r ->
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
    }.getOrNull() ?: 0L

    private class Shrunk(val bytes: ByteArray, val width: Int, val height: Int)

    /**
     * A photo brought inside [STANDARD_EDGE], or null to send the original.
     *
     * Null in three cases, and each is a case where shrinking would be the worse
     * answer: the picture is already small enough, the decode failed, or the result
     * came out no smaller than what it replaced. The last one is not far-fetched -
     * a flat graphic stored as a small PNG re-encodes to a larger JPEG - and sending
     * it would mean spending more bytes to deliver less picture.
     *
     * One that has to be turned goes shrunk even then. A re-encoded photo carries no note
     * saying which way up it is, and not everything that shows the original reads it, so
     * the turn is made here, in the pixels.
     */
    private fun shrink(context: Context, uri: Uri, original: Long): Shrunk? =
        runCatching {
            val bitmap = decodeAt(context, uri, STANDARD_EDGE) ?: return null
            val orientation = orientationOf(context, uri)
            val scaled = upright(scaleTo(bitmap, STANDARD_EDGE), orientation)
            val bytes = ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, SHRUNK_QUALITY, out)
                out.toByteArray()
            }
            if (bytes.isEmpty()) return null
            if (bytes.size >= original && turnFor(orientation) == Turn.NONE) return null
            Shrunk(bytes, scaled.width, scaled.height)
        }.getOrNull()

    /** What puts a photo the right way up: turned clockwise, and then mirrored. */
    internal data class Turn(val degrees: Int, val mirrored: Boolean = false) {
        companion object {
            val NONE = Turn(0)
        }
    }

    /** The turn an EXIF orientation asks for. One that means nothing asks for none. */
    internal fun turnFor(orientation: Int): Turn = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Turn(0, mirrored = true)
        ExifInterface.ORIENTATION_ROTATE_180 -> Turn(180)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Turn(180, mirrored = true)
        ExifInterface.ORIENTATION_TRANSPOSE -> Turn(90, mirrored = true)
        ExifInterface.ORIENTATION_ROTATE_90 -> Turn(90)
        ExifInterface.ORIENTATION_TRANSVERSE -> Turn(270, mirrored = true)
        ExifInterface.ORIENTATION_ROTATE_270 -> Turn(270)
        else -> Turn.NONE
    }

    /** The size a photo is shown at, from the size it is stored at. */
    internal fun uprightSize(width: Int, height: Int, orientation: Int): Pair<Int, Int> =
        if (turnFor(orientation).degrees % 180 != 0) height to width else width to height

    /** How a photo says it is to be held, which is as it is when it does not say. */
    private fun orientationOf(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

    private fun upright(source: Bitmap, orientation: Int): Bitmap {
        val turn = turnFor(orientation)
        if (turn == Turn.NONE) return source
        val matrix = Matrix().apply {
            postRotate(turn.degrees.toFloat())
            if (turn.mirrored) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

/**
 * Reads a video with a retriever and always gives it back.
 *
 * `MediaMetadataRetriever` only became `AutoCloseable` in API 29, so Kotlin's `use`
 * on it compiles happily and throws `NoSuchMethodError` on anything older - which
 * is every video thumbnail on Android 7 through 9. `release()` has been there all
 * along and is what those versions want.
 */
private inline fun <T> withRetriever(block: (MediaMetadataRetriever) -> T): T? {
    val r = MediaMetadataRetriever()
    return try {
        block(r)
    } finally {
        runCatching { r.release() }
    }
}

    /** Reads the bounds first so the decode itself is already near [target]. */
    private fun decodeAt(context: Context, uri: Uri, target: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= target && h / 2 >= target) {
            w /= 2
            h /= 2
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }

    private fun scaleTo(source: Bitmap, target: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= target) return source
        val scale = target.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    /**
     * The longest edge of a photo sent without HD, whichever way it is turned.
     *
     * Enough for what is written on a photo, or in a screenshot, to be read. One already
     * smaller is not scaled up to it.
     */
    internal const val STANDARD_EDGE = 1280

    /**
     * Quality for a shrunk photo. At [STANDARD_EDGE] there are pixels enough to hide what
     * a higher setting would keep, and it would cost a good deal more to send.
     */
    private const val SHRUNK_QUALITY = 82
    private const val SHRUNK_MIME = "image/jpeg"

    /** Kept free beside the copy of a video being cut, for the cut itself and for others. */
    private const val SPARE_BYTES = 100L * 1024 * 1024

    /** How far a cut's length may be from what was asked and still be called that. */
    private const val TRIM_ROUNDING_MS = 500L

    /** How far over it may run - the sound ends a little after the picture - before it is refused. */
    private const val TRIM_TOLERANCE_MS = 1_500L

    /** What [VideoCompressor] writes. */
    private const val COMPRESSED_MIME = "video/mp4"

    /** Big enough to fill a bubble without being the original. */
    private const val THUMB_PX = 720
    private const val THUMB_QUALITY = 80
    private const val THUMB_MIME = "image/jpeg"

    /** The spec's ceiling for a declared thumbnail. */
    private const val THUMB_MAX_BYTES = 512 * 1024

    private fun imageSize(stream: InputStream?): Pair<Int, Int> {
        stream ?: return 0 to 0
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        stream.use { BitmapFactory.decodeStream(it, null, options) }
        return options.outWidth to options.outHeight
    }

    private data class VideoMeta(val width: Int, val height: Int, val durationMs: Long)

    /**
     * The video's size as it is shown, which is what the spec asks for.
     *
     * The retriever gives the size as encoded. A phone held upright records
     * 1920x1080 with a note to turn it 90 degrees, so without the turn a portrait
     * video was declared, and drawn, as a landscape one.
     */
    private fun videoMeta(context: Context, uri: Uri): VideoMeta? = runCatching {
        withRetriever { r ->
            r.setDataSource(context, uri)
            fun key(k: Int) = r.extractMetadata(k)?.toLongOrNull() ?: 0L
            val w = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val h = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val d = key(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val turned = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            when {
                w <= 0 || h <= 0 -> null
                turned -> VideoMeta(h, w, d)
                else -> VideoMeta(w, h, d)
            }
        }
    }.getOrNull()
}
