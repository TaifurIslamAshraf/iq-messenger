package com.iqsocial.iq_message.chatheads

import android.content.Context

/**
 * Whether the reader has turned chat heads on. Off until they do.
 *
 * Kept on the phone rather than the account: drawing over other apps is a
 * permission this phone granted, so a second phone signed in to the same account
 * should not start floating heads because the first one did.
 *
 * Every hook outside this package asks [isEnabled] first, so turning the switch off
 * puts the app back exactly where it was before the feature existed.
 */
object ChatHeadPrefs {

    private const val FILE = "chat_heads"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean =
        runCatching {
            context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
        }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }
    }

    private const val KEY_ASKED = "asked"

    /** Whether the "Keep chats within reach" popup has had its answer. */
    fun wasAsked(context: Context): Boolean =
        runCatching {
            context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_ASKED, false)
        }.getOrDefault(false)

    fun setAsked(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ASKED, true)
                .apply()
        }
    }

    private const val KEY_OFFERS = "tutorial_offers"
    private const val KEY_LAST_OFFER = "tutorial_last_offer"

    /** How many times the tutorial has offered itself, and when it last did. */
    fun offers(context: Context): Pair<Int, Long> =
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            prefs.getInt(KEY_OFFERS, 0) to prefs.getLong(KEY_LAST_OFFER, 0L)
        }.getOrDefault(0 to 0L)

    fun recordOffer(context: Context, at: Long) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            prefs.edit()
                .putInt(KEY_OFFERS, prefs.getInt(KEY_OFFERS, 0) + 1)
                .putLong(KEY_LAST_OFFER, at)
                .apply()
        }
    }

    /** On, and still allowed to draw: the one question a hook needs answered. */
    fun canShow(context: Context): Boolean =
        isEnabled(context) && OverlayPermission.canDraw(context)
}
