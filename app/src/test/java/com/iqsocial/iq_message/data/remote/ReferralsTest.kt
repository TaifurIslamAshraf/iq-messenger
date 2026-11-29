package com.iqsocial.iq_message.data.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `GET /v1/referrals` and its people pages, as the Refer & Earn screen reads them. */
class ReferralsTest {

    @Test
    fun `reads the code, the rules and both levels`() {
        val read = ReferralSummary.from(
            JSONObject(
                """{"ref_code":"IQ-7KQ2M9XA","referred_by":null,
                   "rules":{"level1_percent":10,"level2_percent":5,"duration_days":40},
                   "level1":{"people":2,"active":1,"commission":18},
                   "level2":{"people":4,"active":4,"commission":7},"total_commission":25}"""
            )
        )

        assertEquals("IQ-7KQ2M9XA", read.refCode)
        assertNull(read.referredBy)
        assertEquals(10.0, read.rules.level1Percent, 0.0)
        assertEquals(40, read.rules.durationDays)
        assertEquals(2, read.level1.people)
        assertEquals(7, read.level2.commission)
        assertEquals(25, read.totalCommission)
    }

    @Test
    fun `reads who referred this account`() {
        val read = ReferralSummary.from(
            JSONObject("""{"ref_code":"IQ-5WQ8KT2D","referred_by":{"person":{"uid":"u9","fullname":"Karim"},"applied_at":5}}""")
        )
        assertEquals("Karim", read.referredBy?.person?.fullname)
        assertEquals(5L, read.referredBy?.appliedAt)
    }

    private fun person(extra: String) = ReferredPerson.from(
        JSONObject(
            """{"person":{"uid":"u1","fullname":"Rahim"},"level":2,"via":{"uid":"u2","fullname":"Salma"},
               "percent":5,"started_at":1,$extra}"""
        )
    )

    @Test
    fun `fills the bar towards the next star from what is left of it`() {
        // At 5% a star takes 20 of theirs; 5 left means three quarters of the way.
        val running = person(""""expires_at":9,"status":"active","earned":15,"commission":0,"next_star_in":5""")

        assertTrue(running.active)
        assertEquals("Salma", running.via?.fullname)
        assertEquals(0.75f, running.towardNextStar, 0.0001f)
    }

    @Test
    fun `reads an ended referral, and one that never ends`() {
        val ended = person(""""expires_at":9,"status":"expired","earned":40,"commission":2,"next_star_in":null""")
        assertFalse(ended.active)
        assertNull(ended.nextStarIn)
        assertEquals(0f, ended.towardNextStar, 0f)

        val forever = person(""""expires_at":null,"status":"active","earned":0,"commission":0,"next_star_in":20""")
        assertEquals(0L, forever.expiresAt)
        assertEquals(0f, forever.towardNextStar, 0f)
    }

    @Test
    fun `keeps only the letters, digits and dashes of a typed code, in capitals`() {
        assertEquals("IQ-7KQ2M9XA", typedReferralCode(" iq-7kq2m9xa "))
        assertEquals("AB12", typedReferralCode("ab১২12!"))
        assertEquals(20, typedReferralCode("A".repeat(40)).length)
    }

    @Test
    fun `stops paging at the last page`() {
        val last = ReferralPage.from(JSONObject("""{"items":[],"next_cursor":null}"""))
        assertTrue(last.items.isEmpty())
        assertNull(last.nextCursor)

        val more = ReferralPage.from(JSONObject("""{"items":[],"next_cursor":"1_abc"}"""))
        assertEquals("1_abc", more.nextCursor)
    }
}
