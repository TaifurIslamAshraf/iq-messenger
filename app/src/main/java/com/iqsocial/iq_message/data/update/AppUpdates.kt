package com.iqsocial.iq_message.data.update

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.iqsocial.iq_message.data.call.CallWindow

/**
 * A new version on Play, offered from inside the app.
 *
 * **Flexible**, Play's own prompt: somebody who says yes keeps using the app while
 * the update downloads behind it, and is then offered a restart ([ready]) to put
 * it in. Nothing is forced and nothing is blocked. Someone who says no is not asked
 * about the same version again for a day.
 *
 * Only an install that came from Play is ever offered anything: a build put on by
 * hand, or from another store, gets "no update" from Play and this stays quiet.
 * Never during a call, which is not the moment for a prompt over the screen.
 */
object AppUpdates {

    /** Downloaded and waiting for a restart to put it in. */
    var ready by mutableStateOf(false)
        private set

    private var manager: AppUpdateManager? = null

    private val listener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
            InstallStatus.DOWNLOADED -> ready = true
            InstallStatus.FAILED -> Log.w(TAG, "Update download failed: ${state.installErrorCode()}")
            else -> Unit
        }
    }

    private fun managerFor(context: Context): AppUpdateManager =
        manager ?: AppUpdateManagerFactory.create(context.applicationContext).also {
            it.registerListener(listener)
            manager = it
        }

    /**
     * Asks Play whether there is a newer version, and offers it if so. Called each
     * time the app comes to the front, which is also how a download finished while
     * the app was away comes to be offered its restart.
     */
    fun check(activity: Activity, launcher: ActivityResultLauncher<IntentSenderRequest>) {
        val updates = runCatching { managerFor(activity) }.getOrNull() ?: return
        runCatching {
            updates.appUpdateInfo
                .addOnSuccessListener { info -> consider(activity, updates, info, launcher) }
                .addOnFailureListener { Log.i(TAG, "No update check: ${it.message}") }
        }
    }

    private fun consider(
        activity: Activity,
        updates: AppUpdateManager,
        info: AppUpdateInfo,
        launcher: ActivityResultLauncher<IntentSenderRequest>
    ) {
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            ready = true
            return
        }
        if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return
        if (!info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) return
        // Already downloading: nothing to ask.
        if (info.installStatus() == InstallStatus.DOWNLOADING ||
            info.installStatus() == InstallStatus.PENDING
        ) return
        if (CallWindow.callRunning || CallWindow.callOnScreen) return
        if (activity.isFinishing || activity.isDestroyed) return

        val version = info.availableVersionCode()
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val askedFor = prefs.getInt(KEY_VERSION, 0)
        val askedAt = prefs.getLong(KEY_AT, 0L)
        if (askedFor == version && System.currentTimeMillis() - askedAt < ASK_AGAIN_MS) return
        prefs.edit()
            .putInt(KEY_VERSION, version)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()

        runCatching {
            updates.startUpdateFlowForResult(
                info,
                launcher,
                AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build()
            )
        }.onFailure { Log.w(TAG, "Could not offer the update", it) }
    }

    /** Play's prompt was answered. A yes downloads by itself; [listener] hears the end. */
    fun answered(resultCode: Int) {
        if (resultCode != Activity.RESULT_OK) Log.i(TAG, "Update not taken now ($resultCode)")
    }

    /** Restarts into the downloaded version. */
    fun restart() {
        runCatching { manager?.completeUpdate() }
            .onFailure { Log.w(TAG, "Could not install the update", it) }
    }

    private const val TAG = "AppUpdates"
    private const val PREFS = "app_updates"
    private const val KEY_VERSION = "asked_version"
    private const val KEY_AT = "asked_at"

    /** A version turned down is offered again after this long. */
    private const val ASK_AGAIN_MS = 24 * 60 * 60 * 1000L
}
