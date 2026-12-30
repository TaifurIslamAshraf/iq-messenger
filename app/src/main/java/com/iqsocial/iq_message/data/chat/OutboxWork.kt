package com.iqsocial.iq_message.data.chat

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.media.UploadNotification
import com.iqsocial.iq_message.data.media.UploadQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Emptying the queue when the app is not the one asking.
 *
 * The hole this fills was the biggest one left in working offline. Everything else
 * waited for the app: a message written in a tunnel went when something inside a
 * running app noticed the network was back, so closing the app meant the message sat
 * there until it was opened again. Somebody who writes a message on the underground
 * and puts their phone in their pocket expects it to have gone by the time they take
 * it out, and it had not.
 *
 * Handed to the system instead. The request is stored by [WorkManager] rather than
 * held in this process, so it survives the app being closed and the phone being
 * restarted, and Android runs it when its one condition is met - that there is a
 * network.
 */
object OutboxWork {

    private const val TAG = "OutboxWork"

    /**
     * One request at a time, under one name.
     *
     * [ExistingWorkPolicy.KEEP] rather than REPLACE: the work is "empty the queue",
     * not "send this message", so ten messages written in a row want the one job
     * that was already asked for - replacing it each time would push the start back
     * every time somebody typed.
     */
    private const val NAME = "outbox"

    /** The wait before a worker that asked for another go gets it. Doubles each time. */
    private const val BACKOFF_S = 15L

    fun scheduleFor(context: Context) = schedule(context, ExistingWorkPolicy.KEEP)

    /**
     * The same job, for a file that has just been queued. Asked for once its row is
     * written, never before: a worker that starts first finds nothing to do and ends.
     *
     * REPLACE, because [ExistingWorkPolicy.KEEP] drops the request when a worker is
     * there already - including one on its last line, or one sitting out a long wait
     * before its next try, neither of which would carry this file.
     *
     * One that is at work is told instead of replaced. It may be holding the process up
     * as a foreground service, and Android lets an app start one of those only while it
     * is in front: the replacement could be the one that is not allowed to.
     */
    fun scheduleUploads(context: Context) {
        synchronized(gate) {
            if (carrier?.isStopped == false) {
                asked = true
                return
            }
        }
        schedule(context, ExistingWorkPolicy.REPLACE)
    }

    private val gate = Any()

    /** The worker that is at work in this process, if one is. */
    private var carrier: OutboxWorker? = null

    /** Something was queued since it last looked. */
    private var asked = false

    internal fun begin(worker: OutboxWorker) = synchronized(gate) {
        carrier = worker
        asked = false
    }

    /**
     * Whether [worker] has to go round again. If not, it is no longer the one to tell -
     * decided in one step, so that nothing can be queued in between and heard by nobody.
     */
    internal fun again(worker: OutboxWorker): Boolean = synchronized(gate) {
        if (asked && !worker.isStopped) {
            asked = false
            true
        } else {
            end(worker)
            false
        }
    }

    internal fun end(worker: OutboxWorker) = synchronized(gate) {
        if (carrier === worker) carrier = null
    }

    private fun schedule(context: Context, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_S, TimeUnit.SECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()

        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(NAME, policy, request)
        }.onFailure {
            // Not fatal: a running app still drains on its own. Said out loud
            // because what is lost is exactly the case nobody is watching - the
            // queue going out while the app is closed.
            Log.w(TAG, "Could not hand the outbox to the system", it)
        }
    }

    /** Signing out: there is nothing left to send, and nobody to send it as. */
    fun cancel(context: Context) {
        runCatching {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(NAME)
        }.onFailure { Log.w(TAG, "Could not call off the outbox work", it) }
    }
}

/**
 * The job itself.
 *
 * Suspends until the queue is empty rather than starting it and returning, because a
 * worker that returns is a worker the system may stop - and stopping it halfway
 * would leave a message marked as sending that nothing is sending.
 */
class OutboxWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext
        val token = SessionStore(app).token
        // Signed out between the work being asked for and the system running it.
        // Nothing to do and nothing wrong: whatever was queued belonged to an
        // account that is no longer here, and the sign-out emptied it.
        if (token.isNullOrBlank()) return Result.success()

        OutboxWork.begin(this)
        return try {
            ChatMessages.recoverInterrupted(app)
            coroutineScope {
                val showing = launch { show() }
                do {
                    Outbox.drainNow(app)
                    // Not done while a photo or a voice note is still going up -
                    // including one started in the app a moment before it was closed.
                    // Returning now would let the system freeze the process with it
                    // half sent.
                    UploadQueue.finish(app, token) {
                        if (inForeground) FOREGROUND_LIMIT_MS else LIMIT_MS
                    }
                    // A finished upload has just become a message waiting to go.
                    Outbox.drainNow(app)
                } while (OutboxWork.again(this@OutboxWorker))
                showing.cancel()
            }
            // Asked of the stored rows, not of what is running this second: one that
            // stopped for the network is not running, and is not done either.
            if (UploadQueue.unfinished(app)) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            // Stopped by the system, which has already decided what happens next.
            throw e
        } catch (e: Exception) {
            // Asking to be run again rather than reporting failure. Anything that
            // got this far is a message somebody wrote, and the queue has already
            // decided for itself what is worth giving up on.
            Log.w(TAG, "The queue did not empty; asking for another go", e)
            Result.retry()
        } finally {
            OutboxWork.end(this)
            if (inForeground) UploadNotification.clear(app)
        }
    }

    /** Whether this has become a foreground service, and is not to be paused. */
    @Volatile
    private var inForeground = false

    /**
     * Becomes a foreground service while there are files to send, and says how far they
     * have got for as long as it is one.
     *
     * An ordinary worker keeps the process going on most phones. Some makers stop it
     * seconds after the app is swiped away all the same, and a video that was a tenth
     * of the way up stayed there until the app was next opened.
     */
    private suspend fun show() {
        val began = SystemClock.elapsedRealtime()
        var drawn: UploadQueue.Status? = null
        var tryAfter = 0L
        while (true) {
            val now = UploadQueue.status()
            val clock = SystemClock.elapsedRealtime()
            when {
                now == null -> Unit
                inForeground -> if (now != drawn) {
                    UploadNotification.update(applicationContext, now)
                    drawn = now
                }
                // Before Android 12 the notification shows at once, so a photo that is
                // gone in a second is not worth one. Android 12 and up hold it back
                // themselves, and only allow this at all while the app is in front - so
                // there it is not put off.
                clock >= tryAfter && (now.heavy || clock - began > SMALL_WAIT_MS ||
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) -> {
                    promote(now)
                    drawn = now
                    // Refused because the app is not in front. Asked again when it is.
                    if (!inForeground) tryAfter = if (appInFront()) clock + TRY_AGAIN_MS else clock
                }
            }
            delay(TICK_MS)
        }
    }

    /**
     * Asks to become a foreground service, and carries on as it was if it may not.
     *
     * Android 12 and up refuse one started from the background with
     * `ForegroundServiceStartNotAllowedException`, and Android 15 one that has used up
     * its hours for the day. Neither is a failure: the uploads are running either way,
     * for as long as the system lets an ordinary worker run.
     */
    private suspend fun promote(status: UploadQueue.Status) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !appInFront()) return
        try {
            setForeground(UploadNotification.foreground(applicationContext, status))
            inForeground = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Not allowed in the foreground; sending as an ordinary worker", e)
        }
    }

    private fun appInFront(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        UploadNotification.foreground(applicationContext, UploadQueue.status())

    private companion object {
        const val TAG = "OutboxWork"

        /** How often it looks: often enough for a percentage, not for every percent. */
        const val TICK_MS = 1_000L

        /** How long a small file is given before it is worth a notification. */
        const val SMALL_WAIT_MS = 3_000L

        const val TRY_AGAIN_MS = 10_000L

        /** Under the ten minutes the system gives an ordinary worker. */
        const val LIMIT_MS = 8 * 60_000L

        /** Under the six hours a day Android 15 gives a data sync service. */
        const val FOREGROUND_LIMIT_MS = 5 * 60 * 60_000L
    }
}
