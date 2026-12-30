package com.iqsocial.iq_message.data.call

import android.Manifest
import com.iqsocial.iq_message.data.remote.CallType
import org.junit.Assert.assertEquals
import org.junit.Test

class CallGateTest {

    private val mic = Manifest.permission.RECORD_AUDIO
    private val camera = Manifest.permission.CAMERA

    @Test
    fun `a voice call never asks for the camera`() {
        assertEquals(setOf(mic), CallGate.needed(CallType.AUDIO))
    }

    @Test
    fun `a video call needs both`() {
        assertEquals(setOf(mic, camera), CallGate.needed(CallType.VIDEO))
    }

    @Test
    fun `a refusal names what is missing`() {
        assertEquals("Allow the microphone to use calls", CallGate.refusal(setOf(mic), false))
        assertEquals("Allow the camera to use video calls", CallGate.refusal(setOf(camera), false))
        assertEquals(
            "Allow the microphone and camera to use video calls",
            CallGate.refusal(setOf(mic, camera), false)
        )
    }

    @Test
    fun `a blocked one points to Settings`() {
        assertEquals(
            "Turn on the camera for IQ Message in Settings to use video calls",
            CallGate.refusal(setOf(camera), true)
        )
    }
}
