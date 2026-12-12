package com.iqsocial.iq_message.data.media

import android.content.Context
import android.media.MediaRecorder
import android.util.Log
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Records a voice message to a temporary file.
 *
 * AAC in an MP4 container: `audio/mp4` is on the server's accepted list, plays
 * everywhere, and is what `MediaRecorder` produces most reliably across the
 * versions this app supports.
 *
 * Amplitude is sampled while recording so the waveform sent with the message is the
 * real shape of what was said, rather than a decorative one invented afterwards.
 */
class VoiceRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var output: File? = null
    private var startedAt = 0L
    private val amplitudes = mutableListOf<Int>()

    /**
     * Sampling runs here, not in the screen.
     *
     * It used to be a `LaunchedEffect` in the chat screen ticking `sample()` beside
     * the visible timer. That made the waveform depend on a loop that belongs to the
     * UI: if it did not run, the recording still had the right length - the duration
     * is measured from the clock, not from the ticks - and still sent, but with
     * nothing in it. A voice message would arrive with a flat line and no sign
     * anything had gone wrong.
     *
     * The recorder owns its own waveform now, so there is nothing left to go out of
     * step with.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sampling: Job? = null

    val isRecording: Boolean get() = recorder != null

    /** True while a different chat's recorder - another window's, say - is going. */
    val busyElsewhere: Boolean get() = active.let { it != null && it !== this }

    /** True while a recording is held between [pause] and [resume]. */
    @Volatile
    var isPaused: Boolean = false
        private set

    /** When the current pause began, and how long all the earlier ones lasted. */
    private var pausedAt = 0L
    private var pausedTotal = 0L

    /** How long has actually been recorded: the clock, less the time spent paused. */
    fun elapsedMs(): Long {
        if (recorder == null) return 0L
        val now = if (isPaused) pausedAt else System.currentTimeMillis()
        return (now - startedAt - pausedTotal).coerceAtLeast(0L)
    }

    /**
     * The last [count] loudness readings, oldest first, for the live waveform.
     *
     * The same samples the sent waveform is built from, so what is drawn while
     * recording is what was heard.
     */
    fun recent(count: Int): List<Int> = synchronized(amplitudes) {
        amplitudes.takeLast(count)
    }

    /** Holds the recording. False if there is none, or the phone refused. */
    fun pause(): Boolean {
        val r = recorder ?: return false
        if (isPaused) return true
        return runCatching {
            r.pause()
            pausedAt = System.currentTimeMillis()
            isPaused = true
            true
        }.getOrDefault(false)
    }

    /** Carries on recording into the same file after [pause]. */
    fun resume(): Boolean {
        val r = recorder ?: return false
        if (!isPaused) return true
        return runCatching {
            r.resume()
            pausedTotal += System.currentTimeMillis() - pausedAt
            isPaused = false
            true
        }.getOrDefault(false)
    }

    fun start(): Boolean {
        if (recorder != null || busyElsewhere) return false
        // Opus where the phone can record it (Android 10 and later), as WhatsApp
        // does: about 120 KB a minute at 16 kbps, against the 470 KB AAC at 64 kbps
        // came to, and clearer speech at that size. Older phones cannot record Opus, so they
        // record AAC - at a voice note's rate, not a song's.
        val opus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val file = File(
            context.cacheDir,
            "voice_${System.currentTimeMillis()}" + if (opus) ".ogg" else ".m4a"
        )
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (opus) {
                r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                r.setAudioEncodingBitRate(OPUS_BITRATE)
                r.setAudioSamplingRate(48_000)
            } else {
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(AAC_BITRATE)
                r.setAudioSamplingRate(24_000)
            }
            // One microphone, one voice: a second channel is twice the bytes of
            // the same sound.
            r.setAudioChannels(1)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            active = this
            output = file
            startedAt = System.currentTimeMillis()
            pausedTotal = 0L
            isPaused = false
            amplitudes.clear()
            sampling = scope.launch {
                // The first reading is the peak since the recorder was created
                // rather than since the last call, so it is not a sample of
                // anything and is thrown away.
                runCatching { r.maxAmplitude }
                while (isActive) {
                    delay(SAMPLE_MS)
                    // Nothing is being recorded while paused, so nothing is drawn.
                    if (isPaused) continue
                    val level = runCatching { r.maxAmplitude }.getOrDefault(0)
                    synchronized(amplitudes) {
                        if (amplitudes.size < MAX_SAMPLES) {
                            amplitudes += level.coerceIn(0, MAX_AMPLITUDE)
                        }
                    }
                }
            }
            true
        }.getOrElse {
            runCatching { r.release() }
            file.delete()
            false
        }
    }

    data class Recording(val file: File, val durationMs: Long, val waveform: List<Int>)

    /** Stops and returns the file, or null if it was too short to be a message. */
    fun stop(): Recording? {
        val r = recorder ?: return null
        val duration = elapsedMs()
        val file = output
        recorder = null
        release()
        output = null
        sampling?.cancel()
        sampling = null

        val stopped = runCatching {
            r.stop()
            true
        }.getOrDefault(false)
        runCatching { r.release() }
        isPaused = false

        if (!stopped || file == null || !file.exists() || duration < MIN_MS) {
            file?.delete()
            return null
        }
        val captured = synchronized(amplitudes) { amplitudes.toList() }
        val bars = waveformOf(captured)
        // Said out loud, because a waveform that comes out empty is invisible in
        // every other way: the message still sends, still plays, still shows the
        // right length, and draws the flat line meant for messages that never had a
        // shape. The three numbers tell the three apart - no samples at all means
        // the sampling loop never ran, samples with a peak of zero means this phone
        // reports no amplitude, and bars of zero from a real peak means the floor
        // in [loudness] is set above what was actually said.
        Log.i(
            TAG,
            "voice ${duration}ms: ${captured.size} samples, " +
                "peak=${captured.maxOrNull() ?: 0}, ${bars.size} bars"
        )
        return Recording(file, duration, bars)
    }

    /** Throws the recording away: the bin was tapped, or the chat was left. */
    fun cancel() {
        val r = recorder ?: return
        recorder = null
        release()
        isPaused = false
        sampling?.cancel()
        sampling = null
        runCatching { r.stop() }
        runCatching { r.release() }
        output?.delete()
        output = null
    }

    private fun release() {
        if (active === this) active = null
    }

    /**
     * The bars, built by [VoiceShape] so that both ways of measuring a clip draw
     * the same shape for the same words.
     */
    internal fun waveformOf(raw: List<Int>): List<Int> = VoiceShape.of(raw)

    companion object {
        private const val TAG = "VoiceRecorder"

        /**
         * The one recorder that is going, anywhere in the app.
         *
         * A chat can be open in more than one place at once - the app, a floating
         * chat, a bubble - and each has a recorder of its own. One voice, one
         * microphone: until this one is sent or thrown away, no other starts.
         */
        @Volatile
        private var active: VoiceRecorder? = null

        /** Below this a press reads as a mis-tap, not a message. */
        const val MIN_MS = 700L

        /** Often enough that a two-second clip still has a shape. */
        private const val SAMPLE_MS = 60L

        /** A ceiling so a long recording cannot grow without bound. */
        private const val MAX_SAMPLES = 2_000

        /**
         * Opus for speech, as WhatsApp sends it.
         *
         * 16 kbps, down from 24: a third smaller, and for a voice - not music -
         * the difference is hard to hear. Below this it starts to sound muffled.
         */
        private const val OPUS_BITRATE = 16_000

        /** AAC on phones that cannot record Opus. */
        private const val AAC_BITRATE = 32_000

        /** The range `MediaRecorder.maxAmplitude` reports. */
        private const val MAX_AMPLITUDE = 32767

    }
}
