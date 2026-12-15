package com.iqsocial.iq_message.chatheads

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app itself is on screen, and whether the floating chat window is.
 *
 * The bubble hides in both cases: over the app it would point at the screen it is
 * drawn on, and over the floating window the window's own bar already shows every
 * head. A new message while the app is in front does not become a head at all.
 *
 * Counted from activity callbacks rather than asked of the system, so it is right
 * from the first activity on - [ChatHeadsInit] installs this as the process
 * starts, before any activity exists.
 */
object AppVisibility {

    private val _mainInFront = MutableStateFlow(false)

    /** Any of the app's own screens (everything but the floating window) is started. */
    val mainInFront: StateFlow<Boolean> = _mainInFront.asStateFlow()

    private val _floatingInFront = MutableStateFlow(false)

    /** The floating chat window is started. */
    val floatingInFront: StateFlow<Boolean> = _floatingInFront.asStateFlow()

    private var started = 0
    private var floatingStarted = 0
    private var installed = false

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is FloatingChatActivity) {
                    floatingStarted++
                } else {
                    started++
                }
                publish()
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is FloatingChatActivity) {
                    floatingStarted = (floatingStarted - 1).coerceAtLeast(0)
                } else {
                    started = (started - 1).coerceAtLeast(0)
                }
                publish()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun publish() {
        _mainInFront.value = started > 0
        _floatingInFront.value = floatingStarted > 0
    }
}
