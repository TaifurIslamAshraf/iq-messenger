package com.iqsocial.iq_message.data.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.iqsocial.iq_message.data.media.CropBox.Corner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** That a mark lands in the file where it was made on the screen, whatever was done between. */
class ImageEditTest {

    private val photo = Size(2000f, 1500f)
    private val crops = listOf(Frame.FULL, Rect(0.2f, 0.1f, 0.7f, 0.9f), Rect(0f, 0.5f, 0.3f, 1f))

    private fun near(expected: Offset, actual: Offset, by: Float = 1e-3f) {
        assertEquals("x of $actual, not $expected", expected.x, actual.x, by)
        assertEquals("y of $actual, not $expected", expected.y, actual.y, by)
    }

    private fun near(expected: Rect, actual: Rect) {
        near(expected.topLeft, actual.topLeft)
        near(expected.bottomRight, actual.bottomRight)
    }

    private fun frames() = crops.flatMap { crop -> (0..3).map { Frame(crop, it) } }

    /** The same frame on a screen of this size, and in the file. */
    private fun onScreen(frame: Frame, screen: Rect) =
        Placement(frame, photo, Placement.fit(frame.size(photo), screen))

    private fun inFile(frame: Frame): Placement =
        frame.size(photo).let { Placement(frame, photo, Rect(0f, 0f, it.width, it.height)) }

    /* -- where things land -------------------------------------------------- */

    @Test
    fun `a touch goes to the photo and back to where it was`() {
        for (frame in frames()) {
            val at = onScreen(frame, Rect(0f, 120f, 1080f, 2000f))
            for (p in listOf(at.view.topLeft, at.view.center, Offset(at.view.left + 31f, at.view.bottom - 77f))) {
                near(p, at.toView(at.toPhoto(p)), 0.05f)
            }
        }
    }

    @Test
    fun `a mark is the same way across the file as across the screen`() {
        val screens = listOf(
            Rect(0f, 0f, 1080f, 2400f), Rect(0f, 200f, 720f, 1100f), Rect(0f, 90f, 2560f, 1600f)
        )
        for (frame in frames()) for (screen in screens) {
            val seen = onScreen(frame, screen)
            val file = inFile(frame)
            for (fx in listOf(0f, 0.13f, 0.5f, 1f)) for (fy in listOf(0f, 0.4f, 0.98f)) {
                val touch = Offset(
                    seen.view.left + fx * seen.view.width, seen.view.top + fy * seen.view.height
                )
                val written = file.toView(seen.toPhoto(touch))
                near(Offset(fx * file.view.width, fy * file.view.height), written, 0.5f)
            }
        }
    }

    @Test
    fun `the bars beside a photo do not shift it`() {
        // A wide photo on a tall screen: 1080 across, and so 810 down, in the middle.
        val at = onScreen(Frame(), Rect(0f, 0f, 1080f, 2010f))
        assertEquals(Rect(0f, 600f, 1080f, 1410f), at.view)
        near(Offset(0f, 0f), at.toPhoto(Offset(0f, 600f)))
        near(Offset(0.5f, 0.5f), at.toPhoto(Offset(540f, 1005f)))
    }

    @Test
    fun `a quarter turn takes the top left corner to the top right`() {
        val turned = Frame(turns = 1)
        near(Offset(1f, 0f), turned.fromPhoto(Offset(0f, 0f)))
        near(Offset(1f, 1f), turned.fromPhoto(Offset(1f, 0f)))
        assertEquals(Size(1500f, 2000f), turned.size(photo))
    }

    @Test
    fun `four quarter turns are nothing done`() {
        assertEquals(Frame(), Frame.of(Frame.FULL, 4))
        assertEquals(3, Frame.of(Frame.FULL, -1).turns)
    }

    @Test
    fun `cropping does not move what was drawn before it`() {
        // On something in the photo, before and after it was cropped and turned.
        val spot = Offset(0.4f, 0.6f)
        val cropped = Frame(Rect(0.2f, 0.4f, 0.6f, 0.8f), 1)
        val file = inFile(cropped)
        // It is in the middle of what was kept, both ways, so turning leaves it there.
        near(Offset(file.view.width / 2f, file.view.height / 2f), file.toView(spot), 0.5f)
    }

