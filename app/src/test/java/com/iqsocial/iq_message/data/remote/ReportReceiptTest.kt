package com.iqsocial.iq_message.data.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `POST /v1/reports` answers, as the report sheet reads it. */
class ReportReceiptTest {

    @Test
    fun `a child-safety report on a message says which message was hidden`() {
        val receipt = ReportReceipt.from(
            JSONObject(
                """{"id":"r1","type":"message","reason":"csae_grooming","status":"open",
                   "child_safety":true,"created_at":1,"already_reported":false,
                   "hidden_message_id":"m1","conversation":{"id":"c1","type":"private"}}"""
            )
        )
        assertEquals(ReportReason.CSAE_GROOMING, receipt.reason)
        assertTrue(receipt.childSafety)
        assertEquals("m1", receipt.hiddenMessageId)
        assertEquals("c1", receipt.conversation?.id)
    }

    @Test
    fun `any other report leaves the thread alone`() {
        val receipt = ReportReceipt.from(
            JSONObject(
                """{"id":"r2","type":"person","reason":"spam","child_safety":false,
                   "already_reported":true,"hidden_message_id":null,"conversation":null}"""
            )
        )
        assertFalse(receipt.childSafety)
        assertTrue(receipt.alreadyReported)
        assertNull(receipt.hiddenMessageId)
        assertNull(receipt.conversation)
    }

    @Test
    fun `the reasons are the server's twelve, child safety first`() {
        assertEquals(12, ReportReason.entries.size)
        assertEquals(
            listOf("csae_content", "csae_grooming"),
            ReportReason.entries.filter { it.childSafety }.map { it.wire }
        )
        assertTrue(ReportReason.entries.take(2).all { it.childSafety })
        assertNull(ReportReason.from("rude"))
    }
}
