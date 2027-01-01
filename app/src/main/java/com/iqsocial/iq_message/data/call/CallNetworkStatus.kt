package com.iqsocial.iq_message.data.call

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.livekit.android.room.participant.ConnectionQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the call screen says about one side's line. */
enum class LineLevel(val label: String) {
    /** The server has not said anything about this line yet. */
    CHECKING("..."),
    GOOD("Good"),

    /** Poor on and off: reported poor a moment ago, or only just now. */
    FAIR("Fair"),

    /** Poor, and staying poor. */
    WEAK("Weak"),
    RECONNECTING("Reconnecting...");

    /** Worth showing even while the controls are put away. */
    val trouble: Boolean get() = this == WEAK || this == RECONNECTING
}

/**
 * How good each side's line is, for the call screens to show.
 *
 * So that a stutter can be put down to the right thing: this phone's internet or the
 * other's. It only listens to what LiveKit already reports - nothing is measured, sent
 * or asked for here, so it costs the call no bandwidth.
 *
 * Fed by [CallEngine]; the rules for what is shown, and when, are in [LineTracker].
 */
object CallNetworkStatus {

    /** This phone's line. */
    var you by mutableStateOf(LineLevel.CHECKING)
        private set

    /** The other phone's, in a call between two. */
    var other by mutableStateOf(LineLevel.CHECKING)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mine = LineTracker()
    private var theirs = LineTracker()
    private var metOther = false
    private var settling: Job? = null

    /** [others] is everybody else in the room; only one of them is a line to show. */
    @Synchronized
    internal fun feed(
        local: ConnectionQuality,
        others: List<ConnectionQuality>,
        reconnecting: Boolean
    ) {
        val now = SystemClock.elapsedRealtime()
        mine.feed(now, if (reconnecting) ConnectionQuality.LOST else local)
        // While this phone's own line is down nothing heard about theirs is news, so
        // theirs is left as it last was.
        if (!reconnecting) when (others.size) {
            1 -> {
                metOther = true
                theirs.feed(now, others.first())
            }
            // Out of the room altogether, which the call waits a while for.
            0 -> if (metOther) theirs.feed(now, ConnectionQuality.LOST)
            else -> {
                metOther = false
                theirs = LineTracker()
            }
        }
        show()
        settle()
    }

    @Synchronized
    internal fun end() {
        settling?.cancel()
        settling = null
        mine = LineTracker()
        theirs = LineTracker()
        metOther = false
        show()
    }

    /** Runs only while something shown is still due to change; a steady call has no timer. */
    private fun settle() {
        if (settling?.isActive == true || (mine.settled && theirs.settled)) return
        settling = scope.launch {
            while (stepAll()) delay(STEP_MS)
        }
    }

    /** Whether there is more to come. */
    @Synchronized
    private fun stepAll(): Boolean {
        val now = SystemClock.elapsedRealtime()
        mine.step(now)
        theirs.step(now)
        show()
        val more = !mine.settled || !theirs.settled
        if (!more) settling = null
        return more
    }

    private fun show() {
        you = mine.shown
        other = theirs.shown
    }

    private const val STEP_MS = 500L
}

/**
 * One line's quality, calmed down enough to read.
 *
 * - A change is shown once it has lasted [CALM_MS], so the words do not flicker.
 * - A line that is gone is shown at once, and so is its coming back.
 * - Poor is [LineLevel.FAIR] first and [LineLevel.WEAK] once it has gone on for
 *   [WEAK_AFTER_MS]. A line that was poor within [RECENT_MS] is still fair: LiveKit
 *   has no word between good and poor, and a line going in and out is exactly that.
 *
 * Times are passed in rather than read, so the rules can be tested.
 */
internal class LineTracker {

    var shown = LineLevel.CHECKING
        private set

    private var raw = ConnectionQuality.UNKNOWN
    private var poorSince = 0L
    private var lastBadAt: Long? = null
    private var differsSince: Long? = null
    private var changedAt = 0L

    fun feed(now: Long, quality: ConnectionQuality) {
        // No news is not news - except that it does end "gone".
        if (quality == ConnectionQuality.UNKNOWN && raw != ConnectionQuality.LOST) return
        if (bad(raw)) lastBadAt = now
        if (quality == ConnectionQuality.POOR && raw != ConnectionQuality.POOR) poorSince = now
        raw = quality
        step(now)
    }

    fun step(now: Long) {
        if (bad(raw)) lastBadAt = now
        val target = target(now)
        if (target == shown) {
            differsSince = null
            return
        }
        val since = differsSince ?: now.also { differsSince = it }
        val atOnce = target == LineLevel.RECONNECTING ||
            shown == LineLevel.RECONNECTING || shown == LineLevel.CHECKING
        // Weak has already waited out its own time; it only keeps the pace.
        val due = now - since >= CALM_MS ||
            (target == LineLevel.WEAK && now - changedAt >= CALM_MS && shown == LineLevel.FAIR)
        if (!atOnce && !due) return
        shown = target
        changedAt = now
        differsSince = null
    }

    /** Nothing more will change until something new is heard. */
    val settled: Boolean
        get() = shown == when (raw) {
            ConnectionQuality.UNKNOWN -> LineLevel.CHECKING
            ConnectionQuality.LOST -> LineLevel.RECONNECTING
            ConnectionQuality.POOR -> LineLevel.WEAK
            ConnectionQuality.GOOD, ConnectionQuality.EXCELLENT -> LineLevel.GOOD
        }

    private fun target(now: Long): LineLevel = when (raw) {
        ConnectionQuality.UNKNOWN -> LineLevel.CHECKING
        ConnectionQuality.LOST -> LineLevel.RECONNECTING
        ConnectionQuality.POOR ->
            if (now - poorSince >= WEAK_AFTER_MS) LineLevel.WEAK else LineLevel.FAIR
        ConnectionQuality.GOOD, ConnectionQuality.EXCELLENT -> {
            val bad = lastBadAt
            if (bad != null && now - bad < RECENT_MS) LineLevel.FAIR else LineLevel.GOOD
        }
    }

    private fun bad(q: ConnectionQuality) =
        q == ConnectionQuality.POOR || q == ConnectionQuality.LOST

    companion object {
        const val CALM_MS = 3_500L
        const val WEAK_AFTER_MS = 7_000L
        const val RECENT_MS = 8_000L
    }
}
