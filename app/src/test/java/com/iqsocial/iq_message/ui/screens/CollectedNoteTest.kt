package com.iqsocial.iq_message.ui.screens

import com.iqsocial.iq_message.data.remote.CollectResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Rewards screen says about the success rate. */
class CollectedNoteTest {

    @Test
    fun `shows the success rate to two decimals, as IQ Social does`() {
        assertEquals("87.42%", percentOf(87.42))
        assertEquals("0.02%", percentOf(0.02))
        assertEquals("100.00%", percentOf(100.0))
    }

    @Test
    fun `says what a collect added to the stars and the success rate`() {
        val note = collectedNote(CollectResult(stars = 1200, rateGained = 0.02, ratePercent = 87.44))

        assertEquals("+1,200 ★ collected. Success rate +0.02%, now 87.44%.", note)
    }

    @Test
    fun `says nothing when the success rate gained nothing`() {
        assertNull(collectedNote(CollectResult(stars = 10, rateGained = 0.0, ratePercent = 100.0)))
        assertNull(collectedNote(CollectResult(stars = 10, rateGained = null, ratePercent = null)))
    }
}