    @Test
    fun `a mark made after a crop is on the same thing in the whole photo`() {
        val cropped = onScreen(Frame(Rect(0.5f, 0.5f, 1f, 1f)), Rect(0f, 0f, 1000f, 1000f))
        near(Offset(0.5f, 0.5f), cropped.toPhoto(cropped.view.topLeft))
        near(Offset(0.75f, 0.75f), cropped.toPhoto(cropped.view.center))
    }

    @Test
    fun `a line is as thick against the picture in the file as on the screen`() {
        for (frame in frames()) {
            val seen = onScreen(frame, Rect(0f, 0f, 1080f, 2000f))
            val file = inFile(frame)
            val wide = 0.01f * Placement.unit(photo)
            assertEquals(
                wide * seen.scale / seen.view.width, wide * file.scale / file.view.width, 1e-5f
            )
        }
    }

    @Test
    fun `a photo that has not been measured has no place`() {
        assertEquals(0f, Placement.fit(Size.Zero, Rect(0f, 0f, 10f, 10f)).width, 0f)
        assertEquals(0f, Placement.fit(photo, Rect.Zero).width, 0f)
    }

    /* -- the crop box ------------------------------------------------------- */

    private fun assertOnPicture(box: Rect) {
        assertTrue("$box", box.left >= -1e-4f && box.top >= -1e-4f)
        assertTrue("$box", box.right <= 1.0001f && box.bottom <= 1.0001f)
        assertTrue("$box", box.width > 0f && box.height > 0f)
    }

    @Test
    fun `no drag takes the crop box off the picture or closes it`() {
        val drags = listOf(-3f, -0.4f, 0f, 0.2f, 5f)
        val boxes = listOf(Frame.FULL, Rect(0.3f, 0.2f, 0.5f, 0.9f), Rect(0f, 0f, 0.1f, 0.1f))
        for (box in boxes) for (corner in Corner.entries) for (x in drags) for (y in drags) {
            val free = CropBox.resize(box, corner, Offset(x, y), null)
            assertOnPicture(free)
            assertTrue(free.width >= CropBox.MIN - 1e-4f && free.height >= CropBox.MIN - 1e-4f)
            assertOnPicture(CropBox.move(box, Offset(x, y)))
        }
    }

    @Test
    fun `the corner across from the one dragged stays`() {
        val box = Rect(0.2f, 0.2f, 0.8f, 0.8f)
        near(box.bottomRight, CropBox.resize(box, Corner.TopLeft, Offset(0.1f, -0.1f), null).bottomRight)
        near(box.topLeft, CropBox.resize(box, Corner.BottomRight, Offset(-0.3f, 0.1f), 0.75f).topLeft)
        near(box.bottomLeft, CropBox.resize(box, Corner.TopRight, Offset(0.1f, 0.1f), 1f).bottomLeft)
    }

    @Test
    fun `a square is square in pixels, however it is dragged`() {
        val ratio = CropBox.ratioFor(1f, photo)
        fun check(box: Rect) {
            assertOnPicture(box)
            assertEquals(box.width * photo.width, box.height * photo.height, 1f)
        }
        val whole = CropBox.largest(ratio)
        check(whole)
        assertEquals(1f, whole.height, 1e-4f)
        for (corner in Corner.entries) for (by in listOf(-2f, -0.2f, 0.1f, 2f)) {
            check(CropBox.resize(whole, corner, Offset(by, by / 2f), ratio))
        }
    }

    @Test
    fun `moving the box keeps its size`() {
        val moved = CropBox.move(Rect(0.2f, 0.2f, 0.6f, 0.5f), Offset(9f, -9f))
        near(Rect(0.6f, 0f, 1f, 0.3f), moved)
    }

