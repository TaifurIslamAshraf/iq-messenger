package com.iqsocial.iq_message.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallVideoTest {

    @Test
    fun `the frames a server wipes a screen with are not pictures`() {
        listOf(8 to 8, 2 to 2, 16 to 16).forEach { (w, h) ->
            assertTrue("$w x $h", isBlankFrame(w, h))
        }
    }

    @Test
    fun `the smallest picture a weak line brings is still a picture`() {
        listOf(90 to 160, 160 to 90, 160 to 284, 180 to 320, 720 to 1280, 1280 to 720)
            .forEach { (w, h) -> assertFalse("$w x $h", isBlankFrame(w, h)) }
    }
}
