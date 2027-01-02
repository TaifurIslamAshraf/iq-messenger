package com.iqsocial.iq_message.data.media

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.chat.Outbox
import com.iqsocial.iq_message.data.chat.OutboxWork
import com.iqsocial.iq_message.data.local.ChatStore
import com.iqsocial.iq_message.data.local.OutboxKind
import com.iqsocial.iq_message.data.local.UploadRow
import com.iqsocial.iq_message.data.local.UploadStage
import com.iqsocial.iq_message.data.remote.ApiResult
import com.iqsocial.iq_message.data.remote.MediaApi
import com.iqsocial.iq_message.data.media.VoiceWaveforms
import com.iqsocial.iq_message.data.net.Reachability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Files on their way to the server.
 *
 * **This is why it is an object and not part of the chat screen.** An upload that
 * lives in a composable's scope dies when you leave the conversation, which turns
 * backing out of a thread into a way to lose a photo you already watched start. The
 * scope here belongs to the process, so walking away is just walking away.
 *
 * The queue is also what makes the photo appear at once. The bubble is drawn from
 * the entry below, off the file on the device, before a single byte has been sent -
 * the thing you are waiting for should be the thing you are looking at.
 *
 * That is a change of position, taken deliberately: the thread used to show nothing
 * until the server had the bytes, on the grounds that a bubble before that claims
 * something untrue. What makes it honest now is the progress drawn over it - the
 * bubble says "this is going", not "this is sent", and [Outgoing.failed] says when
 * it did not.
 */
object UploadQueue {

