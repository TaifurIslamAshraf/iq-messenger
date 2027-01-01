package com.iqsocial.iq_message.data.call

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.iqsocial.iq_message.data.remote.CallConnection
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.ConnectionQuality
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.VideoTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import livekit.org.webrtc.VideoSink

/**
 * The media half of a call: one LiveKit room, and the tracks in it.
 *
 * Deliberately knows nothing about ringing, declining or history. Those are the call
 * API's business and change for their own reasons; this connects to a room, turns a
 * microphone and a camera on and off, and says what it can see. Keeping the two
 * apart is what lets the ringing screen exist before there is a room to join, and
 * the room outlive the screen that opened it.
 */
object CallEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /**
     * State rather than a plain field, so the video views can follow it: a view
     * made before the room existed has to be made again once it does - see
     * [renderRoom].
     */
    private var room by mutableStateOf<Room?>(null)
    private var events: Job? = null

    /** True once this device is actually in the room, not merely dialling. */
    var connected by mutableStateOf(false)
        private set

    /**
     * True while the SDK is putting a dropped connection back together.
     *
     * The call is not over in this state and must not be treated as if it were: a
     * lift, a tunnel, or a handover from wi-fi to mobile data all land here for a few
     * seconds and then recover by themselves. `Disconnected` used to be the only
     * event watched, and it tore the call down for every one of them.
     */
    var reconnecting by mutableStateOf(false)
        private set

    /**
     * Somebody's line is weak - this phone's or another's - which is what decides
     * whether the call is usable.
     *
     * Worked out from every participant each time ([judgeConnections]), not from
     * the last event alone: it used to be set from whichever participant reported
     * last, so one person's "good" wiped another's "poor".
     */
    var poorConnection by mutableStateOf(false)
        private set

    /**
     * Everyone else's connection is gone, as far as the server can tell.
     *
     * LiveKit says `LOST` for a participant whose packets have stopped arriving -
     * seconds after their phone falls off the network, long before the server gives
     * up on them and takes them out of the room. Until this, nothing was watched in
     * that gap: the screen read "Connected" with the timer running over a call in
     * which nobody could hear anybody, for as long as the server kept them in.
     *
     * Shown at once, and the call ended from here after [PEER_LOST_MS] if they have
     * not come back - their own phone cannot end it, having no connection to say so
     * over.
     */
    var peerLost by mutableStateOf(false)
        private set

    /** In a group, the people whose connection is gone, by uid, for their tiles. */
    var lostPeers by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What the server last said of this phone's line. */
    var localQuality by mutableStateOf(ConnectionQuality.UNKNOWN)
        private set

    /** The same of the other phone's, in a call between two. */
    var peerQuality by mutableStateOf(ConnectionQuality.UNKNOWN)
        private set

    /** The wait before a call whose other side has gone is ended from here. */
    private var peerGone: Job? = null

    var micOn by mutableStateOf(false)
        private set

    var cameraOn by mutableStateOf(false)
        private set

    /**
     * Bumped a moment after the camera is first turned on, and the self-view is
     * made again when it changes.
     *
     * The first time the camera goes on mid-call its track is made, published and
     * its capture started, and a self-view attached during that came up empty -
     * the other phones saw the picture, this one showed a black tile until the
     * camera was turned off and on again, which attaches a fresh view to a
     * capture already running. This does the same by itself.
     */
    var selfViewEpoch by mutableStateOf(0)
        private set

    /** Makes the self-view again once the camera has had a moment to settle. */
    private fun reattachSelfView() {
        scope.launch {
            kotlinx.coroutines.delay(SELF_VIEW_SETTLE_MS)
            selfViewEpoch++
        }
    }

    /**
     * Whether the call is on the loudspeaker.
     *
     * Derived, not held. It was its own `mutableStateOf` while the route was a
     * boolean, and it stopped being the truth the moment the route grew a third
     * value: a call sent to a headset left this reading false, which the
     * picture-in-picture button and the video screen both drew as "earpiece". Two
     * answers to one question, and the stale one was the one most of the app asked.
     *
     * [CallAudio.route] is the only place that knows, because it is the only place
     * that sets it - and reading its state here keeps every caller observing.
     */
    val speakerOn: Boolean get() = CallAudio.route == CallAudio.Route.SPEAKER

    /**
     * True while this phone is sending its screen.
     *
     * Its own track, beside the camera rather than instead of it: the other end
     * sees the screen big, and this end's self-view goes on showing the camera.
     */
    var screenSharing by mutableStateOf(false)
        private set

    /** Your own camera, for the small preview. Null until it is on. */
    var localVideo by mutableStateOf<VideoTrack?>(null)
        private set

    /**
     * Whether the camera in use faces you.
     *
     * The self-view mirrors only then. A front camera shown mirrored behaves like a
     * mirror, which is what people expect of their own face; the back camera
     * mirrored turns the world round - writing reads backwards - so it is shown as
     * it is. Every camera track starts on the front one.
     */
    var frontCamera by mutableStateOf(true)
        private set

    /**
     * The other side's camera, for the big picture. Null on an audio call.
     *
     * The first of [remoteFeeds], kept because a one-to-one call and the floating
     * window both only ever want one.
     */
    val remoteVideo: VideoTrack? get() = remoteFeeds.firstOrNull()?.video

    /**
     * Everyone else in the room, each with whatever they are sending.
     *
     * This used to be a single track - `firstOrNull` over every remote
     * publication - which was right while a call was two people and became wrong
     * the moment people could be added to one: a call with three in it showed one
     * of them, chosen arbitrarily, and the others were in the room unseen.
     *
     * A participant with their camera off is still here, with a null [video]. They
     * have to be: a grid that drops them has somebody disappear when they cover
     * their lens, and the person who muted their camera is still in the call.
     */
    var remoteFeeds by mutableStateOf<List<RemoteFeed>>(emptyList())
        private set

    /**
     * True while this end is leaving the room on purpose.
     *
     * The SDK reports a hang-up and a collapse with the same event, so without this
     * there is no way to tell them apart - and they need opposite answers.
     */
    private var leaving = false

    /**
     * The room went down and did not come back.
     *
     * Set by [CallCenter], which is the only part that can do anything about it: the
     * server has to be told, or the call goes on running on the other phone with
     * nobody in it from this end.
     *
     * Why this exists at all is written in the file's history. `Disconnected` once
     * tore the call down every time, which broke every lift and tunnel; the fix
     * watched [reconnecting] instead and left `Disconnected` doing nothing but
     * tidying up here - so a call that really had collapsed became a screen reading
     * "Connecting" for ever, over a call the other end still thought was live.
     * Neither extreme is right: the SDK gives up only after its own retries, and
     * when it does, the call is over and somebody has to say so.
     */
    var onConnectionLost: (() -> Unit)? = null

    /**
     * Everybody else has gone, and the server never said so.
     *
     * The other half of the same failure, seen from the other phone. When a call
     * drops because one side's connection died, that side knows: the SDK gives up,
     * [onConnectionLost] fires, and it tells the server. But it tells the server over
     * the connection it has just lost - so the message does not arrive, and the
     * phone that is still fine hears nothing at all. Its room simply empties, and it
     * sat there running a call with nobody in it until somebody pressed the red
     * button.
     *
     * Set by [CallCenter], which is the only part that can end a call properly.
     */
    var onEveryoneLeft: (() -> Unit)? = null

    /**
     * Whether anybody else has ever been in this room.
     *
     * Without it an empty room would end every outgoing call the instant it started:
     * a call that is still ringing is a room of one, and that is not the same thing
     * as a room that has emptied.
     */
    private var metAnyone = false
    private var emptyRoom: Job? = null

    /**
     * The room whose first join is still under way.
     *
     * A join that fails makes the SDK post `Disconnected` as well as throw, and that
     * event used to end the call before the join's own failure path - the one that
     * can try again - had run. While this is set, the failure is the join's to
     * handle, not a dropped call.
     */
    private var joining: Room? = null

    /** The one retry of a failed first join, waiting out its delay. [disconnect] cancels it. */
    private var rejoin: Job? = null

    /** Who is talking right now, by LiveKit identity - which is the account uid. */
    var speaking by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * Joins the room and publishes.
     *
     * The camera starts on only for a video call. A microphone that cannot be opened
     * - permission refused, another app holding it - leaves the call connected and
     * muted rather than failing it: being in a call you cannot speak on is recoverable,
     * and being dropped from one is not.
     */
    fun connect(
        context: Context,
        connection: CallConnection,
        video: Boolean,
        /** Three or more people. */
        group: Boolean = false,
        /** Whether a failed first join may be tried once more - see [CONNECT_RETRY_MS]. */
        retry: Boolean = true
    ) {
        if (room != null) return
        leaving = false
        // Also here: a call can be joined from a push before init has run.
        TunedCameraProvider.register()
        // Whatever was not opened early by now is opened below instead.
        warmUp?.cancel()
        warmUp = null
        // The audio session taken as Answer was pressed is the call's from here, and
        // [clear] is what gives it back.
        val audioUp = stagedAudio
        stagedAudio = false
        // The room made while it rang, with whatever is already open in it - see
        // [prepareCamera] and [prepareAnswer]. Only if it was made for the same kind
        // of call; otherwise it is let go, lens and all, before a new one is made.
        val reuse = staged?.takeIf { stagedGroup == group && (video || warmCamera == null) }
        if (reuse != null) staged = null else releaseStaged()
        val created = reuse ?: createRoom(context, group)
        startedAsVideo = video
        room = created
        groupRoom = group
        CallHdMode.begin(context)

        // The call's audio session first, and before anything records or plays.
        //
        // This used to be set after joining, which left two things wrong: the
        // microphone was opened in whatever mode the phone happened to be in, so
        // the platform's echo canceller was configured for the wrong one, and the
        // ringback the caller hears played on a stream that was not yet the call's.
        // Both are decided when the audio session starts, not later.
        //
        // On the retry it is still up from the first try - see [clear] - and stays
        // where it is, loudspeaker included if that was pressed in the meantime. The
        // same goes for one taken as Answer was pressed.
        CallAudio.begin(
            context,
            if (retry && !audioUp) CallAudio.defaultRoute(context, video) else CallAudio.route
        )

        // The microphone, opened now and published when there is a room to publish
        // to. Opening it costs the time the audio stack takes to come up - the
        // record session, the echo canceller, the routing - and doing that after
        // the join meant the first word or two of every call went nowhere. This is
        // what `prewarm` is for: it starts the recording before anything is
        // published, so the stack is already running when the call connects.
        openMic(context, created)

        // The camera is opened here, beside the room rather than after it.
        //
        // It used to wait for `connect` to come back - signalling, ICE, the whole
        // join - and only then open the lens, so a video call showed a blank
        // rectangle for a second or two before you appeared in it. Nothing about
        // opening a camera needs a connection: the capturer belongs to this
        // process, and every other calling app shows you yourself while the call
        // is still ringing. Publishing is what needs the room, and that still
        // waits; this only means the picture is ready the moment there is
        // somewhere to send it.
        if (video) openCamera(context, created)

        events = scope.launch {
            created.events.collect { event ->
                when (event) {
                    is RoomEvent.TrackSubscribed,
                    is RoomEvent.TrackUnsubscribed,
                    is RoomEvent.TrackPublished,
                    is RoomEvent.TrackUnpublished,
                    is RoomEvent.TrackMuted,
                    is RoomEvent.TrackUnmuted -> refresh(created)

                    // The room's population changed, which is the one kind of
                    // refresh that can also mean the call is over.
                    is RoomEvent.ParticipantConnected,
                    is RoomEvent.ParticipantDisconnected -> {
                        CallHdMode.peerChanged()
                        refresh(created)
                        watchForEmpty(created)
                        judgeConnections(created)
                    }

                    is RoomEvent.ActiveSpeakersChanged ->
                        speaking = event.speakers.mapNotNull { it.identity?.value }.toSet()

                    // Dropped, and being put back together. Not an ending: the
                    // room keeps its tracks and the call keeps its timer, and
                    // tearing down here is what made a call die every time a
                    // phone passed through a tunnel.
                    is RoomEvent.Reconnecting -> {
                        reconnecting = true
                        // Our own line, not theirs: what the server said about
                        // them before ours went is not a verdict on them. An
                        // empty room seen while ours is down is no verdict either.
                        emptyRoom?.cancel()
                        emptyRoom = null
                        judgeConnections(created)
                    }

                    is RoomEvent.Reconnected -> {
                        reconnecting = false
                        CallHdMode.resend()
                        refresh(created)
                        // Looked at again now that the room can be heard.
                        watchForEmpty(created)
                        judgeConnections(created)
                    }

                    // Said rather than acted on. A bad connection is the person's
                    // to do something about - move, or switch the camera off -
                    // and an app that decided for them would be dropping calls
                    // that were still usable.
                    //
                    // Except `LOST` for everybody else, which is not a bad line but
                    // no line: see [peerLost].
                    is RoomEvent.ConnectionQualityChanged ->
                        judgeConnections(created, event.participant, event.quality)

                    // Only from the one other person, in a call between two.
                    is RoomEvent.DataReceived ->
                        if (room === created && !groupRoom && event.participant != null &&
                            created.remoteParticipants.size == 1
                        ) {
                            CallHdMode.receive(event.topic, event.data)
                        }

                    // Ours or not. A hang-up only has to be tidied up; a
                    // collapse is a call that has just died, and the server and the
                    // person both have to hear about it.
                    //
                    // The handler is taken first because `clear` cancels this very
                    // collector, and read through a local so a disconnect arriving
                    // while it is being changed cannot lose it.
                    is RoomEvent.Disconnected -> {
                        // A first join failing, which the join itself answers -
                        // retry included - or a room that is no longer this call's.
                        if (joining === created || room !== created) return@collect
                        val dropped = !leaving
                        val tell = onConnectionLost
                        clear()
                        if (dropped) tell?.invoke()
                    }
                    else -> Unit
                }
            }
        }

        val app = context.applicationContext
        scope.launch {
            joining = created
            val joined = runCatching { created.connect(connection.url, connection.token) }
            if (joining === created) joining = null
            joined.onFailure { why ->
                android.util.Log.w("CallEngine", "Could not join the call", why)
                // Not this call's room any more - hung up while it was joining,
                // perhaps with another call up since - so there is nothing here
                // to take down but the room itself.
                if (room !== created) {
                    runCatching { created.release() }
                    return@launch
                }
                val dropped = !leaving
                // About to be tried again, so the audio session is kept across the
                // wait: the ringback is still playing in it.
                clear(keepAudio = dropped && retry)
                runCatching { created.release() }
                if (!dropped) return@launch
                // Once more, from the start, after a moment. A first join on a
                // weak line fails for reasons a second or two cures - a tower
                // handover, a slow DNS answer - and failing it here ended a call
                // the other person was already waiting on. A fresh room rather
                // than this one: the SDK has disposed this one's tracks.
                if (retry) {
                    android.util.Log.i("CallEngine", "Joining again in ${CONNECT_RETRY_MS}ms")
                    rejoin = scope.launch {
                        delay(CONNECT_RETRY_MS)
                        rejoin = null
                        // Hung up in the wait: `disconnect` cancels this, and a call
                        // put up since owns the engine now.
                        if (leaving || room != null) return@launch
                        connect(app, connection, video, group, retry = false)
                    }
                    return@launch
                }
                // The same as a room that collapses: the call is over, and the
                // server and the person both have to hear it. It used only to tidy
                // up here, which left the call screen reading "Connecting" for good.
                onConnectionLost?.invoke()
                return@launch
            }
            // Hung up in the moment it took to join. The join went through anyway,
            // so it is left here rather than kept open with nobody to close it.
            if (room !== created) {
                runCatching { created.disconnect() }
                runCatching { created.release() }
                return@launch
            }
            connected = true
            CallTiming.mark("room_connected")
            rememberServer(app, connection.url)
            // Both at once. Each publish waits on the server's answer, and the
            // picture used to wait out the sound's before asking for its own. The
            // sound is still asked for first - started undispatched, so its request
            // is on its way before the camera's is made - and neither can hold up
            // or fail the other.
            launch(start = CoroutineStart.UNDISPATCHED) { publishMic(app, created) }
            if (video) publishCamera(created)
            if (room === created) refresh(created)
        }
    }

    /**
     * Sends the microphone, opened early if it could be.
     *
     * Hung up while it was going out, nothing more is touched: [clear] has let go of
     * what this was sending, and what is open by then may be the next call's.
     */
    private suspend fun publishMic(app: Context, r: Room) {
        // Not without the permission. The SDK makes and publishes the track all the
        // same, and it is silent for good - while [micOn] says it is working.
        // [permissionGranted] comes back here once it is allowed.
        if (warmMic == null && !granted(app, android.Manifest.permission.RECORD_AUDIO)) return
        sendingMic = r
        try {
            sendMic(r)
        } finally {
            if (sendingMic === r) sendingMic = null
        }
    }

    private suspend fun sendMic(r: Room) {
        val mic = warmMic
        val up = mic != null && runCatching {
            r.localParticipant.publishAudioTrack(mic)
        }.getOrDefault(false)
        if (room !== r) return
        if (up) {
            micOn = true
            return
        }
        if (mic != null) {
            // Let the recording go before the slow path opens its own, for the
            // same reason as the camera: two of them is one too many.
            warmMic = null
            runCatching { mic.stopPrewarm() }
            runCatching { mic.stop() }
        }
        runCatching { r.localParticipant.setMicrophoneEnabled(true) }
            .onSuccess { if (room === r) micOn = true }
    }

    /** Sends the camera, opened early if it could be. See [publishMic] on hanging up. */
    private suspend fun publishCamera(r: Room) {
        sendingCamera = r
        try {
            sendCamera(r)
        } finally {
            if (sendingCamera === r) sendingCamera = null
        }
    }

    private suspend fun sendCamera(r: Room) {
        val warm = warmCamera
        val published = warm != null && runCatching {
            r.localParticipant.publishVideoTrack(warm)
        }.getOrDefault(false)
        if (room !== r) return
        // Would not go up, so the lens is let go before anything else tries to
        // open it: a second camera track while this one still holds the camera is
        // a second track that cannot start.
        if (!published && warm != null) {
            warmCamera = null
            localVideo = null
            runCatching { warm.stopCapture() }
            runCatching { warm.stop() }
            runCatching { warm.dispose() }
        }
        // The slow path makes a track of its own. It also covers the camera being
        // refused at the moment the call began and granted a second later.
        if ((published || enableCamera(r)) && room === r) {
            cameraOn = true
            reattachSelfView()
        }
    }

    /** The room whose microphone or camera is on its way out, so neither is sent twice. */
    private var sendingMic: Room? = null
    private var sendingCamera: Room? = null

    /**
     * The microphone or camera was allowed during the call: opens and sends it.
     *
     * For a call that began without - answered from its notification or on a locked
     * phone. Before the join is through it is only opened, and the join sends it; after,
     * it is sent from here. Tried a few times, a second apart: the camera can still be
     * held by whatever had it last, or the line be down for a moment.
     *
     * No room yet means the call is still being answered, and [connect] opens both.
     */
    fun permissionGranted(context: Context, camera: Boolean) {
        val r = room ?: return
        val app = context.applicationContext
        // Android 14 refuses a microphone service to an app without the microphone, so
        // the one this call was given has stopped. Started again it is accepted; one
        // still running only posts its notification again, with the camera added.
        CallService.start(app)
        scope.launch { recoverMic(app, r) }
        if (camera) scope.launch { recoverCamera(app, r) }
    }

    private suspend fun recoverMic(app: Context, r: Room) {
        repeat(GRANT_TRIES) {
            if (room !== r || micOn) return
            if (!granted(app, android.Manifest.permission.RECORD_AUDIO)) return
            if (!connected) {
                openMic(app, r)
                if (warmMic != null) return
            } else if (sendingMic !== r) {
                openMic(app, r)
                publishMic(app, r)
                if (micOn) return
            }
            delay(GRANT_RETRY_MS)
        }
    }

    private suspend fun recoverCamera(app: Context, r: Room) {
        repeat(GRANT_TRIES) {
            if (room !== r || cameraOn) return
            if (!granted(app, android.Manifest.permission.CAMERA)) return
            if (!connected) {
                openCamera(app, r)
                if (warmCamera != null) {
                    reattachSelfView()
                    return
                }
            } else if (sendingCamera !== r) {
                publishCamera(r)
                if (room !== r) return
                refresh(r)
                if (cameraOn) return
            }
            delay(GRANT_RETRY_MS)
        }
    }

    /**
     * Counts up each time the microphone is switched on without the permission for it.
     * `CallPermissions` asks when it does; until then the button has nothing to turn on.
     */
    var micAsked by mutableStateOf(0)
        private set

    /**
     * LiveKit's own audio handling is switched off. By default it runs Twilio's
     * AudioSwitch, which on joining picks an output from its own list - Bluetooth,
     * wired, **speakerphone**, earpiece, in that order - and so put every voice call
     * on the loudspeaker a moment after [CallAudio] had put it to the ear. Two things
     * deciding where the sound goes is one too many; [CallAudio] already takes the
     * focus and the mode and follows headsets, so it is the only one now.
     */
    private fun createRoom(context: Context, group: Boolean): Room = LiveKit.create(
        appContext = context.applicationContext,
        options = roomOptions(group),
        overrides = io.livekit.android.LiveKitOverrides(
            audioOptions = io.livekit.android.AudioOptions(
                audioHandler = io.livekit.android.audio.NoAudioHandler(),
                // WebRTC's own echo canceller (AEC3) and noise suppressor, not the
                // phone's. The SDK turns the phone's on from Android 10, and WebRTC
                // then switches its own off - so the call was only ever as good as
                // the cheapest phone's built-in one. On budget phones on the
                // loudspeaker that let the far end's voice back in (the caller
                // heard themselves), and the built-in suppressor gated quiet
                // speech down to a murmur. WebRTC's are the same on every phone.
                // The microphone source, the call audio type and WebRTC's capture
                // defaults - its gain control included - are left as they were.
                javaAudioDeviceModuleCustomizer = { builder ->
                    builder.setUseHardwareAcousticEchoCanceler(false)
                    builder.setUseHardwareNoiseSuppressor(false)
                }
            )
        )
    )

    /**
     * A room made while a call is still ringing or being answered, not joined,
     * holding what is already open for it - the camera while a video call rings, the
     * microphone too once Answer is pressed.
     *
     * Opening a camera takes most of a second, and it used to start only once the
     * call was answered - so the first thing an answered video call showed was a
     * blank square. Nothing is sent from here: publishing still waits for [connect],
     * which picks this room up instead of making its own.
     *
     * Everything in it is let go by [releaseStaged], which [disconnect] always calls.
     */
    private var staged by mutableStateOf<Room?>(null)
    private var stagedGroup = false

    /** The call's audio session was taken as Answer was pressed, ahead of the room. */
    @Volatile
    private var stagedAudio = false

    /** The microphone and camera being opened for an answer; see [prepareAnswer]. */
    private var warmUp: Job? = null

    /** The connection to the media server being got ready; see [warmServer]. */
    private var warmLink: Job? = null

    /**
     * A room for a call that is ringing here, made before it is answered, and the
     * way to the media server got ready with it.
     */
    fun prepareRoom(context: Context, group: Boolean): Room? {
        if (room != null) return null
        staged?.let { if (stagedGroup == group) return it }
        releaseStaged()
        // Also here: a call can ring from a push before init has run.
        TunedCameraProvider.register()
        val created = runCatching { createRoom(context, group) }.getOrNull() ?: return null
        staged = created
        stagedGroup = group
        warmServer(context, created)
        return created
    }

    /**
     * Looks up the media server and shakes hands with it before there is a token.
     *
     * The address only arrives with the answer to `/accept`, so this uses the last
     * one a call joined. Nothing depends on it: wrong, stale or failed, the join
     * goes ahead exactly as it would have.
     */
    private fun warmServer(context: Context, r: Room) {
        val url = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SERVER, null)
        if (url.isNullOrBlank()) return
        warmLink?.cancel()
        warmLink = scope.launch { runCatching { r.prepareConnection(url) } }
    }

    /** The address only. The token is for one person in one call and is never kept. */
    private fun rememberServer(context: Context, url: String) {
        if (url.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SERVER, null) != url) {
            prefs.edit().putString(KEY_SERVER, url).apply()
        }
    }

    /**
     * Opens everything an answered call needs while the server is still being told.
     *
     * The audio session, the microphone and the camera used to wait for `/accept` to
     * come back, though none of them needs it. [connect] picks up what is open here
     * and opens whatever is not.
     *
     * Not before the app is on screen: a call answered from its notification gets
     * here as the activity is being made, and Android refuses the camera, the
     * microphone and audio focus to an app that is not in front yet.
     *
     * [wanted] is asked once it is all open. The end of a call can arrive on another
     * thread in the middle of this, and would then have found nothing to close.
     */
    fun prepareAnswer(context: Context, video: Boolean, group: Boolean, wanted: () -> Boolean) {
        val app = context.applicationContext
        if (prepareRoom(app, group) == null) return
        warmUp?.cancel()
        warmUp = scope.launch {
            snapshotFlow { CallWindow.appInFront }.first { it }
            warmUp = null
            val r = staged
            if (r == null || room != null) return@launch
            if (appContext == null) init(app)
            CallAudio.begin(app, CallAudio.defaultRoute(app, video))
            stagedAudio = true
            // Only with the permission: a track made without it records nothing, and
            // would be the one published after it had been granted.
            if (granted(app, android.Manifest.permission.RECORD_AUDIO)) openMic(app, r)
            if (video && granted(app, android.Manifest.permission.CAMERA)) openCamera(app, r)
            if (!wanted()) releaseStaged()
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Opens the camera for a video call that is ringing here.
     *
     * Only while the app is on screen: Android lets an app in the background keep a
     * camera it has, but not open one, and a camera taken away underneath would be
     * published as a black picture. Returns whether the camera is open.
     */
    fun prepareCamera(context: Context, group: Boolean): Boolean {
        val r = prepareRoom(context, group) ?: return false
        // Refused - no permission yet, the lens busy - and the room is kept for the
        // next try, with its connection already warmed.
        openCamera(context, r)
        return warmCamera != null
    }

    /**
     * Lets go of everything opened ahead of the call: the room, the camera, the
     * microphone, the audio session, and whatever was still being opened.
     *
     * For a call declined, missed or ended while it rang, for an answer the server
     * refused or that was hung up before it came back, and for the app leaving the
     * screen while it rings - a camera the system takes back would otherwise be the
     * one published once the call is answered.
     */
    fun releaseStaged() {
        warmUp?.cancel()
        warmUp = null
        warmLink?.cancel()
        warmLink = null
        if (stagedAudio) {
            stagedAudio = false
            CallAudio.end()
        }
        val r = staged
        staged = null
        // Joined meanwhile: these are the call's now, and not this to close. Asked
        // even with no room held: one let go of from another thread can have had
        // its microphone opened a moment later.
        if (room == null) {
            warmMic?.let { track ->
                warmMic = null
                runCatching { track.stopPrewarm() }
                runCatching { track.stop() }
                runCatching { track.dispose() }
            }
            warmCamera?.let { track ->
                warmCamera = null
                runCatching { track.stopCapture() }
                runCatching { track.stop() }
                runCatching { track.dispose() }
            }
            localVideo = null
            cameraOn = false
            frontCamera = true
        }
        runCatching { r?.release() }
    }

    fun toggleMic() {
        val r = room ?: return
        val want = !micOn
        val app = appContext
        if (want && app != null && !granted(app, android.Manifest.permission.RECORD_AUDIO)) {
            micAsked++
            return
        }
        scope.launch {
            runCatching { r.localParticipant.setMicrophoneEnabled(want) }
                .onSuccess { micOn = want }
        }
    }

    fun toggleCamera() {
        val r = room ?: return
        val want = !cameraOn
        scope.launch {
            val done = if (want) {
                enableCamera(r)
            } else {
                runCatching { r.localParticipant.setCameraEnabled(false) }.isSuccess
            }
            if (done) {
                cameraOn = want
                refresh(r)
                if (want) reattachSelfView()
            }
        }
    }

    /**
     * A voice call becomes a video call: the camera goes on, and the sound moves to
     * the loudspeaker, since a phone being looked at is not at anybody's ear.
     *
     * The call object keeps its type - that is the server's word - and the screen
     * follows the picture, as it already does when a camera is turned on mid-call.
     */
    fun switchToVideo() {
        val r = room ?: return
        toSpeakerIfAtEar()
        if (cameraOn) return
        scope.launch {
            if (enableCamera(r)) {
                cameraOn = true
                refresh(r)
                reattachSelfView()
            }
        }
    }

    /**
     * Starts sending the screen, with the consent the system dialog handed back.
     *
     * The SDK does the rest: it starts its own foreground service of type
     * `mediaProjection` - which Android 14 requires before a projection may be
     * made - and publishes the screen as a second video track.
     */
    fun startScreenShare(permission: android.content.Intent) {
        val r = room ?: return
        if (screenSharing) return
        // Remembered so the call can go back to what it was: a voice call is a
        // video call only while the screen is going out, and returns to the ear
        // - camera off, earpiece if that is where it was - when the share ends.
        cameraBeforeShare = cameraOn
        routeBeforeShare = CallAudio.route
        toSpeakerIfAtEar()
        scope.launch {
            // The camera off first, as on Messenger - the other side is looking at
            // the screen - and only muted, not taken down. Taking it down right
            // after the share went up was two renegotiations on top of each other,
            // and the share was the one that lost: the other phone's camera
            // picture stopped and nothing came in its place. A mute is a message,
            // not a renegotiation. The track is replaced when the share ends, in
            // [cameraBackOn], which has to happen anyway.
            if (cameraOn) cameraOffForShare(r)
            val ok = runCatching {
                r.localParticipant.setScreenShareEnabled(
                    true,
                    io.livekit.android.room.track.screencapture.ScreenCaptureParams(
                        mediaProjectionPermissionResultData = permission,
                        // Stopped from outside - the system's own "stop sharing",
                        // or the projection being revoked - and not by the button.
                        onStop = {
                            scope.launch {
                                val was = screenSharing
                                screenSharing = false
                                if (room === r) {
                                    refresh(r)
                                    if (was) afterShare(r)
                                }
                            }
                        }
                    )
                )
            }.onFailure {
                android.util.Log.w(SHARE_TAG, "Could not share the screen", it)
            }.getOrDefault(false)
            screenSharing = ok
            // What actually went up, for the next time the other side sees nothing.
            r.localParticipant.trackPublications.values.forEach { pub ->
                android.util.Log.i(
                    SHARE_TAG,
                    "share=" + ok + " published " + pub.source + " muted=" + pub.muted +
                        " track=" + (pub.track?.javaClass?.simpleName ?: "none")
                )
            }
            // No share - refused, or failed - so the call goes back to what it was.
            if (!ok) afterShare(r)
            refresh(r)
        }
    }

    private suspend fun cameraOffForShare(r: Room) {
        cameraReturn?.cancel()
        runCatching { r.localParticipant.setCameraEnabled(false) }
        cameraOn = false
        refresh(r)
    }

    fun stopScreenShare() {
        val r = room ?: return
        scope.launch {
            runCatching { r.localParticipant.setScreenShareEnabled(false) }
            screenSharing = false
            refresh(r)
            afterShare(r)
        }
    }

    /** Whether the camera was on when the share began. */
    private var cameraBeforeShare = false

    /** Where the sound was when the share began. */
    private var routeBeforeShare: CallAudio.Route? = null

    /**
     * The call as it was before the screen was shared.
     *
     * A video call gets its camera back. A voice call stays a voice call: no
     * camera is turned on, and a call that was at the ear before the share - moved
     * to the loudspeaker for it - goes back to the earpiece, unless the other side
     * has a picture up now, which keeps it a video call.
     */
    private fun afterShare(r: Room) {
        if (cameraBeforeShare) {
            cameraBackOn(r)
            return
        }
        val context = appContext ?: return
        if (routeBeforeShare == CallAudio.Route.EARPIECE &&
            CallAudio.route == CallAudio.Route.SPEAKER &&
            !inVideo
        ) {
            CallAudio.apply(context, CallAudio.Route.EARPIECE)
        }
    }

    private var cameraReturn: Job? = null

    /**
     * The camera on again once the screen has stopped being shared.
     *
     * Not just unmuted. While the screen was shared this app was mostly in the
     * background showing something else, and Android takes the camera away from an
     * app that is not on screen - so the camera track can come out of a share still
     * published but sending nothing, a frozen picture on the other phone. It is
     * taken down and a new one made, the same way the camera is first turned on.
     *
     * Once, however many ways the share ends: the button and the system's own
     * "stop sharing" can both report it, a moment apart.
     */
    private fun cameraBackOn(r: Room) {
        cameraReturn?.cancel()
        cameraReturn = scope.launch {
            // Let the projection let go first; the camera and the screen capture
            // share the same graphics pipeline on some phones.
            delay(CAMERA_RETURN_MS)
            if (room !== r) return@launch
            val me = r.localParticipant
            val cam = me.getTrackPublication(io.livekit.android.room.track.Track.Source.CAMERA)
                ?.track as? io.livekit.android.room.track.LocalVideoTrack
            if (cam != null) {
                // The same track, its camera opened afresh. Android takes the
                // camera from an app that is not on screen, and while the screen
                // was shared this one mostly was not - so the capture is stopped
                // and started again to get the lens back, and the track, which was
                // only muted, is unmuted. Nothing is unpublished or published:
                // taking the track down and putting a new one up was a
                // renegotiation the new camera did not survive, and the other side
                // got nothing while this side's preview stayed blank.
                runCatching { cam.stopCapture() }
                runCatching { cam.startCapture() }
                    .onFailure { android.util.Log.w(SHARE_TAG, "Camera would not restart", it) }
                val on = runCatching { me.setCameraEnabled(true) }
                    .onFailure { android.util.Log.w(SHARE_TAG, "Camera would not unmute", it) }
                    .getOrDefault(false)
                cameraOn = on
                android.util.Log.i(SHARE_TAG, "camera back after share: $on")
            } else if (enableCamera(r)) {
                // No camera track at all - the call started without one - so the
                // ordinary way of turning it on.
                cameraOn = true
            }
            refresh(r)
        }
    }

    /** The earpiece is for a phone held to the head; anything looked at is not. */
    private fun toSpeakerIfAtEar() {
        val context = appContext ?: return
        if (CallAudio.route == CallAudio.Route.EARPIECE) {
            CallAudio.apply(context, CallAudio.Route.SPEAKER)
        }
    }

    /** Whether this call began as a video call. */
    private var startedAsVideo = false

    /**
     * A call with a picture in it, from either end.
     *
     * A video call is looked at, never held to the ear, so it has two places for
     * its sound - the loudspeaker or a headset - and the earpiece is not one of
     * them. That holds for a voice call that grew a picture too.
     */
    private val inVideo: Boolean
        get() = startedAsVideo || cameraOn || screenSharing ||
            remoteFeeds.any { it.video != null }

    /** Off the earpiece whenever the call has a picture - see [inVideo]. */
    private fun keepVideoOffEarpiece() {
        // Only during a call: a late room event after hanging up must not take
        // the audio stream back from whatever the phone went back to.
        if (room == null) return
        if (inVideo) toSpeakerIfAtEar()
    }

    /**
     * Front to back and back again.
     *
     * The side wanted is named. Left to itself the SDK steps to the next camera on
     * the phone's list, and a phone with two lenses on the back has three or more on
     * it - so "flip" could go from one back camera to another, and the mirror, which
     * only knows two sides, came out on the wrong one.
     *
     * One at a time: a second press while the lens is still changing is refused by
     * the camera, and counting it would leave the mirror a step out.
     */
    fun flipCamera() {
        val r = room ?: return
        if (flipping?.isActive == true) return
        flipping = scope.launch {
            runCatching {
                val track = r.localParticipant
                    .getTrackPublication(io.livekit.android.room.track.Track.Source.CAMERA)
                    ?.track as? io.livekit.android.room.track.LocalVideoTrack
                    ?: return@runCatching
                val toFront = !frontCamera
                track.switchCamera(
                    position = if (toFront) {
                        io.livekit.android.room.track.CameraPosition.FRONT
                    } else {
                        io.livekit.android.room.track.CameraPosition.BACK
                    }
                )
                // The mirror follows the lens, so the back camera is not shown
                // reversed.
                frontCamera = toFront
                delay(FLIP_SETTLE_MS)
            }
        }
    }

    private var flipping: Job? = null

    /**
     * Earpiece or loudspeaker - and neither, when a headset is attached.
     *
     * [CallAudio] decides what that actually means: forcing the loudspeaker here
     * would cut off a Bluetooth headset, which is the one case where the person has
     * already said where they want the call.
     */
    /**
     * Earpiece, speaker, headset, round again - skipping the headset when none is
     * there, so the button is never a no-op.
     *
     * One button rather than a sheet of radio buttons: there are at most three
     * places a call can come out of, and cycling is how every phone app has offered
     * them.
     */
    fun cycleRoute() {
        val context = appContext ?: return
        val next = if (inVideo) {
            // Speaker and headset only: the earpiece is skipped, not offered.
            when (CallAudio.route) {
                CallAudio.Route.SPEAKER ->
                    if (CallAudio.headsetAvailable) CallAudio.Route.BLUETOOTH
                    else CallAudio.Route.SPEAKER
                else -> CallAudio.Route.SPEAKER
            }
        } else {
            when (CallAudio.route) {
                CallAudio.Route.EARPIECE -> CallAudio.Route.SPEAKER
                CallAudio.Route.SPEAKER ->
                    if (CallAudio.headsetAvailable) CallAudio.Route.BLUETOOTH
                    else CallAudio.Route.EARPIECE
                CallAudio.Route.BLUETOOTH -> CallAudio.Route.EARPIECE
            }
        }
        if (next != CallAudio.route) CallAudio.apply(context, next)
    }

    fun setSpeaker(on: Boolean) {
        appContext?.let {
            CallAudio.apply(
                it,
                if (on || inVideo) CallAudio.Route.SPEAKER else CallAudio.Route.EARPIECE
            )
        }
    }

    private var appContext: Context? = null

    /**
     * Hands a renderer the room's drawing context.
     *
     * Required before it will show anything: the decoder draws into the room's EGL
     * context, and a renderer that does not share it stays black. Harmless before a
     * room exists, but the view is then black for good - which is why [CallVideo]
     * makes its view again whenever [renderRoom] changes.
     */
    fun initRenderer(view: io.livekit.android.renderer.TextureViewRenderer) {
        runCatching { renderRoom?.initVideoRenderer(view) }
    }

    /**
     * The room video is drawn with: the call's, or while a video call is still
     * ringing, the one holding the camera opened for it. Null before either.
     *
     * Observable. The call screen now opens the moment Answer is pressed, before
     * the server has answered and so before there is a room - and a view made then
     * stayed black for the whole call. The views key themselves on this instead.
     */
    val renderRoom: Room? get() = room ?: staged

    /** Leaves the room and lets go of everything it was holding. */
    fun disconnect() {
        // A join waiting to be tried again is a call that has now ended.
        rejoin?.cancel()
        rejoin = null
        joining = null
        // A call that ended while it was still ringing has no room, only the
        // camera opened for it.
        releaseStaged()
        // Said before the room is touched, so the `Disconnected` this causes is
        // read as a hang-up rather than as the line going dead.
        leaving = true
        dropFirstFrame()
        CallTiming.stop()
        runCatching { room?.disconnect() }
        runCatching { room?.release() }
        clear()
    }

    /**
     * [keepAudio] only while a failed first join waits to be tried again: the call
     * is still on, so its focus, mode and route are too. A hang-up in that wait
     * comes through [disconnect], which clears again and gives them back.
     */
    private fun clear(keepAudio: Boolean = false) {
        // A microphone opened for a call that never connected belongs to nobody,
        // the same as the camera below - and a record session left running is a
        // phone that thinks it is still being listened to.
        warmMic?.let { track ->
            warmMic = null
            if (room?.localParticipant?.audioTrackPublications.isNullOrEmpty()) {
                runCatching { track.stopPrewarm() }
                runCatching { track.stop() }
            }
        }
        // A camera opened for a call that never connected belongs to nobody: the
        // room disposes what it published, and this was never published. Left
        // alone it would hold the lens open after the call was gone.
        warmCamera?.let { track ->
            warmCamera = null
            if (room?.localParticipant?.videoTrackPublications.isNullOrEmpty()) {
                runCatching { track.stopCapture() }
                runCatching { track.stop() }
                runCatching { track.dispose() }
            }
        }
        dropFirstFrame()
        // Back to whatever the phone was doing before the call took the stream.
        if (!keepAudio) CallAudio.end()
        events?.cancel()
        events = null
        CallHdMode.end()
        CallNetworkStatus.end()
        hdVideo = false
        groupRoom = false
        localQuality = ConnectionQuality.UNKNOWN
        peerQuality = ConnectionQuality.UNKNOWN
        emptyRoom?.cancel()
        emptyRoom = null
        peerGone?.cancel()
        peerGone = null
        peerLost = false
        lostPeers = emptySet()
        cameraReturn?.cancel()
        cameraReturn = null
        metAnyone = false
        room = null
        connected = false
        reconnecting = false
        poorConnection = false
        micOn = false
        cameraOn = false
        screenSharing = false
        cameraBeforeShare = false
        routeBeforeShare = null
        startedAsVideo = false
        localVideo = null
        frontCamera = true
        remoteFeeds = emptyList()
        speaking = emptySet()
    }

    /**
     * Re-reads the tracks after anything that could have changed them.
     *
     * Rebuilt from the room rather than tracked event by event: the events say *what*
     * happened and the room says *what is true*, and only the second one cannot drift.
     */
    /**
     * Ends the call when the last other person has gone and stayed gone.
     *
     * Not the moment the room empties. A phone that drops off a tunnel is removed
     * from the room by the server and rejoins a second or two later, and ending on
     * the first empty reading would turn every lift into a dropped call - the same
     * mistake `Disconnected` used to make from this end. So an empty room is
     * *suspected* for [EMPTY_ROOM_MS] and anybody arriving in that time calls it
     * off.
     *
     * Only after somebody has been here: see [metAnyone]. And never while this
     * phone is itself reconnecting: a room this phone cannot hear looks empty, and
     * ending the call then turned every network switch here into a hang-up there.
     * The room is looked at again once it is back.
     */
    private fun watchForEmpty(r: Room) {
        if (r.remoteParticipants.isNotEmpty()) {
            metAnyone = true
            emptyRoom?.cancel()
            emptyRoom = null
            return
        }
        if (reconnecting) {
            emptyRoom?.cancel()
            emptyRoom = null
            return
        }
        if (!metAnyone || emptyRoom != null) return
        emptyRoom = scope.launch {
            delay(EMPTY_ROOM_MS)
            emptyRoom = null
            // Asked again rather than trusted: the room is the truth, and between
            // the two readings somebody may have come back - or this phone's own
            // line may have gone.
            if (room !== r || reconnecting || r.remoteParticipants.isNotEmpty()) return@launch
            onEveryoneLeft?.invoke()
        }
    }

    /**
     * Reads every participant's connection and decides what it means.
     *
     * [changed] and [quality] are the event that brought this on, used for that
     * participant in case the SDK's own field has not caught up with its event.
     *
     * - A weak line anywhere, this phone's or another's, is [poorConnection].
     * - Everybody else `LOST` is [peerLost], and starts the wait: still so after
     *   [PEER_LOST_MS], the call is ended from here as though they had left. Anyone
     *   coming back in that time calls it off. A room that empties during the wait
     *   is them gone for good, and ends it too.
     * - Not while this phone is itself reconnecting: then nobody's state can be
     *   heard, and the silence is ours.
     */
    private fun judgeConnections(
        r: Room,
        changed: Participant? = null,
        quality: ConnectionQuality? = null
    ) {
        if (room !== r) return
        fun qualityOf(p: Participant): ConnectionQuality =
            if (quality != null && p === changed) quality else p.connectionQuality

        val others = r.remoteParticipants.values.toList()
        val lost = if (reconnecting) emptyList() else others.filter { qualityOf(it) == ConnectionQuality.LOST }
        lostPeers = lost.mapNotNull { it.identity?.value }.toSet()
        poorConnection = qualityOf(r.localParticipant) == ConnectionQuality.POOR ||
            others.any { qualityOf(it) == ConnectionQuality.POOR }
        peerLost = others.isNotEmpty() && lost.size == others.size
        localQuality = qualityOf(r.localParticipant)
        peerQuality = others.singleOrNull()?.let { qualityOf(it) } ?: ConnectionQuality.UNKNOWN
        CallNetworkStatus.feed(localQuality, others.map { qualityOf(it) }, reconnecting)
        tellHd(r)

        if (peerLost) {
            if (peerGone != null) return
            android.util.Log.i("CallEngine", "Everyone else's connection is lost; waiting ${PEER_LOST_MS}ms")
            peerGone = scope.launch {
                delay(PEER_LOST_MS)
                peerGone = null
                // Asked again, as the empty room is: they may be back, or it may be
                // this phone that went in the meantime.
                if (room !== r || reconnecting) return@launch
                val gone = r.remoteParticipants.values.all { it.connectionQuality == ConnectionQuality.LOST }
                if (!gone) return@launch
                android.util.Log.i("CallEngine", "Still lost after ${PEER_LOST_MS}ms; ending the call")
                onEveryoneLeft?.invoke()
            }
        } else if (others.isNotEmpty() || reconnecting) {
            // Somebody's line is back - or ours went, which is not their doing.
            peerGone?.cancel()
            peerGone = null
        }
    }

    /**
     * The look of the camera: a filter of its own for every camera track.
     *
     * It was one filter for the life of the process, which held while there was
     * only ever one camera track at a time. A screen share ends by replacing the
     * camera track, and for a moment there are two - and a filter is the track's
     * processor, so the old track stopping told the shared filter to forget where
     * its frames go (`setSink(null)`) and to start over (`onCapturerStopped`),
     * after the new track had already plugged itself in. The new camera's frames
     * then went nowhere: the self-view froze and so did the picture the other phone
     * saw. A filter per track is told only about its own track.
     *
     * The look itself lives in [CameraLook], which every filter reads, so a new
     * one looks exactly like the last.
     */
    private val cameraFilter: CameraFilter get() = CameraFilter()

    /**
     * Turns the camera on, with the filter already inside the track.
     *
     * The track is made here rather than left to `setCameraEnabled`, because a
     * filter cannot safely be added to a camera track that already exists. The
     * SDK's way in is `restartTrack(videoProcessor = ...)`, and in 2.29.0 that
     * kills the self-view: a track built without a processor feeds local
     * renderers raw frames through a `CaptureDispatchObserver`, renderers
     * registered that way never reach the `sinks` list that `restartTrack`
     * migrates, and the field holding the observer is not reassigned afterwards -
     * so the old renderers stay bound to a disposed capturer and every later one
     * joins them. The other phone still saw the picture; this one showed an empty
     * box where the self-view should be.
     *
     * Making the track with the processor is the path the SDK documents, and it
     * has no dispatch observer at all: local renderers hang off the track, so the
     * self-view shows exactly the frames being sent - filter included, which is
     * the only way to judge the sliders while moving them.
     *
     * `setCameraEnabled(true)` still finishes the job either way. For the track
     * published here it only unmutes it and starts the capture; if publishing
     * failed - no camera permission, a camera already held - it makes its own
     * unfiltered track, and the call keeps its picture rather than losing it to a
     * filter nobody asked about.
     */
    /** The microphone that was opened before the room was ready. */
    private var warmMic: io.livekit.android.room.track.LocalAudioTrack? = null

    /**
     * Starts recording before there is anywhere to send it.
     *
     * `prewarm` is the SDK's own word for this and does exactly what the name says:
     * it brings up the record session with the platform's echo cancellation and
     * noise suppression configured, without publishing anything. The track is then
     * published the moment the room is joined, and the first thing said into the
     * phone is already being captured rather than waiting for a microphone that has
     * not opened yet.
     *
     * Refused - no microphone permission, another app holding it - is not a
     * failure: the call connects muted and the ordinary path tries again once there
     * is a room, by which time the person may have granted it.
     */
    private fun openMic(context: Context, r: Room) {
        if (warmMic != null) return
        // Asked here, because the SDK does not refuse: it makes a track that records
        // nothing, which would then be the one published.
        if (!granted(context, android.Manifest.permission.RECORD_AUDIO)) return
        runCatching {
            val track = r.localParticipant.createAudioTrack()
            track.prewarm()
            track.start()
            warmMic = track
        }.onFailure {
            android.util.Log.w("CallEngine", "Could not open the microphone early", it)
        }
    }

    /** The camera that was opened before the room was ready, waiting to be published. */
    private var warmCamera: io.livekit.android.room.track.LocalVideoTrack? = null

    /**
     * Opens the lens now and publishes it later.
     *
     * Made with the filter already in it, for the reason written over
     * [enableCamera]: a filter cannot safely be added to a camera track that
     * already exists.
     *
     * [localVideo] is set here, so the self-view has something to draw from the
     * first frame rather than from the first publication. Refused - no camera
     * permission yet, another app holding the lens - is not a failure: the call
     * goes on without a picture and the ordinary path tries again once there is a
     * room, by which time the person may well have granted it.
     */
    private fun openCamera(context: Context, r: Room) {
        if (warmCamera != null) return
        if (!granted(context, android.Manifest.permission.CAMERA)) return
        runCatching {
            val track = r.localParticipant.createVideoTrack(videoProcessor = cameraFilter)
            track.start()
            track.startCapture()
            warmCamera = track
            localVideo = track
            frontCamera = true
            cameraOn = true
        }.onFailure {
            android.util.Log.w("CallEngine", "Could not open the camera early", it)
        }
    }

    private suspend fun enableCamera(r: Room): Boolean {
        val me = r.localParticipant
        if (me.getTrackPublication(io.livekit.android.room.track.Track.Source.CAMERA) == null) {
            var made: io.livekit.android.room.track.LocalVideoTrack? = null
            val published = runCatching {
                val track = me.createVideoTrack(videoProcessor = cameraFilter)
                made = track
                track.start()
                track.startCapture()
                frontCamera = true
                me.publishVideoTrack(track)
            }.onFailure {
                android.util.Log.w("CallEngine", "Could not publish the filtered camera", it)
            }.getOrDefault(false)
            // Would not go up - which the SDK says with `false`, not by throwing, and
            // without stopping the track. Let go here, as in [connect]: nobody else
            // knows about it, so it would hold the lens after the call was over, and
            // keep the track made below from opening it.
            val orphan = made?.takeIf {
                !published &&
                    me.getTrackPublication(io.livekit.android.room.track.Track.Source.CAMERA)?.track !== it
            }
            if (orphan != null) {
                android.util.Log.w("CallEngine", "The filtered camera was not published; closing it")
                runCatching { orphan.stopCapture() }
                runCatching { orphan.stop() }
                runCatching { orphan.dispose() }
            }
        }
        return runCatching { me.setCameraEnabled(true) }.getOrDefault(false)
    }

    private fun refresh(r: Room) {
        refreshTracks(r)
        keepVideoOffEarpiece()
        // A camera published afresh - a full reconnect does that - starts again at the
        // ordinary ceiling.
        if (hdVideo) applyVideoCeiling()
        tellHd(r)
    }

    /** Whether the room was made for three or more. */
    private var groupRoom = false

    /** Whether the camera is being sent at [HD_VIDEO_MAX_BITRATE]. Decided by [CallHdMode]. */
    private var hdVideo = false

    /** Tells [CallHdMode] how the call stands: HD is for two people with their cameras on. */
    private fun tellHd(r: Room) {
        if (room !== r) return
        val them = remoteFeeds.singleOrNull()
        CallHdMode.update(
            active = connected && !groupRoom && cameraOn && !screenSharing &&
                them?.video != null && !them.screen,
            local = localQuality,
            remote = peerQuality,
            reconnecting = reconnecting
        )
    }

    /** Raises the camera's bitrate ceiling, or puts back the one it was published with. */
    internal fun setHdVideo(on: Boolean) {
        if (hdVideo == on) return
        hdVideo = on
        applyVideoCeiling()
    }

    private fun applyVideoCeiling() {
        val camera = room?.localParticipant
            ?.getTrackPublication(io.livekit.android.room.track.Track.Source.CAMERA)
            ?.track as? io.livekit.android.room.track.LocalVideoTrack ?: return
        HdVideoSender.setMaxBitrate(camera, if (hdVideo) HD_VIDEO_MAX_BITRATE else VIDEO_MAX_BITRATE)
    }

    /** One of [CallHdMode]'s messages, to everyone in the room. Lost if it cannot be sent. */
    internal fun sendHd(data: ByteArray) {
        val me = room?.localParticipant ?: return
        if (me.permissions?.canPublishData == false) return
        scope.launch {
            runCatching {
                me.publishData(
                    data,
                    io.livekit.android.room.track.DataPublishReliability.RELIABLE,
                    CallHdMode.TOPIC
                )
            }
        }
    }

    private fun refreshTracks(r: Room) {
        // Falls back to the warm track, which is the same camera before it has been
        // published. Without that, any room event arriving in the gap between
        // opening the camera and publishing it would blank the self-view.
        //
        // The camera by name: once the screen is being shared there are two video
        // tracks, and the self-view is the face, not a picture of this phone's own
        // screen inside itself.
        val mine = r.localParticipant.videoTrackPublications
        localVideo = (
            mine.firstOrNull {
                it.first.source == io.livekit.android.room.track.Track.Source.CAMERA &&
                    it.second is VideoTrack
            } ?: mine.firstOrNull {
                it.first.source != io.livekit.android.room.track.Track.Source.SCREEN_SHARE &&
                    it.second is VideoTrack
            }
            )?.second as? VideoTrack
            ?: warmCamera

        remoteFeeds = r.remoteParticipants.values.map { p: Participant ->
            // Their screen before their face. Somebody sharing it is showing it, and
            // it is the thing being talked about.
            // A muted camera is no picture: its last frame would sit there frozen.
            // It is muted while they share their screen, and when they switch it off.
            val tracks = p.videoTrackPublications.filter { it.second is VideoTrack && !it.first.muted }
            val shared = tracks.firstOrNull {
                it.first.source == io.livekit.android.room.track.Track.Source.SCREEN_SHARE
            }
            RemoteFeed(
                // LiveKit's identity is the account uid, which is what ties a feed
                // to the person the call object already describes.
                uid = p.identity?.value.orEmpty(),
                name = p.name.orEmpty(),
                video = (shared ?: tracks.firstOrNull())?.second as? VideoTrack,
                screen = shared != null
            )
        }
        timeFirstFrame(remoteVideo)
    }

    /** What is waiting for the other side's first picture, for [CallTiming] only. */
    private var firstFrame: Pair<VideoTrack, VideoSink>? = null

    /** Notes when the first picture from the other side is ready to draw, once. */
    private fun timeFirstFrame(track: VideoTrack?) {
        if (track == null || !CallTiming.running || firstFrame?.first === track) return
        dropFirstFrame()
        val seen = java.util.concurrent.atomic.AtomicBoolean(false)
        val sink = VideoSink {
            if (seen.compareAndSet(false, true)) {
                CallTiming.mark("first_remote_video_frame")
                CallTiming.stop()
                // Not from here: this is the decoder's own thread.
                scope.launch { if (firstFrame?.first === track) dropFirstFrame() }
            }
        }
        firstFrame = track to sink
        runCatching { track.addRenderer(sink) }
    }

    private fun dropFirstFrame() {
        val (track, sink) = firstFrame ?: return
        firstFrame = null
        runCatching { track.removeRenderer(sink) }
    }

    /** One other person in the room, and what they are sending. */
    @androidx.compose.runtime.Immutable
    data class RemoteFeed(
        val uid: String,
        val name: String,
        /** Null while their camera is off, which is not the same as them being gone. */
        val video: VideoTrack?,
        /** [video] is their screen, which is shown whole rather than cropped to fill. */
        val screen: Boolean = false
    )

    /**
     * How the picture is captured, encoded and sent.
     *
     * - **Two layers in a group**: the camera at full size, and one small
     *   fallback ([LOW_LAYER], 320x180 at 15 fps, 150 kbps). With a single layer a
     *   viewer on a weak line could only be sent the full picture or nothing, and
     *   the server chose nothing - a frozen call. The small layer is what it sends
     *   instead. Not the SDK's default three: the middle one was a third encode on
     *   phones that encode in software, for a viewer the small one serves.
     * - **One layer between two people.** There is one viewer, and with nothing
     *   between 180p and 720p they were held on the small layer, blurred, for the
     *   first fifteen or twenty seconds. With one layer the sender's own bandwidth
     *   estimate shapes the picture instead. A two-person call that somebody is
     *   added to keeps the layer it started with.
     * - **Speech-rate audio** ([AudioPresets.SPEECH], 24 kbps) with DTX and RED.
     *   The SDK's default is music-rate, 48 kbps, and with RED that was close to
     *   100 kbps of voice - most of a weak line before any picture.
     * - **720p at 30 fps, at most 1.2 Mbps between two people and 1.5 Mbps in a
     *   group.** A ceiling, not a target: WebRTC's own bandwidth estimate still
     *   brings bitrate, then size and frame rate, down on a weak connection. Was
     *   540p / 800 kbps; raised for a sharper picture on good networks.
     * - **VP8**, not H.264. H.264 was tried for its hardware encoders and froze
     *   calls: WebRTC scales a hardware H.264 encoder down hard - the Redmi's went
     *   to 160x284 - and rebuilds it at every new size, and each rebuild is a
     *   stop while the other side waits for a fresh keyframe.
     * - **Dynacast on, adaptive stream off.** The sender stops a layer nobody
     *   watches, which earns its keep with two of them. Adaptive stream stays off: on the OPPO it reported the picture as
     *   160x284 and stopped it for fifteen seconds at a time while the view was
     *   plainly on screen. The small layer does not need it - the server drops a
     *   viewer to it from its own estimate of their line.
     *
     * The capture defaults - echo cancellation, noise suppression, gain control -
     * are the SDK's own and are left alone.
     */
    private fun roomOptions(group: Boolean): io.livekit.android.RoomOptions {
        val encoding = io.livekit.android.room.track.VideoEncoding(
            /* maxBitrate = */ if (group) GROUP_VIDEO_MAX_BITRATE else VIDEO_MAX_BITRATE,
            /* maxFps = */ VIDEO_FPS
        )
        return io.livekit.android.RoomOptions(
            adaptiveStream = false,
            dynacast = true,
            videoTrackCaptureDefaults = io.livekit.android.room.track.LocalVideoTrackOptions(
                captureParams = io.livekit.android.room.track.VideoCaptureParameter(
                    VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS
                )
            ),
            audioTrackPublishDefaults = io.livekit.android.room.participant.AudioTrackPublishDefaults(
                audioBitrate = io.livekit.android.room.participant.AudioPresets.SPEECH.maxBitrate,
                dtx = true,
                red = true
            ),
            videoTrackPublishDefaults = io.livekit.android.room.participant.VideoTrackPublishDefaults(
                videoEncoding = encoding,
                simulcast = group,
                videoCodec = io.livekit.android.room.track.VideoCodec.VP8.codecName,
                simulcastLayers = if (group) listOf(LOW_LAYER) else null
            )
        )
    }

    /** A group's one fallback layer under the full picture: 320x180, 15 fps, 150 kbps. */
    private val LOW_LAYER = object : io.livekit.android.room.track.VideoPreset {
        override val capture = io.livekit.android.room.track.VideoCaptureParameter(320, 180, 15)
        override val encoding = io.livekit.android.room.track.VideoEncoding(150_000, 15)
    }

    /** Called once at start-up, so routing can be set without a context to hand. */
    fun init(context: Context) {
        appContext = context.applicationContext
        CallAudio.init(context)
        // The camera that looks after faces in poor light, for every camera track.
        TunedCameraProvider.register()
    }

    /**
     * How long an empty room is given to fill again before the call is called over.
     *
     * Long enough for a rejoin after a connection the server dropped, short enough
     * that nobody sits watching a call that has already ended.
     */
    private const val EMPTY_ROOM_MS = 15_000L

    /** How long after a failed first join it is tried once more. */
    private const val CONNECT_RETRY_MS = 1_800L

    /** How long everybody else may be `LOST` before the call is ended from here. */
    private const val PEER_LOST_MS = 15_000L

    /** The camera's picture: 720p (the long side is the width the camera reports). */
    private const val VIDEO_WIDTH = 1280
    private const val VIDEO_HEIGHT = 720
    private const val VIDEO_FPS = 30

    /** Ceiling on what the camera is sent at between two people, in bits per second. */
    private const val VIDEO_MAX_BITRATE = 1_200_000

    /** The ceiling while [CallHdMode] is on: the same 720p, with more bits to send it. */
    private const val HD_VIDEO_MAX_BITRATE = 2_000_000

    /** The same for the full layer of a group call. */
    private const val GROUP_VIDEO_MAX_BITRATE = 1_500_000

    private const val PREFS = "call_engine"
    private const val KEY_SERVER = "media_server"

    /** How long after a screen share ends before the camera is opened again. */
    private const val CAMERA_RETURN_MS = 400L

    /** How long one camera flip is given before the next is listened to. */
    private const val FLIP_SETTLE_MS = 800L

    /** How long after the camera goes on the self-view is made again. */
    private const val SELF_VIEW_SETTLE_MS = 700L

    /** How often, and how far apart, a device allowed mid-call is tried. */
    private const val GRANT_TRIES = 4
    private const val GRANT_RETRY_MS = 1_000L

    private const val SHARE_TAG = "ScreenShare"
}

/**
 * How long each step from pressing Answer to seeing the other person took.
 *
 * `adb logcat -s CallTiming`. Each line is the time since the press, so the wait for
 * the server's `/accept` can be told from the wait for the room.
 */
internal object CallTiming {

    private const val TAG = "CallTiming"

    @Volatile
    private var from = 0L

    val running: Boolean get() = from > 0L

    fun start() {
        from = android.os.SystemClock.elapsedRealtime()
        android.util.Log.d(TAG, "accept_tap 0ms")
    }

    fun mark(step: String) {
        val began = from
        if (began <= 0L) return
        android.util.Log.d(TAG, "$step +${android.os.SystemClock.elapsedRealtime() - began}ms")
    }

    fun stop() {
        from = 0L
    }
}
