package com.iqsocial.iq_message.data.media

import com.iqsocial.iq_message.data.remote.MessengerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * A message's media, brought down to a file that can be played.
 *
 * Fetched rather than streamed, and that is forced by the route: `/media` answers a
 * **302** to a signed link, and the bearer token must not follow it. A player handed
 * the original URL would carry the header across to storage, which rejects a request
 * signed one way and authorised another - so the redirect is walked here, by hand,
 * with the token dropped at the first hop.
 *
 * One copy of that walk, shared. It was written once for voice and would have been
 * written again for video, and the part worth getting right - stopping the token at
 * the redirect, and never leaving a half-written file behind as though it were
 * whole - is the part that quietly diverges when it exists twice.
 */
object MediaFiles {

    /**
     * The file for [messageId], downloading it if this is the first ask.
     *
     * Null when it could not be had. The partial file is removed on the way out:
     * a truncated video that stays on disk is one that never plays again, because
     * every later call finds it and believes it.
     */
    suspend fun cached(
        cacheDir: File,
        token: String,
        messageId: String,
        suffix: String
    ): File? = withContext(Dispatchers.IO) {
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty() || token.isBlank()) return@withContext null

        // Sent from this phone: the file is here already.
        (UploadQueue.localFile(messageId) ?: sent(cacheDir, messageId))
            ?.let { return@withContext it }

        val target = File(cacheDir, "$suffix$safe")
        // One download per file at a time. The viewer fetching a video and Save asked
        // for the same video would otherwise both write into this one file, and the
        // second to finish would find a whole-looking file that is two halves.
        val lock = locks.getOrPut(target.absolutePath) { Mutex() }
        lock.withLock {
            if (target.exists() && target.length() > 0) return@withLock target

            runCatching { fetch(token, messageId, target) }.getOrNull()
                ?: run { target.delete(); null }
        }
    }

    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * What this phone sent, kept under the message's own id.
     *
     * The bytes that went up are the very ones the server would send back, so playing
     * your own video never has to fetch it. In the cache, because they can be fetched:
     * Android may empty it for room, and then they are.
     */
    fun sent(cacheDir: File, messageId: String): File? {
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty()) return null
        return File(File(cacheDir, SENT_DIR), safe).takeIf { it.exists() && it.length() > 0 }
    }

    /** Takes [file] over as what [messageId] was sent as. Null when it could not. */
    fun keepSent(cacheDir: File, messageId: String, file: File): File? = runCatching {
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty() || !file.exists()) return null
        val dir = File(cacheDir, SENT_DIR).apply { mkdirs() }
        val target = File(dir, safe)
        if (!file.renameTo(target)) {
            runCatching { file.copyTo(target, overwrite = true) }.onFailure { target.delete() }.getOrThrow()
            file.delete()
        }
        // Its age here is what decides who goes first, not when it was recorded.
        target.setLastModified(System.currentTimeMillis())
        trimSent(dir, target)
        target
    }.getOrNull()

    /** Keeps the folder under [SENT_BYTES], oldest first, but never [newest]. */
    private fun trimSent(dir: File, newest: File) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= SENT_BYTES) break
            if (f == newest) continue
            total -= f.length()
            f.delete()
        }
    }

    /** Signing out: these were sent by somebody who is no longer here. */
    fun clearSent(cacheDir: File) {
        runCatching { File(cacheDir, SENT_DIR).deleteRecursively() }
    }

    private const val SENT_DIR = "sent_media"
    private const val SENT_BYTES = 512L * 1024 * 1024

    /** The file for [messageId] if there is a whole one here, sent or downloaded. */
    fun existing(cacheDir: File, messageId: String, suffix: String): File? {
        sent(cacheDir, messageId)?.let { return it }
        val safe = messageId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safe.isEmpty()) return null
        val file = File(cacheDir, "$suffix$safe")
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    /** Where a player can read [messageId]'s media from, and what to send with it. */
    data class Stream(val url: String, val headers: Map<String, String>)

    /**
     * Somewhere to stream [messageId] from without downloading it first.
     *
     * The same first hop as [cached], stopped before the body: a redirect gives the
     * signed link, which is played with no token at all. If the route answers with
     * the file itself instead, that URL is played with the token - there is no
     * redirect for it to leak across.
     *
     * The signed link expires. A player that fails part way should ask again.
     */
    suspend fun stream(token: String, messageId: String): Stream? = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext null
        val url = "${MessengerConfig.BASE_URL}/v1/messages/$messageId/media"
        runCatching {
            val first = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_MS
                readTimeout = READ_MS
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                when (first.responseCode) {
                    in 300..399 -> first.getHeaderField("Location")
                        ?.takeIf { it.isNotBlank() }
                        // A relative Location is read against the route it came from.
                        ?.let { Stream(URL(URL(url), it).toString(), emptyMap()) }

                    in 200..299 -> Stream(url, mapOf("Authorization" to "Bearer $token"))
                    else -> null
                }
            } finally {
                first.disconnect()
            }
        }.getOrNull()
    }

    private fun fetch(token: String, messageId: String, target: File): File? {
        val first = (URL("${MessengerConfig.BASE_URL}/v1/messages/$messageId/media")
            .openConnection() as HttpURLConnection).apply {
            // The token stops here. Everything after this hop is already signed.
            instanceFollowRedirects = false
            connectTimeout = CONNECT_MS
            readTimeout = READ_MS
            setRequestProperty("Authorization", "Bearer $token")
        }
        val location = try {
            when (first.responseCode) {
                in 300..399 -> first.getHeaderField("Location")
                in 200..299 -> {
                    first.inputStream.use { input ->
                        target.outputStream().use { out -> input.copyTo(out) }
                    }
                    return target
                }

                else -> null
            }
        } finally {
            first.disconnect()
        }
        if (location.isNullOrBlank()) return null

        val second = (URL(location).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_MS
            readTimeout = READ_MS
        }
        return try {
            if (second.responseCode in 200..299) {
                second.inputStream.use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                target
            } else {
                null
            }
        } finally {
            second.disconnect()
        }
    }

    private const val CONNECT_MS = 20_000
    private const val READ_MS = 60_000
}
