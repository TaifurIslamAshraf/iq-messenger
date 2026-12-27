package com.iqsocial.iq_message.data.reels

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.Reel
import com.iqsocial.iq_message.data.remote.ReelPage
import com.iqsocial.iq_message.data.remote.ReelsApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * The reels feed as this process knows it: one list, shared by the strip on the
 * chat list and the full-screen viewer.
 *
 * Shared because the viewer is opened *at* a reel in the strip and swiped onward
 * from there. Two lists would mean two orders, and the reel under the finger in
 * the viewer would not be the one tapped in the strip.
 *
 * **Kept on disk between launches.** The first page the server last gave is written
 * to a file, and read back when the app opens - so the strip has its reels at once,
 * and opening the app asks the server for nothing reels-wise. The new shuffle is
 * asked for later: once the app has settled (see `ReelsStrip`), or the moment the
 * viewer is opened.
 */
object ReelsFeed {

    var reels by mutableStateOf<List<Reel>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    /** The first page has been asked for and answered, either way. */
    var loaded by mutableStateOf(false)
        private set

    private var cursor: String? = null

    /** The server has said there are no more: its last page came with no cursor. */
    var ended by mutableStateOf(false)
        private set
    private var fetchedAt = 0L

    /**
     * What is showing came from the disk, not from the server this launch. Its old
     * cursor is not kept - a shuffle from another day is not one to page through -
     * so the next reels after these come from a fresh first page.
     */
    private var fromCache = false

    /** How many full-screen viewers are open: while one is, nothing is swapped. */
    private var viewing = 0

    private var file: File? = null

    /**
     * The reels kept from last time, if nothing newer is here yet. Cheap: one small
     * file, read off the main thread. Nothing is asked of the server.
     */
    suspend fun restore(context: Context) {
        val at = fileOf(context)
        if (reels.isNotEmpty() || loading) return
        val page = withContext(Dispatchers.IO) {
            runCatching {
                if (!at.exists()) null else ReelsApi.pageOf(JSONObject(at.readText()))
            }.getOrNull()
        } ?: return
        val kept = page.items.distinctBy { it.id }
        if (kept.isEmpty() || reels.isNotEmpty()) return
        reels = kept
        cursor = null
        ended = false
        fromCache = true
        loaded = true
        // Not fresh: the first refresh after this goes to the server.
        fetchedAt = 0L
    }

    /** The full-screen viewer opened or closed: see [viewing]. */
    fun viewerOpened() { viewing++ }
    fun viewerClosed() { viewing = (viewing - 1).coerceAtLeast(0) }

    /**
     * The first page, again - which is a new shuffle of the feed.
     *
     * Skipped when the list is recent: coming back to the chat list from a chat
     * would otherwise reload the feed every time, and swap it under somebody who
     * was about to tap the reel they had been looking at.
     */
    suspend fun refresh(token: String?, force: Boolean = false) {
        if (token.isNullOrBlank() || loading) return
        if (!force && loaded && System.currentTimeMillis() - fetchedAt < FRESH_MS) return
        loading = true
        try {
            when (val r = ReelsApi.feed(token)) {
                is ApiResult.Success -> {
                    take(r.data)
                    fetchedAt = System.currentTimeMillis()
                }
                // Quiet on screen. The strip is an extra on the chat list, not its
                // point: a feed that will not load is a strip that is not there, not
                // an error over somebody's conversations. But said in the log, or a
                // missing strip is indistinguishable from an empty feed - which is
                // exactly the question somebody looking at a phone will be asking.
                is ApiResult.Failure -> Log.w(TAG, describe("feed", r))
            }
        } finally {
            loading = false
            loaded = true
        }
    }

    /**
     * The next page, appended.
     *
     * De-duplicated by id, as the API asks: a few reels share one, and the strip
     * is keyed by it.
     */
    suspend fun loadMore(token: String?) {
        if (token.isNullOrBlank() || loading || ended) return
        // The kept reels have no cursor of their own. In the viewer, what follows
        // them is a fresh first page, put after them. In the strip, nothing yet:
        // its five kept cards all but reach its end, and asking here would be the
        // very request at opening that keeping them is meant to save - the strip's
        // own refresh comes once the app has settled.
        if (fromCache) {
            if (viewing > 0) refresh(token, force = true)
            return
        }
        val next = cursor ?: return
        loading = true
        try {
            var page: String? = next
            // On through a page that brings nothing new - every reel on it already
            // here, or none with a video to play. Stopping there left the feed the
            // same length, and the viewer, waiting for it to grow, waited for good.
            repeat(EMPTY_PAGES_SKIPPED) {
                val at = page ?: return@repeat
                when (val r = ReelsApi.feed(token, at)) {
                    is ApiResult.Success -> {
                        val seen = reels.mapTo(HashSet()) { it.id }
                        val fresh = r.data.items.filter { seen.add(it.id) }
                        cursor = r.data.nextCursor
                        ended = cursor == null
                        Log.i(
                            TAG,
                            "next page: ${r.data.items.size} reels, ${fresh.size} new, " +
                                "${reels.size + fresh.size} in all" +
                                if (ended) ", and that is the end of the feed" else ""
                        )
                        if (fresh.isNotEmpty()) {
                            reels = reels + fresh
                            return
                        }
                        page = cursor
                    }
                    is ApiResult.Failure -> {
                        Log.w(TAG, describe("next page", r))
                        return
                    }
                }
            }
        } finally {
            loading = false
        }
    }

    /**
     * A first page from the server, into the feed.
     *
     * In place of what is there - except while the viewer is open: then after it,
     * so the reel on screen and every index the viewer holds stay where they are.
     */
    private suspend fun take(page: ReelPage) {
        val fresh = page.items.distinctBy { it.id }
        if (viewing > 0 && reels.isNotEmpty()) {
            val seen = reels.mapTo(HashSet()) { it.id }
            reels = reels + fresh.filter { seen.add(it.id) }
        } else {
            reels = fresh
        }
        cursor = page.nextCursor
        ended = cursor == null
        fromCache = false
        keep(page)
    }

    /** The newest first page, for the next launch to open with. */
    private suspend fun keep(page: ReelPage) {
        val at = file ?: return
        if (page.raw.isBlank() || page.items.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val part = File(at.parentFile, at.name + ".part")
                part.writeText(page.raw)
                if (!part.renameTo(at)) {
                    at.delete()
                    part.renameTo(at)
                }
            }.onFailure { Log.w(TAG, "Could not keep the reels", it) }
        }
    }

    private fun fileOf(context: Context): File =
        file ?: File(context.applicationContext.cacheDir, FILE_NAME).also { file = it }

    /** Signing out: somebody else's feed is not this account's to keep. */
    fun clear(context: Context? = null) {
        reels = emptyList()
        cursor = null
        ended = false
        loaded = false
        fetchedAt = 0L
        fromCache = false
        val at = context?.let(::fileOf) ?: file
        at?.let { runCatching { it.delete() } }
    }

    private fun describe(what: String, failure: ApiResult.Failure): String = when {
        failure.notImplemented -> "Reels $what: the server has no such route (404) - " + failure.message
        failure.offline -> "Reels $what: no connection - " + failure.message
        else -> "Reels $what failed: " + failure.message
    }

    private const val TAG = "ReelsFeed"

    private const val FILE_NAME = "reels_feed.json"

    /** How many pages in a row with nothing new are gone through before giving up. */
    private const val EMPTY_PAGES_SKIPPED = 4

    /** How long a loaded feed is good for before the strip asks again. */
    private const val FRESH_MS = 5 * 60 * 1000L
}
