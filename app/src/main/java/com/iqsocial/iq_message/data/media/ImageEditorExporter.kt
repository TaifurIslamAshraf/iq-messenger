package com.iqsocial.iq_message.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Opens photos to be edited, and makes the files that are sent of the edited ones.
 *
 * What comes out is one flat JPEG. What was under a mosaic is not in it, and neither is
 * where the photo was taken. When one cannot be made nothing takes its place: the photo
 * it was made from may be showing the very thing that was painted over.
 */
object ImageEditorExporter {

    /** The longest edge of what is edited, and of what is sent. */
    const val MAX_EDGE = 2048

    /** What is tried when there is no memory for that. */
    private const val SMALL_EDGE = 1280
    private const val QUALITY = 90

    /** One for each mosaic there is; see [EditMath.blocks]. */
    private val BLUR_WIDTHS = floatArrayOf(0f, 0.06f, 0.2f)
    private const val TAG = "ImageEditor"

    /** [uri] ready to be edited, or null when this phone cannot read it. */
    suspend fun open(context: Context, uri: Uri): EditorPhoto? = withContext(Dispatchers.IO) {
        smallerIfNeeded { edge ->
            decode(context, uri, edge)?.let(::EditorPhoto)?.also { photo ->
                // Ready before they are asked for, which is by the main thread.
                BLUR_WIDTHS.forEach { photo.mosaic(it) }
            }
        }
    }

    /**
     * The file to send for each of [edits], by the photo it was made from.
     *
     * All of them or none: half of what was chosen going out with the rest missing is
     * harder to put right than pressing Send again. One at a time, because two photos
     * open at once is what a small phone has no memory for.
     */
    suspend fun export(context: Context, edits: Map<Uri, ImageEdit>): Result<Map<Uri, Uri>> =
        withContext(Dispatchers.IO) {
            val made = LinkedHashMap<Uri, File>()
            var done = false
            try {
                for ((uri, edit) in edits) {
                    ensureActive()
                    made[uri] = smallerIfNeeded { edge -> flatten(context, uri, edit, edge) }
                        ?: return@withContext Result.failure(IllegalStateException(FAILED))
                }
                done = true
                Result.success(made.mapValues { Uri.fromFile(it.value) })
            } finally {
                if (!done) made.values.forEach { it.delete() }
            }
        }

    private inline fun <T> smallerIfNeeded(make: (edge: Int) -> T?): T? {
        for (edge in intArrayOf(MAX_EDGE, SMALL_EDGE)) {
            try {
                return make(edge)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "No memory for a photo at $edge")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read or write a photo", e)
                return null
            }
        }
        return null
    }

    private fun flatten(context: Context, uri: Uri, edit: ImageEdit, edge: Int): File? {
        var photo: EditorPhoto? = null
        var unclaimed: Bitmap? = null
        val id = UUID.randomUUID().toString()
        val dir = UploadQueue.pendingDir(context)
        val part = File(dir, "$id.part")
        try {
            photo = EditorPhoto(decode(context, uri, edge) ?: return null)
            val size = edit.frame.size(photo.size)
            val w = size.width.roundToInt().coerceAtLeast(1)
            val h = size.height.roundToInt().coerceAtLeast(1)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            unclaimed = out
            val canvas = Canvas(out)
            // A JPEG has nothing to see through. Black is what was behind it on the screen.
            canvas.drawColor(Color.BLACK)
            ImageEditPainter(photo).draw(
                canvas, Placement(edit.frame, photo.size, Rect(0f, 0f, w.toFloat(), h.toFloat())), edit
            )
            photo.recycle()
            photo = null

            // Under another name until it is whole.
            val written = part.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            val file = File(dir, "$id.jpg")
            if (!written || !part.renameTo(file)) return null
            // The bubble opens on this, before anything has been read back. It takes the
            // bitmap over, and lets go of it.
            unclaimed = null
            DeviceGallery.seedPreview(Uri.fromFile(file), PreviewBitmap.prepare(out))
            return file
        } finally {
            photo?.recycle()
            unclaimed?.recycle()
            part.delete()
        }
    }

    /**
     * The photo the right way up, with its longest edge no more than [edge].
     *
     * Never read in much bigger than that: a 108 megapixel photo is 400 MB read whole.
     */
    private fun decode(context: Context, uri: Uri, edge: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, edge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
        }
        val read = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return null
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val turn = Matrix()
        val scale = edge.toFloat() / maxOf(read.width, read.height)
        if (scale < 1f) turn.postScale(scale, scale)
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> turn.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { turn.postRotate(90f); turn.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> turn.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { turn.postRotate(270f); turn.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> turn.postRotate(270f)
        }
        if (turn.isIdentity) return read
        return Bitmap.createBitmap(read, 0, 0, read.width, read.height, turn, true)
            .also { if (it !== read) read.recycle() }
    }

    /**
     * How much smaller to read it. Up to half as big again as [edge] is read and scaled;
     * past that the next step down is taken, which is never less than three quarters of it.
     */
    internal fun sampleFor(width: Int, height: Int, edge: Int): Int {
        var sample = 1
        while (maxOf(width, height) / sample > edge * 3 / 2) sample *= 2
        return sample
    }

    private const val FAILED = "Could not save your edits, so nothing was sent. Try again"
}
