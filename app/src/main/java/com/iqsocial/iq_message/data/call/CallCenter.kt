package com.iqsocial.iq_message.data.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.chat.ChatMessages
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.CallSession
import com.iqsocial.iq_message.data.remote.CallStatus
import com.iqsocial.iq_message.data.remote.CallType
import com.iqsocial.iq_message.data.remote.CallsApi
import com.iqsocial.iq_message.data.remote.ChatCall
import com.iqsocial.iq_message.data.remote.ConversationsApi
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one call this phone is in, and everything that can change it.
 *
 * A single object rather than screen state, because a call is not a screen. It
 * survives the one that started it, is answered from a notification as readily as
 * from the app, and has to be ended from whichever of those the person reaches for.
 * It also arrives unbidden: a push can wake the app into a ringing call with no
 * screen open at all.
 *
 * Everything that happens to a call arrives **twice** - once on the socket and once
 * as a push - so every entry point here is written to be repeated without effect.
 */
object CallCenter {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The live call, or null. Screens are drawn from this. */
    var call by mutableStateOf<ChatCall?>(null)
        private set

    /** Set while a start or an accept is in flight, so buttons can say so. */
    var busy by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /**
     * The id of an incoming call that has been answered here, from the moment the
     * answer is pressed.
     *
     * The server's answer takes a round trip, and until it lands the call still says
     * "ringing" - which put the ringing screen, Accept and Decline and all, in front
     * of somebody who had just pressed Answer on the notification. With this the call
     * screen comes up at once and says "Connecting" instead.
     */
    var answering by mutableStateOf<String?>(null)
        private set

    /**
     * Which answer is being waited on. Moved on by every answer and by every call
     * ending, so a reply that comes back late can tell it is no longer wanted.
     */
    private val answerNo = AtomicInteger()

    /** The call this device is actually in - placed here or answered here. */
    private var joinedId by mutableStateOf<String?>(null)

    /** The call this phone was last told to ring for; see [ringing]. */
    private var rungId by mutableStateOf<String?>(null)

    /** This account's uid, to find itself among a group call's participants. */
    private var me = ""

    /**
     * Whether the call is ringing for **this** person, whatever the call as a whole
     * is doing.
     *
     * The two differ in a group. Somebody added to a call already running is sent
     * one whose status is `ongoing` - it is, for everyone else - and the screens,
     * which asked only whether the call was `ringing`, skipped the question and
     * showed them a call in progress they had never answered. The same happened to
     * everyone still ringing the moment the first person picked up.
     */
    val ringingHere: Boolean
        get() {
            val live = call ?: return false
            if (!live.isIncoming || !live.isLive) return false
            if (answering == live.id || joinedId == live.id) return false
            if (live.status == CallStatus.RINGING) return true
            if (!live.isGroup && rungId != live.id) return false
            // Their own place in it decides. Not listed - a server that left the
            // list out - means nothing says they answered, so it still rings.
            return myState(live)?.let { it == "ringing" } ?: true
        }

    private fun myState(of: ChatCall): String? =
        of.participants.firstOrNull { it.uid == me }?.state

    private var ringTimer: Job? = null

    /* -- starting ----------------------------------------------------------- */

    /**
     * Places a call and connects immediately.
     *
     * The room is joined before the other person answers, on purpose: the connection
     * is then already up when they do, instead of a silent few seconds while it is
     * negotiated.
     */
    fun start(context: Context, peerId: String, type: CallType) {
        if (call?.isLive == true || busy) return
        val token = SessionStore(context).token ?: return
        busy = true
        error = null
        // Before the request, not after it. A long silence after pressing call is
        // what makes people press it again, so [Ringback] beeps if the ringing is
        // slow to start - and stays quiet if it is not.
        //
        // The call's audio session first, so the tone plays as part of a call -
        // in communication mode, with focus taken - rather than starting as an
        // ordinary sound and having the mode change underneath it. The room picks
        // the same session up when it joins.
        CallAudio.begin(context, CallAudio.defaultRoute(context, video = type == CallType.VIDEO))
        Ringback.connecting(context)
        scope.launch {
            when (val r = CallsApi.start(token, peerId, type)) {
                is ApiResult.Success -> adopt(context, r.data, type)
                is ApiResult.Failure -> {
                    Ringback.stop()
                    // No call, so the session taken for its tone goes back.
                    CallAudio.end()
                    error = if (r.code == 403) askInstead(context, token, peerId) ?: r.message else r.message
                    busy = false
                    // A call that came in meanwhile was kept quiet for this one, and
                    // is still waiting to be answered.
                    if (ringingHere && CallWindow.appInFront) Ringtone.start(context)
                }
            }
        }
    }

