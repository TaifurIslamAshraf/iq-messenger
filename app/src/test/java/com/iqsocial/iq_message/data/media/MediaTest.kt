package com.iqsocial.iq_message.data.media

import com.iqsocial.iq_message.ui.screens.clock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a picked file is declared as, and what it costs to show. */
class MediaPreparerTest {

    @Test
    fun `the types the image variant accepts are declared as images`() {
        listOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif")
            .forEach {
                assertEquals(it, MediaPreparer.Kind.IMAGE, MediaPreparer.kindFor(it))
            }
    }

    @Test
    fun `video types are declared as video`() {
        listOf("video/mp4", "video/3gpp", "video/quicktime", "video/webm", "video/x-matroska")
            .forEach {
                assertEquals(it, MediaPreparer.Kind.VIDEO, MediaPreparer.kindFor(it))
            }
    }

    @Test
    fun `an unrecognised image still goes as a document rather than being refused`() {
        // TIFF has bytes worth sending even though the image variant will not take it.
        assertEquals(MediaPreparer.Kind.DOCUMENT, MediaPreparer.kindFor("image/tiff"))
        assertEquals(MediaPreparer.Kind.DOCUMENT, MediaPreparer.kindFor("application/pdf"))
    }

    @Test
    fun `any audio type is declared as audio`() {
        listOf("audio/mpeg", "audio/mp4", "audio/ogg", "audio/x-wav", "audio/flac", "AUDIO/AAC").forEach {
            assertEquals(it, MediaPreparer.Kind.AUDIO, MediaPreparer.kindFor(it))
        }
    }

    @Test
    fun `a missing type is still sendable`() {
        assertEquals(MediaPreparer.Kind.DOCUMENT, MediaPreparer.kindFor(""))
        assertEquals(
            MediaPreparer.Kind.DOCUMENT,
            MediaPreparer.kindFor("application/octet-stream")
        )
    }

    @Test
    fun `a resolver type with charset or odd case is still recognised`() {
        // Providers hand back things like "image/jpeg; charset=utf-8" and "IMAGE/PNG".
        assertEquals(MediaPreparer.Kind.IMAGE, MediaPreparer.kindFor("image/jpeg; charset=utf-8"))
        assertEquals(MediaPreparer.Kind.IMAGE, MediaPreparer.kindFor("IMAGE/PNG"))
        assertEquals(MediaPreparer.Kind.VIDEO, MediaPreparer.kindFor(" video/mp4 "))
    }

    @Test
    fun `a file inside its limit is accepted`() {
        assertNull(MediaPreparer.overLimit(MediaPreparer.Kind.IMAGE, 20L * 1024 * 1024))
        assertNull(MediaPreparer.overLimit(MediaPreparer.Kind.VIDEO, 1L))
    }

    @Test
    fun `a file over its limit is refused with the limit named`() {
        val message = MediaPreparer.overLimit(MediaPreparer.Kind.IMAGE, 20L * 1024 * 1024 + 1)
        assertNotNull(message)
        assertTrue("should name the limit, was: $message", message!!.contains("20 MB"))
        assertTrue("should name the kind, was: $message", message.contains("image"))
    }

    @Test
    fun `the limits are the ones the spec sets`() {
        assertEquals(20L * 1024 * 1024, MediaPreparer.Kind.IMAGE.maxBytes)
        assertEquals(300L * 1024 * 1024, MediaPreparer.Kind.VIDEO.maxBytes)
        assertEquals(16L * 1024 * 1024, MediaPreparer.Kind.VOICE.maxBytes)
        assertEquals(100L * 1024 * 1024, MediaPreparer.Kind.AUDIO.maxBytes)
        assertEquals(100L * 1024 * 1024, MediaPreparer.Kind.DOCUMENT.maxBytes)
    }
}

/** That a photo taken with the phone upright arrives upright. */
class PhotoTurnTest {

    /** Where the top left of the stored picture is shown: right or left, bottom or top. */
    private fun corner(orientation: Int): Pair<Boolean, Boolean> {
        val turn = MediaPreparer.turnFor(orientation)
        var x = -1
        var y = -1
        repeat(turn.degrees / 90) {
            val was = x
            x = -y
            y = was
        }
        if (turn.mirrored) x = -x
        return (x > 0) to (y > 0)
    }

    @Test
    fun `each orientation puts the first pixel where EXIF says it goes`() {
        // The table in the EXIF standard, 1 to 8.
        val right = listOf(false, true, true, false, false, true, true, false)
        val bottom = listOf(false, false, true, true, false, false, true, true)
        for (i in 0 until 8) {
            assertEquals("orientation ${i + 1}", right[i] to bottom[i], corner(i + 1))
        }
    }

    @Test
    fun `a photo on its side is declared the way it is shown`() {
        for (o in 1..4) assertEquals(4000 to 3000, MediaPreparer.uprightSize(4000, 3000, o))
        for (o in 5..8) assertEquals(3000 to 4000, MediaPreparer.uprightSize(4000, 3000, o))
    }

