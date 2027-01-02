package com.iqsocial.iq_message.data.media

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * The phone's own photos and videos, for an in-app picker.
 *
 * The system picker needs no permission and is the right default for a one-off
 * choice; a tray that lives in the composer is a different thing — it has to show
 * the roll itself, which means reading MediaStore and asking for access.
 */
object DeviceGallery {

    // Bound decoder work when several local attachments enter the viewport together.
    private val decodeGate = Semaphore(2)

    @Immutable
    data class Item(
        val uri: Uri,
        val isVideo: Boolean,
        val durationMs: Long
    )

    /**
     * What to ask for, which changed in Android 13 and again in 14.
     *
     * Before 13 one storage permission covered everything; after it, images and
     * video are asked for separately. From 14 there is a third answer - "select
     * photos" - and it has to be asked for by name or the system treats the
     * selection as a one-off and asks again on every open.
     */
    val permissions: Array<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )

            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun isGranted(context: Context): Boolean = permissions.any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * The most recent [limit] items, newest first.
     *
     * Images and video come from one query over `MediaStore.Files` rather than two
     * merged ones, so the ordering is the store's own and paging it later stays
     * honest.
     */
    suspend fun recent(context: Context, limit: Int = 120): List<Item> =
        withContext(Dispatchers.IO) {
            if (!isGranted(context)) return@withContext emptyList()

            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.DURATION
            )
            val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
            val args = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
            )
            val order = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

            val items = mutableListOf<Item>()
            runCatching {
                context.contentResolver.query(collection, projection, selection, args, order)
                    ?.use { cursor ->
                        val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                        val typeColumn =
                            cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                        val durationColumn =
                            cursor.getColumnIndex(MediaStore.Files.FileColumns.DURATION)

                        while (cursor.moveToNext() && items.size < limit) {
                            val id = cursor.getLong(idColumn)
                            val isVideo = cursor.getInt(typeColumn) ==
                                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                            val duration =
                                if (durationColumn >= 0 && !cursor.isNull(durationColumn)) {
                                    cursor.getLong(durationColumn)
                                } else {
                                    0L
                                }
                            items += Item(
                                uri = ContentUris.withAppendedId(collection, id),
                                isVideo = isVideo,
                                durationMs = duration
                            )
                        }
                    }
            }
            items
        }

    /* -- thumbnails ---------------------------------------------------------- */

    private val thumbs = object : LruCache<String, ImageBitmap>(THUMB_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun peek(uri: Uri): ImageBitmap? = thumbs.get(uri.toString())

    /**
     * A grid-sized thumbnail.
     *
     * `loadThumbnail` asks the store for one it may already have, which is far
     * cheaper than decoding the original; below API 29 there is no such call, so
     * the bounds are read and the decode is downsampled instead. What the store
     * answers with is the right way up already, and is not to be turned again.
     */
    suspend fun thumbnail(context: Context, uri: Uri): ImageBitmap? {
        thumbs.get(uri.toString())?.let { return it }
        return withContext(Dispatchers.IO) {
            decodeGate.withPermit {
                thumbs.get(uri.toString())?.let { return@withPermit it }
                val bitmap = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        context.contentResolver.loadThumbnail(uri, Size(THUMB_PX, THUMB_PX), null)
                    } else {
                        decodeDownsampled(context, uri)
                    }
                }.getOrNull() ?: return@withPermit null

                PreviewBitmap.prepare(bitmap, THUMB_PX).also { thumbs.put(uri.toString(), it) }
            }
        }
    }

    /** The picture near [targetPx], and the right way up. */
    private fun decodeDownsampled(
        context: Context,
        uri: Uri,
        targetPx: Int = THUMB_PX
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = PreviewBitmap.sampleSize(bounds.outWidth, bounds.outHeight, targetPx)
        }
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val turn = turnOf(bounds.outMimeType) { context.contentResolver.openInputStream(uri) }
        return bitmap.turned(turn, targetPx)
    }

    /* -- bubble-sized previews ----------------------------------------------- */

    private val PREVIEW_CACHE_BYTES = (Runtime.getRuntime().maxMemory() / 16)
        .coerceIn(8L * 1024 * 1024, 32L * 1024 * 1024)
        .toInt()

    private val previews = object : LruCache<String, ImageBitmap>(PREVIEW_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun peekPreview(uri: Uri): ImageBitmap? = previews.get(uri.toString())

    /** For a file this app has just made, whose picture is still in hand. */
    fun seedPreview(uri: Uri, picture: ImageBitmap) {
        previews.put(uri.toString(), picture)
    }

    /** For a file that has been written over: what was read from it is not what it holds. */
    fun forgetPreview(uri: Uri) {
        previews.remove(uri.toString())
    }

    /**
     * [uri] drawn from [ms] into the video rather than from its beginning.
     *
     * Said in the address, as links to a moment in a video say it, because the address
     * is what a bubble is drawn from and what its picture is kept under.
     */
    fun at(uri: Uri, ms: Long): Uri =
        if (ms <= 0L) uri else uri.buildUpon().fragment(AT + ms).build()

    /**
     * The picture at bubble size, for one being uploaded.
     *
     * Not [thumbnail]: that is 256px for a grid tile, and a bubble is three times
     * that across, so a tile stretched into one is visibly soft. The file is on the
     * device either way, so there is no reason to show a worse copy of it than the
     * one that is about to be sent.
     *
     * [video] is what the caller knows it to be. The system only says so for a file
     * another app is sharing: about one of this app's own it says nothing, so a video
     * still going up after a restart was opened as a photo, and drawn as an empty box.
     */
    suspend fun preview(context: Context, uri: Uri, video: Boolean = false): ImageBitmap? {
        previews.get(uri.toString())?.let { return it }
        return withContext(Dispatchers.IO) {
            decodeGate.withPermit {
                previews.get(uri.toString())?.let { return@withPermit it }
                val at = uri.fragment?.takeIf { it.startsWith(AT) }
                    ?.removePrefix(AT)?.toLongOrNull() ?: 0L
                val file = if (at > 0L) uri.buildUpon().fragment(null).build() else uri
                // Exactly there when it is the start of a cut. The nearest whole frame
                // can be seconds before it, and that is a part that was cut out.
                val option = if (at > 0L) MediaMetadataRetriever.OPTION_CLOSEST
                else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                val bitmap = runCatching {
                    val moving = !uri.path.orEmpty().endsWith(UploadQueue.THUMB) &&
                        (video || at > 0L || context.contentResolver.getType(uri)
                            .orEmpty().startsWith("video/"))
                    if (moving) {
                        withRetriever { r ->
                            r.setDataSource(context, file)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                r.getScaledFrameAtTime(at * 1000L, option, PREVIEW_PX, PREVIEW_PX)
                            } else {
                                r.getFrameAtTime(at * 1000L, option)
                            }
                        }
                    } else {
                        decodeDownsampled(context, uri, PREVIEW_PX)
                    }
                }.getOrNull() ?: return@withPermit null
                PreviewBitmap.prepare(bitmap).also { previews.put(uri.toString(), it) }
            }
        }
    }

    private const val AT = "t="
    private const val THUMB_PX = 256
    private const val THUMB_CACHE_BYTES = 16 * 1024 * 1024
    /** The same ceiling a message photo gets; a bubble is a bubble either way. */
    private const val PREVIEW_PX = PreviewBitmap.MAX_EDGE
}