    /**
     * A call the person hasn't allowed becomes a request to allow it: a message in
     * their chat with Allow / Not now. Returns what to tell the caller, or null when
     * the request could not be made and the server's refusal should stand.
     */
    private suspend fun askInstead(context: Context, token: String, peerId: String): String? {
        val chat = (ConversationsApi.open(token, peerId) as? ApiResult.Success)?.data ?: return null
        val first = chat.peer?.fullname?.substringBefore(" ")?.ifBlank { null } ?: "This person"
        return when (val r = ConversationsApi.askToCall(token, chat.id, UUID.randomUUID().toString())) {
            is ApiResult.Success -> {
                r.data.message?.let {
                    ChatMessages.store(context, it)
                    ChatRepository.invalidate()
                }
                "$first hasn't allowed calls from you yet. We've asked them in your chat, " +
                    "and you can call as soon as they allow it."
            }
            is ApiResult.Failure -> r.message
        }
    }

    /* -- being called -------------------------------------------------------- */

    /**
     * A call is ringing for us, from the socket or a push.
     *
     * Ignored when it is the call we are already showing, which is what makes the
     * two deliveries harmless. A second, different call while one is live is also
     * ignored: the server has already told the caller we are busy.
     */
    /**
     * @param context optional because the socket has none to give. The one kept at
     *   start-up stands in, so a call arriving over the socket rings exactly as one
     *   arriving by push does.
     */
    fun ringing(incoming: ChatCall, context: Context? = null) {
        val main = Looper.getMainLooper()
        if (Looper.myLooper() == main) {
            ring(incoming, context)
            return
        }
        // The socket and the push each have a thread of their own, and a ring worked
        // out there could be overtaken by the answer: the ringtone was stopped by
        // Accept and then started by this, and played on over the call. On the main
        // thread the two take turns.
        //
        // Waited for, so the push service is not done - and its process not let go -
        // before the phone rings, and so a cancel behind this on the same thread
        // still comes after it.
        val rung = CountDownLatch(1)
        Handler(main).post {
            try {
                ring(incoming, context)
            } finally {
                rung.countDown()
            }
        }
        runCatching { rung.await(RING_WAIT_MS, TimeUnit.MILLISECONDS) }
    }