    @Test
    fun `an orientation that means nothing is left alone`() {
        for (o in listOf(-1, 0, 1, 9)) {
            assertEquals(MediaPreparer.Turn.NONE, MediaPreparer.turnFor(o))
        }
    }

    @Test
    fun `a screenshot is not opened to ask which way up it is`() {
        for (mime in listOf("image/png", "image/gif", "image/bmp", "", null)) {
            val turn = turnOf(mime) { throw AssertionError("$mime was opened") }
            assertEquals(MediaPreparer.Turn.NONE, turn)
        }
    }

    @Test
    fun `what a camera writes is asked once, and closed again`() {
        for (mime in listOf("image/jpeg", "image/heic", "image/heif", "image/webp")) {
            var opened = 0
            var closed = 0
            turnOf(mime) {
                opened++
                object : java.io.ByteArrayInputStream(ByteArray(0)) {
                    override fun close() {
                        closed++
                    }
                }
            }
            assertEquals(mime, 1, opened)
            assertEquals(mime, 1, closed)
        }
    }

    @Test
    fun `a photo that cannot be asked is shown as it is`() {
        assertEquals(MediaPreparer.Turn.NONE, turnOf("image/jpeg") { null })
        assertEquals(
            MediaPreparer.Turn.NONE,
            turnOf("image/jpeg") { throw java.io.FileNotFoundException() }
        )
    }

    @Test
    fun `a photo without HD keeps enough to be read`() {
        assertEquals(1280, MediaPreparer.STANDARD_EDGE)
    }
}

/** Which videos are brought down to the standard size, and which go as they are. */
class VideoCompressorTest {

    private val mb = 1024L * 1024

    @Test
    fun `a video up to 300 MB is accepted and one over it is refused`() {
        assertNull(MediaPreparer.overLimit(MediaPreparer.Kind.VIDEO, 300 * mb))
        val message = MediaPreparer.overLimit(MediaPreparer.Kind.VIDEO, 300 * mb + 1)
        assertNotNull(message)
        assertTrue("should name the limit, was: $message", message!!.contains("300 MB"))
    }

    @Test
    fun `anything over 720p is compressed whatever its bitrate`() {
        // 1080p and 4K, landscape and portrait, even when small for their length.
        assertTrue(VideoCompressor.needsCompressing(1920, 1080, 60_000, 5 * mb))
        assertTrue(VideoCompressor.needsCompressing(1080, 1920, 60_000, 5 * mb))
        assertTrue(VideoCompressor.needsCompressing(3840, 2160, 10_000, 50 * mb))
    }

    @Test
    fun `a 720p video at a camera's bitrate is compressed`() {
        // A minute of 720p at 10 Mbps is about 72 MB; the standard is about 15.
        assertTrue(VideoCompressor.needsCompressing(1280, 720, 60_000, 72 * mb))
    }

    @Test
    fun `a video already at the standard size goes as it is`() {
        // A minute at 2 Mbps of video plus audio is about 15 MB.
        assertFalse(VideoCompressor.needsCompressing(1280, 720, 60_000, 15 * mb))
        assertFalse(VideoCompressor.needsCompressing(640, 360, 60_000, 8 * mb))
    }

    @Test
    fun `a video only a little over the standard is not re-encoded`() {
        // About 2.6 Mbps in all: inside the allowance, so not worth the quality.
        assertFalse(VideoCompressor.needsCompressing(720, 1280, 60_000, 19 * mb))
    }

    @Test
    fun `a small video of unknown length is left alone`() {
        assertFalse(VideoCompressor.needsCompressing(1280, 720, 0, 20 * mb))
    }

    @Test
    fun `a large video of unknown length is not sent whole in silence`() {
        assertTrue(VideoCompressor.needsCompressing(1280, 720, 0, 200 * mb))
    }
}

/** How large a photo is opened to be looked at, and what is read into memory to do it. */
class FullPhotoTest {

    private fun read(w: Int, h: Int, edge: Int = MediaCache.FULL_EDGE): Pair<Int, Int> {
        val sample = MediaCache.fullSample(w, h, edge)
        return w / sample to h / sample
    }

    private fun shown(w: Int, h: Int, edge: Int = MediaCache.FULL_EDGE): Pair<Int, Int> {
        val (rw, rh) = read(w, h, edge)
        return PreviewBitmap.size(rw, rh, edge)
    }

    @Test
    fun `a photo inside the limit is opened pixel for pixel`() {
        // Sent without HD, edited, a tall screenshot, and one right at the limit.
        for ((w, h) in listOf(1280 to 960, 960 to 1280, 2048 to 1536, 1080 to 2400, 2560 to 1920, 300 to 200)) {
            assertEquals(1, MediaCache.fullSample(w, h, MediaCache.FULL_EDGE))
            assertEquals(w to h, shown(w, h))
        }
    }

