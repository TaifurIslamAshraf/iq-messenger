package com.iqsocial.iq_message.data.call

import io.livekit.android.room.participant.ConnectionQuality.EXCELLENT
import io.livekit.android.room.participant.ConnectionQuality.GOOD
import io.livekit.android.room.participant.ConnectionQuality.LOST
import io.livekit.android.room.participant.ConnectionQuality.POOR
import io.livekit.android.room.participant.ConnectionQuality.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallNetworkStatusTest {

    private val line = LineTracker()

    /** Steps every half second up to and including [to], as the call does. */
    private fun run(from: Long, to: Long) {
        var t = from
        while (t <= to) {
            line.step(t)
            t += 500
        }
    }

    @Test
    fun `nothing is claimed before the server has spoken`() {
        line.feed(0, UNKNOWN)
        assertEquals(LineLevel.CHECKING, line.shown)
        assertTrue(line.settled)
    }

    @Test
    fun `the first word is shown at once`() {
        line.feed(0, EXCELLENT)
        assertEquals(LineLevel.GOOD, line.shown)
    }

    @Test
    fun `good and excellent are the same to look at`() {
        line.feed(0, GOOD)
        line.feed(1_000, EXCELLENT)
        line.feed(2_000, GOOD)
        assertEquals(LineLevel.GOOD, line.shown)
        assertTrue(line.settled)
    }

    @Test
    fun `a dip shorter than the smoothing is never shown`() {
        line.feed(0, GOOD)
        line.feed(20_000, POOR)
        run(20_500, 21_500)
        assertEquals(LineLevel.GOOD, line.shown)
    }

    @Test
    fun `a poor line is fair after three and a half seconds and weak once it lasts`() {
        line.feed(0, GOOD)
        line.feed(20_000, POOR)
        run(20_500, 23_000)
        assertEquals(LineLevel.GOOD, line.shown)
        line.step(23_500)
        assertEquals(LineLevel.FAIR, line.shown)
        run(24_000, 26_500)
        assertEquals(LineLevel.FAIR, line.shown)
        line.step(27_000)
        assertEquals(LineLevel.WEAK, line.shown)
        assertTrue(line.settled)
    }

    @Test
    fun `a line going in and out stays fair without flickering`() {
        line.feed(0, GOOD)
        var t = 20_000L
        line.feed(t, POOR)
        run(t, t + 4_500)
        repeat(6) { i ->
            t += 5_000
            line.feed(t, if (i % 2 == 0) GOOD else POOR)
            var at = t
            while (at < t + 5_000) {
                line.step(at)
                assertEquals(LineLevel.FAIR, line.shown)
                at += 500
            }
        }
    }

    @Test
    fun `a lost line is shown with no delay, and so is its return`() {
        line.feed(0, GOOD)
        line.feed(10_000, LOST)
        assertEquals(LineLevel.RECONNECTING, line.shown)
        line.feed(10_100, GOOD)
        assertEquals(LineLevel.FAIR, line.shown)
        assertFalse(line.settled)
        run(10_500, 30_000)
        assertEquals(LineLevel.GOOD, line.shown)
        assertTrue(line.settled)
    }

    @Test
    fun `no news keeps the last word, but does end lost`() {
        line.feed(0, GOOD)
        line.feed(1_000, UNKNOWN)
        assertEquals(LineLevel.GOOD, line.shown)
        line.feed(2_000, LOST)
        line.feed(3_000, UNKNOWN)
        assertEquals(LineLevel.CHECKING, line.shown)
    }

    @Test
    fun `only weak and reconnecting outlast the controls`() {
        assertEquals(
            listOf(LineLevel.WEAK, LineLevel.RECONNECTING),
            LineLevel.entries.filter { it.trouble }
        )
    }

    @Test
    fun `the words are the agreed ones`() {
        assertEquals(
            listOf("...", "Good", "Fair", "Weak", "Reconnecting..."),
            LineLevel.entries.map { it.label }
        )
    }

    @Test
    fun `each side keeps its own word`() {
        val other = LineTracker()
        line.feed(0, GOOD)
        other.feed(0, GOOD)
        other.feed(10_000, POOR)
        var t = 10_000L
        while (t <= 18_000) {
            line.step(t)
            other.step(t)
            t += 500
        }
        assertEquals(LineLevel.GOOD, line.shown)
        assertEquals(LineLevel.WEAK, other.shown)
    }
}
