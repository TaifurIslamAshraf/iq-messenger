package com.iqsocial.iq_message.data.media

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import java.util.IdentityHashMap
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A photo opened for editing: upright, and no bigger than what is sent. */
class EditorPhoto(val bitmap: Bitmap) {
    val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())

    private val mosaics = HashMap<Int, Bitmap>()

    /**
     * The whole photo as blocks, [EditMath.blocks] of them along its longest edge.
     *
     * Shrunk until each block is one pixel, which is where what was there is lost, and
     * then blown up again. Kept small: it is stretched over the photo when it is drawn.
     */
    @Synchronized
    fun mosaic(width: Float): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        // A block of a tiny picture still has to cover something.
        val cells = EditMath.blocks(width).coerceAtMost((longest / MIN_BLOCK).coerceAtLeast(2))
        return mosaics.getOrPut(cells) {
            val across = (bitmap.width.toFloat() * cells / longest).roundToInt().coerceAtLeast(1)
            val down = (bitmap.height.toFloat() * cells / longest).roundToInt().coerceAtLeast(1)
            // By halves, so that every pixel counts towards its block. One big step reads
            // only a few of them, and what it leaves is a coarse copy, not an average.
            var small = bitmap
            while (small.width / 2 >= across && small.height / 2 >= down) {
                small = small.scaled(small.width / 2, small.height / 2, smooth = true)
            }
            small = small.scaled(across, down, smooth = true)
            // Blown up here and not left to the canvas: some phones smooth what they
            // stretch whatever they are told, and the screen would not match the file.
            small.scaled(across * BLOCK_PX, down * BLOCK_PX, smooth = false)
        }
    }

    /** The next size of it, letting go of the one before unless that is the photo itself. */
    private fun Bitmap.scaled(w: Int, h: Int, smooth: Boolean): Bitmap {
        val next = Bitmap.createScaledBitmap(this, w, h, smooth)
        if (next !== this && this !== bitmap) recycle()
        return next
    }

    /** Only when nothing can still be drawing it, so never for the one on the screen. */
    fun recycle() {
        mosaics.values.forEach { if (it !== bitmap) it.recycle() }
        mosaics.clear()
        bitmap.recycle()
    }

    private companion object {
        const val MIN_BLOCK = 10
        const val BLOCK_PX = 8
    }
}

/**
 * Draws a photo and what was done to it.
 *
 * The screen and the exported file both come from here. The only thing that differs
 * between them is the [Placement], so there is no second version to disagree with the
 * first about where an arrow points. One for each canvas: it is not for two threads.
 */
class ImageEditPainter(val photo: EditorPhoto) {

