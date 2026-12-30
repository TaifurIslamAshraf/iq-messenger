package com.iqsocial.iq_message.data.media

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import androidx.media3.common.MediaItem

/**
 * The part of a video that is to be sent, in milliseconds of the original.
 *
 * Only ever exists for a video somebody has cut. A whole one has none - null, rather
 * than a trim from nothing to the end - so that a video nobody touched goes down the
 * very path it went down before there was any trimming.
 *
 * What is outside it was left out on purpose. Everything that handles one of these
 * therefore stops when it cannot cut, and never reaches for the original instead.
 */
@Immutable
data class VideoTrim(
    val startMs: Long,
    /** Below zero for "to the end of the file". */
    val endMs: Long
) {
    /** How long the cut runs, or 0 when only the file knows. */
    val lengthMs: Long get() = if (endMs < 0L) 0L else (endMs - startMs).coerceAtLeast(0L)

    companion object {
        /** The shortest cut there can be, so the two handles never meet. */
        const val MIN_MS = 1_000L

        /** What is stored for the end of a video that was not cut. */
        const val WHOLE = -1L

        /** The two handles as a cut, or null when they are both where they started. */
        fun of(startMs: Long, endMs: Long, durationMs: Long): VideoTrim? =
            if (startMs <= 0L && endMs >= durationMs) null
            else VideoTrim(startMs.coerceAtLeast(0L), endMs.coerceAtMost(durationMs))

        /**
         * A stored cut. Null only for the pair that means "not cut".
         *
         * Any other pair is a cut, even one that makes no sense: that fails when the
         * video is made, where taking it for a whole video would send all of it.
         */
        fun stored(startMs: Long, endMs: Long): VideoTrim? =
            if (startMs <= 0L && endMs < 0L) null else VideoTrim(startMs.coerceAtLeast(0L), endMs)

        /** Where the start handle stops when it is dragged to [to]. */
        fun moveStart(to: Long, endMs: Long): Long =
            to.coerceIn(0L, (endMs - MIN_MS).coerceAtLeast(0L))

        /** The same for the end handle. */
        fun moveEnd(to: Long, startMs: Long, durationMs: Long): Long =
            to.coerceIn((startMs + MIN_MS).coerceAtMost(durationMs), durationMs)
    }
}

/**
 * Whether something is taken out of a video before it goes: parts of it, or its sound.
 *
 * One of these is always made again, and the video it is made from is never sent, nor
 * handed out as the message's own file.
 */
internal fun isAltered(trim: VideoTrim?, muteAudio: Boolean): Boolean = trim != null || muteAudio

/** [uri] as something to play or to export: the cut when there is one, or all of it. */
fun VideoTrim?.mediaItem(uri: Uri): MediaItem {
    if (this == null) return MediaItem.fromUri(uri)
    return MediaItem.Builder()
        .setUri(uri)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(if (endMs < 0L) C.TIME_END_OF_SOURCE else endMs)
                .build()
        )
        .build()
}