    /** [ringing], on the main thread. */
    private fun ring(incoming: ChatCall, context: Context?) {
        // Kept before anything else: in a process woken by a push nothing has run
        // [init], and the end of this call would have no way to take the notice down.
        context?.let { ringingContext = it.applicationContext }
        if (incoming.id == call?.id || incoming.id == waiting?.id) return
        // A late copy of a call that is already over.
        if (EndedCalls.blocks(ringingContext, incoming)) {
            Log.d(NOTIF_TAG, "skipped_already_ended ring id=${incoming.id}")
            // Only with no call: otherwise the notice up is that call's, not this one's.
            if (call == null) ringingContext?.let { RingingNotification.hide(it) }
            return
        }
        EndedCalls.forget(ringingContext, incoming.id)
        ringingContext?.let { me = SessionStore(it).load()?.uid.orEmpty() }

        // Already on one, so this one waits rather than being thrown away.
        //
        // It used to be declined on the spot, which at least told the caller
        // something - but it decided for the person holding the phone, who may well
        // want to take it. Held here instead, shown over the call in progress, and
        // declined only if they say so or it rings out by itself.
        if (call?.isLive == true) {
            waiting = incoming
            armWaitingTimeout(incoming)
            return
        }
        // Only one that arrived already running needs remembering: that is somebody
        // adding this person to a call, and the status alone will not say so.
        rungId = incoming.id.takeIf { incoming.status == CallStatus.ONGOING }
        call = incoming

        // The notification still goes up either way - it is how the call is reached
        // from the lock screen and the shade, and on Android 14 it is what takes
        // over a locked screen. What changes is which of the two makes the sound.
        //
        // Both would be two ringtones over each other, started a moment apart.
        (context ?: ringingContext)?.let { host ->
            //
            // Read once: the app coming forward in between made it both.
            val inFront = CallWindow.appInFront
            RingingNotification.show(host, incoming, silent = inFront)
            // Looked at again right before the sound: it may have ended meanwhile, and
            // a call being placed or answered here is not to be rung over.
            if (inFront && stillRinging(incoming)) {
                Ringtone.start(host)
                // The end of a call can arrive on another thread, between the look
                // and the sound.
                if (!stillRinging(incoming)) Ringtone.stop()
            }
            // The room and the way to the media server, ready before it is answered.
            // After the ringing, which must not wait for it, and looked at again
            // once made: the call can end on another thread in the meantime.
            scope.launch {
                if (call?.id != incoming.id) return@launch
                CallEngine.prepareRoom(host.applicationContext, incoming.isGroup)
                if (call?.id != incoming.id) CallEngine.releaseStaged()
            }
        }
        armRingTimeout(incoming)
    }

    private fun stillRinging(incoming: ChatCall): Boolean =
        call?.id == incoming.id && ringingHere && !busy

    /**
     * Answers it.
     *
     * [CallsApi.accept] is safe to repeat and so is this, which matters: the same
     * tap can arrive from the ringing screen and from a notification action.
     *
     * The microphone, camera and audio are opened while the server is being told, not
     * after it. Whichever way this then goes other than into the call - refused, or
     * hung up before the reply - they are let go: here on a refusal, and by
     * [finish] when the call ends.
     *
     * @param pressed the call the notification's Answer was for, as the notification
     *   carried it. It stands in when this process holds no call - see [restore].
     */
    fun accept(context: Context, pressed: ChatCall? = null) {
        val current = call ?: restore(context, pressed) ?: return
        // A notice left over from another call must not answer this one.
        if (pressed != null && pressed.id != current.id) {
            Log.d(NOTIF_TAG, "accept_other_call id=${pressed.id} held=${current.id}")
            if (!ringingHere) RingingNotification.hide(context)
            return
        }
        // First, before anything that can fail or take a moment: a ringtone still
        // going while the call connects is the loudest kind of bug.
        Ringtone.stop()
        // The ringing notice goes now too, and its channel's sound with it: it has been
        // answered, and a heads-up with Answer on it still ringing over the call screen
        // invites a second press. Before anything that can turn this away.
        RingingNotification.hide(context)
        if (busy) return
        val token = SessionStore(context).token ?: return
        busy = true
        answering = current.id
        val mine = answerNo.incrementAndGet()
        CallTiming.start()
        scope.launch {
            val r = CallsApi.accept(token, current.id, current)
            // Over before the reply came. Joining now would bring back a call already
            // hung up, so it is not joined - and the server is told again, because
            // the first time may have reached it before this answer did.
            if (mine != answerNo.get()) {
                if (r is ApiResult.Success && call?.id != current.id) {
                    CallsApi.end(token, current.id)
                }
                return@launch
            }
            when (r) {
                is ApiResult.Success -> {
                    CallTiming.mark("accept_api_ok")
                    adopt(context, r.data, current.type)
                }
                is ApiResult.Failure -> {
                    error = r.message
                    // Over, says the server, so there is nothing to go back to
                    // ringing for. [finish] takes the notice down and lets go of
                    // whatever was opened for the answer.
                    if (r.code in CALL_GONE) {
                        Log.d(NOTIF_TAG, "accept_refused id=${current.id} code=${r.code}")
                        finish(context)
                        return@launch
                    }
                    busy = false
                    // Back to the ringing screen, where it can be tried again - and
                    // nothing left open for an answer that did not happen.
                    answering = null
                    CallTiming.stop()
                    CallEngine.releaseStaged()
                    if (call?.id == current.id) {
                        RingingNotification.show(context, current, silent = true)
                        // Its time may have run out while the answer was in flight.
                        if (ringTimer?.isActive != true) armRingTimeout(current)
                    }
                }
            }
        }
        // After the request above has been queued, so opening the hardware never
        // holds it up.
        scope.launch {
            if (mine != answerNo.get() || !busy) return@launch
            CallEngine.prepareAnswer(
                context,
                video = current.type == CallType.VIDEO,
                group = current.isGroup,
                wanted = { mine == answerNo.get() && answering == current.id }
            )
        }
    }

