package com.iqsocial.iq_message.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.iqsocial.iq_message.data.remote.MessengerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches and caches the image on a message.
 *
 * `GET /v1/messages/{id}/media` answers **302** to a short-lived R2 link, and the
 * spec is explicit that the redirect must be followed *without* the Authorization
 * header. `HttpURLConnection` would carry it across automatically, so redirects are
 * turned off and the second hop is made by hand.
 */
object MediaCache {

    /** Wide enough to read as the picture, small enough to keep hundreds. */
    private const val TINY_PX = 48
    private const val TINY_BYTES = 4 * 1024 * 1024

    /** Photos on disk are cheap; this is roughly a few hundred of them. */
    private const val DISK_BYTES = 128L * 1024 * 1024
    private const val TRIM_EVERY = 20

    /**
     * A share of the heap rather than a fixed figure, because the right size depends
     * on the device and a number picked here would be wrong on most of them.
     */
    private val CACHE_BYTES = (Runtime.getRuntime().maxMemory() / 8)
        .coerceIn(16L * 1024 * 1024, 64L * 1024 * 1024)
        .toInt()

    /** Decoded images, capped by bytes rather than count so one huge photo cannot evict everything. */
    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    /**
     * Messages whose file could not be fetched.
     *
     * Without this a failure is retried every time the row comes back on screen,
     * which while scrolling means a fresh request per pass - the work that makes a
     * thread of photos stutter, and none of it ever succeeding.
     */
    private val failed = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Where downloaded bytes are kept between launches.
     *
     * Set once at start-up. Without it a photo evicted from memory has to come back
     * over the network, which is what you feel when one scrolls off and then back
     * on: the bubble empties and refills. The decode still has to happen again, but
     * a decode is milliseconds and a round trip is not.
     */
    @Volatile
    var cacheDir: File? = null

