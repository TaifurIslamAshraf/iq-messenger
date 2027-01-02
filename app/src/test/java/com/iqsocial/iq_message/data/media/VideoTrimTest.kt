package com.iqsocial.iq_message.data.media

import com.iqsocial.iq_message.ui.screens.megabytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which part of a video is sent, and that the rest of it never is by mistake. */
class VideoTrimTest {

    private val mb = 1024L * 1024

    @Test
    fun `handles left where they started are not a cut`() {
        assertNull(VideoTrim.of(0, 60_000, 60_000))
        assertNull(VideoTrim.of(0, 60_001, 60_000))
    }

    @Test
    fun `moving either handle is a cut`() {
        assertEquals(VideoTrim(5_000, 60_000), VideoTrim.of(5_000, 60_000, 60_000))
        assertEquals(VideoTrim(0, 30_000), VideoTrim.of(0, 30_000, 60_000))
        assertEquals(18_000L, VideoTrim(12_000, 30_000).lengthMs)
    }

    @Test
    fun `the handles stop a second apart`() {
        assertEquals(29_000L, VideoTrim.moveStart(45_000, endMs = 30_000))
        assertEquals(11_000L, VideoTrim.moveEnd(2_000, startMs = 10_000, durationMs = 60_000))
    }

    @Test
    fun `the handles stay on the video`() {
        assertEquals(0L, VideoTrim.moveStart(-500, endMs = 30_000))
        assertEquals(60_000L, VideoTrim.moveEnd(99_000, startMs = 10_000, durationMs = 60_000))
        // A video hardly longer than the shortest cut, dragged every way.
        assertEquals(100L, VideoTrim.moveStart(900, endMs = 1_100))
        assertEquals(1_100L, VideoTrim.moveEnd(0, startMs = 100, durationMs = 1_100))
    }

    @Test
    fun `a cut comes back from the store as it went in`() {
        val cut = VideoTrim(12_345, 30_678)
        assertEquals(cut, VideoTrim.stored(cut.startMs, cut.endMs))
    }

    @Test
    fun `a row written before there was trimming is a whole video`() {
        assertNull(VideoTrim.stored(0, VideoTrim.WHOLE))
    }

    @Test
    fun `stored numbers that make no sense are still a cut`() {
        // Taken for a whole video they would send all of it. As a cut they only fail.
        assertNotNull(VideoTrim.stored(5_000, VideoTrim.WHOLE))
        assertNotNull(VideoTrim.stored(0, 0))
        assertNotNull(VideoTrim.stored(9_000, 3_000))
    }

    @Test
    fun `a cut of a light video is not asked for at a heavier rate`() {
        // A minute at 500 kbps. The standard is 2 Mbps.
        val size = 500_000L * 60 / 8
        val rate = VideoCompressor.trimmedBitrate(VideoCompressor.Profile.STANDARD, 60_000, size)
        assertTrue("was $rate", rate in 400_000..700_000)
    }

    @Test
    fun `a cut of a camera video is made at the profile's rate`() {
        VideoCompressor.Profile.entries.forEach {
            assertEquals(it.bitrate, VideoCompressor.trimmedBitrate(it, 60_000, 400 * mb))
            assertEquals(it.bitrate, VideoCompressor.trimmedBitrate(it, 0, 400 * mb))
        }
    }

    @Test
    fun `the size shown follows the cut`() {
        val cut = VideoCompressor.estimate(3840, 2160, 60_000, 350 * mb, VideoTrim(0, 18_000))
        assertEquals("~4.7 MB", megabytes(cut))
        val shorter = VideoCompressor.estimate(3840, 2160, 60_000, 350 * mb, VideoTrim(0, 9_000))
        assertEquals(cut / 2, shorter)
    }

    /** The one it was found on: 7:24 and 30 MB, about 0.57 Mbps in all. */
    private val lightMs = 444_000L
    private val lightSize = 30 * mb
    private fun light(lengthMs: Long, startMs: Long = 0L) = VideoCompressor.estimate(
        1280, 720, lightMs, lightSize, VideoTrim.of(startMs, startMs + lengthMs, lightMs)
    )

    @Test
    fun `cutting a light video never makes it bigger`() {
        assertEquals(lightSize, light(lightMs))
        val cut = light(351_000)
        assertTrue("5:51 was ${megabytes(cut)}", cut < lightSize)
        assertEquals("~24 MB", megabytes(cut))
        assertEquals("~20 MB", megabytes(light(296_000)))
        // The same length from the other end is the same size.
        assertEquals(cut, light(351_000, startMs = 93_000))
    }

    @Test
    fun `a shorter cut is always a smaller one`() {
        // From far under the standard to far over it, on either side of 720p.
        for (size in listOf(5, 10, 30, 60, 110, 140, 290, 2_000).map { it * mb }) {
            for ((w, h) in listOf(640 to 360, 1280 to 720, 1080 to 1920)) {
                var last = VideoCompressor.estimate(w, h, lightMs, size, null)
                assertTrue(last <= size)
                for (length in lightMs - 1_000 downTo 1_000L step 1_000) {
                    val now = VideoCompressor.estimate(w, h, lightMs, size, VideoTrim(0, length))
                    assertTrue("$size at ${w}x$h, $length ms: $now after $last", now < last)
                    last = now
                }
            }
        }
    }

