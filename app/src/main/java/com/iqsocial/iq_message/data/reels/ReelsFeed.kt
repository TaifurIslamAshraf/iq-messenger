package com.iqsocial.iq_message.data.reels

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.Reel
import com.iqsocial.iq_message.data.remote.ReelsApi

/**
 * The reels feed as this process knows it: one list, shared by the strip on the
 * chat list and the full-screen viewer.
 *
 * Shared because the viewer is opened *at* a reel in the strip and swiped onward
 * from there. Two lists would mean two orders, and the reel under the finger in
 * the viewer would not be the one tapped in the strip.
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
                    reels = r.data.items.distinctBy { it.id }
                    cursor = r.data.nextCursor
                    ended = cursor == null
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

    /** Signing out: somebody else's feed is not this account's to keep. */
    fun clear() {
        reels = emptyList()
        cursor = null
        ended = false
        loaded = false
        fetchedAt = 0L
    }

    private fun describe(what: String, failure: ApiResult.Failure): String = when {
        failure.notImplemented -> "Reels $what: the server has no such route (404) - " + failure.message
        failure.offline -> "Reels $what: no connection - " + failure.message
        else -> "Reels $what failed: " + failure.message
    }

    private const val TAG = "ReelsFeed"

    /** How many pages in a row with nothing new are gone through before giving up. */
    private const val EMPTY_PAGES_SKIPPED = 4

    /** How long a loaded feed is good for before the strip asks again. */
    private const val FRESH_MS = 5 * 60 * 1000L
}