    private fun fileFor(messageId: String): File? {
        val dir = cacheDir ?: return null
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty()) return null
        val media = File(dir, "media")
        if (!media.exists() && !media.mkdirs()) return null
        return File(media, safe)
    }

    /**
     * A thumbnail of every photo ever decoded, kept far longer than the full one.
     *
     * At this size a picture is about twelve kilobytes, so a few hundred of them fit
     * where two full-size ones would. The point is the moment a photo scrolls back
     * into view: the full bitmap may be long evicted, and without this the bubble is
     * an empty rectangle until it is fetched and decoded again. Blurred is a far
     * better answer than blank, and it costs nothing to keep.
     */
    private val tiny = object : LruCache<String, ImageBitmap>(TINY_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun peek(messageId: String): ImageBitmap? = cache.get(messageId)

    /**
     * A picture this phone already has, filed under the message it now belongs to.
     *
     * For a photo or video just sent: the bubble was drawing it from the file on
     * this phone, and the moment the server answers, the bubble becomes the
     * server's message and asks for it by that id instead. Without this it would
     * be an empty box until the same picture came back down from the server.
     *
     * [file] is the preview that was uploaded beside it, kept as what the server would
     * have answered with, so it is not fetched after a restart either.
     */
    fun seed(messageId: String, picture: ImageBitmap?, file: File? = null) {
        if (messageId.isBlank()) return
        // Asked for before it was there, it may already be down as not to be had.
        failed -= messageId
        val kept = fileFor(messageId)
        if (file != null && kept != null && !kept.exists()) {
            runCatching { file.copyTo(kept) }.onFailure { kept.delete() }
        }
        if (picture != null && cache.get(messageId) == null) cache.put(messageId, picture)
    }

    /** The blurred stand-in, if this photo has ever been decoded. */
    fun peekTiny(messageId: String): ImageBitmap? = tiny.get(messageId)

    /** For a retry the user asked for; a failure is otherwise remembered. */
    fun forget(messageId: String) {
        failed -= messageId
    }

    /**
     * Signing out: the pictures were from somebody's conversations.
     *
     * Both halves, because both are the account's. The memory caches would go with
     * the process anyway; the files would not, and a photo somebody was sent stays
     * decodable on disk long after they have signed out of the phone.
     */
    fun clear() {
        cache.evictAll()
        tiny.evictAll()
        failed.clear()
        cacheDir?.let { dir ->
            runCatching { File(dir, "media").deleteRecursively() }
            runCatching { File(dir, ARRIVING).deleteRecursively() }
            originals(dir).forEach { runCatching { it.delete() } }
        }
    }

    /**
     * At most this many photos are fetched and decoded at once.
     *
     * Every row that scrolls into view asks for its picture, so flinging through a
     * thread of them used to start a download *and a decode* for each one. Decoding
     * is the expensive half and it is not free of the main thread - enough of them
     * at once and the frame budget goes, which is the stutter you feel as a photo
     * scrolls back in. Three keeps the pipe busy without taking the device over.
     */
    private val gate = Semaphore(3)

    /**
     * Loads already running, keyed by message.
     *
     * The same photo can be asked for twice over - scrolled away and back before the
     * first fetch returned - and without this both would download and decode it. The
     * second caller waits on the first instead.
     */
    private val inFlight = mutableMapOf<String, Deferred<ImageBitmap?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * @param thumbnailOnly for a video, where the file behind `/media` is the video
     *   itself. Falling back to it would download the whole clip and then fail to
     *   decode it as an image - the slowest possible way to arrive at nothing.
     */
    suspend fun load(
        token: String?,
        messageId: String,
        thumbnailOnly: Boolean = false
    ): ImageBitmap? {
        if (token.isNullOrBlank() || messageId.isBlank()) return null
        cache.get(messageId)?.let { return it }
        if (messageId in failed) return null

        // Started on a scope of its own, so a row scrolling away mid-fetch cancels
        // its own wait without throwing away work the next row will want.
        val job = synchronized(inFlight) {
            inFlight[messageId] ?: scope.async {
                try {
                    gate.withPermit { fetchAndDecode(token, messageId, thumbnailOnly) }
                } finally {
                    synchronized(inFlight) { inFlight -= messageId }
                }
            }.also { inFlight[messageId] = it }
        }
        return job.await()
    }

    private fun fetchAndDecode(
        token: String,
        messageId: String,
        thumbnailOnly: Boolean
    ): ImageBitmap? {
        cache.get(messageId)?.let { return it }

        val file = fileFor(messageId)
        // Disk before network. A file that is there was whole when it was written -
        // it is only written after the body has been read in full.
        val bytes = file?.takeIf { it.exists() && it.length() > 0 }
            ?.let { runCatching { it.readBytes() }.getOrNull() }
            ?: runCatching { download(token, messageId, thumbnailOnly) }.getOrNull()
                ?.also { downloaded ->
                    runCatching {
                        file?.writeBytes(downloaded)
                        trimDisk()
                    }
                }
        if (bytes == null) {
            failed += messageId
            return null
        }

        // Bounds first, so a large photo is downsampled instead of decoded whole.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (decoded == null) {
            failed += messageId
            return null
        }
        // Before the small one is made of it. An original, which is what comes when there
        // is no preview, may be stored on its side.
        val bitmap = decoded.turned(
            turnOf(bounds.outMimeType) { bytes.inputStream() }, PreviewBitmap.MAX_EDGE
        )

        rememberTiny(messageId, bitmap)
        return PreviewBitmap.prepare(bitmap).also { cache.put(messageId, it) }
    }

    /* -- the whole photo, for looking at ------------------------------------- */

    /** The longest edge a photo is opened at: sharp when zoomed into, and still drawable. */
    internal const val FULL_EDGE = 2560

    /** What is settled for when there is no memory for that. */
    internal const val LESS_EDGE = 1600
    private const val SMALL_HEAP = 192L * 1024 * 1024

    /** What the originals of photos that were opened may take up on disk. */
    private const val ORIGINAL_BYTES = 128L * 1024 * 1024

    /** The name [GallerySaver] keeps them under too, so neither fetches what the other has. */
    private const val ORIGINAL = "photo_"

    /** Where one is written until it is whole. */
    private const val ARRIVING = "photo_arriving"
    private const val STALE_MS = 60 * 60_000L
    private const val TAG = "MediaCache"

    /** One at a time: two photos opened large at once is what a phone has no memory for. */
    private val fullGate = Semaphore(1)
    private val arriving = mutableMapOf<String, Deferred<File?>>()

    /**
     * The photo itself rather than the preview a bubble shows, the right way up.
     *
     * Not kept here, in the bubbles' cache or in any other: one of these is the size of
     * ten previews. It belongs to whoever asked, and goes when they let go of it. The file
     * it is read from stays on the phone, so opening the photo again costs no data.
     *
     * Null when it cannot be had, or there is no memory for more than the preview. That is
     * then what there is to look at.
     */
    suspend fun loadFull(token: String?, messageId: String): ImageBitmap? {
        if (token.isNullOrBlank() || messageId.isBlank()) return null
        val file = original(token, messageId) ?: return null
        return withContext(Dispatchers.IO) { fullGate.withPermit { decodeFull(file) } }
    }

    /** The edges to try, largest first. A small heap is not asked for the largest. */
    internal fun fullEdges(heapBytes: Long): List<Int> =
        if (heapBytes < SMALL_HEAP) listOf(LESS_EDGE) else listOf(FULL_EDGE, LESS_EDGE)

    /** How much smaller to read it: never under [edge], and less than twice over it. */
    internal fun fullSample(width: Int, height: Int, edge: Int): Int =
        PreviewBitmap.sampleSize(width, height, edge)

    private fun decodeFull(file: File): ImageBitmap? {
        for (edge in fullEdges(Runtime.getRuntime().maxMemory())) {
            try {
                return decodeFull(file, edge)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "No memory for a photo at $edge")
            } catch (e: Exception) {
                Log.w(TAG, "Could not open a photo", e)
                return null
            }
        }
        return null
    }

    private fun decodeFull(file: File, edge: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val turn = turnOf(bounds.outMimeType) { file.inputStream() }
        val options = BitmapFactory.Options().apply {
            inSampleSize = fullSample(bounds.outWidth, bounds.outHeight, edge)
        }
        val decoded = BitmapFactory.decodeFile(file.path, options) ?: return null

        val upright = decoded.turned(turn, edge)
        if (turn != MediaPreparer.Turn.NONE && upright === decoded) {
            // There was no memory to turn it. On its side is worse than the preview,
            // which is not, so a smaller one is tried.
            decoded.recycle()
            throw OutOfMemoryError("turning a photo")
        }
        val (width, height) = PreviewBitmap.size(upright.width, upright.height, edge)
        val photo = if (width == upright.width && height == upright.height) upright
        else try {
            Bitmap.createScaledBitmap(upright, width, height, true)
        } finally {
            upright.recycle()
        }
        // It is mostly drawn at under half its size, where fine print would shimmer.
        photo.setHasMipMap(true)
        photo.prepareToDraw()
        return photo.asImageBitmap()
    }

    /**
     * The file that was sent: from this phone if it is here, and otherwise fetched.
     *
     * What [load] keeps on disk is no use for this. It is the preview, for any message
     * that has one.
     *
     * Fetched on this object's own scope. Closing the photo does not throw away what has
     * come down, and opening it again waits for the same one.
     */
    private suspend fun original(token: String, messageId: String): File? {
        val dir = cacheDir ?: return null
        val job = synchronized(arriving) {
            arriving[messageId] ?: scope.async {
                try {
                    runCatching { findOriginal(dir, token, messageId) }.getOrNull()
                } finally {
                    synchronized(arriving) { arriving -= messageId }
                }
            }.also { arriving[messageId] = it }
        }
        return job.await()
    }

    private suspend fun findOriginal(dir: File, token: String, messageId: String): File? {
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty()) return null
        val kept = File(dir, ORIGINAL + safe)
        if (kept.exists() || MediaFiles.sent(dir, messageId) != null) {
            // Through there even so: it waits for a Save that is still writing this file.
            return MediaFiles.cached(dir, token, messageId, ORIGINAL)?.also {
                // Its age says when it was last looked at, which decides who goes first.
                if (it == kept) kept.setLastModified(System.currentTimeMillis())
            }
        }
        // Somewhere else until it is whole. One cut short by the app being killed would
        // otherwise be taken for the photo from then on.
        val part = File(dir, ARRIVING).apply { mkdirs() }
        File(part, ORIGINAL + safe).delete()
        val got = MediaFiles.cached(part, token, messageId, ORIGINAL) ?: return null
        // An upload's own file, which is not this one's to move.
        if (got.parentFile != part) return got
        if (!got.renameTo(kept)) return got
        trimOriginals(dir, kept)
        return kept
    }

    private fun originals(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(ORIGINAL) }.orEmpty().toList()

    /** Keeps them under [ORIGINAL_BYTES], oldest first, but never [newest]. */
    private fun trimOriginals(dir: File, newest: File) {
        val files = originals(dir).sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= ORIGINAL_BYTES) break
            if (f == newest) continue
            total -= f.length()
            f.delete()
        }
        val before = System.currentTimeMillis() - STALE_MS
        File(dir, ARRIVING).listFiles()?.forEach { if (it.lastModified() < before) it.delete() }
    }

    /** Whether this is only the blurred stand-in, and not yet something to look at. */
    fun isTiny(picture: ImageBitmap): Boolean = maxOf(picture.width, picture.height) <= TINY_PX

    private fun rememberTiny(messageId: String, source: Bitmap) {
        if (tiny.get(messageId) != null) return
        runCatching {
            val scale = TINY_PX.toFloat() / maxOf(source.width, source.height)
            if (scale >= 1f) return
            val small = Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true
            )
            small.prepareToDraw()
            tiny.put(messageId, small.asImageBitmap())
        }
    }

    /**
     * The preview if there is one, the file itself if there is not.
     *
     * Messages sent before thumbnails were declared have none, and the endpoint says
     * so rather than inventing one - so a miss here is ordinary and falls through to
     * the original rather than being treated as a failure.
     */
    private fun download(token: String, messageId: String, thumbnailOnly: Boolean): ByteArray? {
        val thumb = fetch(token, "/v1/messages/$messageId/media/thumbnail")
        if (thumb != null || thumbnailOnly) return thumb
        return fetch(token, "/v1/messages/$messageId/media")
    }

    private fun fetch(token: String, path: String): ByteArray? {
        val first = (URL("${MessengerConfig.BASE_URL}$path")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false          // the token must not travel on
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
        }

        val target = try {
            when (first.responseCode) {
                in 300..399 -> first.getHeaderField("Location")
                in 200..299 -> return first.inputStream.use { it.readAllBytesCompat() }
                else -> null
            }
        } finally {
            first.disconnect()
        }
        if (target.isNullOrBlank()) return null

        // Second hop: signed link, no headers of our own.
        val second = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
        }
        return try {
            if (second.responseCode in 200..299) {
                second.inputStream.use { it.readAllBytesCompat() }
            } else {
                null
            }
        } finally {
            second.disconnect()
        }
    }

    private fun java.io.InputStream.readAllBytesCompat(): ByteArray {
        val out = ByteArrayOutputStream()
        copyTo(out, DEFAULT_BUFFER_SIZE)
        return out.toByteArray()
    }

    /**
     * Keeps the folder under [DISK_BYTES], oldest first.
     *
     * Checked only every so often rather than on every write: listing a directory to
     * save a few megabytes is not worth doing in the middle of a scroll.
     */
    private var writesSinceTrim = 0

    private fun trimDisk() {
        if (++writesSinceTrim < TRIM_EVERY) return
        writesSinceTrim = 0
        val dir = cacheDir?.let { File(it, "media") } ?: return
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= DISK_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    /** The long edge governs decoding so a narrow image cannot bypass downsampling. */
    internal fun sampleFor(width: Int, height: Int): Int =
        PreviewBitmap.sampleSize(width, height)

}