    @Test
    fun `a cut is not asked for at more than the video had`() {
        val profile = VideoCompressor.Profile.STANDARD
        fun rate(kbps: Long) = VideoCompressor.trimmedBitrate(profile, 60_000, kbps * 1000 * 60 / 8)
        // What is left of it once the sound is taken off.
        assertEquals(808_000, rate(1_000))
        // The lowest a picture is made at.
        assertEquals(450_000, rate(566))
        // Which one that had less than that in all is not brought up to.
        assertEquals(200_000, rate(200))
        assertEquals(profile.bitrate, rate(20_000))
    }

    @Test
    fun `an uncut video that goes as it is shows its own size`() {
        assertEquals(8 * mb, VideoCompressor.estimate(640, 360, 60_000, 8 * mb, null))
    }

    private fun video(size: Long, durationMs: Long = 120_000) =
        MediaPreparer.VideoInfo(3840, 2160, durationMs, size, MediaPreparer.Kind.VIDEO)

    @Test
    fun `a video over the limit can be sent once it is cut`() {
        val raw = video(900 * mb)
        assertTrue(raw.refusal(null)!!.contains("300 MB"))
        assertNull(raw.refusal(VideoTrim(10_000, 40_000)))
    }

    @Test
    fun `a cut that is itself too long is refused before it is made`() {
        val hours = video(9_000 * mb, durationMs = 7_200_000)
        assertNotNull(hours.refusal(VideoTrim(0, 3_600_000)))
        assertNull(hours.refusal(VideoTrim(0, 60_000)))
    }

    @Test
    fun `a video inside the limit is not stopped`() {
        assertNull(video(200 * mb).refusal(null))
    }

    @Test
    fun `the log says what was cut`() {
        assertEquals(" trimmed=false", MediaUploadMetrics.trimNote("video", null))
        assertEquals(
            " trimmed=true (12000..30000ms)",
            MediaUploadMetrics.trimNote("video", VideoTrim(12_000, 30_000))
        )
        assertEquals("", MediaUploadMetrics.trimNote("image", null))
    }

    @Test
    fun `a failed cut offers no way to send the whole video`() {
        val report = MediaUploadMetrics.Report("failed", "trimmed", 900 * mb)
        val why: Throwable = MediaPreparer.TrimFailed(report)
        // The queue offers "Send anyway" for this type and no other.
        assertFalse(why is MediaPreparer.NotShrunk)
    }

    @Test
    fun `a video goes with its sound unless it is said not to`() {
        val info = video(200 * mb)
        assertEquals(info.estimate(null, muted = false), info.estimate(null))
        assertFalse(MediaUploadMetrics.Report("compressed", "", 0L).muted)
    }

    @Test
    fun `a muted video is said to be smaller`() {
        // Small enough to go as it is, over the standard, and with next to nothing in it.
        for (size in listOf(5, 30, 110, 140, 290).map { it * mb }) {
            for ((w, h) in listOf(1280 to 720, 1080 to 1920)) {
                for (trim in listOf(null, VideoTrim(0, 351_000), VideoTrim(0, 1_000))) {
                    val heard = VideoCompressor.estimate(w, h, lightMs, size, trim)
                    val silent = VideoCompressor.estimate(w, h, lightMs, size, trim, muted = true)
                    assertTrue("$size $w $trim: $silent of $heard", silent in 1 until heard)
                }
            }
        }
        // 128 kbps for 60 seconds.
        val heard = VideoCompressor.estimate(3840, 2160, 60_000, 350 * mb, null)
        val silent = VideoCompressor.estimate(3840, 2160, 60_000, 350 * mb, null, muted = true)
        assertEquals(128_000L * 60 / 8, heard - silent)
    }

    @Test
    fun `a muted video of unknown length shows its own size`() {
        assertEquals(8 * mb, VideoCompressor.estimate(640, 360, 0, 8 * mb, null, muted = true))
    }

    @Test
    fun `a muted video is always made again`() {
        // Nothing else about it asks for that, and as it is it still has its sound.
        assertNull(MediaPreparer.whyRemake(null, muteAudio = false, large = null))
        assertEquals("muted", MediaPreparer.whyRemake(null, muteAudio = true, large = null))
        assertEquals(
            "trimmed, muted, big", MediaPreparer.whyRemake(VideoTrim(0, 5_000), true, "big")
        )
        assertEquals("big", MediaPreparer.whyRemake(null, false, "big"))
    }

    @Test
    fun `a video that could not be muted offers no way to send it with its sound`() {
        val report = MediaUploadMetrics.Report("failed", "muted", 900 * mb, muted = true)
        val why: Throwable = MediaPreparer.TrimFailed(report)
        assertFalse(why is MediaPreparer.NotShrunk)
        assertTrue(why.message!!.contains("could not be muted"))
    }

    @Test
    fun `a muted video is never sent or handed out as it was, cut or not`() {
        assertFalse(isAltered(null, muteAudio = false))
        assertTrue(isAltered(null, muteAudio = true))
        assertTrue(isAltered(VideoTrim(0, 5_000), muteAudio = false))
    }

    @Test
    fun `the log says whether it was muted`() {
        assertEquals(" muted=true", MediaUploadMetrics.muteNote("video", true))
        assertEquals(" muted=false", MediaUploadMetrics.muteNote("video", false))
        assertEquals("", MediaUploadMetrics.muteNote("image", false))
    }

    @Test
    fun `the frames of the strip are spread over the whole video`() {
        val at = (0 until FilmStrip.FRAMES).map { FilmStrip.middleOf(it, 80_000) }
        assertEquals(listOf(5_000L, 15_000, 25_000, 35_000, 45_000, 55_000, 65_000, 75_000), at)
    }
}