    /**
     * The call an Answer was pressed for, when this process does not hold one.
     *
     * Either the process that was ringing was killed, and the call can be taken up
     * from what the notification carried, or the call is over and the notification
     * outlived it. Null for the second, with the notification taken down.
     */
    private fun restore(context: Context, pressed: ChatCall?): ChatCall? {
        ringingContext = context.applicationContext
        // A call being placed has no [call] yet, and is not to be replaced.
        if (pressed == null || busy || SessionStore(context).token == null) {
            Log.d(NOTIF_TAG, "accept_no_call_state id=${pressed?.id} busy=$busy")
            RingingNotification.hide(context)
            return null
        }
        if (EndedCalls.has(context, pressed.id) ||
            pressed.ringExpiresAt <= System.currentTimeMillis()
        ) {
            Log.d(NOTIF_TAG, "skipped_already_ended accept id=${pressed.id}")
            RingingNotification.hide(context)
            return null
        }
        Log.d(NOTIF_TAG, "restored_from_extra_call id=${pressed.id}")
        me = SessionStore(context).load()?.uid.orEmpty()
        rungId = pressed.id.takeIf { pressed.status == CallStatus.ONGOING }
        call = pressed
        return pressed
    }

    /**
     * Turns it down. Returns the telling of the server, for a caller that has to keep
     * the process up until it is done.
     *
     * @param callId the call the notification's Decline was for. One this phone no
     *   longer holds still has its notification taken down and the server told.
     */
    fun decline(context: Context, callId: String? = null): Job? {
        val current = call
        val token = SessionStore(context).token
        if (current == null || (callId != null && callId != current.id)) {
            // Unless another call is ringing, whose notification it then is.
            if (!ringingHere) RingingNotification.hide(context)
            if (callId == null || token == null || EndedCalls.has(context, callId)) return null
            EndedCalls.mark(context, callId, over = false)
            // Refused if it is already over, which is as good as declined.
            return scope.launch { CallsApi.decline(token, callId) }
        }
        finish(context)
        if (token == null) return null
        return scope.launch { CallsApi.decline(token, current.id) }
    }

    /* -- ending -------------------------------------------------------------- */

    /**
     * Hangs up, or cancels while it is still ringing.
     *
     * The call is let go **here** rather than when the server answers. Hanging up is
     * the one thing that must never appear to fail: a screen that stays on a dead
     * call because the network did not reply is worse than a server that catches up
     * a moment later - and `end` is safe to repeat, so it will.
     */
    fun end(context: Context) {
        val current = call ?: return
        val token = SessionStore(context).token
        finish(context)
        if (token != null) scope.launch { CallsApi.end(token, current.id) }
    }

    /**
     * The server says the call changed - answered, somebody left, or it is over.
     *
     * Only the changed half arrives, so it is merged over what we hold rather than
     * replacing it; otherwise answering a call would lose who was on it.
     */
    /**
     * Adds people to the call already in progress.
     *
     * The API for this was written and never called, and the button for it was on
     * screen with an empty handler - so "Add Call" did nothing at all.
     *
     * The reply is the call as it now stands, which is what makes the new people
     * appear: the participant list comes back with them on it, rather than this side
     * guessing who joined.
     */
    fun invite(context: Context, uids: List<String>) {
        val live = call ?: return
        if (uids.isEmpty()) return
        val token = SessionStore(context).token ?: return
        scope.launch {
            when (val r = CallsApi.invite(token, live.id, uids)) {
                is ApiResult.Success -> updated(r.data, context)
                is ApiResult.Failure -> error = r.message
            }
        }
    }