    @Test
    fun `turning with a box on keeps the same part of the photo`() {
        val kept = Rect(0.1f, 0.2f, 0.5f, 0.9f)
        for (turns in 0..3) {
            val before = Frame(turns = turns)
            val box = CropBox.turned(before.fromPhoto(kept))
            near(kept, Frame(turns = (turns + 1) % 4).toPhoto(box))
        }
    }

    @Test
    fun `a crop left at the edges is no crop`() {
        assertEquals(Frame.FULL, CropBox.snapped(Rect(0.001f, 0f, 0.999f, 0.9985f)))
    }

    /* -- undo and redo ------------------------------------------------------ */

    private fun pen(id: Long) = PenLayer(id, listOf(Offset(0.1f, 0.1f), Offset(0.5f, 0.5f)), 1, 0.01f)

    @Test
    fun `everything comes back off in turn, and goes back on`() {
        val steps = ArrayList<ImageEdit>()
        var h = EditHistory()
        fun does(next: ImageEdit) { h = h.push(next); steps += next }
        does(h.now.with(pen(h.now.nextId)))
        does(h.now.with(ShapeLayer(h.now.nextId, ShapeKind.Arrow, Offset.Zero, Offset(1f, 1f), 1, 0.01f)))
        does(h.now.with(BlurLayer(h.now.nextId, listOf(Offset(0.5f, 0.5f)), 0.05f)))
        does(h.now.with(StickerLayer(h.now.nextId, Sticker.Emoji("🔥"), Offset(0.5f, 0.5f), 0.2f)))
        does(h.now.with(TextLayer(h.now.nextId, "এখানে", 1, TextBack.Solid, Offset(0.5f, 0.5f), 0.05f)))
        does(h.now.copy(frame = Frame(Rect(0.1f, 0.1f, 0.6f, 0.6f), 1)))
        does(h.now.without(4L))

        for (i in steps.indices.reversed()) {
            assertEquals(steps[i], h.now)
            assertTrue(h.canUndo)
            h = h.undo()
        }
        assertTrue(h.now.isNone)
        assertFalse(h.canUndo)
        assertSame(h, h.undo())

        steps.forEach { h = h.redo(); assertEquals(it, h.now) }
        assertFalse(h.canRedo)
        assertSame(h, h.redo())
    }

    @Test
    fun `something new after an undo gives up what was undone`() {
        val one = ImageEdit().with(pen(1))
        val h = EditHistory().push(one).push(one.with(pen(2))).undo().push(one.with(pen(9)))
        assertFalse(h.canRedo)
        assertEquals(one, h.undo().now)
    }

    @Test
    fun `doing nothing is not a step, and does not lose the way forward`() {
        val h = EditHistory().push(ImageEdit().with(pen(1))).undo()
        assertSame(h, h.push(ImageEdit()))
        assertTrue(h.canRedo)
    }

    @Test
    fun `the way back is long but not endless`() {
        var h = EditHistory()
        repeat(EditHistory.LIMIT + 40) { h = h.push(h.now.with(pen(h.now.nextId))) }
        var steps = 0
        while (h.canUndo) { h = h.undo(); steps++ }
        assertEquals(EditHistory.LIMIT, steps)
    }

    @Test
    fun `a sticker that was moved is still one sticker, on top`() {
        val first = StickerLayer(1, Sticker.Emoji("👍"), Offset(0.5f, 0.5f), 0.2f)
        val edit = ImageEdit().with(first).with(pen(2)).with(first.placed(Offset(0.1f, 0.2f), 0.4f, 30f))
        assertEquals(listOf(2L, 1L), edit.layers.map { it.id })
        assertEquals(Offset(0.1f, 0.2f), edit.movable(1)?.center)
        assertEquals(3L, edit.nextId)
        assertNull(edit.movable(2))
        assertNull(edit.movable(null))
    }

    /* -- the tools ---------------------------------------------------------- */

