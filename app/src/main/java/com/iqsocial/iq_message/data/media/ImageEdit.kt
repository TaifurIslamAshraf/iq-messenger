package com.iqsocial.iq_message.data.media

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * What has been done to a photo, and where, with no pixels in it.
 *
 * Every place is a fraction of the whole upright photo, 0..1 across and 0..1 down, and
 * every length a fraction of its longest edge. Nothing here knows how big the screen is.
 * The screen and the file that is sent are both drawn from this, by the same code, each
 * through a [Placement] of its own, which is what puts a mark on the same spot in both.
 *
 * Cropping and turning do not move any of it. They only choose which part is looked at,
 * so a mark made before a crop and one made after are measured from the same corner.
 */

/** The part of the photo that is kept, and how many quarter turns clockwise it is shown at. */
@Immutable
data class Frame(val crop: Rect = FULL, val turns: Int = 0) {

    private val sideways: Boolean get() = turns % 2 != 0

    /** From a place in what is shown to the same place in the photo. */
    fun toPhoto(p: Offset): Offset {
        val q = when (turns) {
            1 -> Offset(p.y, 1f - p.x)
            2 -> Offset(1f - p.x, 1f - p.y)
            3 -> Offset(1f - p.y, p.x)
            else -> p
        }
        return Offset(crop.left + q.x * crop.width, crop.top + q.y * crop.height)
    }

    /** And back. */
    fun fromPhoto(p: Offset): Offset {
        val x = (p.x - crop.left) / crop.width
        val y = (p.y - crop.top) / crop.height
        return when (turns) {
            1 -> Offset(1f - y, x)
            2 -> Offset(1f - x, 1f - y)
            3 -> Offset(y, 1f - x)
            else -> Offset(x, y)
        }
    }

    fun toPhoto(r: Rect): Rect = around(toPhoto(r.topLeft), toPhoto(r.bottomRight))
    fun fromPhoto(r: Rect): Rect = around(fromPhoto(r.topLeft), fromPhoto(r.bottomRight))

    /** How big what is shown is, in the pixels of a photo of this size. */
    fun size(photo: Size): Size {
        val w = crop.width * photo.width
        val h = crop.height * photo.height
        return if (sideways) Size(h, w) else Size(w, h)
    }

    companion object {
        val FULL = Rect(0f, 0f, 1f, 1f)

        /** Whole turns come off, so that four quarter turns are no change at all. */
        fun of(crop: Rect, turns: Int): Frame = Frame(crop, ((turns % 4) + 4) % 4)
    }
}

private fun around(a: Offset, b: Offset): Rect =
    Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))

/**
 * A photo of [photo] pixels, seen through [frame], filling [view].
 *
 * [view] is a rectangle on the screen, or the whole of the file being made.
 */
@Immutable
data class Placement(val frame: Frame, val photo: Size, val view: Rect) {

    /** How many pixels of [view] one pixel of the photo covers. */
    val scale: Float get() = view.width / frame.size(photo).width

    fun toPhoto(p: Offset): Offset =
        frame.toPhoto(Offset((p.x - view.left) / view.width, (p.y - view.top) / view.height))

    fun toView(n: Offset): Offset {
        val p = frame.fromPhoto(n)
        return Offset(view.left + p.x * view.width, view.top + p.y * view.height)
    }

    /** The longest edge of what is shown, against the longest edge of the photo. */
    val zoom: Float
        get() {
            val shown = frame.size(photo)
            return maxOf(shown.width, shown.height) / unit(photo)
        }

    companion object {
        /** What a length of 1 is. */
        fun unit(photo: Size): Float = maxOf(photo.width, photo.height)

        /** The biggest [content] can be inside [area], in the middle of it. */
        fun fit(content: Size, area: Rect): Rect {
            if (content.width <= 0f || content.height <= 0f || area.width <= 0f || area.height <= 0f) {
                return Rect(area.center, 0f)
            }
            val s = minOf(area.width / content.width, area.height / content.height)
            val w = content.width * s
            val h = content.height * s
            val left = area.left + (area.width - w) / 2f
            val top = area.top + (area.height - h) / 2f
            return Rect(left, top, left + w, top + h)
        }
    }
}

/* -- what is on it --------------------------------------------------------- */