    /**
     * Asks the server what the call is doing now.
     *
     * For when a push went missing - which the push spec says will happen - and this
     * side is holding a call that may be long over, or missing one that is running.
     */
    fun resync(context: Context) {
        val live = call ?: return
        val token = SessionStore(context).token ?: return
        scope.launch {
            val r = CallsApi.one(token, live.id)
            if (r is ApiResult.Success) updated(r.data, context)
        }
    }

    /**
     * A second call, ringing while the first is still up.
     *
     * Separate from [call] on purpose: the call in progress must not be disturbed by
     * one that may never be answered, and the two have to be told apart to end the
     * right one.
     */
    var waiting by mutableStateOf<ChatCall?>(null)
        private set

    private var waitingTimer: Job? = null

    /** Takes the waiting call and hangs up the one in progress. */
    fun endAndAccept(context: Context) {
        val next = waiting ?: return
        clearWaiting()
        end(context)
        // The call object is already in hand from the push, so this goes straight to
        // accepting rather than asking for it again.
        rungId = next.id.takeIf { next.status == CallStatus.ONGOING }
        call = next
        accept(context)
    }

    /** Turns the waiting call away, leaving the one in progress alone. */
    fun declineWaiting(context: Context) {
        val next = waiting ?: return
        clearWaiting()
        EndedCalls.mark(context, next.id, over = false)
        val token = SessionStore(context).token ?: return
        scope.launch { CallsApi.decline(token, next.id) }
    }

    private fun clearWaiting() {
        waitingTimer?.cancel()
        waitingTimer = null
        waiting = null
    }

    /** A waiting call stops waiting when its own ringing time is up. */
    private fun armWaitingTimeout(target: ChatCall) {
        waitingTimer?.cancel()
        val until = ringUntil(target)
        if (until <= 0L) return
        waitingTimer = scope.launch {
            val wait = until - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            if (waiting?.id == target.id) clearWaiting()
        }
    }

    fun updated(state: ChatCall, context: Context? = null) {
        context?.let { ringingContext = it.applicationContext }
        if (state.status == CallStatus.ENDED) {
            // Before asking whether it is ours: the end can overtake the ring, or
            // reach a new process after the one that was ringing was killed.
            EndedCalls.mark(ringingContext, state.id, over = true)
            if (call == null) ringingContext?.let { RingingNotification.hide(it) }
        }
        // The second call can end before it is answered - cancelled, or picked up on
        // another device - and nothing else is watching it.
        waiting?.let { held ->
            if (state.id == held.id && state.status == CallStatus.ENDED) clearWaiting()
        }
        val current = call ?: return
        if (state.id != current.id) return
        val merged = current.merge(state)
        call = merged
        // Answered, here or on another of their devices, or over. Not on `ongoing`
        // alone: a group call is that for everyone else while it still rings here.
        if (!ringingHere) Ringtone.stop()
        // Answered, so the waiting tone has done its job. Said here because this is
        // where the status actually changes - stopping it only in `finish` would
        // leave it ringing underneath a connected call.
        heard(null, merged)
        // Over - or over for this person while it rang: turned down or picked up on
        // another of their devices, or rung out. The others carry on without this
        // phone, which has nothing left to ring for.
        if (merged.status == CallStatus.ENDED || ringGone(merged)) finish(context)
    }

    private fun ringGone(live: ChatCall): Boolean =
        live.isIncoming && answering != live.id && joinedId != live.id &&
            myState(live) in RING_OVER

    /* -- the machinery ------------------------------------------------------- */

