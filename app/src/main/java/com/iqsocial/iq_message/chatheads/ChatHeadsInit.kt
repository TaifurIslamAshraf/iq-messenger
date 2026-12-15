package com.iqsocial.iq_message.chatheads

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

/**
 * Runs once as the process starts, before any activity, to install
 * [AppVisibility].
 *
 * A provider because the app has no Application class of its own, and adding one
 * would touch the app's start-up for every reader. This is the same trick the
 * Firebase and WorkManager libraries use, and it does nothing else: no queries are
 * answered and it is not exported.
 */
class ChatHeadsInit : ContentProvider() {

    override fun onCreate(): Boolean {
        runCatching {
            (context?.applicationContext as? Application)?.let(AppVisibility::install)
        }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
