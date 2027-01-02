package com.iqsocial.iq_message.data.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.iqsocial.iq_message.data.remote.CallType

/**
 * Stands in front of a call until this phone may use its microphone and camera.
 *
 * A call used to be placed first and the permission asked for over it. On a fresh
 * install that meant the camera was opened before anybody had allowed it, refused, and
 * the first call went by without a picture. Asked for here instead, the call starts with
 * everything it needs.
 *
 * Held here rather than in a screen because a call is also placed from windows that
 * cannot ask: a bubble, a chat head's panel. They leave the request here and bring the
 * app forward, and the app asks - see `CallGateHost`.
 */
object CallGate {

    /** A call waiting for the answer to a permission dialog. */
    sealed interface Want {
        val type: CallType
        val at: Long

        data class Place(
            val peerId: String,
            override val type: CallType,
            override val at: Long
        ) : Want

        data class Answer(
            val callId: String,
            override val type: CallType,
            override val at: Long
        ) : Want
    }

    var want by mutableStateOf<Want?>(null)
        private set

    /**
     * The incoming call whose permissions were asked about here, just before it was
     * answered. What was refused is not asked for again a second later.
     */
    var askedFor: String? = null
        private set

    /** Places a call, once it may use what it needs. */
    fun start(context: Context, peerId: String, type: CallType) {
        // The dialog is up already. A second request would be thrown away by Android,
        // and take the first one's answer with it.
        if (CallWindow.askingPermission) return
        // Already in a call, or placing one: [CallCenter] turns it away, as always.
        val taken = CallCenter.call?.isLive == true || CallCenter.busy
        if (taken || missing(context, type).isEmpty()) {
            want = null
            CallCenter.start(context, peerId, type)
            return
        }
        want = Want.Place(peerId, type, SystemClock.elapsedRealtime())
    }

    /**
     * Answers the call ringing on screen, once it may use what it needs.
     *
     * Not on a locked phone: the dialog would wait behind the lock while the call rang
     * out. Answered there it starts without, and `CallPermissions` asks as soon as the
     * phone is unlocked.
     */
    fun accept(context: Context) {
        if (CallWindow.askingPermission) return
        val ringing = CallCenter.call
        if (ringing == null || locked(context) || missing(context, ringing.type).isEmpty()) {
            want = null
            CallCenter.accept(context)
            return
        }
        want = Want.Answer(ringing.id, ringing.type, SystemClock.elapsedRealtime())
    }

    /** Whether [asked] has waited so long that a dialog now would come out of nowhere. */
    fun stale(asked: Want): Boolean = SystemClock.elapsedRealtime() - asked.at > STALE_MS

    fun drop() {
        want = null
    }

    /**
     * The dialog was answered: goes ahead with the call, or says why not.
     *
     * Asked of the system rather than read from the dialog's own reply, which is empty
     * when it was cancelled.
     *
     * @return what is still missing that the person should be told about; empty when
     *   there is nothing to say.
     */
    fun answered(context: Context): Set<String> {
        val asked = want ?: return emptySet()
        want = null
        val missing = missing(context, asked.type)
        when (asked) {
            is Want.Place ->
                if (missing.isEmpty()) CallCenter.start(context, asked.peerId, asked.type)

            is Want.Answer -> {
                // Hung up, or answered elsewhere, while the dialog was up.
                if (CallCenter.call?.id != asked.callId || !CallCenter.ringingHere) {
                    return emptySet()
                }
                // Without the microphone there is no answering. Without the camera
                // there is: somebody is waiting on the other end, and a person who
                // never allows it must still be able to pick up.
                if (Manifest.permission.RECORD_AUDIO !in missing) {
                    askedFor = asked.callId
                    CallCenter.accept(context)
                }
            }
        }
        return missing
    }

    /** What a call of this kind cannot do without. */
    fun needed(type: CallType): Set<String> =
        if (type == CallType.VIDEO) {
            setOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        } else {
            setOf(Manifest.permission.RECORD_AUDIO)
        }

    fun missing(context: Context, type: CallType): Set<String> =
        needed(type).filterTo(linkedSetOf()) {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun locked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /**
     * What to say when a permission was refused.
     *
     * @param blocked Android will not show the dialog again, so only Settings can help.
     */
    fun refusal(missing: Set<String>, blocked: Boolean): String {
        val mic = Manifest.permission.RECORD_AUDIO in missing
        val camera = Manifest.permission.CAMERA in missing
        val what = when {
            mic && camera -> "microphone and camera"
            camera -> "camera"
            else -> "microphone"
        }
        val calls = if (camera) "video calls" else "calls"
        return if (blocked) "Turn on the $what for IQ Message in Settings to use $calls"
        else "Allow the $what to use $calls"
    }

    /** Long enough for the app to come forward from a bubble, short enough to be meant. */
    private const val STALE_MS = 30_000L
}