    private fun adopt(context: Context, session: CallSession, type: CallType) {
        // Whatever was ringing, and however it came to be: a call that is on never
        // rings. One that came in while this one was being placed is replaced below,
        // and nothing else would have stopped its sound.
        Ringtone.stop()
        joinedId = session.call.id
        call = session.call
        busy = false
        RingingNotification.hide(context)
        ringTimer?.cancel()
        CallEngine.connect(
            context,
            session.connection,
            video = type == CallType.VIDEO,
            group = session.call.isGroup
        )
        // A voice call goes to the ear, so the screen gets out of the way.
        CallScreenLock.begin(context, video = type == CallType.VIDEO)
        CallService.start(context)
        // An outgoing call still rings; a ring that nobody answers has to stop.
        if (session.call.status == CallStatus.RINGING) {
            armRingTimeout(session.call)
        }
        heard(context, session.call)
    }

    /**
     * What the caller is listening to, decided from where the call has got to.
     *
     * Three states, and the middle one is the point: **asked for** (the beep),
     * **ringing on their phone** (the ringback), **anything else** (silence, because
     * the call is either live or over). Both sounds are safe to ask for repeatedly -
     * [Ringback] ignores a stage it is already playing - so this can simply be said
     * on every update rather than worked out from what was said last.
     *
     * **Nothing in the API says whether their phone is actually ringing.** There is
     * no event for it and no field: `POST /v1/calls` "creates the call as ringing,
     * rings the other person (call:incoming on their socket, and an FCM push)", and
     * after that the caller hears only accepted, updated or ended. Per-person state
     * exists in `participants`, but the spec is explicit that it is "empty for a
     * direct call" - so for an ordinary one-to-one call it is never there.
     *
     * So the beep covers what is genuinely unknown - the request still in flight,
     * where the call may yet come back `busy` or refused - and the ringback begins
     * when the server says the call exists and the ring has gone out. Where the
     * participant list does arrive (a group call), it is better information and is
     * used: the ringback waits for somebody to actually be ringing.
     *
     * Telling the caller the moment the other phone truly rings would need the
     * server to say so - a `call:ringing` event, or participant states on direct
     * calls. It cannot be worked out from this end.
     *
     * Only the caller hears any of this: the person being called has a ringtone of
     * its own, and two at once is one too many.
     */
    private fun heard(context: Context?, live: ChatCall) {
        if (live.isIncoming) return
        if (live.status != CallStatus.RINGING) {
            unconfirmed?.cancel()
            unconfirmed = null
            Ringback.stop()
            return
        }
        val host = context ?: ringingContext ?: return
        // No participant list means no per-person news, which is the normal case:
        // the spec says participants is "empty for a direct call". Then the
        // server's own `ringing` is the most that is known, and it is enough - it
        // is returned once the call exists and the ring has been sent out.
        if (live.participants.isEmpty() || live.participants.any { it.ringing }) {
            unconfirmed?.cancel()
            unconfirmed = null
            Ringback.ringing(host)
        } else {
            Ringback.connecting(host)
            armRingbackFallback(host, live)
        }
    }

    private var unconfirmed: Job? = null

    /**
     * Moves on to the ringback even if nobody ever says the other phone is ringing.
     *
     * The participant list is the honest signal and it is not guaranteed: a server
     * that leaves `participants` out of its reply, or never updates a state from
     * `invited` to `ringing`, would leave the caller beeping through an entire call
     * that was ringing perfectly well. A beep that never becomes a ringback reads as
     * a call that never connected, which is worse than ringing a second early.
     */
    private fun armRingbackFallback(context: Context, target: ChatCall) {
        if (unconfirmed?.isActive == true) return
        unconfirmed = scope.launch {
            delay(UNCONFIRMED_MS)
            val live = call ?: return@launch
            if (live.id != target.id || live.isIncoming) return@launch
            if (live.status == CallStatus.RINGING) Ringback.ringing(context)
        }
    }

    /**
     * Stops ringing when the server said it would, whatever else arrives.
     *
     * The push spec is explicit that a `call:ended` can be late or lost, and that a
     * ringing push FCM cannot deliver within forty-five seconds is dropped - so a
     * phone that was offline must not start ringing for a call that is long over.
     * `ring_expires_at` is the only thing that can be trusted here.
     */
    private fun armRingTimeout(target: ChatCall) {
        ringTimer?.cancel()
        val until = ringUntil(target)
        if (until <= 0L) return
        ringTimer = scope.launch {
            val wait = until - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            // Not under an answer the server is still being told of: that decides it,
            // and starts this again if it is refused.
            if (busy && answering == target.id) return@launch
            if (call?.id == target.id &&
                (call?.status == CallStatus.RINGING || ringingHere)
            ) finish()
        }
    }