sealed interface Layer {
    val id: Long
}

/** A line drawn with a finger. */
@Immutable
data class PenLayer(
    override val id: Long, val points: List<Offset>, val color: Int, val width: Float
) : Layer

enum class ShapeKind { Arrow, Oval, Box }

/** An arrow pointing at [to], or a shape with the two in opposite corners. */
@Immutable
data class ShapeLayer(
    override val id: Long, val kind: ShapeKind, val from: Offset, val to: Offset,
    val color: Int, val width: Float
) : Layer

/** Where the photo is hidden under a mosaic. Always under everything else. */
@Immutable
data class BlurLayer(
    override val id: Long, val points: List<Offset>, val width: Float
) : Layer

/** Something that can be picked up: moved, turned, and made bigger or smaller. */
sealed interface Movable : Layer {
    val center: Offset
    val size: Float
    val degrees: Float
    fun placed(center: Offset, size: Float, degrees: Float): Movable
}

/** [size] is its height. */
@Immutable
data class StickerLayer(
    override val id: Long, val sticker: Sticker,
    override val center: Offset, override val size: Float, override val degrees: Float = 0f
) : Movable {
    override fun placed(center: Offset, size: Float, degrees: Float) =
        copy(center = center, size = size, degrees = degrees)
}

enum class TextBack { None, Solid, Soft }

/** [size] is the height of its letters. */
@Immutable
data class TextLayer(
    override val id: Long, val text: String, val color: Int, val back: TextBack,
    override val center: Offset, override val size: Float, override val degrees: Float = 0f
) : Movable {
    override fun placed(center: Offset, size: Float, degrees: Float) =
        copy(center = center, size = size, degrees = degrees)
}

/** Everything done to one photo. An untouched one is equal to `ImageEdit()`. */
@Immutable
data class ImageEdit(val frame: Frame = Frame(), val layers: List<Layer> = emptyList()) {

    val isNone: Boolean get() = this == NONE

    val nextId: Long get() = (layers.maxOfOrNull { it.id } ?: 0L) + 1L

    fun movable(id: Long?): Movable? =
        layers.firstOrNull { it.id == id } as? Movable

    /** With [layer] on top, in place of what had its id. */
    fun with(layer: Layer): ImageEdit = copy(layers = layers.filter { it.id != layer.id } + layer)

    fun without(id: Long): ImageEdit = copy(layers = layers.filter { it.id != id })

    companion object {
        val NONE = ImageEdit()
    }
}

/**
 * What was done, what it is now, and what was taken back.
 *
 * Whole states and not the steps between them: nothing has to know how to undo itself,
 * so a crop, a stroke and a sticker being thrown away all come back the same way. They
 * share their layers, so a hundred of them is not a hundred copies.
 */
@Immutable
data class EditHistory(
    private val past: List<ImageEdit> = emptyList(),
    val now: ImageEdit = ImageEdit.NONE,
    private val ahead: List<ImageEdit> = emptyList()
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = ahead.isNotEmpty()

    /** Doing something new gives up what had been taken back. Doing nothing does not. */
    fun push(next: ImageEdit): EditHistory =
        if (next == now) this
        else EditHistory((past + now).takeLast(LIMIT), next, emptyList())

    fun undo(): EditHistory =
        if (past.isEmpty()) this
        else EditHistory(past.dropLast(1), past.last(), listOf(now) + ahead)

    fun redo(): EditHistory =
        if (ahead.isEmpty()) this
        else EditHistory(past + now, ahead.first(), ahead.drop(1))

    companion object {
        const val LIMIT = 100
    }
}

/* -- arithmetic of the tools ----------------------------------------------- */

object EditMath {

    /** Where an arrow's shaft stops and its head is, in pixels. */
    class Arrow(val neck: Offset, val left: Offset, val right: Offset)

    /**
     * The head grows with the line, but never past most of a short arrow, or one drawn
     * between two things close together would be all head.
     */
    fun arrow(from: Offset, to: Offset, width: Float): Arrow {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val length = hypot(dx, dy)
        if (length <= 0f) return Arrow(to, to, to)
        val head = minOf(width * 4.2f, length * 0.6f)
        val half = head * 0.52f
        val ux = dx / length
        val uy = dy / length
        val base = Offset(to.x - ux * head, to.y - uy * head)
        return Arrow(
            // A little inside the head, so there is no hairline between the two.
            neck = Offset(base.x + ux * head * 0.2f, base.y + uy * head * 0.2f),
            left = Offset(base.x - uy * half, base.y + ux * half),
            right = Offset(base.x + uy * half, base.y - ux * half)
        )
    }

