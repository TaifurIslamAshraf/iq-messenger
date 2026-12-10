package com.iqsocial.iq_message.data.call

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.remote.CallConnection
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.ConnectionQuality
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.VideoTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    /** The worst connection in the room, which is what decides whether it is usable. */
    var poorConnection by mutableStateOf(false)
        private set

    var micOn by mutableStateOf(false)
        private set

    var cameraOn by mutableStateOf(false)
        private set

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
        /** Three or more people: see [roomOptions] for what that changes. */
        group: Boolean = false
    ) {
        if (room != null) return
        leaving = false
        // Also here: a call can be joined from a push before init has run.
        TunedCameraProvider.register()
        // The room made while it rang, with the camera already open in it - see
        // [prepareCamera]. Only if it was made for the same kind of call; otherwise
        // it is let go, lens and all, before a new one is made.
        val reuse = staged?.takeIf { stagedGroup == group && video }
        if (reuse != null) staged = null else releaseStaged()
        val created = reuse ?: createRoom(context, group)
        startedAsVideo = video
        room = created

        // The call's audio session first, and before anything records or plays.
        //
        // This used to be set after joining, which left two things wrong: the
        // microphone was opened in whatever mode the phone happened to be in, so
        // the platform's echo canceller was configured for the wrong one, and the
        // ringback the caller hears played on a stream that was not yet the call's.
        // Both are decided when the audio session starts, not later.
        CallAudio.begin(
            context,
            when {
                CallAudio.headsetAttached(context) -> CallAudio.Route.BLUETOOTH
                video -> CallAudio.Route.SPEAKER
                else -> CallAudio.Route.EARPIECE
            }
        )

        // The microphone, opened now and published when there is a room to publish
        // to. Opening it costs the time the audio stack takes to come up - the
        // record session, the echo canceller, the routing - and doing that after
        // the join meant the first word or two of every call went nowhere. This is
        // what `prewarm` is for: it starts the recording before anything is
        // published, so the stack is already running when the call connects.
        openMic(created)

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
        if (video) openCamera(created)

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
                        refresh(created)
                        watchForEmpty(created)
                    }

                    is RoomEvent.ActiveSpeakersChanged ->
                        speaking = event.speakers.mapNotNull { it.identity?.value }.toSet()

                    // Dropped, and being put back together. Not an ending: the
                    // room keeps its tracks and the call keeps its timer, and
                    // tearing down here is what made a call die every time a
                    // phone passed through a tunnel.
                    is RoomEvent.Reconnecting -> reconnecting = true

                    is RoomEvent.Reconnected -> {
                        reconnecting = false
                        refresh(created)
                    }

                    // Said rather than acted on. A bad connection is the person's
                    // to do something about - move, or switch the camera off -
                    // and an app that decided for them would be dropping calls
                    // that were still usable.
                    is RoomEvent.ConnectionQualityChanged ->
                        poorConnection = event.quality == ConnectionQuality.POOR

                    // Ours or not. A hang-up only has to be tidied up; a
                    // collapse is a call that has just died, and the server and the
                    // person both have to hear about it.
                    //
                    // The handler is taken first because `clear` cancels this very
                    // collector, and read through a local so a disconnect arriving
                    // while it is being changed cannot lose it.
                    is RoomEvent.Disconnected -> {
                        val dropped = !leaving
                        val tell = onConnectionLost
                        clear()
                        if (dropped) tell?.invoke()
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            runCatching { created.connect(connection.url, connection.token) }
                .onFailure { why ->
                    android.util.Log.w("CallEngine", "Could not join the call", why)
                    // Not this call's room any more - hung up while it was joining,
                    // perhaps with another call up since - so there is nothing here
                    // to take down.
                    if (room !== created) return@launch
                    val dropped = !leaving
                    clear()
                    runCatching { created.release() }
                    // The same as a room that collapses: the call is over, and the
                    // server and the person both have to hear it. It used only to
                    // tidy up here, which left the call screen reading "Connecting"
                    // for good.
                    if (dropped) onConnectionLost?.invoke()
                    return@launch
                }
            // Hung up in the moment it took to join.
            if (room !== created) return@launch
            connected = true
            // Audio first. A call with no picture is a call; a call with no sound is
            // not, so the microphone is never left behind a camera that may fail.
            val mic = warmMic
            val micUp = mic != null && runCatching {
                created.localParticipant.publishAudioTrack(mic)
            }.getOrDefault(false)
            if (!micUp && mic != null) {
                // Let the recording go before the slow path opens its own, for the
                // same reason as the camera: two of them is one too many.
                warmMic = null
                runCatching { mic.stopPrewarm() }
                runCatching { mic.stop() }
            }
            if (micUp) {
                micOn = true
            } else {
                runCatching { created.localParticipant.setMicrophoneEnabled(true) }
                    .onSuccess { micOn = true }
            }
            if (video) {
                val warm = warmCamera
                val published = warm != null && runCatching {
                    created.localParticipant.publishVideoTrack(warm)
                }.getOrDefault(false)
                // Would not go up, so the lens is let go before anything else
                // tries to open it: a second camera track while this one still
                // holds the camera is a second track that cannot start.
                if (!published && warm != null) {
                    warmCamera = null
                    localVideo = null
                    runCatching { warm.stopCapture() }
                    runCatching { warm.stop() }
                    runCatching { warm.dispose() }
                }
                // The slow path makes a track of its own. It also covers the
                // camera being refused at the moment the call began and granted a
                // second later.
                if (published || enableCamera(created)) cameraOn = true
            }
            refresh(created)
        }
    }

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
                audioHandler = io.livekit.android.audio.NoAudioHandler()
            )
        )
    )

    /**
     * A room made while a video call is still ringing, not joined, holding the camera
     * open so that answering does not wait for the lens.
     *
     * Opening a camera takes most of a second, and it used to start only once the
     * call was answered - so the first thing an answered video call showed was a
     * blank square. Nothing is sent from here: publishing still waits for [connect],
     * which picks this room up instead of making its own.
     */
    private var staged by mutableStateOf<Room?>(null)
    private var stagedGroup = false

    /**
     * Opens the camera for a video call that is ringing here.
     *
     * Only while the app is on screen: Android lets an app in the background keep a
     * camera it has, but not open one, and a camera taken away underneath would be
     * published as a black picture. Returns whether the camera is open.
     */
    fun prepareCamera(context: Context, group: Boolean): Boolean {
        if (room != null) return false
        if (staged != null) return warmCamera != null
        TunedCameraProvider.register()
        val created = runCatching { createRoom(context, group) }.getOrNull() ?: return false
        staged = created
        stagedGroup = group
        openCamera(created)
        // Refused - no permission yet, the lens busy - so there is nothing to keep.
        if (warmCamera == null) releaseStaged()
        return warmCamera != null
    }

    /**
     * Lets go of the ringing-time camera and its room.
     *
     * For a call declined, missed or ended while it rang, and for the app leaving the
     * screen while it rings - a camera the system takes back would otherwise be the
     * one published once the call is answered.
     */
    fun releaseStaged() {
        val r = staged ?: return
        staged = null
        // Joined meanwhile: the camera is the call's now, and not this to close.
        if (room == null) {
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
        runCatching { r.release() }
    }

    fun toggleMic() {
        val r = room ?: return
        val want = !micOn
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
        // A call that ended while it was still ringing has no room, only the
        // camera opened for it.
        releaseStaged()
        // Said before the room is touched, so the `Disconnected` this causes is
        // read as a hang-up rather than as the line going dead.
        leaving = true
        runCatching { room?.disconnect() }
        runCatching { room?.release() }
        clear()
    }

    private fun clear() {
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
        // Back to whatever the phone was doing before the call took the stream.
        CallAudio.end()
        events?.cancel()
        events = null
        emptyRoom?.cancel()
        emptyRoom = null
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
     * Only after somebody has been here: see [metAnyone].
     */
    private fun watchForEmpty(r: Room) {
        if (r.remoteParticipants.isNotEmpty()) {
            metAnyone = true
            emptyRoom?.cancel()
            emptyRoom = null
            return
        }
        if (!metAnyone || emptyRoom != null) return
        emptyRoom = scope.launch {
            delay(EMPTY_ROOM_MS)
            emptyRoom = null
            // Asked again rather than trusted: the room is the truth, and between
            // the two readings somebody may have come back.
            if (room !== r || r.remoteParticipants.isNotEmpty()) return@launch
            onEveryoneLeft?.invoke()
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
    private fun openMic(r: Room) {
        if (warmMic != null) return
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
    private fun openCamera(r: Room) {
        if (warmCamera != null) return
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
            runCatching {
                val track = me.createVideoTrack(videoProcessor = cameraFilter)
                track.start()
                track.startCapture()
                frontCamera = true
                me.publishVideoTrack(track)
            }.onFailure {
                android.util.Log.w("CallEngine", "Could not publish the filtered camera", it)
            }
        }
        return runCatching { me.setCameraEnabled(true) }.getOrDefault(false)
    }

    private fun refresh(r: Room) {
        refreshTracks(r)
        keepVideoOffEarpiece()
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
     * - **One layer for a call between two.** Simulcast sends the same camera
     *   three times over at three sizes, so a server can hand each viewer the one
     *   that suits them. With one viewer there is nobody to choose for: it was
     *   three encodes on the phone and two of them wasted. A group call - three
     *   or more - keeps it, because there the viewers do differ.
     * - **720p at 30 fps, at most 1.5 Mbps.** A ceiling, not a target: WebRTC's
     *   own bandwidth estimate still brings bitrate, then size and frame rate,
     *   down on a weak connection. Was 540p / 800 kbps; raised for a sharper
     *   picture on good networks.
     * - **VP8**, not H.264. H.264 was tried for its hardware encoders and froze
     *   calls: WebRTC scales a hardware H.264 encoder down hard - the Redmi's went
     *   to 160x284 - and rebuilds it at every new size, and each rebuild is a
     *   stop while the other side waits for a fresh keyframe.
     * - **Dynacast for group calls only, adaptive stream off.** Adaptive stream
     *   has the viewing phone tell the server how big the picture is and whether
     *   it is on screen at all. On the OPPO it got that wrong: the picture
     *   arrived at 160x284 and stopped for fifteen seconds at a time - a frozen
     *   call - while the view was plainly on screen. With one viewer there are no
     *   layers to choose between anyway, so dynacast only earns its keep in a
     *   group call, where it stops layers nobody is watching.
     *
     * Decided when the room is made. A direct call that has people added later
     * keeps its single layer for the rest of the call.
     */
    private fun roomOptions(group: Boolean): io.livekit.android.RoomOptions {
        val encoding = io.livekit.android.room.track.VideoEncoding(
            /* maxBitrate = */ VIDEO_MAX_BITRATE,
            /* maxFps = */ VIDEO_FPS
        )
        return io.livekit.android.RoomOptions(
            adaptiveStream = false,
            dynacast = group,
            videoTrackCaptureDefaults = io.livekit.android.room.track.LocalVideoTrackOptions(
                captureParams = io.livekit.android.room.track.VideoCaptureParameter(
                    VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_FPS
                )
            ),
            videoTrackPublishDefaults = io.livekit.android.room.participant.VideoTrackPublishDefaults(
                videoEncoding = encoding,
                simulcast = group,
                videoCodec = io.livekit.android.room.track.VideoCodec.VP8.codecName
            )
        )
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
    private const val EMPTY_ROOM_MS = 6_000L

    /** The camera's picture: 720p (the long side is the width the camera reports). */
    private const val VIDEO_WIDTH = 1280
    private const val VIDEO_HEIGHT = 720
    private const val VIDEO_FPS = 30

    /** Ceiling on what the camera is sent at, in bits per second. */
    private const val VIDEO_MAX_BITRATE = 1_500_000

    /** How long after a screen share ends before the camera is opened again. */
    private const val CAMERA_RETURN_MS = 400L

    /** How long one camera flip is given before the next is listened to. */
    private const val FLIP_SETTLE_MS = 800L

    private const val SHARE_TAG = "ScreenShare"
}