    /**
     * When [target] stops ringing here.
     *
     * The call's own deadline, while the call itself is ringing. For somebody added
     * to one already running that deadline passed when the first person was rung, so
     * theirs is the one on their own place in the list - or, where the server sends
     * none, the length of an ordinary ring from now.
     */
    private fun ringUntil(target: ChatCall): Long {
        if (target.status != CallStatus.ONGOING) return target.ringExpiresAt
        val now = System.currentTimeMillis()
        val mine = target.participants.firstOrNull { it.uid == me }?.ringExpiresAt ?: 0L
        return listOf(mine, target.ringExpiresAt).firstOrNull { it > now }
            ?: (now + INVITE_RING_MS)
    }

    private fun finish(context: Context? = null) {
        val host = context ?: ringingContext
        call?.let { EndedCalls.mark(host, it.id, over = it.status == CallStatus.ENDED) }
        Ringback.stop()
        Ringtone.stop()
        clearWaiting()
        ringTimer?.cancel()
        ringTimer = null
        unconfirmed?.cancel()
        unconfirmed = null
        call = null
        // Again, now that no ring can still find the call: see [ring].
        Ringtone.stop()
        busy = false
        answerNo.incrementAndGet()
        answering = null
        joinedId = null
        rungId = null
        CallEngine.disconnect()
        // Before anything else can go wrong: a proximity lock left held is a phone
        // whose screen never comes back on.
        CallScreenLock.release()
        // The processor and Wi-Fi with it, now rather than when the service gets
        // round to stopping. [CallService] took them, and lets go again as it dies.
        CallScreenLock.releaseActive()
        CallService.stop()
        host?.let { RingingNotification.hide(it) }
    }

    /**
     * Kept so the ringing can be taken down from places that have no context.
     *
     * `call:ended` arrives on the socket, which has none, and a notification left
     * ringing for a call the caller has already given up on is the worst of the
     * failures here.
     */
    @Volatile
    private var ringingContext: Context? = null

    fun init(context: Context) {
        ringingContext = context.applicationContext
        CallEngine.onConnectionLost = { connectionLost() }
        CallEngine.onEveryoneLeft = { everyoneLeft() }
        // Anything left ringing from a previous life of this process. A call
        // notification is taken down by whatever ends the call, and a process that
        // was killed ends nothing - so the one thing that can be relied on to clear
        // it is the next start, which is this.
        if (call == null) RingingNotification.hide(context)
    }

    /**
     * The room collapsed under a live call.
     *
     * Ended rather than waited on: the SDK has already spent its own reconnection
     * attempts by the time it says this, so there is nothing left to wait for. What
     * there is to do is the half that was being skipped - **tell the server**, so
     * the call stops on the other phone too, and **say so**, so this is not a call
     * that silently stopped working.
     *
     * Observed after answering on the lock screen and then unlocking, where the room
     * goes down with the call still up at the far end. Why it goes down is not
     * decided here; this is about not losing the call quietly when it does.
     */
    private fun connectionLost() {
        if (call == null) return
        error = "The connection was lost."
        // Through `end`, which is what reports to the server. Only `finish` without
        // a context, where the report cannot be made - the local side still has to
        // come down either way.
        ringingContext?.let { end(it) } ?: finish()
    }

