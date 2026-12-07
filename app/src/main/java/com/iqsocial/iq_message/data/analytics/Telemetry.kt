package com.iqsocial.iq_message.data.analytics

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Firebase Analytics and Crashlytics, behind one door.
 *
 * Both SDKs start by themselves - Firebase's content provider wires them up before
 * any code here runs, and Crashlytics catches crashes from the first line. This
 * object adds what they cannot know on their own: which screen is showing (the app
 * is one activity, so Analytics would see a single screen all day), who is signed
 * in, and whether a report came from a debug build.
 *
 * **Nothing personal goes out.** The account is named by its uid only - never a
 * phone number or a name - and screens by their kind, never by the conversation or
 * person on them. A screen name carrying a conversation id would put every chat
 * this account opens into somebody's analytics table.
 *
 * Every call is guarded: a reporting library that throws must never be the thing
 * that takes the app down.
 */
object Telemetry {

    private const val TAG = "Telemetry"

    private var analytics: FirebaseAnalytics? = null

    /** The last screen logged, so a recomposition does not log the same one twice. */
    private var lastScreen: String? = null

    /** Called once at start-up, with whoever is already signed in. */
    fun init(context: Context, uid: String?) {
        guard {
            val app = context.applicationContext
            analytics = FirebaseAnalytics.getInstance(app)
            val debug = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            // Filterable in the Crashlytics console, so a crash met while testing a
            // debug build is not read as one that users are hitting.
            FirebaseCrashlytics.getInstance().setCustomKey("build_type", if (debug) "debug" else "release")
        }
        setUser(uid)
    }

    /** The account a crash or an event belongs to; null or blank when signed out. */
    fun setUser(uid: String?) {
        val id = uid?.takeIf { it.isNotBlank() }
        guard {
            FirebaseCrashlytics.getInstance().setUserId(id.orEmpty())
            analytics?.setUserId(id)
        }
    }

    /** Signed in with an existing account. */
    fun loggedIn(uid: String?) {
        setUser(uid)
        event(FirebaseAnalytics.Event.LOGIN)
    }

    /** A new account, just made. */
    fun signedUp(uid: String?) {
        setUser(uid)
        event(FirebaseAnalytics.Event.SIGN_UP)
    }

    /** Signed out: what follows belongs to nobody until the next sign-in. */
    fun loggedOut() {
        event("logout")
        setUser(null)
    }

    /**
     * The screen now showing, by its kind: "chat", "profile", "video_call".
     *
     * Also left in Crashlytics as a breadcrumb, so a crash report says which screen
     * it happened on without anybody having to guess from the stack.
     */
    fun screen(name: String) {
        if (name == lastScreen) return
        lastScreen = name
        guard {
            analytics?.logEvent(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, name)
                putString(FirebaseAnalytics.Param.SCREEN_CLASS, "MainActivity")
            })
            FirebaseCrashlytics.getInstance().log("screen: $name")
        }
    }

    /** Any other event. Names: lower_snake_case, at most 40 characters. */
    fun event(name: String, params: Bundle? = null) {
        guard { analytics?.logEvent(name, params) }
    }

    /**
     * An error that was caught and handled, but is still worth knowing about.
     *
     * For the places that recover - a fallback, a retry - where the user sees
     * nothing wrong and so nobody would otherwise hear of it.
     */
    fun caught(error: Throwable) {
        guard { FirebaseCrashlytics.getInstance().recordException(error) }
    }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "Firebase reporting failed; carrying on without it", t)
        }
    }
}