    private val width = photo.size.width
    private val height = photo.size.height
    private val unit = Placement.unit(photo.size)

    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)

    /** By the very layer: a line that is still being drawn is a new one each time. */
    private val paths = IdentityHashMap<Layer, Path>()

    /** [held] is what is in the hand: over everything, and not cut off at the picture's edge. */
    fun draw(canvas: Canvas, place: Placement, edit: ImageEdit, held: Movable? = null) {
        // Let go of already, by a screen on its way out.
        if (photo.bitmap.isRecycled) return
        canvas.save()
        canvas.clipRect(place.view.left, place.view.top, place.view.right, place.view.bottom)
        canvas.concat(matrix(place))
        canvas.drawBitmap(photo.bitmap, 0f, 0f, picture)
        // The mosaic hides the photo, so it goes on the photo, whatever order they were
        // made in. A mark made to be seen is not lost under one made later.
        edit.layers.forEach { if (it is BlurLayer) draw(canvas, it) }
        edit.layers.forEach { if (it !is BlurLayer && it.id != held?.id) draw(canvas, it) }
        canvas.restore()
        if (held != null) {
            canvas.save()
            canvas.concat(matrix(place))
            draw(canvas, held)
            canvas.restore()
        }
        if (paths.size > MAX_PATHS) paths.clear()
    }

    /** From the pixels of the photo to those of the view, by where three corners land. */
    private fun matrix(place: Placement): Matrix {
        val a = place.toView(Offset(0f, 0f))
        val b = place.toView(Offset(1f, 0f))
        val c = place.toView(Offset(0f, 1f))
        return Matrix().apply {
            setPolyToPoly(
                floatArrayOf(0f, 0f, width, 0f, 0f, height), 0,
                floatArrayOf(a.x, a.y, b.x, b.y, c.x, c.y), 0, 3
            )
        }
    }

    private fun draw(canvas: Canvas, layer: Layer) {
        when (layer) {
            is PenLayer -> {
                line.shader = null
                line.color = layer.color
                stroke(canvas, layer, layer.points, layer.width)
            }

            is BlurLayer -> {
                val mosaic = photo.mosaic(layer.width)
                line.color = OPAQUE
                line.shader = BitmapShader(mosaic, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(
                        Matrix().apply { setScale(width / mosaic.width, height / mosaic.height) }
                    )
                }
                stroke(canvas, layer, layer.points, layer.width)
                line.shader = null
            }

            is ShapeLayer -> shape(canvas, layer)

            is Movable -> {
                canvas.save()
                canvas.translate(layer.center.x * width, layer.center.y * height)
                canvas.rotate(layer.degrees)
                val s = layer.size * unit
                when (layer) {
                    is StickerLayer -> StickerArt.draw(canvas, layer.sticker, s)
                    is TextLayer -> TextArt.draw(canvas, layer, s)
                }
                canvas.restore()
            }
        }
    }

    private fun stroke(canvas: Canvas, layer: Layer, points: List<Offset>, thick: Float) {
        line.strokeWidth = thick * unit
        val path = paths.getOrPut(layer) {
            Path().apply {
                val first = points.firstOrNull() ?: return@apply
                moveTo(first.x * width, first.y * height)
                // A tap is a dot, and a line of no length is not drawn on every phone.
                if (points.size == 1) lineTo(first.x * width + 0.1f, first.y * height)
                for (i in 1 until points.size) {
                    val from = points[i - 1]
                    val to = points[i]
                    // Through the middles, bent at the points: a hand moves in curves.
                    quadTo(
                        from.x * width, from.y * height,
                        (from.x + to.x) / 2f * width, (from.y + to.y) / 2f * height
                    )
                }
                points.last().let { lineTo(it.x * width, it.y * height) }
            }
        }
        canvas.drawPath(path, line)
    }

    private fun shape(canvas: Canvas, layer: ShapeLayer) {
        val thick = layer.width * unit
        line.shader = null
        line.color = layer.color
        line.strokeWidth = thick
        val from = Offset(layer.from.x * width, layer.from.y * height)
        val to = Offset(layer.to.x * width, layer.to.y * height)
        val box = RectF(minOf(from.x, to.x), minOf(from.y, to.y), maxOf(from.x, to.x), maxOf(from.y, to.y))
        when (layer.kind) {
            ShapeKind.Oval -> canvas.drawOval(box, line)
            ShapeKind.Box -> canvas.drawRoundRect(box, thick, thick, line)
            ShapeKind.Arrow -> {
                val head = EditMath.arrow(from, to, thick)
                canvas.drawLine(from.x, from.y, head.neck.x, head.neck.y, line)
                solid.color = layer.color
                canvas.drawPath(
                    Path().apply {
                        moveTo(to.x, to.y)
                        lineTo(head.left.x, head.left.y)
                        lineTo(head.right.x, head.right.y)
                        close()
                    },
                    solid
                )
            }
        }
    }

    /** How big it is, in the pixels of the photo, before it is turned. */
    fun sizeOf(layer: Movable): Size {
        val s = layer.size * unit
        return when (layer) {
            is StickerLayer -> Size(s * StickerArt.aspect(layer.sticker), s)
            is TextLayer -> TextArt.size(layer) * s
        }
    }

    /** The topmost thing that can be picked up at [p], a place in the photo. */
    fun at(edit: ImageEdit, p: Offset, slackPx: Float): Movable? =
        edit.layers.asReversed().firstOrNull { it is Movable && hits(it, p, slackPx) } as? Movable

    private fun hits(layer: Movable, p: Offset, slackPx: Float): Boolean = EditMath.hits(
        Offset(p.x * width, p.y * height),
        Offset(layer.center.x * width, layer.center.y * height),
        sizeOf(layer), layer.degrees, slackPx
    )

    private companion object {
        const val OPAQUE = 0xFF000000.toInt()
        const val MAX_PATHS = 400
    }
}

/* -- text ------------------------------------------------------------------ */