    @Immutable
    data class Outgoing(
        val clientId: String,
        val conversationId: String,
        val uri: Uri,
        val kind: String,
        /** Shape of the picture, so the bubble is the right size from the start. */
        val aspect: Float,
        val sentBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val failed: Boolean = false,
        /**
         * Held up by there being no network, as opposed to refused.
         *
         * Worth its own state rather than being shown as a failure. An upload that
         * never left the phone has not gone wrong, and offering a retry button for
         * it would ask somebody to press a thing that cannot work yet - it will be
         * picked up on its own when there is a connection again.
         */
        val waiting: Boolean = false,
        val error: String = "",
        /**
         * Whether this photo goes up as it was taken.
         *
         * Carried on the item rather than read when the upload runs: the choice was
         * made when it was picked, and a toggle flipped while something is still in
         * the queue must not change what that one sends.
         */
        val hd: Boolean = true,
        /** Voice only: what the bubble needs to draw itself before it has been sent. */
        val durationMs: Long = 0L,
        val waveform: List<Int> = emptyList(),
        /**
         * When it was picked.
         *
         * Fixed at that moment rather than read when the bubble is built: the bubble
         * is built from derived state, and a clock read in there would make the
         * result different every time it was evaluated.
         */
        val startedAt: Long = System.currentTimeMillis(),
        /**
         * A video being brought down to the standard size, before any of it is sent.
         *
         * That can take a minute for a long video. Without its own state the ring
         * would sit at nothing for all of it, which looks like an upload that has
         * stuck.
         */
        val compressing: Boolean = false,
        /** How far the compression is, 0..1. */
        val compressed: Float = 0f,
        /**
         * The preview kept on this phone, for one picked up again after a restart.
         *
         * Not set on one that was just picked: its bubble is already drawing [uri], and
         * changing what it draws from half way would make it blink.
         */
        val thumb: Uri? = null,
        /** The bytes on this phone as they are now, to be played while they go up. */
        val file: File? = null,
        /** What sending a video whole would take, when it could not be made smaller. */
        val fullSize: Long = 0L,
        /** The part of the video that is being sent, when it is not all of it. */
        val trim: VideoTrim? = null,
        /** Whether a video is being sent without its sound. */
        val muted: Boolean = false,
        /** Whether [file] is what is sent already, rather than the video it is made from. */
        val cut: Boolean = false,
        /** How far into [uri] the bubble's picture is: where the cut starts. */
        val pictureAt: Long = 0L
    ) {
        /** What the bubble draws. */
        val picture: Uri get() = thumb ?: DeviceGallery.at(uri, pictureAt)

        /** Still the video as it was, with parts or a sound in it that are not to be sent. */
        internal val uncut: Boolean get() = isAltered(trim, muted) && !cut

        /** 0..1: the compression while it runs, then the upload, which starts again at 0. */
        val progress: Float
            get() = when {
                compressing -> compressed.coerceIn(0f, 1f)
                totalBytes <= 0L -> 0f
                else -> (sentBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            }
    }

    /** Survives any one screen, so uploads are not tied to what is on top. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val outgoing = mutableStateListOf<Outgoing>()

    /**
     * Held for every change to [outgoing], and the reason is a crash rather than
     * tidiness.
     *
     * The list is written from two directions at once: the composition adds an entry
     * when something is picked, and an upload coroutine on a background thread
     * rewrites it several times a second as the bytes go up. Each of those writes
     * was a pair - find the row, then replace it:
     *
     *     val at = outgoing.indexOfFirst { it.clientId == clientId }
     *     if (at >= 0) outgoing[at] = block(outgoing[at])
     *
     * and a pair is not one action. Anything that *removes* a row in between - a
     * send finishing, a failed one dismissed, another upload completing - moves
     * every index after it. The write then lands on the wrong row, or, when the row
     * was the last one, on no row at all:
     *
     *     IndexOutOfBoundsException: index 2, size 2
     *
     * thrown inside a coroutine with nobody to catch it, which is the whole app.
     * Rare, and rarest on a fast phone: the slower the upload the more progress
     * writes there are to collide with, which is exactly the shape of "sometimes,
     * on some phones, when sending a photo".
     *
     * A `SnapshotStateList` is safe to write from two threads; what it cannot do is
     * make two of those writes into one. That is what this does.
     */
    private val lock = Any()

    /** Finds the row and replaces it, with nothing able to move it in between. */
    private fun change(clientId: String, block: (Outgoing) -> Outgoing) {
        synchronized(lock) {
            val at = outgoing.indexOfFirst { it.clientId == clientId }
            if (at >= 0) outgoing[at] = block(outgoing[at])
        }
    }

    /**
     * Uploads that are going right now, as opposed to merely on the list.
     *
     * The list holds the ones waiting for a connection and the refused ones too,
     * so it cannot answer "is this one already being sent". Asking it that was the
     * bug: [walk] skipped everything on the list, which made a voice note or
     * a file sent with no signal wait for ever - the network came back, resume was
     * called, and it walked straight past the one upload it was called for.
     */
    private val running = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Once each: two resumes at the same moment both find the same row to show. */
    private fun addOutgoing(item: Outgoing) {
        synchronized(lock) {
            if (outgoing.none { it.clientId == item.clientId }) outgoing += item
        }
    }

    private fun dropOutgoing(clientId: String) {
        synchronized(lock) { outgoing.removeAll { it.clientId == clientId } }
    }

    // There was a flow of accepted messages here, for whichever screen was
    // listening. Nothing needs it now: the message goes to the store, and the store
    // is what every thread reads - so a screen hears about it the same way it hears
    // about a message somebody else sent, and a screen that is closed misses
    // nothing.

    fun forConversation(conversationId: String): List<Outgoing> =
        outgoing.filter { it.conversationId == conversationId }

    private fun listed(clientId: String): Outgoing? =
        synchronized(lock) { outgoing.firstOrNull { it.clientId == clientId } }

    /** Where the file of an upload that has landed went, for a player still open on it. */
    private val landed = java.util.concurrent.ConcurrentHashMap<String, File>()

    /**
     * The bytes of an upload, going or just gone, by its client id.
     *
     * None while a video is still to be cut or muted: whoever asks takes the file for the
     * message, and until then it is more than that.
     */
    fun localFile(clientId: String): File? {
        val item = listed(clientId)
        if (item?.uncut == true) return null
        return (item?.file ?: landed[clientId])?.takeIf { it.exists() }
    }

    /** Something to play, which part of it, and whether to be silent about it. */
    class Playable(val uri: Uri, val trim: VideoTrim?, val muted: Boolean = false)

    /** The same for a player, which can also read the picked file while it is copied. */
    fun playable(clientId: String): Playable? {
        // Read once: the file and whether it has been cut change together.
        val item = listed(clientId)
        val file = (item?.file ?: landed[clientId])?.takeIf { it.exists() }
        return when {
            file != null -> Playable(
                Uri.fromFile(file), item?.trim.takeIf { item?.uncut == true }, item?.muted == true
            )
            item != null -> Playable(item.uri, item.trim, item.muted)
            else -> null
        }
    }

    /** What is going up right now, for the notification. */
    data class Status(
        val count: Int,
        /** The kind of the only one, or of the first. */
        val kind: String,
        val percent: Int,
        val preparing: Boolean,
        /** Every one of them is held up by the network. */
        val waiting: Boolean,
        /** Big enough to take a while, and so worth showing at once. */
        val heavy: Boolean
    )

    fun status(): Status? {
        val going = synchronized(lock) { outgoing.filter { !it.failed } }
        val first = going.firstOrNull() ?: return null
        return Status(
            count = going.size,
            kind = first.kind,
            // One is said as its ring says it. Several are averaged over the sending
            // alone, or the number would fall back each time one was done preparing.
            percent = (100 * if (going.size == 1) first.progress
            else going.map { if (it.compressing) 0f else it.progress }.average().toFloat()).toInt(),
            preparing = going.size == 1 && first.compressing,
            waiting = going.all { it.waiting },
            heavy = going.any {
                it.kind == "video" || maxOf(it.totalBytes, it.file?.length() ?: 0L) > HEAVY_BYTES
            }
        )
    }

    /** Uploads the person said may go whole, however large. */
    private val whole = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Sends a video that could not be made smaller as it is, because they said so. */
    fun sendWhole(context: Context, token: String, clientId: String) {
        whole += clientId
        retry(context, token, clientId)
    }

    private val watching = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Picks up whatever is waiting the moment the app is looked at again.
     *
     * An upload the network stopped waits a while before its next go, and longer each
     * time, and a process that was frozen in between comes back with that wait still to
     * serve. Somebody who has just opened the app to see whether their video went is
     * not going to sit it out.
     */
    private fun watch(context: Context) {
        val app = context.applicationContext as? Application ?: return
        if (!watching.compareAndSet(false, true)) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                val held = synchronized(lock) { outgoing.any { it.waiting && it.clientId !in running } }
                if (!held) return
                val token = SessionStore(app).token
                if (token.isNullOrBlank()) return
                tries.clear()
                resume(app, token)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Another go at one that failed, asked for by the person, from where it got to. */
    fun retry(context: Context, token: String, clientId: String) {
        val app = context.applicationContext
        val item = synchronized(lock) { outgoing.firstOrNull { it.clientId == clientId } } ?: return
        // A second tap, or one on an upload that is going after all.
        if (!item.failed || clientId in running) return
        tries -= clientId
        change(clientId) { it.copy(failed = false, waiting = false, error = "", fullSize = 0L) }
        scope.launch {
            // No row means its bytes were never got hold of, so that is what is tried.
            if (ChatStore.of(app).chats().upload(clientId) == null && !hold(
                    app, clientId, item.conversationId, item.uri, item.kind, item.aspect,
                    item.hd, replies[clientId], item.durationMs, item.waveform,
                    ours = item.kind == "voice" || madeHere(app, item.uri), trim = item.trim,
                    muteAudio = item.muted
                )
            ) return@launch
            OutboxWork.scheduleUploads(app)
            run(app, token, clientId)
        }
    }

    /**
     * Gives up on one, for good.
     *
     * The stored row goes with it, and so do the kept bytes. Taking it off the list
     * alone would not be giving up: the row is what [resume] works from, so the
     * upload would come back by itself the next time the app started. One that is
     * going meanwhile finds its row gone at its next step, and stops there.
     */
    fun discard(context: Context, clientId: String) {
        val item = synchronized(lock) { outgoing.firstOrNull { it.clientId == clientId } }
        dropOutgoing(clientId)
        tries -= clientId
        replies -= clientId
        whole -= clientId
        val app = context.applicationContext
        scope.launch {
            val dao = ChatStore.of(app).chats()
            // Its message too, when it had got that far and the server refused it.
            if (dao.message(clientId)?.serverId?.isBlank() == true) dao.forgetUnsent(clientId)
            forget(app, clientId)
            // A recording that was never taken hold of is still where it was made, and so
            // is an edited photo.
            if (item != null && (item.kind == "voice" || madeHere(app, item.uri))) item.uri.path?.let { runCatching { File(it).delete() } }
        }
    }

    /** Where the bytes wait. Not the cache, which Android empties when it wants room. */
    fun pendingDir(context: Context): File =
        File(context.filesDir, "pending_uploads").apply { mkdirs() }

    /**
     * Whether [uri] is a file made in [pendingDir] to be sent: an edited photo.
     *
     * It is already where it has to be, so it is taken as it is. It is named the way an
     * upload's own files are, and gives the upload its id.
     */
    private fun madeHere(context: Context, uri: Uri): Boolean =
        uri.scheme == "file" &&
            uri.path?.let { File(it).parentFile } == File(context.filesDir, "pending_uploads")

    /** Takes the row away, and every file that was kept for it. */
    private suspend fun forget(app: Context, clientId: String) {
        val dao = ChatStore.of(app).chats()
        val row = dao.upload(clientId) ?: return
        dao.dropUpload(clientId)
        deleteFiles(app, row)
    }

    private fun deleteFiles(app: Context, row: UploadRow) {
        listOf(row.path, row.thumbPath).filter { it.isNotBlank() }
            .forEach { runCatching { File(it).delete() } }
        // And what a step in between may have left: they are all named after it.
        pendingDir(app).listFiles { f -> f.name.startsWith(row.clientId) }
            ?.forEach { runCatching { it.delete() } }
    }

    /**
     * Starts an upload and returns at once.
     *
     * [aspect] is passed in because the caller has already measured the picture to
     * build the request; measuring it twice would mean reading the file twice.
     */
    fun enqueue(
        context: Context,
        token: String,
        conversationId: String,
        uri: Uri,
        kind: String,
        aspect: Float,
        replyToId: String? = null,
        /** False shrinks a photo before it goes; see [MediaPreparer.prepare]. */
        hd: Boolean = true,
        /** The part of a video to send. Null sends all of it. */
        trim: VideoTrim? = null,
        /** Sends a video without its sound. */
        muteAudio: Boolean = false
    ): String {
        val ours = madeHere(context, uri)
        // Its name, so that taking hold of it does not move it: the bubble is already
        // drawing it from where it is.
        val clientId = if (ours) File(uri.path!!).nameWithoutExtension else UUID.randomUUID().toString()
        addOutgoing(Outgoing(
            clientId = clientId,
            conversationId = conversationId,
            uri = uri,
            kind = kind,
            aspect = aspect,
            hd = hd,
            durationMs = trim?.lengthMs ?: 0L,
            trim = trim,
            muted = muteAudio,
            pictureAt = trim?.startMs ?: 0L
        ))
        replies[clientId] = replyToId
        watch(context)
        scope.launch {
            if (hold(
                    context, clientId, conversationId, uri, kind, aspect, hd, replyToId,
                    durationMs = trim?.lengthMs ?: 0L, ours = ours, trim = trim,
                    muteAudio = muteAudio
                )
            ) {
                // The system is told there is something to send, so that it goes on
                // going once the app is closed or the screen is off - see [finish].
                OutboxWork.scheduleUploads(context)
                run(context, token, clientId)
            }
        }
        return clientId
    }

    /**
     * The same, for a recording that is already measured.
     *
     * A voice note goes through here for the reasons a photo does - it shows at once
     * and it outlives the screen - and for one more: it is the only copy. A picked
     * photo is still in the gallery if the upload is cancelled by walking away, but a
     * recording exists in the cache and nowhere else.
     */
    fun enqueueVoice(
        context: Context,
        token: String,
        conversationId: String,
        file: File,
        durationMs: Long,
        waveform: List<Int>,
        replyToId: String? = null
    ): String {
        val clientId = UUID.randomUUID().toString()
        addOutgoing(Outgoing(
            clientId = clientId,
            conversationId = conversationId,
            uri = Uri.fromFile(file),
            kind = "voice",
            aspect = 1f,
            durationMs = durationMs,
            waveform = waveform,
            file = file
        ))
        replies[clientId] = replyToId
        watch(context)
        scope.launch {
            // Measured from the clip itself when the microphone would not say how
            // loud it was. Several phones return nothing from `maxAmplitude` - this
            // one among them - and a voice note from one of them arrived with no
            // shape at all, drawn as the flat line meant for messages that never
            // had one. Here rather than in the recorder because it is a decode: tens
            // of milliseconds, off the main thread, and the release gesture should
            // not wait for it.
            val shape = waveform.ifEmpty { VoiceShape.measure(file) }
            if (shape.isNotEmpty() && waveform.isEmpty()) {
                // The bubble is already on screen and already flat; this is the
                // moment it stops being.
                change(clientId) { it.copy(waveform = shape) }
            }
            // The recording is already a file of ours, so it is moved, not copied.
            if (hold(
                    context, clientId, conversationId, Uri.fromFile(file), "voice",
                    aspect = 1f, hd = true, replyToId = replyToId,
                    durationMs = durationMs, waveform = shape, ours = true
                )
            ) {
                OutboxWork.scheduleUploads(context)
                run(context, token, clientId)
            }
        }
        return clientId
    }

    private val replies = mutableMapOf<String, String?>()

    /**
     * Takes hold of the bytes, before anything is prepared.
     *
     * This is the first thing that happens to a picked file, and it is the whole
     * point: until the bytes are somewhere of ours with a row pointing at them, an
     * upload exists only in this process. Preparing a photo takes a second or two,
     * and the app being killed in that second used to lose it outright - which is
     * exactly the second it is most likely to be killed in, because preparing a
     * large photo is the most memory the app ever asks for.
     *
     * The row goes in with a blank declaration, which is what marks it as not yet
     * prepared. [run] finishes the job, here or after a restart.
     */
    private suspend fun hold(
        context: Context,
        clientId: String,
        conversationId: String,
        uri: Uri,
        kind: String,
        aspect: Float,
        hd: Boolean,
        replyToId: String?,
        durationMs: Long = 0L,
        waveform: List<Int> = emptyList(),
        /** A file this app made and nobody else needs: moved in rather than copied. */
        ours: Boolean = false,
        trim: VideoTrim? = null,
        muteAudio: Boolean = false
    ): Boolean {
        val app = context.applicationContext
        val held = runCatching {
            if (ours) {
                val made = File(uri.path!!)
                File(pendingDir(app), clientId + "." + made.extension).also { move(made, it) }
            } else {
                File(pendingDir(app), clientId + suffixFor(app, uri)).also { out ->
                    // A copy cut short - no room, usually - is not left behind.
                    runCatching {
                        MediaPreparer.open(app, uri)!!.use { input ->
                            out.outputStream().use(input::copyTo)
                        }
                    }.onFailure { out.delete() }.getOrThrow()
                }
            }
        }.getOrNull()

        if (held == null || !held.exists()) {
            change(clientId) { it.copy(failed = true, error = "Could not read that file") }
            return false
        }
        // It is not where it was any more, and a retry has to know that.
        change(clientId) {
            it.copy(uri = if (ours) Uri.fromFile(held) else it.uri, file = held, cut = false)
        }

        ChatStore.of(app).chats().putUpload(
            UploadRow(
                clientId = clientId,
                conversationId = conversationId,
                path = held.absolutePath,
                thumbPath = "",
                // Blank: nothing has been measured yet.
                body = "",
                size = 0L,
                kind = kind,
                aspect = aspect,
                hd = hd,
                durationMs = durationMs,
                waveform = JSONArray(waveform).toString(),
                replyToId = replyToId.orEmpty(),
                createdAt = System.currentTimeMillis(),
                trimStartMs = trim?.startMs ?: 0L,
                trimEndMs = trim?.endMs ?: VideoTrim.WHOLE,
                muteAudio = muteAudio
            )
        )
        return true
    }

    /**
     * The extension the copy is given, taken from what the source says it is.
     *
     * Not decoration, and not cosmetic: it is the only thing that still knows what
     * the file is by the time it is prepared. [MediaPreparer.prepare] runs against
     * *this* copy rather than the picked file - the picked file's permission dies
     * with the process, which is why there is a copy at all - and it asks the system
     * what type it is. For a `file://` path the system has nothing to go on but the
     * name, so a copy called `.src` came back as "application/octet-stream", which
     * is not a picture of anything: every photo chosen from the gallery was then
     * declared, uploaded and delivered as a **document**.
     *
     * Read here because here is the last moment it can be: the `content://` grant
     * that answers this question is gone a moment later.
     */
    private fun suffixFor(context: Context, uri: Uri): String {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime).orEmpty()
        // Something the system has no name for is a document, and `.src` says so as
        // well as anything else would. So does `.bin`, which is what [keep] names the
        // prepared bytes: the same name would have it read a file it is writing over.
        return if (extension.isBlank() || extension == "bin") ".src" else ".$extension"
    }

    /**
     * Picks up uploads that were interrupted.
     *
     * Called when the app starts and whenever the socket reconnects. Before this
     * there was nothing to pick up: the queue lived in memory, so a photo chosen
     * with no signal was gone the moment the app was killed - which, being offline,
     * is exactly when it was most likely to be.
     */
    fun resume(context: Context, token: String) {
        val app = context.applicationContext
        watch(app)
        scope.launch {
            // With the system told, so leaving the app again does not stop them.
            if (unfinished(app)) OutboxWork.scheduleUploads(app)
            walk(app, token)
        }
    }

    /**
     * One after another, everything stored that can go now.
     *
     * Always in this queue's own scope. In the worker's, an upload would be cut off
     * whenever the worker was stopped or replaced.
     */
    private suspend fun walk(app: Context, token: String) {
        val dao = ChatStore.of(app).chats()
        val rows = dao.uploads()
        sweep(app, rows)
        for (row in rows) {
            // Already going: leave it be.
            if (row.clientId in running) continue
            if (row.stage == UploadStage.HANDED_OVER) {
                settle(app, row)
                continue
            }
            val listed = outgoing.firstOrNull { it.clientId == row.clientId }
            // Refused by the server, not held up by the network: that one waits
            // for the person to press retry, as it always did.
            if (listed != null && listed.failed && !listed.waiting) continue
            if (listed == null) {
                // The bubble comes back first, so a thread reopened after a restart
                // shows what is still going rather than a gap where it was.
                replies[row.clientId] = row.replyToId.takeIf { it.isNotBlank() }
                addOutgoing(row.toOutgoing())
            }
            run(app, token, row.clientId)
        }
    }

    /**
     * An upload whose message the outbox has: shown until that lands, never sent again.
     *
     * Reached after a restart. The outbox says which way it went - still waiting, gone
     * through, or refused, which is the one the person has to be shown.
     */
    private suspend fun settle(app: Context, row: UploadRow) {
        val dao = ChatStore.of(app).chats()

        /** Gone through, or thrown away: either way there is nothing left to show. */
        suspend fun over(): Boolean {
            val message = dao.message(row.clientId)
            if (message != null && message.serverId.isBlank()) return false
            handedOver(app, row.clientId, message?.serverId.orEmpty())
            return true
        }
        if (over()) return
        // Refused earlier, and already saying why.
        if (outgoing.any { it.clientId == row.clientId && it.failed }) return
        addOutgoing(row.toOutgoing())
        // Asked again now it is on the list: a send that landed in between had no
        // bubble to take away, and this one would have stayed for good.
        if (over()) return
        if (!awaitingSend(app, row.clientId)) refused(row.clientId, "The message could not be sent")
    }

    private suspend fun awaitingSend(app: Context, clientId: String): Boolean =
        ChatStore.of(app).chats().queuedFor(clientId).any { it.kind == OutboxKind.SEND }

    /**
     * Clears files no row speaks for.
     *
     * Left by a copy the app was killed in the middle of. The cache used to be emptied
     * by the system in the end; this folder never is. A day old, so that nothing being
     * written right now is taken for one.
     */
    private fun sweep(app: Context, rows: List<UploadRow>) {
        val known = rows.mapTo(HashSet()) { it.clientId }
        val before = System.currentTimeMillis() - STRAY_MS
        pendingDir(app).listFiles()?.forEach { f ->
            val id = f.name.substringBefore('.')
            if (id !in known && outgoing.none { it.clientId == id } && f.lastModified() < before) {
                runCatching { f.delete() }
            }
        }
    }

    /**
     * Picks up what is stored and waits for it, for the background worker.
     *
     * This is what lets a send outlive the app. An upload runs in this process, and a
     * process that is not on screen is frozen by Android within seconds - the screen
     * going off is enough - or killed outright when the app is swiped away. A voice
     * note sent and then pocketed stopped where it was, and went only when the app
     * was next opened. A worker that is still running keeps the process awake and
     * allowed on the network, so the worker waits here until the last byte is up.
     * Killed all the same, the system runs it again, and this starts from the stored
     * rows.
     *
     * [limitMs] is asked every time round, because it changes: a worker that has become
     * a foreground service has hours where an ordinary one has minutes.
     */
    suspend fun finish(context: Context, token: String, limitMs: () -> Long) {
        val app = context.applicationContext
        val began = SystemClock.elapsedRealtime()
        val walking = scope.launch { walk(app, token) }
        while (walking.isActive || busy()) {
            if (SystemClock.elapsedRealtime() - began > limitMs()) return
            delay(500)
        }
    }

    /**
     * Whether anything is going, or about to be tried again.
     *
     * The second half matters to a worker in the foreground: ending while an upload is
     * between two tries gives up a place that cannot be asked for again until the app
     * is next opened.
     */
    private fun busy(): Boolean =
        running.isNotEmpty() || (Reachability.online && retrying.isNotEmpty())

    /**
     * Whether anything stored still has to go, now or later.
     *
     * One the server refused does not count: only the person can start that again.
     */
    suspend fun unfinished(context: Context): Boolean {
        val app = context.applicationContext
        return ChatStore.of(app).chats().uploads().any { row ->
            val listed = outgoing.firstOrNull { it.clientId == row.clientId }
            when {
                listed != null && listed.failed && !listed.waiting -> false
                row.stage == UploadStage.HANDED_OVER -> awaitingSend(app, row.clientId)
                else -> true
            }
        }
    }

    /**
     * Drops the placeholder, and the kept bytes, once the message itself exists.
     *
     * Called by the outbox when the send lands. The two cannot be done in one place
     * any more: the upload hands the message to the queue and stops being involved,
     * and the queue may not get it away for hours.
     */
    suspend fun handedOver(context: Context, clientId: String, serverId: String = "") {
        val app = context.applicationContext
        val leaving = listed(clientId)
        // Every message that is sent comes through here, and most never had a file.
        val row = ChatStore.of(app).chats().upload(clientId)
        // Before the bubble goes, all of it: the message's own takes its place in the
        // same frame, and looks for its picture once.
        if (serverId.isNotBlank() && (row != null || leaving != null)) {
            keepForSender(app, clientId, serverId, leaving, row)
        }
        dropOutgoing(clientId)
        replies -= clientId
        whole -= clientId
        forget(app, clientId)
    }

    /**
     * What this phone already has of a file it sent, filed under the message it became.
     *
     * The picture the bubble was drawing, so the message's own opens on the same one
     * rather than on nothing, and the file itself, so playing it back costs no data.
     */
    private suspend fun keepForSender(
        app: Context,
        clientId: String,
        serverId: String,
        leaving: Outgoing?,
        row: UploadRow?
    ) {
        val kind = leaving?.kind ?: row?.kind.orEmpty()
        if (kind == "image" || kind == "video") {
            val thumb = row?.thumbPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
            val from = leaving?.picture ?: thumb?.let(Uri::fromFile)
            val picture = from?.let(DeviceGallery::peekPreview)
                ?: thumb?.let { DeviceGallery.preview(app, Uri.fromFile(it)) }
                ?: from?.let { DeviceGallery.preview(app, it, video = kind == "video") }
            // Set by the app's first screen, which a worker runs without.
            if (MediaCache.cacheDir == null) MediaCache.cacheDir = app.cacheDir
            MediaCache.seed(serverId, picture, thumb)
        }
        if (row == null) return
        // Nothing plays a document here, so there is nothing to keep one for.
        if (kind != "document") {
            MediaFiles.keepSent(app.cacheDir, serverId, File(row.path))?.let { landed[clientId] = it }
        }
        VoicePlayer.rename(clientId, serverId)
        MediaUploadMetrics.landed(clientId, kind, System.currentTimeMillis() - row.createdAt)
    }

    /** The server would not take the message. The bubble says so, and can be retried. */
    fun refused(clientId: String, why: String) =
        change(clientId) { it.copy(failed = true, waiting = false, error = why) }

    /**
     * Signing out: nothing here is the next account's to send.
     *
     * The rows go with the rest of the store, but the bytes do not - they are files
     * of this app's, and a photo somebody chose to send stays on disk under
     * its own name until something deletes it. The in-memory list goes too, or the
     * next person to sign in would find a stranger's photo half-uploaded in a
     * conversation they cannot open.
     */
    fun clear(context: Context) {
        synchronized(lock) { outgoing.clear() }
        replies.clear()
        whole.clear()
        landed.clear()
        val app = context.applicationContext
        scope.launch {
            MediaFiles.clearSent(app.cacheDir)
            runCatching { pendingDir(app).deleteRecursively() }
            // Where they were kept before.
            runCatching { File(app.cacheDir, "uploads").deleteRecursively() }
        }
    }

    /**
     * How many times in a row each upload has stopped for the network.
     *
     * For the wait before the next go, which grows: a server that is down answers
     * every try with a timeout, and trying every few seconds for an hour would be
     * a phone busy doing nothing.
     */
    private val tries = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Uploads whose next go is a moment away. Not the ones that have had many already. */
    private val retrying = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Another go at an upload the network stopped, once there is a network.
     *
     * The network coming back is not enough on its own, because of when it comes
     * back. A connection that goes mid-upload does not fail at once: the socket
     * hangs until it times out, which can be a minute or two. If the network
     * returns inside that minute, the call to pick the upload up finds it still
     * running and leaves it, and when it does time out there is no network change
     * left to wake it - it waited for good. So the upload asks for its own retry:
     * now, if the phone is online, or when it is, through [Reachability].
     */
    private fun tryAgainLater(context: Context, token: String, clientId: String) {
        val n = tries.merge(clientId, 1) { a, b -> a + b } ?: 1
        val wait = minOf(RETRY_FIRST_MS shl (n - 1).coerceAtMost(4), RETRY_MAX_MS)
        if (n <= STAY_TRIES) retrying += clientId
        scope.launch {
            delay(wait)
            retrying -= clientId
            // Offline: the network coming back calls resume, which starts it.
            if (!Reachability.online) return@launch
            val listed = listed(clientId) ?: return@launch
            if (!listed.waiting || clientId in running) return@launch
            run(context.applicationContext, token, clientId)
        }
    }

    private suspend fun run(context: Context, token: String, clientId: String) {
        // One run per upload at a time, however many ways it is asked for -
        // the network coming back and the socket reconnecting can both say so.
        if (!running.add(clientId)) return
        try {
            carry(context.applicationContext, token, clientId)
        } finally {
            running.remove(clientId)
        }
    }

    /** Takes one upload from wherever it had got to as far as it will go. */
    private suspend fun carry(context: Context, token: String, clientId: String) {
        fun update(block: (Outgoing) -> Outgoing) = change(clientId, block)

        /** Stopped until the person does something about it. */
        fun refuse(message: String) = refused(clientId, message)

        /**
         * Marks the entry, telling apart "refused" from "not tried yet".
         *
         * An upload with no network has not failed, and showing it in red with a
         * retry button would be the app blaming somebody for being in a lift. Nor has
         * one the server was too busy for. Both wait instead, and are tried again.
         */
        fun stop(why: ApiResult.Failure) {
            if (MediaApi.worthRetrying(why)) {
                update { it.copy(waiting = true, error = "") }
                tryAgainLater(context, token, clientId)
            } else {
                refuse(why.message)
            }
        }

        val dao = ChatStore.of(context).chats()
        update { it.copy(waiting = false, failed = false, error = "") }

        // Everything from here is driven by the row, which [hold] wrote before any
        // of this started. A blank declaration on it means the bytes are held but
        // not yet measured - the state a restart can land in.
        var stored = dao.upload(clientId)?.let { rehome(context, it) }
        if (stored == null) {
            refuse(FILE_GONE)
            return
        }
        var row = if (stored.body.isNotBlank()) stored else {
            val source = File(stored.path)
            if (!source.exists()) {
                refuse(FILE_GONE)
                return
            }
            // The preview first, and written down. Making a video smaller can take
            // minutes, and an app killed in the middle of that had nothing to draw the
            // bubble from when it came back.
            stored = previewed(context, stored, source)
            // From the row and not from the bubble, which a restart has forgotten.
            val trim = stored.trim()
            // A video is brought down to the standard size inside prepare - see
            // VideoCompressor - and the bubble shows how far it has got.
            val prepared = if (stored.kind == "voice") {
                MediaPreparer.voiceUpload(source, stored.durationMs, stored.waveform.toBars())
            } else {
                val measured = MediaPreparer.prepare(
                    context,
                    Uri.fromFile(source),
                    hd = stored.hd,
                    expected = stored.kind,
                    fullSize = clientId in whole,
                    preview = stored.thumbPath.takeIf { it.isNotBlank() }
                        ?.let { path -> runCatching { File(path).readBytes() }.getOrNull() },
                    trim = trim,
                    muteAudio = stored.muted(),
                    onCompress = { done ->
                        update { it.copy(compressing = true, compressed = done) }
                    }
                )
                update { it.copy(compressing = false) }
                measured.getOrElse { why ->
                    if (why is MediaPreparer.NotShrunk) {
                        MediaUploadMetrics.notPrepared(clientId, stored.kind, why.report)
                        update { it.copy(fullSize = why.size) }
                    }
                    if (why is MediaPreparer.TrimFailed) {
                        MediaUploadMetrics.notPrepared(clientId, stored.kind, why.report)
                    }
                    refuse(why.message ?: "Could not read that file")
                    return
                }
            }
            val ready = keep(context, stored, prepared)
            if (ready == null) {
                refuse("No room to keep that file")
                return
            }
            if (dao.changeUpload(ready) == 0) {
                // Given up on while it was being prepared.
                deleteFiles(context, ready)
                return
            }
            // What a tap plays from now on, before the other one goes.
            update { it.copy(file = File(ready.path), durationMs = ready.durationMs, cut = true) }
            // Made again, from the cut, under the name it had.
            if (trim != null && ready.thumbPath.isNotBlank()) {
                DeviceGallery.forgetPreview(Uri.fromFile(File(ready.thumbPath)))
            }
            // The raw copy has been measured and rewritten.
            if (ready.path != stored.path) runCatching { source.delete() }
            ready
        }

        update {
            it.copy(
                totalBytes = row.size,
                sentBytes = if (row.stage >= UploadStage.SENT) row.size else 0L
            )
        }

        /** Notes how far it has got. False once it has been given up on. */
        suspend fun reached(stage: Int, mediaId: String): Boolean {
            row = row.copy(stage = stage, mediaId = mediaId)
            return dao.setUploadStage(clientId, mediaId, stage) > 0
        }

        // How many times this run has gone back for a new link. Bounded, because a
        // link can also be refused for a reason that a new one will not cure.
        var fresh = 0
        while (row.stage < UploadStage.COMPLETED) {
            if (row.stage < UploadStage.SENT) {
                val file = File(row.path)
                if (!file.exists()) {
                    refuse(FILE_GONE)
                    return
                }
                val thumb = row.thumbPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
                val body = JSONObject(row.body)
                // Declared and then lost, it would have the server wait for it for good.
                if (thumb == null) body.remove("thumbnail")

                // Asked for on every try, so the link is always a new one.
                val created = when (val r = MediaApi.createUpload(token, body)) {
                    is ApiResult.Success -> r.data
                    is ApiResult.Failure -> {
                        stop(r)
                        return
                    }
                }

                // The thumbnail first. It is small, and with it already there the file
                // arriving is the whole of the upload: nothing that can fail after
                // that needs a link again, only the server's confirmation.
                val thumbTarget = created.thumbnailUpload
                var put: ApiResult<Unit> =
                    if (thumbTarget != null && thumb != null) {
                        MediaApi.putBytes(thumbTarget, thumb.length()) { thumb.inputStream() }
                    } else {
                        ApiResult.Success(Unit)
                    }
                val began = SystemClock.elapsedRealtime()
                if (put is ApiResult.Success) {
                    put = MediaApi.putBytes(
                        target = created.upload,
                        size = row.size,
                        // putBytes already reports only on whole percents, so this does
                        // not rewrite the list on every buffer.
                        onProgress = { done -> update { it.copy(sentBytes = done) } }
                    ) {
                        // The kept bytes, which are the ones the declaration was measured
                        // from. The server presigned for that exact length, so reading
                        // the original again here would send a different number of them
                        // and be refused.
                        file.inputStream()
                    }
                }
                if (put is ApiResult.Failure) {
                    if (MediaApi.linkRefused(put) && fresh++ < FRESH_LINKS) continue
                    stop(put)
                    return
                }
                MediaUploadMetrics.uploaded(
                    clientId, row.kind, row.size, SystemClock.elapsedRealtime() - began
                )
                // Before anything else can fail: from here the bytes never go again.
                if (!reached(UploadStage.SENT, created.mediaId)) return
            }

            when (val done = confirm(token, row.mediaId)) {
                is ApiResult.Success ->
                    if (!reached(UploadStage.COMPLETED, row.mediaId)) return

                is ApiResult.Failure -> {
                    // The server no longer has them, as after a long time half done.
                    if (done.code in BYTES_GONE && fresh++ < FRESH_LINKS) {
                        if (!reached(UploadStage.HELD, "")) return
                        continue
                    }
                    stop(done)
                    return
                }
            }
        }

        // The server has the bytes, so the message is handed to the outbox and this
        // stops being an upload. From here it is a message like any other: it goes
        // when the network allows, and it survives the app being killed because the
        // store is holding it rather than this list.
        val message = dao.message(clientId)
        if (message != null && message.serverId.isNotBlank()) {
            // Sent already, by a run that was killed before it could say so.
            handedOver(context, clientId, message.serverId)
            return
        }
        if (row.kind == "voice") {
            // We measured this one; keep the measurement rather than depending on
            // the server echoing it back. Filed under the client id, which is what
            // the message will carry until the server answers.
            VoiceWaveforms.remember(clientId, row.waveform.toBars())
        }
        if (awaitingSend(context, clientId)) {
            Outbox.drain(context)
        } else {
            Outbox.send(
                context = context,
                conversationId = row.conversationId,
                clientId = clientId,
                senderUid = SessionStore(context).load()?.uid.orEmpty(),
                text = "",
                replyToId = row.replyToId.takeIf { it.isNotBlank() },
                mediaId = row.mediaId
            )
        }
        reached(UploadStage.HANDED_OVER, row.mediaId)
        tries -= clientId
        Sounds.sent(context)
        ChatRepository.invalidate()
        // The placeholder stays until the send lands, so the thread never shows a
        // bubble with nothing in it, and the row and the bytes stay with it. The
        // outbox retires them all through [handedOver].
        update { it.copy(sentBytes = row.size, waiting = false) }
    }

    /**
     * Tells the server the bytes are there, asking again if it has not seen them yet:
     * that is a 409, and it is a much smaller thing to repeat than the upload.
     */
    private suspend fun confirm(token: String, mediaId: String): ApiResult<Unit> {
        repeat(CONFIRM_TRIES - 1) {
            val answer = MediaApi.complete(token, mediaId)
            if (answer !is ApiResult.Failure || answer.code != 409) return answer
            delay(CONFIRM_WAIT_MS)
        }
        return MediaApi.complete(token, mediaId)
    }

    /**
     * Brings in the bytes of an upload queued by a version that kept them in the cache.
     *
     * Copied, then the row changed, then the old ones deleted, so that being killed at
     * any point leaves a row whose files exist. No room for that, and they stay put.
     */
    private suspend fun rehome(app: Context, row: UploadRow): UploadRow {
        val cache = app.cacheDir.absolutePath + File.separator
        val old = File(row.path)
        if (!row.path.startsWith(cache) || !old.exists()) return row
        val oldThumb = row.thumbPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
        val moved = runCatching {
            val dir = pendingDir(app)
            row.copy(
                path = old.copyTo(File(dir, row.clientId + "." + old.extension), true).absolutePath,
                thumbPath = oldThumb
                    ?.copyTo(File(dir, row.clientId + ".thumb"), true)?.absolutePath.orEmpty()
            )
        }.getOrNull() ?: return row
        if (ChatStore.of(app).chats().changeUpload(moved) == 0) return row
        change(row.clientId) {
            if (it.uri == Uri.fromFile(old)) it.copy(uri = Uri.fromFile(File(moved.path))) else it
        }
        runCatching { old.delete() }
        runCatching { oldThumb?.delete() }
        return moved
    }

    /** The row with its preview made and named, or as it was when there is none to make. */
    private suspend fun previewed(app: Context, row: UploadRow, source: File): UploadRow {
        if (row.kind != "image" && row.kind != "video") return row
        val file = File(pendingDir(app), row.clientId + THUMB)
        val named = if (row.thumbPath.isNotBlank() && file.exists()) row else {
            val made = MediaPreparer.thumbnail(
                app, Uri.fromFile(source), row.kind, atMs = row.trim()?.startMs ?: 0L
            ) ?: return row
            if (runCatching { file.writeBytes(made) }.isFailure) {
                file.delete()
                return row
            }
            row.copy(thumbPath = file.absolutePath).also { ChatStore.of(app).chats().changeUpload(it) }
        }
        // Under its new name as well, so that a photo changing over does not blink.
        if (row.kind == "image") listed(row.clientId)?.takeIf { it.thumb == null }
            ?.let { DeviceGallery.peekPreview(it.picture) }
            ?.let { DeviceGallery.seedPreview(Uri.fromFile(file), it) }
        // A bubble drawing one of our own files is drawing one about to be replaced.
        change(row.clientId) {
            if (it.thumb == null && it.uri.scheme == "file") it.copy(thumb = Uri.fromFile(file)) else it
        }
        return named
    }

    /** Moves a file, by copying where it cannot simply be renamed. */
    private fun move(from: File, to: File) {
        if (from.absolutePath == to.absolutePath || from.renameTo(to)) return
        runCatching { from.copyTo(to, overwrite = true) }.onFailure { to.delete() }.getOrThrow()
        from.delete()
    }

    /**
     * Writes the prepared bytes into this app's own files and describes them as a row.
     *
     * The declaration is kept beside them because it was measured from these exact
     * bytes. Null if the write failed, which on a full disk it can.
     */
    private fun keep(
        context: Context,
        row: UploadRow,
        prepared: MediaPreparer.Prepared
    ): UploadRow? {
        val clientId = row.clientId
        val dir = pendingDir(context)
        return runCatching {
            val payload = File(dir, "$clientId.bin")
            val bytes = prepared.payload
            val made = prepared.payloadFile
            when {
                bytes != null -> payload.writeBytes(bytes)
                // A compressed video is already a file of ours, so it is moved, not
                // copied. Copying would need its size again in free space.
                made != null -> move(made, payload)
                else -> MediaPreparer.open(context, prepared.uri)!!.use { input ->
                    payload.outputStream().use(input::copyTo)
                }
            }

            val thumb = prepared.thumbnail?.let {
                File(dir, clientId + THUMB).apply { writeBytes(it) }
            }

            // However the video was made. The size stays what was declared.
            val fast = if (prepared.mimeType in REORDERED) {
                Mp4FastStart.ensure(payload, File(dir, "$clientId.fast")).label
            } else {
                ""
            }
            MediaUploadMetrics.prepared(
                clientId,
                prepared.kind.value,
                prepared.report ?: MediaUploadMetrics.Report(
                    status = if (bytes != null) "compressed" else "skipped",
                    reason = if (bytes != null) "photo shrunk" else "only videos and photos are made smaller",
                    originalBytes = File(row.path).length()
                ),
                sentBytes = payload.length(),
                fastStart = fast
            )

            row.copy(
                path = payload.absolutePath,
                thumbPath = thumb?.absolutePath.orEmpty(),
                body = prepared.body.toString(),
                size = prepared.size,
                durationMs = if (prepared.kind != MediaPreparer.Kind.AUDIO) row.durationMs
                else MediaPreparer.lengthOf(context, Uri.fromFile(payload))
            )
        }.onFailure {
            // A compressed video that could not be kept is not used again: the next
            // try compresses afresh.
            prepared.payloadFile?.delete()
            // Nor is a half-written copy left taking up the room there was not.
            File(dir, "$clientId.bin").takeIf { it.absolutePath != row.path }?.delete()
        }.getOrNull()
    }

    /** The part of the video this row is to send, or null for all of it. */
    private fun UploadRow.trim(): VideoTrim? =
        if (kind == "video") VideoTrim.stored(trimStartMs, trimEndMs) else null

    private fun UploadRow.muted(): Boolean = kind == "video" && muteAudio

    private fun UploadRow.toOutgoing(): Outgoing = Outgoing(
        clientId = clientId,
        conversationId = conversationId,
        // The held bytes either way: the raw copy before it is measured, the
        // prepared one after. Both draw the same picture in the bubble.
        uri = Uri.fromFile(File(path)),
        kind = kind,
        aspect = aspect,
        hd = hd,
        sentBytes = if (stage >= UploadStage.SENT) size else 0L,
        totalBytes = size,
        durationMs = durationMs,
        waveform = waveform.toBars(),
        startedAt = createdAt,
        thumb = thumbPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
            ?.let(Uri::fromFile),
        file = File(path),
        trim = trim(),
        muted = muted(),
        // A declaration is written once the cut has been made, with the path to it.
        cut = body.isNotBlank(),
        pictureAt = if (body.isBlank()) trim()?.startMs ?: 0L else 0L
    )

    private fun String.toBars(): List<Int> =
        runCatching {
            val arr = JSONArray(this)
            (0 until arr.length()).map { arr.optInt(it) }
        }.getOrElse { emptyList() }

    /** The first wait before an upload the network stopped is tried again. */
    private const val RETRY_FIRST_MS = 3_000L

    /** The longest wait between tries, however many there have been. */
    private const val RETRY_MAX_MS = 60_000L

    /** How many tries in a row a worker stays for: about a minute and a half of them. */
    private const val STAY_TRIES = 5

    /** Bigger than this and a file is not gone in a second or two. */
    private const val HEAVY_BYTES = 5L * 1024 * 1024

    /** What a preview's file name ends in. */
    internal const val THUMB = ".thumb"

    /** The types whose index [Mp4FastStart] can put in front. */
    private val REORDERED = setOf("video/mp4", "video/quicktime", "video/3gpp")

    /** How many times one run goes back for a new link before the person is asked. */
    private const val FRESH_LINKS = 2

    /** What `complete` answers when the bytes it is about are not there. */
    private val BYTES_GONE = setOf(404, 409, 410)
    private const val CONFIRM_TRIES = 3
    private const val CONFIRM_WAIT_MS = 1_500L

    /** How old a file with no row has to be before it is cleared away. */
    private const val STRAY_MS = 24 * 60 * 60_000L

    private const val FILE_GONE = "This file is no longer on your phone"
}
