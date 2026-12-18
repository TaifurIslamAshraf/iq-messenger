package com.iqsocial.iq_message.data.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transfer offer on `/v1/rewards/today`, and the two history lists, as the app reads them. */
class RewardsTransferTest {

    private fun today(extra: String) = RewardsToday.from(
        JSONObject("""{"day":"2026-12-17","points":{"balance":85},"slots":{"items":[]},"special":{}$extra}""")
    )

    @Test
    fun `reads the offer - 5,000 stars for 425 coins after 15 percent VAT`() {
        val offer = today(
            ""","transfer":{"stars":5000,"coins_gross":500,"vat_percent":15,"vat_coins":75,"coins_net":425,
               "rate":{"stars":100,"coins":10},"can_transfer":false,"stars_needed":4915,
               "totals":{"count":2,"stars":10000,"coins":850}}"""
        ).transfer!!

        assertEquals(5000, offer.stars)
        assertEquals(500, offer.coinsGross)
        assertEquals(15.0, offer.vatPercent, 0.0)
        assertEquals(75, offer.vatCoins)
        assertEquals(425, offer.coinsNet)
        assertEquals(100, offer.rateStars)
        assertEquals(10, offer.rateCoins)
        assertFalse(offer.canTransfer)
        assertEquals(4915, offer.starsNeeded)
        assertEquals(TransferTotals(2, 10000, 850), offer.totals)
    }

    @Test
    fun `no offer from a server without transfers`() {
        assertNull(today("").transfer)
    }

    @Test
    fun `reads an earnings page - slot, special and referral`() {
        val page = EarningPage.from(
            JSONObject(
                """{"items":[
                    {"id":"e1","kind":"special","stars":60,"person":{"uid":"u1","fullname":"Rakib"},"level":null,"day":"2026-12-16","at":3},
                    {"id":"e2","kind":"referral","stars":1,"person":null,"level":2,"day":null,"at":2},
                    {"id":"e3","kind":"slot","stars":10,"person":{"uid":"u2","fullname":"Salma"},"level":null,"day":"2026-12-15","at":1}
                   ],"next_cursor":"1_abc"}"""
            )
        )

        val (special, referral, slot) = page.items
        assertEquals(EarningKind.SPECIAL, special.kind)
        assertEquals("2026-12-16", special.day)
        assertNull(special.level)
        assertEquals(EarningKind.REFERRAL, referral.kind)
        assertEquals(2, referral.level)
        assertNull(referral.day)
        assertNull(referral.person)
        assertEquals(EarningKind.SLOT, slot.kind)
        assertEquals(10, slot.stars)
        assertEquals("1_abc", page.nextCursor)
    }

    @Test
    fun `reads a transfers page, and anything unfinished as processing`() {
        val page = TransferPage.from(
            JSONObject(
                """{"items":[
                    {"id":"t1","status":"completed","stars":5000,"coins_gross":500,"vat_percent":15,"vat_coins":75,"coins_net":425,"created_at":10,"completed_at":11},
                    {"id":"t2","status":"review","stars":5000,"coins_net":425,"created_at":5,"completed_at":null},
                    {"id":"t3","status":"something_new","created_at":1}
                   ],"next_cursor":null}"""
            )
        )

        assertEquals(TransferStatus.COMPLETED, page.items[0].status)
        assertEquals(425, page.items[0].coinsNet)
        assertEquals(11L, page.items[0].completedAt)
        assertEquals(TransferStatus.REVIEW, page.items[1].status)
        assertEquals(0L, page.items[1].completedAt)
        assertEquals(TransferStatus.PROCESSING, page.items[2].status)
        assertNull(page.nextCursor)
    }

    @Test
    fun `every tap gets its own request key, valid for the server`() {
        val a = RewardsApi.newRequestKey()
        val b = RewardsApi.newRequestKey()
        assertTrue(a != b)
        assertTrue(Regex("^[A-Za-z0-9_-]{8,64}$").matches(a))
    }
}
