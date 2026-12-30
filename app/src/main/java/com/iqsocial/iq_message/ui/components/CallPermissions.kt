package com.iqsocial.iq_message.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import com.iqsocial.iq_message.data.call.CallCenter
import com.iqsocial.iq_message.data.call.CallEngine
import com.iqsocial.iq_message.data.call.CallGate
import com.iqsocial.iq_message.data.call.CallWindow
import com.iqsocial.iq_message.data.remote.CallType
import kotlinx.coroutines.delay

/**
 * Asks for what a call needs before it is placed or answered - see [CallGate].
 *
 * Not at launch: the microphone is asked for when a call is wanted, and the camera only
 * when that call has a picture. Someone who never makes a video call is never asked
 * about their camera. The call goes ahead by itself the moment both are allowed.
 */
@Composable
fun CallGateHost() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val want = CallGate.want

    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        CallWindow.askingPermission = false
        val refused = CallGate.answered(context)
        if (refused.isNotEmpty()) sayRefused(context, refused)
    }

    LaunchedEffect(want) {
        if (want == null) return@LaunchedEffect
        // Only from in front: a call placed from a bubble gets here while the app is
        // still coming forward.
        lifecycle.withResumed {
            if (CallGate.stale(want)) {
                CallGate.drop()
                return@withResumed
            }
            ask.launchForCall(CallGate.missing(context, want.type))
        }
    }
}

/**
 * Asks during a call for whatever it is still without.
 *
 * [CallGateHost] has normally seen to it first. What reaches here is a call answered
 * from its notification or on a locked phone, which is answered at once rather than kept
 * waiting on a dialog: it connects silent, and [CallEngine.permissionGranted] turns the
 * microphone and camera on when they are allowed. Bluetooth is only asked for here,
 * since a call does not need it - only a headset does.
 */
@Composable
fun CallPermissions() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val call = CallCenter.call
    val video = call?.type == CallType.VIDEO
    val ringing = CallCenter.ringingHere

    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        CallWindow.askingPermission = false
        val camera = granted[Manifest.permission.CAMERA] == true
        if (granted[Manifest.permission.RECORD_AUDIO] == true || camera) {
            CallEngine.permissionGranted(context, camera = camera)
        }
        // The other side cannot hear them, which nothing else on screen explains.
        if (granted[Manifest.permission.RECORD_AUDIO] == false) {
            sayRefused(context, setOf(Manifest.permission.RECORD_AUDIO))
        }
    }

    val wanted = remember(video) { needed(video) }

    LaunchedEffect(call?.id, video, ringing) {
        // Not over a call still ringing: Answer asks, if it has to.
        if (call == null || ringing) return@LaunchedEffect
        // Behind a lock screen there is nobody to read it.
        while (CallGate.locked(context)) delay(LOCK_LOOK_MS)
        lifecycle.withResumed {
            val asked = if (CallGate.askedFor == call.id) CallGate.needed(call.type) else emptySet()
            ask.launchForCall(
                wanted.filter {
                    it !in asked && ContextCompat.checkSelfPermission(context, it) !=
                        PackageManager.PERMISSION_GRANTED
                }
            )
        }
    }

    // The microphone button, pressed without the permission.
    val presses = CallEngine.micAsked
    val before = remember { presses }
    LaunchedEffect(presses) {
        if (presses == before) return@LaunchedEffect
        lifecycle.withResumed { ask.launchForCall(listOf(Manifest.permission.RECORD_AUDIO)) }
    }
}

/** Opens the dialog, saying so first: see [CallWindow.askingPermission]. */
private fun ActivityResultLauncher<Array<String>>.launchForCall(permissions: Collection<String>) {
    // One at a time. Android answers a second request by cancelling it.
    if (permissions.isEmpty() || CallWindow.askingPermission) return
    CallWindow.askingPermission = true
    runCatching { launch(permissions.toTypedArray()) }
        .onFailure { CallWindow.askingPermission = false }
}

private fun sayRefused(context: Context, missing: Set<String>) {
    var at: Context? = context
    while (at is ContextWrapper && at !is Activity) at = at.baseContext
    val activity = at as? Activity
    // After a refusal, Android offers to explain only while it would still ask again.
    val blocked = activity != null && missing.any {
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
    }
    Toast.makeText(
        context.applicationContext,
        CallGate.refusal(missing, blocked),
        Toast.LENGTH_LONG
    ).show()
}

/** How often a call answered on a locked phone looks whether it has been unlocked. */
private const val LOCK_LOOK_MS = 500L

/**
 * The camera button, with the permission asked for at the tap.
 *
 * The camera was only ever asked for when the call began as a video call, and that was
 * the whole of it - so a voice call that grew a picture never asked. The camera was
 * then turned on by `setCameraEnabled`, inside a `runCatching` that swallowed the
 * SecurityException: the button did nothing, said nothing, and stayed looking off,
 * on both ends. The one who pressed it had no picture, and the one who already had
 * their camera on could not be joined.
 *
 * Asked here instead, at the moment the camera is actually wanted. That also keeps
 * the promise this file opens with - nothing is asked for before it is needed -
 * which widening the call-start request would have broken for every voice call.
 *
 * Turning the camera back off needs no permission: it is already granted, or the
 * camera would not be on.
 */
@Composable
fun rememberCameraToggle(): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        CallWindow.askingPermission = false
        // Only on the way on. A refusal leaves the call as it was, which is a voice
        // call - and that is a better answer than an error.
        if (granted && !CallEngine.cameraOn) CallEngine.toggleCamera()
    }
    // Both of what it closes over outlive recomposition - the launcher is
    // remembered and the context is the activity's - so the lambda can be too.
    return remember(ask) {
        {
            val held = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            if (held) {
                CallEngine.toggleCamera()
            } else {
                CallWindow.askingPermission = true
                runCatching { ask.launch(Manifest.permission.CAMERA) }
                    .onFailure { CallWindow.askingPermission = false }
            }
        }
    }
}

/**
 * What a call of this kind needs.
 *
 * Bluetooth is in the list from Android 12, because without it a headset is not even
 * visible to the audio router - the call would quietly use the phone's own microphone
 * while somebody is wearing one.
 */
private fun needed(video: Boolean): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (video) add(Manifest.permission.CAMERA)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
}

/** Whether a microphone is to hand at all, for deciding what to say rather than to block. */
fun micGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Shares the screen, or stops sharing it.
 *
 * A screen share is a picture, so it belongs to a video call: on a voice call the
 * call is switched to video first - the camera turned on, asking for it if it has
 * never been granted - and only then is the system asked for the screen. A camera
 * that is refused does not stop the share; the screen is a picture by itself, and
 * the call is drawn as a video call either way.
 */
@Composable
fun rememberScreenShareToggle(): () -> Unit {
    val context = LocalContext.current
    val capture = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            CallEngine.startScreenShare(data)
        }
    }
    val askScreen: () -> Unit = {
        val projection = context.getSystemService(
            Context.MEDIA_PROJECTION_SERVICE
        ) as? android.media.projection.MediaProjectionManager
        if (projection != null) {
            runCatching { capture.launch(projection.createScreenCaptureIntent()) }
        }
    }
    val askCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Asked for now so the camera can come on when the share ends; refused,
        // the share goes ahead all the same.
        askScreen()
    }
    return remember(capture, askCamera) {
        {
            // Straight to the screen, on either kind of call. A voice call is drawn
            // as a video call while the share lasts and goes back to being a voice
            // call after it, so it never needs the camera - see afterShare.
            if (CallEngine.screenSharing) CallEngine.stopScreenShare() else askScreen()
        }
    }
}
