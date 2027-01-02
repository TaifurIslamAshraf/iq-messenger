package com.iqsocial.iq_message.data.media

import android.util.Log
import java.util.Locale

/**
 * What sending a file actually cost, in logcat.
 *
 *     adb logcat -s MediaUploadMetrics
 *
 * Sizes, times and reasons only. Never a file's name, who it is for, or a link to it:
 * the first eight letters of the client id are enough to tell two sends apart.
 */
object MediaUploadMetrics {

    private const val TAG = "MediaUploadMetrics"

    /** What happened to a file's bytes before they were sent, and why. */
    class Report(
        /** `compressed`, `fallback`, `skipped` or `failed`. */
        val status: String,
        val reason: String,
        val originalBytes: Long,
        val tookMs: Long = 0L,
        /** The part of a video that was sent, when it was not all of it. */
        val trim: VideoTrim? = null,
        /** Whether a video was to go without its sound. */
        val muted: Boolean = false
    )

    /** `trimmed=true (12000..30000ms)`, said of videos only: nothing else can be. */
    internal fun trimNote(kind: String, trim: VideoTrim?): String = when {
        kind != "video" -> ""
        trim == null -> " trimmed=false"
        else -> " trimmed=true (${trim.startMs}..${if (trim.endMs < 0L) "end" else "${trim.endMs}ms"})"
    }

    /** `muted=true`, of videos only as well. */
    internal fun muteNote(kind: String, muted: Boolean): String =
        if (kind == "video") " muted=$muted" else ""

    fun prepared(clientId: String, kind: String, report: Report, sentBytes: Long, fastStart: String) =
        say(
            clientId,
            "$kind prepared: original=${mb(report.originalBytes)} compressed=${mb(sentBytes)}" +
                " status=${report.status} reason=\"${report.reason}\"" +
                " compression_ms=${report.tookMs}" + trimNote(kind, report.trim) +
                muteNote(kind, report.muted) +
                if (fastStart.isBlank()) "" else " faststart=\"$fastStart\""
        )

    fun notPrepared(clientId: String, kind: String, report: Report) =
        say(
            clientId,
            "$kind not sent: original=${mb(report.originalBytes)} status=${report.status}" +
                " reason=\"${report.reason}\" compression_ms=${report.tookMs}" +
                trimNote(kind, report.trim) + muteNote(kind, report.muted)
        )

    fun uploaded(clientId: String, kind: String, bytes: Long, tookMs: Long) {
        val rate = if (tookMs > 0) bytes * 8.0 / tookMs / 1000 else 0.0
        say(
            clientId,
            "$kind uploaded: size=${mb(bytes)} upload_ms=$tookMs" +
                " speed=${"%.1f".format(Locale.US, rate)}Mbps"
        )
    }

    /** From being picked to the server having the message, waits and all. */
    fun landed(clientId: String, kind: String, totalMs: Long) =
        say(clientId, "$kind sent: total_ms=$totalMs")

    private fun mb(bytes: Long): String = "%.2fMB".format(Locale.US, bytes / (1024.0 * 1024))

    private fun say(clientId: String, what: String) {
        Log.i(TAG, "[${clientId.take(8)}] $what")
    }
}