/**
 * Words, laid out once at a fixed size and scaled from there.
 *
 * Laid out at the size it is drawn, the same sentence can break in a different place on
 * the screen and in the file, by the rounding of a letter's width.
 */
object TextArt {
    private const val EM = 100f

    /** As wide as a line gets, in letters' heights. */
    const val WRAP = 10f
    private const val PAD_X = 0.4f
    private const val PAD_Y = 0.18f
    private const val SOFT = 0x8C000000.toInt()

    private class Laid(val layout: StaticLayout, val wide: Float)

    private val cache = LruCache<String, Laid>(32)

    private fun laid(text: String): Laid = cache.get(text) ?: run {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = EM
            typeface = Typeface.DEFAULT_BOLD
        }
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, (WRAP * EM).toInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val wide = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: 0f
        Laid(layout, wide).also { cache.put(text, it) }
    }

    /** In letters' heights, with the pill round it whether or not there is one. */
    fun size(layer: TextLayer): Size = laid(layer.text).let {
        Size(it.wide / EM + 2 * PAD_X, it.layout.height / EM + 2 * PAD_Y)
    }

    /** Black or white, whichever can be read on [color]. */
    fun on(color: Int): Int {
        val r = color shr 16 and 0xFF
        val g = color shr 8 and 0xFF
        val b = color and 0xFF
        return if (r * 299 + g * 587 + b * 114 > 150_000) 0xFF121214.toInt() else 0xFFFFFFFF.toInt()
    }

    @Synchronized
    fun draw(canvas: Canvas, layer: TextLayer, em: Float) {
        val it = laid(layer.text)
        val box = size(layer)
        canvas.save()
        canvas.scale(em / EM, em / EM)
        if (layer.back != TextBack.None) {
            val w = box.width * EM / 2f
            val h = box.height * EM / 2f
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (layer.back == TextBack.Solid) layer.color else SOFT
            }
            canvas.drawRoundRect(RectF(-w, -h, w, h), EM * 0.35f, EM * 0.35f, fill)
        }
        it.layout.paint.color = if (layer.back == TextBack.Solid) on(layer.color) else layer.color
        // Bare letters lie on whatever the photo has there, so they carry their own edge.
        if (layer.back == TextBack.None) it.layout.paint.setShadowLayer(6f, 0f, 2f, 0x80000000.toInt())
        else it.layout.paint.clearShadowLayer()
        canvas.translate(-WRAP * EM / 2f, -it.layout.height / 2f)
        it.layout.draw(canvas)
        canvas.restore()
    }
}

/* -- stickers -------------------------------------------------------------- */

/** The built-in stickers, each drawn in a box 100 high with its middle at 0, 0. */
object StickerArt {

    private const val WHITE = 0xFFFFFFFF.toInt()

    fun aspect(sticker: Sticker): Float = when {
        sticker is Sticker.Drawn && (sticker.art == Art.Underline || sticker.art == Art.Marker) -> 3.2f
        else -> 1f
    }

    /** Whether this phone's font has it. An old one is missing the newer faces. */
    fun canDraw(sticker: Sticker): Boolean =
        sticker !is Sticker.Emoji || Paint().hasGlyph(sticker.text)

    fun draw(canvas: Canvas, sticker: Sticker, height: Float) {
        when (sticker) {
            is Sticker.Emoji -> canvas.drawBitmap(
                emoji(sticker.text), null,
                RectF(-height / 2f, -height / 2f, height / 2f, height / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            )

            is Sticker.Drawn -> {
                canvas.save()
                canvas.scale(height / 100f, height / 100f)
                art(canvas, sticker.art, sticker.color)
                canvas.restore()
            }
        }
    }

    private const val EMOJI_PX = 320
    private val emojis = LruCache<String, Bitmap>(48)

    /** As a picture, because letters this big are not drawn at all by some older phones. */
    private fun emoji(text: String): Bitmap = emojis.get(text) ?: run {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = EMOJI_PX * 0.76f
            color = 0xFF000000.toInt()
        }
        val wide = paint.measureText(text)
        if (wide > EMOJI_PX) paint.textSize *= EMOJI_PX / wide
        val made = Bitmap.createBitmap(EMOJI_PX, EMOJI_PX, Bitmap.Config.ARGB_8888)
        val m = paint.fontMetrics
        Canvas(made).drawText(
            text, (EMOJI_PX - paint.measureText(text)) / 2f, EMOJI_PX / 2f - (m.ascent + m.descent) / 2f, paint
        )
        made.also { emojis.put(text, it) }
    }

    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    /** The shape in its colour, with a white edge so that it shows up on anything. */
    private fun edged(canvas: Canvas, path: Path, color: Int) {
        canvas.drawPath(path, stroke(WHITE, 10f))
        canvas.drawPath(path, fill(color))
    }

