package com.iqsocial.iq_message.data.call

import io.livekit.android.room.participant.ConnectionQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallHdModeTest {

    private val right = HdLine(
        active = true,
        wifi = true,
        local = ConnectionQuality.GOOD,
        remote = ConnectionQuality.EXCELLENT,
        shownGood = true,
        batteryOk = true
    )
    private val ready = HdMessage.State(wifi = true, good = true, hd = false)

    /** One phone whose other side has said [ready], stepped every second. */
    private inner class Phone(var line: HdLine = right, peer: HdMessage.State? = ready) {
        val hd = HdDecider()
        var now = 0L

        init {
            if (peer != null) hd.receive(0, peer)
            hd.step(0, line)
        }

        fun wait(ms: Long): Phone {
            val end = now + ms
            while (now < end) {
                now = minOf(now + 1_000, end)
                hd.step(now, line)
            }
            return this
        }

        fun line(next: HdLine) {
            line = next
            hd.step(now, line)
        }

        fun hear(message: HdMessage) {
            hd.receive(now, message)
            hd.step(now, line)
        }

        /** On, and agreed to by the other side. */
        fun turnedOn(): Phone {
            wait(7_000)
            hd.turnOn(now)
            hd.step(now, line)
            hear(ready.copy(hd = true))
            hd.takeOutbox()
            return this
        }
    }

    /* -- the gate ------------------------------------------------------------------ */

    @Test
    fun `only unmetered wifi will do`() {
        assertTrue(hdWorthyWifi(wifi = true, notMetered = true))
        assertFalse("a hotspot", hdWorthyWifi(wifi = true, notMetered = false))
        assertFalse("mobile data", hdWorthyWifi(wifi = false, notMetered = false))
        assertFalse("unlimited mobile data", hdWorthyWifi(wifi = false, notMetered = true))
    }

    @Test
    fun `offered after seven steady seconds and not before`() {
        val phone = Phone().wait(6_000)
        assertFalse(phone.hd.offered)
        assertTrue(phone.wait(1_000).hd.offered)
        assertFalse(phone.hd.toggleShown)
    }

    @Test
    fun `a wobble starts the wait again`() {
        val phone = Phone().wait(6_000)
        phone.line(right.copy(remote = ConnectionQuality.POOR))
        phone.line(right)
        assertFalse(phone.wait(6_000).hd.offered)
        assertTrue(phone.wait(1_000).hd.offered)
    }

    @Test
    fun `nothing is shown unless everything is right`() {
        listOf(
            right.copy(wifi = false),
            right.copy(local = ConnectionQuality.POOR),
            right.copy(remote = ConnectionQuality.UNKNOWN),
            right.copy(batteryOk = false),
            right.copy(cool = false),
            right.copy(reconnecting = true),
            right.copy(shownGood = false),
            right.copy(active = false)
        ).forEach { line ->
            val hd = Phone(line).wait(30_000).hd
            assertFalse("$line", hd.offered || hd.toggleShown || hd.on || hd.boosted)
        }
    }

    @Test
    fun `nothing is shown when the other side is not ready`() {
        listOf(ready.copy(wifi = false), ready.copy(good = false)).forEach {
            val hd = Phone(peer = it).wait(30_000).hd
            assertFalse(hd.offered || hd.toggleShown)
        }
    }

    @Test
    fun `an older version that never answers is never offered HD`() {
        val phone = Phone(peer = null).wait(60_000)
        assertFalse(phone.hd.offered || phone.hd.toggleShown)
        phone.hd.turnOn(phone.now)
        assertFalse(phone.hd.on)
    }

    @Test
    fun `nothing is sent outside a video call between two`() {
        assertTrue(Phone(right.copy(active = false)).wait(10_000).hd.takeOutbox().isEmpty())
    }

    /* -- the two phones ------------------------------------------------------------ */

    /** Carries what each has to say to the other until both are quiet. */
    private fun talk(a: Phone, b: Phone) {
        repeat(5) {
            a.hd.takeOutbox().forEach { m -> b.hear(HdMessage.decode(m.encode())!!) }
            b.hd.takeOutbox().forEach { m -> a.hear(HdMessage.decode(m.encode())!!) }
        }
    }

    @Test
    fun `one press turns both on, and another turns both off`() {
        val a = Phone(peer = null)
        val b = Phone(peer = null)
        talk(a, b)
        a.wait(7_000)
        b.wait(7_000)
        assertTrue(a.hd.offered && b.hd.offered)

        a.hd.turnOn(a.now)
        a.hd.step(a.now, a.line)
        talk(a, b)
        a.wait(20_000)
        b.wait(20_000)
        assertTrue(a.hd.on && b.hd.on && a.hd.boosted && b.hd.boosted)
        assertFalse(a.hd.offered || b.hd.offered)

        b.hd.turnOff()
        b.hd.step(b.now, b.line)
        talk(a, b)
        assertFalse(a.hd.on || b.hd.on || a.hd.boosted || b.hd.boosted)
        assertEquals("the one who pressed is not told", 0, b.hd.notices)
        assertEquals(1, a.hd.notices)
    }

    @Test
    fun `losing wifi on one side takes both back at once`() {
        val a = Phone(peer = null)
        val b = Phone(peer = null)
        talk(a, b)
        a.wait(7_000)
        b.wait(7_000)
        a.hd.turnOn(a.now)
        a.hd.step(a.now, a.line)
        talk(a, b)

        b.line(right.copy(wifi = false))
        assertFalse(b.hd.on || b.hd.boosted)
        talk(a, b)
        assertFalse(a.hd.on || a.hd.boosted)
        assertEquals(1, a.hd.notices)
        assertEquals(1, b.hd.notices)
    }

    @Test
    fun `a request that would not do here is refused`() {
        val phone = Phone(right.copy(cool = false))
        phone.hd.takeOutbox()
        phone.hear(HdMessage.Toggle(true))
        assertFalse(phone.hd.on)
        assertTrue(HdMessage.Toggle(false) in phone.hd.takeOutbox())
    }

    @Test
    fun `an agreement that never comes ends it`() {
        val phone = Phone().wait(7_000)
        phone.hd.turnOn(phone.now)
        assertTrue(phone.wait(4_000).hd.on)
        assertFalse(phone.wait(1_000).hd.on)
    }

    @Test
    fun `the first word from them is answered with ours`() {
        val phone = Phone(peer = null)
        phone.hd.takeOutbox()
        phone.hear(ready)
        assertEquals(listOf(HdMessage.State(wifi = true, good = true, hd = false)), phone.hd.takeOutbox())
        phone.hear(ready)
        assertTrue("and only the first", phone.hd.takeOutbox().isEmpty())
    }

    @Test
    fun `said again after a reconnect`() {
        val phone = Phone()
        phone.hd.takeOutbox()
        phone.wait(3_000)
        assertTrue(phone.hd.takeOutbox().isEmpty())
        phone.hd.resend()
        phone.wait(1_000)
        assertEquals(1, phone.hd.takeOutbox().size)
    }

    @Test
    fun `messages survive the trip and anything else is ignored`() {
        listOf(
            HdMessage.State(wifi = true, good = false, hd = true),
            HdMessage.Toggle(true),
            HdMessage.Toggle(false)
        ).forEach { assertEquals(it, HdMessage.decode(it.encode())) }
        listOf("", "nonsense", "[]", "{}", """{"t":"other"}""", """{"t":"toggle"}""", "x".repeat(5_000))
            .forEach { assertNull(it, HdMessage.decode(it.toByteArray())) }
        assertEquals(
            HdMessage.State(wifi = true, good = true, hd = false),
            HdMessage.decode("""{"t":"state","wifi":true,"good":true,"hd":false}""".toByteArray())
        )
    }

    /* -- offered once -------------------------------------------------------------- */

    @Test
    fun `dismissed, only the quiet button is left`() {
        val phone = Phone().wait(7_000)
        phone.hd.dismiss()
        phone.wait(1_000)
        assertFalse(phone.hd.offered)
        assertTrue(phone.hd.toggleShown)
        assertFalse(phone.hd.on)

        phone.line(right.copy(wifi = false))
        assertFalse("gone with the wifi", phone.hd.toggleShown)
        phone.line(right)
        phone.wait(7_000)
        assertTrue(phone.hd.toggleShown)
        assertFalse(phone.hd.offered)
    }

    @Test
    fun `an offer that was seen and withdrawn is not made again`() {
        val phone = Phone().wait(7_000)
        phone.hd.offerSeen()
        phone.line(right.copy(remote = ConnectionQuality.POOR))
        assertFalse(phone.hd.offered)
        phone.line(right)
        phone.wait(10_000)
        assertFalse(phone.hd.offered)
        assertTrue(phone.hd.toggleShown)
    }

    @Test
    fun `an offer nobody saw is still to be made`() {
        val phone = Phone().wait(7_000)
        phone.line(right.copy(remote = ConnectionQuality.POOR))
        phone.line(right)
        assertTrue(phone.wait(7_000).hd.offered)
    }

    /** What [CallNetworkStatus] and [HdDecider] make of the same news, side by side. */
    @Test
    fun `the button waits for the screen to say good again, not only the server`() {
        val you = LineTracker()
        val other = LineTracker()
        val hd = HdDecider()
        var now = 0L
        var remote = ConnectionQuality.GOOD
        fun second() {
            you.feed(now, ConnectionQuality.GOOD)
            other.feed(now, remote)
            val shownGood = you.shown == LineLevel.GOOD && other.shown == LineLevel.GOOD
            hd.step(now, right.copy(remote = remote, shownGood = shownGood))
            now += 1_000
        }
        hd.receive(0, ready)
        repeat(9) { second() }
        assertTrue(hd.offered)
        hd.dismiss()
        second()
        assertTrue(hd.toggleShown)

        remote = ConnectionQuality.LOST
        second()
        assertEquals(LineLevel.RECONNECTING, other.shown)
        assertFalse(hd.toggleShown)

        remote = ConnectionQuality.GOOD
        var fair = 0
        second()
        while (other.shown != LineLevel.GOOD) {
            assertEquals(LineLevel.FAIR, other.shown)
            assertFalse("still fair after $fair s", hd.toggleShown || hd.offered)
            fair++
            second()
        }
        assertTrue("longer than HD's own wait, or this proves nothing", fair > 7)
        assertTrue("there with the word", hd.toggleShown)
        assertFalse(hd.on || hd.offered)
    }

    /* -- taken back ---------------------------------------------------------------- */

    @Test
    fun `their wifi going is acted on at once`() {
        val phone = Phone().turnedOn()
        phone.hear(HdMessage.State(wifi = false, good = true, hd = false))
        assertFalse(phone.hd.on)
        assertEquals(1, phone.hd.notices)
    }

    @Test
    fun `the first poor word lowers the ceiling quietly`() {
        listOf(
            right.copy(local = ConnectionQuality.POOR),
            right.copy(remote = ConnectionQuality.POOR),
            right.copy(remote = ConnectionQuality.LOST),
            right.copy(reconnecting = true)
        ).forEach { bad ->
            val phone = Phone().turnedOn()
            assertTrue(phone.hd.boosted)
            phone.line(bad)
            assertFalse("$bad", phone.hd.boosted)
            assertTrue("$bad", phone.hd.on)
            phone.wait(4_000)
            phone.line(right)
            assertTrue("back after a short dip", phone.hd.boosted && phone.hd.on)
            assertEquals(0, phone.hd.notices)
        }
    }

    @Test
    fun `five seconds of it takes HD back`() {
        val phone = Phone().turnedOn()
        phone.line(right.copy(remote = ConnectionQuality.POOR))
        assertTrue(phone.wait(4_000).hd.on)
        assertFalse(phone.wait(1_000).hd.on)
        assertEquals(1, phone.hd.notices)
        assertTrue(HdMessage.Toggle(false) in phone.hd.takeOutbox())
    }

    @Test
    fun `an overheating phone takes HD back`() {
        val phone = Phone().turnedOn()
        phone.line(right.copy(cool = false))
        assertFalse(phone.hd.on)
        assertEquals(1, phone.hd.notices)
    }

    @Test
    fun `a camera going off ends HD without a word`() {
        val phone = Phone().turnedOn()
        phone.line(right.copy(active = false))
        assertFalse(phone.hd.on || phone.hd.boosted || phone.hd.toggleShown)
        assertEquals(0, phone.hd.notices)
    }

    @Test
    fun `a room that looks empty while we reconnect is not the end of it`() {
        val phone = Phone().turnedOn()
        phone.line(right.copy(active = false, reconnecting = true))
        assertTrue(phone.hd.on)
        phone.line(right)
        assertTrue(phone.hd.on && phone.hd.boosted)
    }

    @Test
    fun `taken back, it never returns by itself`() {
        val phone = Phone().turnedOn()
        phone.line(right.copy(wifi = false))
        phone.hear(ready)
        phone.line(right)
        assertFalse("not straight away", phone.hd.toggleShown)
        phone.wait(6_000)
        assertFalse(phone.hd.toggleShown)
        phone.wait(1_000)
        assertTrue("the button, once steady", phone.hd.toggleShown)
        phone.wait(60_000)
        assertFalse(phone.hd.on || phone.hd.boosted || phone.hd.offered)

        phone.hd.turnOn(phone.now)
        phone.hd.step(phone.now, phone.line)
        assertTrue("until somebody presses it", phone.hd.on && phone.hd.boosted)
    }
}