    /** Whether [p] is on a [size] box round [center] turned by [degrees], give or take [slack]. */
    fun hits(p: Offset, center: Offset, size: Size, degrees: Float, slack: Float): Boolean {
        val turn = Math.toRadians(-degrees.toDouble())
        val dx = p.x - center.x
        val dy = p.y - center.y
        val x = dx * cos(turn) - dy * sin(turn)
        val y = dx * sin(turn) + dy * cos(turn)
        return abs(x) <= size.width / 2f + slack && abs(y) <= size.height / 2f + slack
    }

    /** Whether any of a mark is inside [crop]. One that is not would be an undo of nothing. */
    fun shows(layer: Layer, crop: Rect): Boolean {
        val (points, reach) = when (layer) {
            is PenLayer -> layer.points to layer.width / 2f
            is BlurLayer -> layer.points to layer.width / 2f
            is ShapeLayer -> listOf(layer.from, layer.to) to layer.width / 2f
            is Movable -> return true
        }
        if (points.isEmpty()) return false
        return points.maxOf { it.x } + reach > crop.left && points.minOf { it.x } - reach < crop.right &&
            points.maxOf { it.y } + reach > crop.top && points.minOf { it.y } - reach < crop.bottom
    }

    /** Brought back over the picture, if it was let go of beside it. */
    fun inside(center: Offset, crop: Rect): Offset =
        Offset(center.x.coerceIn(crop.left, crop.right), center.y.coerceIn(crop.top, crop.bottom))

    /** Straightened when it is nearly straight: a level line is nearly always what is meant. */
    fun settle(degrees: Float, within: Float = 4f): Float {
        val d = ((degrees % 360f) + 360f) % 360f
        val nearest = (d / 90f).roundToInt() * 90f
        return (if (abs(d - nearest) <= within) nearest else d) % 360f
    }

    /**
     * How many blocks long the mosaic is under a brush this wide.
     *
     * Coarser under a wide one: a wide brush is for large letters, and blocks that hide
     * small print leave a large word quite readable.
     */
    fun blocks(width: Float): Int = when {
        width < 0.045f -> 44
        width < 0.085f -> 30
        else -> 20
    }
}

/**
 * The crop box while it is being dragged, 0..1 across what is on the screen.
 *
 * `ratio` everywhere is width over height in those same fractions, not in pixels: a
 * square of a wide photo is not a square of its fractions. See [ratioFor]. Null for any.
 */
object CropBox {

    enum class Corner(val left: Boolean, val top: Boolean) {
        TopLeft(true, true), TopRight(false, true), BottomLeft(true, false), BottomRight(false, false)
    }

    /** The smallest a side can be. */
    const val MIN = 0.1f

    fun ratioFor(pixels: Float, shown: Size): Float = pixels * shown.height / shown.width

    /** The biggest box of [ratio] in the middle of the picture. */
    fun largest(ratio: Float): Rect {
        val w = minOf(1f, ratio)
        val h = w / ratio
        return Rect((1f - w) / 2f, (1f - h) / 2f, (1f + w) / 2f, (1f + h) / 2f)
    }

    /** [corner] dragged by [by], the opposite one staying where it is. */
    fun resize(box: Rect, corner: Corner, by: Offset, ratio: Float?): Rect {
        // From the corner that stays: how far there is to go, and how far it has gone.
        val anchorX = if (corner.left) box.right else box.left
        val anchorY = if (corner.top) box.bottom else box.top
        val roomX = if (corner.left) anchorX else 1f - anchorX
        val roomY = if (corner.top) anchorY else 1f - anchorY
        var w = box.width + if (corner.left) -by.x else by.x
        var h = box.height + if (corner.top) -by.y else by.y
        if (ratio == null) {
            w = w.coerceIn(minOf(MIN, roomX), roomX)
            h = h.coerceIn(minOf(MIN, roomY), roomY)
        } else {
            val most = minOf(roomX, roomY * ratio)
            val least = maxOf(MIN, MIN * ratio).coerceAtMost(most)
            w = maxOf(w, h * ratio).coerceIn(least, most)
            h = w / ratio
        }
        return Rect(
            if (corner.left) anchorX - w else anchorX,
            if (corner.top) anchorY - h else anchorY,
            if (corner.left) anchorX else anchorX + w,
            if (corner.top) anchorY else anchorY + h
        )
    }