    private fun badge(canvas: Canvas, color: Int, mark: Path) {
        canvas.drawCircle(0f, 0f, 48f, fill(WHITE))
        canvas.drawCircle(0f, 0f, 43f, fill(color))
        canvas.drawPath(mark, stroke(WHITE, 11f))
    }

    private fun lettered(canvas: Canvas, color: Int, text: String) {
        badge(canvas, color, Path())
        val paint = fill(TextArt.on(color)).apply {
            textSize = 62f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, 0f, -(paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f, paint)
    }

    private fun arrow(canvas: Canvas, color: Int, degrees: Float) {
        canvas.save()
        canvas.rotate(degrees)
        edged(
            canvas,
            Path().apply {
                moveTo(44f, 0f)
                lineTo(4f, 36f); lineTo(4f, 15f)
                lineTo(-44f, 15f); lineTo(-44f, -15f)
                lineTo(4f, -15f); lineTo(4f, -36f)
                close()
            },
            color
        )
        canvas.restore()
    }

    private fun spikes(count: Int, outer: Float, inner: Float) = Path().apply {
        for (i in 0 until count * 2) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.PI * i / count - Math.PI / 2
            val x = (r * cos(a)).toFloat()
            val y = (r * sin(a)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private fun art(canvas: Canvas, art: Art, color: Int) {
        when (art) {
            Art.ArrowRight -> arrow(canvas, color, 0f)
            Art.ArrowDown -> arrow(canvas, color, 90f)
            Art.ArrowLeft -> arrow(canvas, color, 180f)
            Art.ArrowUp -> arrow(canvas, color, 270f)
            Art.ArrowCurved -> {
                val shaft = Path().apply {
                    moveTo(-38f, 34f)
                    cubicTo(-36f, -14f, -8f, -26f, 14f, -22f)
                }
                val head = Path().apply {
                    moveTo(42f, -14f); lineTo(10f, -44f); lineTo(6f, 4f); close()
                }
                canvas.drawPath(shaft, stroke(WHITE, 24f))
                canvas.drawPath(head, stroke(WHITE, 10f))
                canvas.drawPath(shaft, stroke(color, 14f))
                canvas.drawPath(head, fill(color))
            }

            Art.Check -> badge(canvas, color, Path().apply {
                moveTo(-20f, 2f); lineTo(-6f, 17f); lineTo(21f, -14f)
            })

            Art.Cross -> badge(canvas, color, Path().apply {
                moveTo(-16f, -16f); lineTo(16f, 16f); moveTo(16f, -16f); lineTo(-16f, 16f)
            })

            Art.Alert -> lettered(canvas, color, "!")
            Art.Question -> lettered(canvas, color, "?")
            Art.One -> lettered(canvas, color, "1")
            Art.Two -> lettered(canvas, color, "2")
            Art.Three -> lettered(canvas, color, "3")

            Art.Ring -> canvas.drawCircle(0f, 0f, 44f, stroke(color, 9f))
            Art.Frame -> canvas.drawRoundRect(RectF(-44f, -44f, 44f, 44f), 10f, 10f, stroke(color, 9f))
            // These two are 320 wide.
            Art.Underline -> canvas.drawPath(
                Path().apply { moveTo(-145f, 8f); quadTo(-10f, -22f, 145f, 2f); moveTo(-95f, 34f); quadTo(20f, 12f, 110f, 28f) },
                stroke(color, 13f)
            )

            Art.Marker -> canvas.drawRoundRect(
                RectF(-156f, -44f, 156f, 44f), 14f, 14f, fill(color and 0x00FFFFFF or 0x66000000)
            )

            Art.Star -> edged(canvas, spikes(5, 44f, 19f), color)
            Art.Burst -> edged(canvas, spikes(12, 45f, 31f), color)
        }
    }
}