    @Test
    fun `an arrow points at where the finger stopped`() {
        val a = EditMath.arrow(Offset(0f, 0f), Offset(100f, 0f), 5f)
        assertEquals(a.left.x, a.right.x, 1e-3f)
        assertEquals(-a.left.y, a.right.y, 1e-3f)
        assertEquals(79f, a.left.x, 1e-3f)
        // The shaft ends inside the head, not out past the point of it.
        assertTrue(a.neck.x > a.left.x && a.neck.x < 100f)
    }

    @Test
    fun `a short arrow keeps some of its shaft`() {
        val a = EditMath.arrow(Offset(0f, 0f), Offset(0f, 10f), 20f)
        assertEquals(4f, a.left.y, 1e-3f)
        val none = EditMath.arrow(Offset(3f, 3f), Offset(3f, 3f), 20f)
        assertEquals(Offset(3f, 3f), none.neck)
    }

    @Test
    fun `a turned sticker is touched where it is drawn`() {
        val wide = Size(200f, 20f)
        val middle = Offset(500f, 500f)
        assertTrue(EditMath.hits(Offset(590f, 500f), middle, wide, 0f, 0f))
        assertFalse(EditMath.hits(Offset(500f, 590f), middle, wide, 0f, 0f))
        assertTrue(EditMath.hits(Offset(500f, 590f), middle, wide, 90f, 0f))
        val along = (90 / hypot(1f, 1f))
        assertTrue(EditMath.hits(Offset(500f + along, 500f + along), middle, wide, 45f, 0f))
        assertFalse(EditMath.hits(Offset(500f + along, 500f - along), middle, wide, 45f, 0f))
        assertTrue(EditMath.hits(Offset(500f, 518f), middle, wide, 0f, 10f))
    }

    @Test
    fun `a mark that is all outside the crop is not made`() {
        val crop = Rect(0.4f, 0.4f, 0.6f, 0.6f)
        assertFalse(EditMath.shows(PenLayer(1, listOf(Offset(0.1f, 0.5f)), 1, 0.01f), crop))
        assertTrue(EditMath.shows(PenLayer(1, listOf(Offset(0.1f, 0.5f), Offset(0.5f, 0.5f)), 1, 0.01f), crop))
        assertTrue(EditMath.shows(BlurLayer(1, listOf(Offset(0.39f, 0.5f)), 0.05f), crop))
        // Round the crop, and so across it, with neither end in it.
        assertTrue(EditMath.shows(ShapeLayer(1, ShapeKind.Oval, Offset(0.3f, 0.3f), Offset(0.7f, 0.7f), 1, 0.01f), crop))
    }

    @Test
    fun `nearly straight is straight`() {
        assertEquals(0f, EditMath.settle(357f), 0f)
        assertEquals(0f, EditMath.settle(-2f), 0f)
        assertEquals(270f, EditMath.settle(-90f), 0f)
        assertEquals(45f, EditMath.settle(405f), 1e-3f)
    }

    @Test
    fun `what is let go of beside the picture comes back onto it`() {
        assertEquals(Offset(0.2f, 0.8f), EditMath.inside(Offset(-1f, 3f), Rect(0.2f, 0.1f, 0.7f, 0.8f)))
    }

    @Test
    fun `a wider blur brush never hides less`() {
        val blocks = (1..30).map { EditMath.blocks(it / 100f) }
        assertEquals(blocks.sortedDescending(), blocks)
        // Few enough that a line of small print is a block high.
        assertTrue(blocks.first() <= 50)
    }

    /* -- reading it in ------------------------------------------------------ */

    @Test
    fun `no photo is read in much bigger than it is sent`() {
        val edge = ImageEditorExporter.MAX_EDGE
        for ((w, h) in listOf(4000 to 3000, 4032 to 3024, 8160 to 6120, 12000 to 9000, 3000 to 4000, 20000 to 900)) {
            val longest = maxOf(w, h) / ImageEditorExporter.sampleFor(w, h, edge)
            assertTrue("$w x $h read at $longest", longest <= edge * 3 / 2)
            assertTrue("$w x $h read at $longest", longest >= edge * 3 / 4 - 1)
        }
        assertEquals(1, ImageEditorExporter.sampleFor(640, 480, edge))
    }
}
