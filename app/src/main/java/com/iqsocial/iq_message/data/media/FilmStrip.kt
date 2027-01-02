package com.iqsocial.iq_message.data.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The row of small pictures behind the trim handles.
 *
 * A few frames, spread evenly over the video, each no bigger than it is drawn. They
 * come one at a time as they are read, because a phone can take a second or two over
 * all of them and an empty bar for that long looks broken.
 */
object FilmStrip {

    const val FRAMES = 8

    /** The longest side of one frame. All eight together are about a megabyte. */
    private const val FRAME_PX = 256

    /** The last few videos', so going back to one does not read it again. */
    private val kept = LruCache<String, List<ImageBitmap?>>(6)

    /** One video read at a time, however quickly somebody moves between them. */
    private val gate = Mutex()

    /** The frames so far, [FRAMES] long, with null where one has not come or cannot be had. */
    fun of(context: Context, uri: Uri, durationMs: Long): Flow<List<ImageBitmap?>> = flow {
        val key = uri.toString()
        kept.get(key)?.let {
            emit(it)
            return@flow
        }
        if (durationMs <= 0L) return@flow
        gate.withLock {
            val frames = arrayOfNulls<ImageBitmap>(FRAMES)
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                for (i in 0 until FRAMES) {
                    // Closed meanwhile: the rest of them are for nobody.
                    currentCoroutineContext().ensureActive()
                    frames[i] = frameAt(r, middleOf(i, durationMs)) ?: continue
                    emit(frames.toList())
                }
                if (frames.any { it != null }) kept.put(key, frames.toList())
            } catch (e: RuntimeException) {
                // A file the retriever cannot open or read: the bar works without
                // pictures. Being cancelled is one of these too, and has to go on.
                if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            } catch (_: OutOfMemoryError) {
                // The same: what came so far stays.
            } finally {
                runCatching { r.release() }
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Let go when the preview is closed. */
    fun clear() = kept.evictAll()

    /** The middle of the stretch frame [i] stands for. */
    internal fun middleOf(i: Int, durationMs: Long): Long = durationMs * (2 * i + 1) / (2 * FRAMES)

    private fun frameAt(r: MediaMetadataRetriever, ms: Long): ImageBitmap? {
        val at = ms * 1000L
        // The nearest frame that stands on its own: exact ones cost many times more,
        // and nobody can tell at this size.
        val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val frame: Bitmap? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                r.getScaledFrameAtTime(at, option, FRAME_PX, FRAME_PX)
            } else {
                r.getFrameAtTime(at, option)
            }
        }.getOrNull()
        return frame?.let { PreviewBitmap.prepare(it, FRAME_PX) }
    }
}