    @Test
    fun `a camera photo is opened at the limit and no less`() {
        // 12, 24, 48, 50 and 108 megapixels.
        for ((w, h) in listOf(4032 to 3024, 5712 to 4284, 8064 to 6048, 6120 to 8160, 12000 to 9000)) {
            val (sw, sh) = shown(w, h)
            assertEquals("${w}x$h", 2560, maxOf(sw, sh))
            assertEquals(w.toDouble() / h, sw.toDouble() / sh, 0.01)
        }
    }

    @Test
    fun `however large the photo, what is read in is bounded`() {
        for (edge in listOf(MediaCache.FULL_EDGE, MediaCache.LESS_EDGE)) {
            for (w in 1_000..16_000 step 500) for (h in 1_000..16_000 step 500) {
                val (rw, rh) = read(w, h, edge)
                assertTrue("${w}x$h read at ${rw}x$rh", maxOf(rw, rh) < 2 * edge)
                assertTrue(maxOf(rw, rh) >= minOf(edge, maxOf(w, h)))
            }
        }
    }

    @Test
    fun `short of memory it is still sharper than the bubble`() {
        assertEquals(1600 to 1200, shown(4032, 3024, MediaCache.LESS_EDGE))
        assertTrue(MediaCache.LESS_EDGE > PreviewBitmap.MAX_EDGE)
        // A quarter of what the first try reads, for a photo of 12 megapixels.
        assertEquals(1, MediaCache.fullSample(4032, 3024, MediaCache.FULL_EDGE))
        assertEquals(2, MediaCache.fullSample(4032, 3024, MediaCache.LESS_EDGE))
    }

    @Test
    fun `a small heap is not asked for the largest`() {
        val mb = 1024L * 1024
        assertEquals(listOf(2560, 1600), MediaCache.fullEdges(256 * mb))
        assertEquals(listOf(1600), MediaCache.fullEdges(128 * mb))
    }
}

/**
 * Downsampling, which is silent when wrong: too small and avatars are mush, too
 * large and a list of them evicts itself out of the cache on every scroll.
 */
class DownsampleTest {

    @Test
    fun `an image already small enough is decoded whole`() {
        assertEquals(1, RemoteImage.sampleFor(180, 180))
        assertEquals(1, RemoteImage.sampleFor(300, 300))
    }

    @Test
    fun `a large photo is halved until it is near the target`() {
        // 1536 -> 768 -> 384 -> 192. The last halving is taken because it lands *on*
        // the target, not under it; the next would reach 96 and is not.
        assertEquals(8, RemoteImage.sampleFor(1536, 1536))
        assertEquals(192, 1536 / RemoteImage.sampleFor(1536, 1536))
    }

    @Test
    fun `the result never falls below the target in either dimension`() {
        for (w in listOf(200, 400, 900, 1080, 2000, 4032)) {
            for (h in listOf(200, 400, 900, 1080, 2000, 3024)) {
                val sample = RemoteImage.sampleFor(w, h)
                assertTrue(
                    "sample $sample for ${w}x$h is not a power of two",
                    sample > 0 && (sample and (sample - 1)) == 0
                )
                assertTrue(
                    "${w}x$h sampled by $sample drops under 192",
                    w / sample >= 192 || h / sample >= 192
                )
            }
        }
    }

    @Test
    fun `a panorama is governed by its shorter side`() {
        // 4000x200: halving would take the height under the target at once, so the
        // wide edge stays large rather than the image being reduced to a strip.
        assertEquals(1, RemoteImage.sampleFor(4000, 200))
    }

    @Test
    fun `message photos keep far more detail than avatars`() {
        // A chat preview keeps more detail than an avatar, within a bounded texture.
        val forBubble = MediaCache.sampleFor(4032, 3024)
        val forAvatar = RemoteImage.sampleFor(4032, 3024)
        assertTrue(
            "bubble sample $forBubble should be smaller than avatar sample $forAvatar",
            forBubble < forAvatar
        )
        val (width, height) = PreviewBitmap.size(4032 / forBubble, 3024 / forBubble)
        assertEquals(720, width)
        assertEquals(540, height)
    }

    @Test
    fun `zero dimensions do not loop or crash`() {
        assertEquals(1, RemoteImage.sampleFor(0, 0))
        assertEquals(1, RemoteImage.sampleFor(-1, -1))
    }
}

/** The duration badge on a video tile. */
class ClockTest {

    @Test
    fun `seconds are padded so the colon does not jump`() {
        assertEquals("0:05", clock(5_000))
        assertEquals("0:00", clock(0))
    }

    @Test
    fun `minutes roll over`() {
        assertEquals("1:00", clock(60_000))
        assertEquals("2:03", clock(123_000))
    }

    @Test
    fun `a long video is still minutes, not hours`() {
        assertEquals("90:00", clock(90L * 60 * 1000))
    }

    @Test
    fun `part seconds round down rather than up`() {
        // 9.9s is still 0:09; showing 0:10 would overstate a clip's length.
        assertEquals("0:09", clock(9_900))
    }
}