    /**
     * The room emptied and the server never said the call was over.
     *
     * The far side of [connectionLost]. When a call dies because one phone's
     * connection went, that phone says so - over the connection that has just gone,
     * so the message never lands. This end hears nothing: no `call:ended`, no
     * `Disconnected` of its own, because its own connection is fine. All that
     * happens is that the room empties, and without this the call screen ran on,
     * timer counting, over a call that ended minutes ago.
     *
     * The reason is shown rather than ended silently, because from here it looks
     * exactly like the other person hanging up - and they did not; their phone
     * fell off the network mid-sentence, which is worth knowing when deciding
     * whether to call back.
     */
    private fun everyoneLeft() {
        if (call == null) return
        error = "The other side lost connection."
        // Through `end` so the server is told: this phone's connection is the one
        // that still works, so it is the one that can close the call properly.
        ringingContext?.let { end(it) } ?: finish()
    }

    /** Signing out ends whatever was going on. */
    fun clear() {
        finish()
        error = null
    }

    fun dismissError() {
        error = null
    }

    /**
     * How long the beep waits for somebody to say the other phone is ringing.
     *
     * Longer than a round trip to the server and a push on its way, short enough
     * that a caller who gets no confirmation at all is not still beeping when the
     * call is answered.
     */
    private const val UNCONFIRMED_MS = 4_000L

    /** How long a push or socket thread waits for the main one to ring. */
    private const val RING_WAIT_MS = 5_000L

    /** How long an invitation into a running call rings when the server sets no end. */
    private const val INVITE_RING_MS = 45_000L

    /** A participant's states that mean their phone should no longer be ringing. */
    private val RING_OVER = setOf("joined", "left", "declined", "missed", "busy")

    /** What `/accept` answers for a call that can no longer be joined. */
    private val CALL_GONE = setOf(404, 409, 410)

    /** `adb logcat -s CallNotif`: what became of a press on the ringing notification. */
    const val NOTIF_TAG = "CallNotif"
}

/**
 * The calls that have lately ended here, so a late push cannot ring for one again.
 *
 * On disk as well as in memory: the push that comes late is often the one that
 * starts a new process.
 */
private object EndedCalls {

    /** [over]: the server ended it for everyone, rather than this phone leaving it. */
    private class Ended(val at: Long, val over: Boolean)

    private val held = LinkedHashMap<String, Ended>()
    private var loaded = false

    @Synchronized
    fun mark(context: Context?, id: String, over: Boolean) {
        if (id.isBlank()) return
        load(context)
        val before = held.remove(id)
        held[id] = Ended(System.currentTimeMillis(), over || before?.over == true)
        save(context)
    }

    @Synchronized
    fun forget(context: Context?, id: String) {
        load(context)
        if (held.remove(id) != null) save(context)
    }

    @Synchronized
    fun has(context: Context?, id: String): Boolean {
        load(context)
        prune()
        return id in held
    }

    /**
     * Whether [incoming] is a leftover rather than a new ring.
     *
     * Somebody who left a group call and is added back is rung with the same id, by
     * a call that is `ongoing`. That one is real, unless the whole call has ended.
     */
    @Synchronized
    fun blocks(context: Context?, incoming: ChatCall): Boolean {
        load(context)
        prune()
        val ended = held[incoming.id] ?: return false
        return ended.over || incoming.status != CallStatus.ONGOING
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        // Either way out of range: a clock set back must not hold one for good.
        held.values.removeAll { now - it.at !in 0..KEEP_MS }
        while (held.size > KEEP) held.remove(held.keys.first())
    }

    private fun load(context: Context?) {
        if (loaded || context == null) return
        loaded = true
        val now = LinkedHashMap(held)
        held.clear()
        prefs(context).getString(KEY, null).orEmpty().lineSequence().forEach { line ->
            val parts = line.split(' ', limit = 3)
            val at = parts[0].toLongOrNull() ?: return@forEach
            if (parts.size == 3) held[parts[2]] = Ended(at, parts[1] == "1")
        }
        held.putAll(now)
    }

    private fun save(context: Context?) {
        prune()
        if (context == null) return
        val lines = held.entries.joinToString("\n") { (id, e) ->
            "${e.at} ${if (e.over) 1 else 0} $id"
        }
        prefs(context).edit().putString(KEY, lines).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("ended_calls", Context.MODE_PRIVATE)

    private const val KEY = "ended"
    private const val KEEP = 30
    private const val KEEP_MS = 3 * 60_000L
}
