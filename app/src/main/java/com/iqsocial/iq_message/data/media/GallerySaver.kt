package com.iqsocial.iq_message.data.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A chat photo or video, copied into the phone's own gallery.
 *
 * The original file, not what the screen is showing: the viewer may still be on the
 * bubble's thumbnail, and a saved picture that turns out to be 400 pixels wide is
 * worse than none. [MediaFiles] brings the file down - for a video the viewer has
 * usually fetched it already, so saving costs nothing more.
 *
 * Android 10 and up write through MediaStore, which needs no permission for files the
 * app adds itself. Below that MediaStore has no relative paths, so the file is written
 * into the public folder directly and the media scanner is told about it; that path
 * needs WRITE_EXTERNAL_STORAGE, which the caller asks for first.
 */
object GallerySaver {

    /** The folder under Pictures / Movies, so saves are found together. */
    private const val ALBUM = "IQ Message"

    /** Outlives the viewer, so a save carries on after it is closed. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** True when this Android needs the storage permission to save. */
    val needsPermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    /**
     * Saves message [messageId]'s media. True when it landed in the gallery.
     */
    suspend fun save(
        context: Context,
        token: String,
        messageId: String,
        video: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val source = MediaFiles.cached(
            context.cacheDir,
            token,
            messageId,
            if (video) "video_" else "photo_"
        ) ?: return@withContext false

        val (mime, ext) = sniff(source, video)
        val safe = messageId.filter { it.isLetterOrDigit() }.takeLast(12)
        val name = "IQ_${System.currentTimeMillis()}_$safe.$ext"

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveScoped(context, source, name, mime, video)
            } else {
                saveLegacy(context, source, name, mime, video)
            }
        }.getOrDefault(false)
    }

    private fun saveScoped(
        context: Context,
        source: File,
        name: String,
        mime: String,
        video: Boolean
    ): Boolean {
        val resolver = context.contentResolver
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val root = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/$ALBUM")
            // Hidden from the gallery until it is whole, so a half-copied video never
            // shows up as a broken thumbnail.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return false
        return try {
            val out = resolver.openOutputStream(uri) ?: error("no stream")
            out.use { stream -> source.inputStream().use { it.copyTo(stream) } }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
            true
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context,
        source: File,
        name: String,
        mime: String,
        video: Boolean
    ): Boolean {
        val root = Environment.getExternalStoragePublicDirectory(
            if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        )
        val dir = File(root, ALBUM)
        if (!dir.exists() && !dir.mkdirs()) return false
        val target = File(dir, name)
        return try {
            source.inputStream().use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(target.absolutePath),
                arrayOf(mime),
                null
            )
            true
        } catch (e: Exception) {
            target.delete()
            false
        }
    }

    /**
     * Mime type and extension from the file's first bytes. The cached file has no
     * extension and the message does not say what was uploaded, so the bytes are
     * the only honest answer; the gallery refuses or mislabels a file whose name and
     * type disagree.
     */
    private fun sniff(file: File, video: Boolean): Pair<String, String> {
        val head = ByteArray(16)
        val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        fun at(offset: Int, vararg bytes: Int) =
            read >= offset + bytes.size &&
                bytes.indices.all { head[offset + it] == bytes[it].toByte() }

        return when {
            at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg" to "jpg"
            at(0, 0x89, 0x50, 0x4E, 0x47) -> "image/png" to "png"
            at(0, 0x47, 0x49, 0x46, 0x38) -> "image/gif" to "gif"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) ->
                "image/webp" to "webp"
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "video/webm" to "webm"
            // ISO base media: "ftyp" at byte 4. HEIC photos share the box with MP4.
            at(4, 0x66, 0x74, 0x79, 0x70) -> when {
                at(8, 0x68, 0x65, 0x69, 0x63) || at(8, 0x6D, 0x69, 0x66, 0x31) ->
                    "image/heic" to "heic"
                at(8, 0x71, 0x74, 0x20, 0x20) -> "video/quicktime" to "mov"
                else -> "video/mp4" to "mp4"
            }
            video -> "video/mp4" to "mp4"
            else -> "image/jpeg" to "jpg"
        }
    }
}