/** The formats a camera writes, which are the ones that say which way up they are. */
private val TURNABLE = setOf("image/jpeg", "image/heic", "image/heif", "image/webp")

/**
 * The turn a picture asks for, which `BitmapFactory` reads past.
 *
 * A phone held upright mostly stores the photo on its side with a note to turn it. The
 * note is at the front of the file, so no more than that is read, and nothing at all of a
 * type that has none: a PNG, which is what a screenshot is, is not even opened.
 */
internal fun turnOf(mime: String?, open: () -> InputStream?): MediaPreparer.Turn {
    if (mime !in TURNABLE) return MediaPreparer.Turn.NONE
    return runCatching {
        open()?.use {
            MediaPreparer.turnFor(
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            )
        }
    }.getOrNull() ?: MediaPreparer.Turn.NONE
}

/**
 * A newly decoded picture the right way up, or itself when it is already.
 *
 * Takes the bitmap over, as [PreviewBitmap.prepare] does. Turned and brought down to
 * [maxEdge] in one go, so the copy is never bigger than what is drawn. With no memory for
 * even that it is given back as it was: on its side is better than not there.
 */
internal fun Bitmap.turned(turn: MediaPreparer.Turn, maxEdge: Int): Bitmap {
    if (turn == MediaPreparer.Turn.NONE) return this
    val scale = minOf(1f, maxEdge.toFloat() / maxOf(width, height))
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(turn.degrees.toFloat())
        if (turn.mirrored) postScale(-1f, 1f)
    }
    val upright = try {
        Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    } catch (e: OutOfMemoryError) {
        Log.w("DeviceGallery", "No memory to turn a picture")
        return this
    }
    if (upright !== this) recycle()
    return upright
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