    fun move(box: Rect, by: Offset): Rect = box.translate(
        by.x.coerceIn(-box.left, (1f - box.right).coerceAtLeast(-box.left)),
        by.y.coerceIn(-box.top, (1f - box.bottom).coerceAtLeast(-box.top))
    )

    /** The same part of the picture, once that has been turned a quarter clockwise. */
    fun turned(box: Rect): Rect = Rect(1f - box.bottom, box.left, 1f - box.top, box.right)

    /** A side a hair from the edge is on it. */
    fun snapped(box: Rect): Rect {
        fun s(v: Float) = if (v < SNAP) 0f else if (v > 1f - SNAP) 1f else v
        return Rect(s(box.left), s(box.top), s(box.right), s(box.bottom))
    }

    private const val SNAP = 0.003f
}

/* -- stickers -------------------------------------------------------------- */

/** One of the built-in ones: a drawing, or an emoji the phone's own font draws. */
@Immutable
sealed interface Sticker {
    data class Emoji(val text: String) : Sticker
    data class Drawn(val art: Art, val color: Int) : Sticker
}

enum class Art(val label: String) {
    ArrowRight("Arrow right"), ArrowLeft("Arrow left"), ArrowUp("Arrow up"), ArrowDown("Arrow down"),
    ArrowCurved("Curved arrow"),
    Check("Check"), Cross("Cross"), Alert("Exclamation"), Question("Question"),
    One("One"), Two("Two"), Three("Three"),
    Ring("Ring"), Frame("Frame"), Underline("Underline"), Marker("Highlighter"), Star("Star"),
    Burst("Burst")
}

object Stickers {
    const val RED = 0xFFE8114C.toInt()
    const val GREEN = 0xFF16C647.toInt()
    const val YELLOW = 0xFFFFC91F.toInt()
    const val BLUE = 0xFF1E88FF.toInt()

    class Group(val label: String, val stickers: List<Sticker>)

    private fun emoji(all: String): List<Sticker> = all.split(' ').map { Sticker.Emoji(it) }
    private fun drawn(color: Int, vararg art: Art): List<Sticker> = art.map { Sticker.Drawn(it, color) }

    val groups: List<Group> = listOf(
        Group(
            "Pointers",
            drawn(RED, Art.ArrowRight, Art.ArrowLeft, Art.ArrowUp, Art.ArrowDown, Art.ArrowCurved) +
                drawn(YELLOW, Art.ArrowRight, Art.ArrowLeft, Art.ArrowUp, Art.ArrowDown, Art.ArrowCurved) +
                emoji("👉 👈 👆 👇 👀 📍")
        ),
        Group(
            "Badges",
            drawn(GREEN, Art.Check) + drawn(RED, Art.Cross) +
                drawn(YELLOW, Art.Alert) + drawn(BLUE, Art.Question) +
                drawn(RED, Art.One, Art.Two, Art.Three) + emoji("✅ ❌ ⚠️ 🚫 💯")
        ),
        Group(
            "Highlights",
            drawn(RED, Art.Ring, Art.Frame, Art.Underline) +
                drawn(YELLOW, Art.Ring, Art.Frame, Art.Underline, Art.Marker) +
                drawn(GREEN, Art.Marker) + drawn(YELLOW, Art.Star) + drawn(RED, Art.Burst)
        ),
        Group(
            "Emoji",
            emoji(
                "😂 😍 🥰 😘 😎 🤩 😊 😁 🤣 😅 😜 🤔 😴 😭 😢 😡 😱 🥳 🤯 😇 " +
                    "👍 👎 👏 🙏 💪 👌 🤝 👋 ❤️ 💔 💖 🔥 ⭐ ✨ 🎉 🎂 🌹 💋 👑 💰"
            )
        )
    )
}
