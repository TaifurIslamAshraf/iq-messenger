package com.iqsocial.iq_message.data.call

import android.graphics.Matrix
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.util.Log
import livekit.org.webrtc.GlTextureFrameBuffer
import livekit.org.webrtc.TextureBufferImpl
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.VideoProcessor
import livekit.org.webrtc.VideoSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * The camera, cleaned, softened and brightened, between the lens and everything else.
 *
 * A `VideoProcessor` sits where it does for a reason: the capturer hands frames to
 * it, and it hands them to the video source - so what comes out of here is what
 * gets encoded for the other phone **and** what the self-view draws. There is no
 * way for the two to disagree, and nothing extra is sent to make them agree.
 *
 * **On the GPU, on the thread the frame arrived on.** A camera frame is an OES
 * texture living in the capturer's EGL context, and that context is current on the
 * capture thread when [onFrameCaptured] runs. So the filter is two shader passes
 * into framebuffers of our own: no readback, no copy through the CPU, and no second
 * EGL context to keep in step.
 *
 * 1. **Clean** - the camera frame, smoothed against its neighbours and, where
 *    nothing is moving, averaged with the frame before it. Written into one of two
 *    [History] textures, which is what the next frame is compared with.
 * 2. **Look** - that clean frame, brightened, into the texture sent downstream.
 *
 * Brightness comes after the cleaning, never before, and is kept out of the
 * history: what the next frame is compared with is the camera's own picture, not
 * one that was lifted by however dark the room was a moment ago.
 *
 * **Off is free.** With both settings at zero the frame is passed straight on,
 * untouched, and no GL call is made at all.
 *
 * The camera's own exposure is asked for in [livekit.org.webrtc.TunedCamera2Capturer];
 * what is done here is after the fact, which is why the lift is small and kept off
 * the shadows.
 */
class CameraFilter : VideoProcessor {

    private var sink: VideoSink? = null

    /** The shader programs, built on the capture thread the first time one is needed. */
    private var cleanOes: Program? = null
    private var cleanFlat: Program? = null
    private var lookProgram: Program? = null

    /**
     * Somewhere to draw, more than one.
     *
     * A frame handed downstream is not finished with when `onFrame` returns: the
     * encoder reads it on its own schedule. Drawing the next frame into the same
     * texture would rewrite a picture somebody is still reading, which looks like
     * tearing or a flash of the wrong frame. Each slot is taken when it is drawn
     * into and given back when the frame it belongs to is released.
     */
    private var slots = Array(SLOTS) { Slot() }

    /** The last clean frame and the one being written - see [History]. */
    private var history = History()

    /**
     * The GL context everything above was made in.
     *
     * This filter lives as long as the process - one for every call - but each
     * call's capturer brings an EGL context of its own, and a texture or a
     * framebuffer is a number that only means something inside the context that
     * made it. The slots were made once and kept: from the second call on they
     * held the first call's numbers, and `setSize` at an unchanged size does
     * nothing, so nothing ever noticed. The filter drew into a framebuffer that
     * did not exist and handed downstream a texture name that, in the new
     * context, was nothing or somebody else's. The encoder reading it raised a GL
     * error inside native code, and WebRTC answers that by aborting the process:
     * the SIGABRT Sentry caught here.
     *
     * So every frame checks which context is current, and a different one means
     * building afresh. The same one means these are still ours: see [adopt].
     */
    private var madeIn: EGLContext? = null

    /**
     * The thread [madeIn] is current on: the only one these objects may be deleted
     * from. Also half of what says a context is the same one - a new context can be
     * given a dead one's handle, but it comes with a capture thread of its own.
     */
    @Volatile
    private var owner: Handler? = null

    /** Passes in this context that ended in a GL error. Reset with the context. */
    private var failures = 0

    /** Set when the capturer stops; the next frame, on its own thread, starts over. */
    @Volatile
    private var stale = true

    private val quad: FloatBuffer = floats(
        // x, y, u, v - a triangle strip covering the whole target
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f
    )

    private val texMatrix = FloatArray(16)

    override fun setSink(sink: VideoSink?) {
        this.sink = sink
    }

    override fun onCapturerStarted(success: Boolean) = Unit

    override fun onCapturerStopped() {
        // Marked, so the next frame has no frame from before the stop to blend.
        stale = true
        // This runs on whatever thread stopped the capturer, and GL objects belong
        // to the thread whose context made them - so they are deleted over there.
        // Left alone they outlived the stop: the camera going off and on keeps its
        // context, and a track let go shares its textures with the whole call.
        // Posted and never waited for: the caller holds the video source's lock,
        // and the capture thread may be waiting on that very lock.
        val on = owner ?: return
        if (on.looper === Looper.myLooper()) releaseIfOurs() else on.post { releaseIfOurs() }
    }

    /** On the [owner] thread: deletes what is held, if its context is still current there. */
    private fun releaseIfOurs() {
        val current = EGL14.eglGetCurrentContext()
        if (current == null || current == EGL14.EGL_NO_CONTEXT || current != madeIn) return
        releaseHeld()
    }

    /**
     * Deletes every GL object held. Only in the context that made them, on its
     * thread; each is made again when next needed.
     *
     * Except a slot still lent to a frame in flight: somebody is reading it. It
     * stays in [slots] and is drawn into again once given back, so it is not lost.
     */
    private fun releaseHeld() {
        listOfNotNull(cleanOes, cleanFlat, lookProgram).forEach { GLES20.glDeleteProgram(it.id) }
        cleanOes = null
        cleanFlat = null
        lookProgram = null
        slots.forEach { it.release() }
        history.release()
    }

    /**
     * Starts again in the context that is current.
     *
     * **The same one** - the camera went off and on again - and everything held is
     * still good, so it is kept. Only the frame before is forgotten: it is from
     * before the stop. Dropping the objects here instead leaked them, several
     * megabytes every time the camera was switched.
     *
     * **A different one**, and every GL object is forgotten, not deleted: their
     * names belong to a context that is gone, and in this one the same numbers may
     * name objects that are not ours - deleting them would delete the camera's own
     * texture. A slot still lent to a frame in flight is simply dropped; its frame
     * gives it back to nobody when released.
     */
    private fun adopt(context: EGLContext) {
        val here = Looper.myLooper()
        if (context == madeIn && owner != null && owner?.looper === here) {
            history.forget()
            stale = false
            return
        }
        cleanOes = null
        cleanFlat = null
        lookProgram = null
        slots = Array(SLOTS) { Slot() }
        history = History()
        failures = 0
        madeIn = context
        owner = here?.let { Handler(it) }
        stale = false
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val out = sink ?: return
        val buffer = frame.buffer

        // Nothing asked for, or a frame this cannot work on (an I420 buffer from a
        // software capturer). Either way it goes on untouched rather than being
        // dropped - a filter that loses frames is worse than no filter. The frame
        // before is no longer one this filter made, so it is not blended with.
        if (CameraLook.off || buffer !is TextureBufferImpl) {
            history.forget()
            out.onFrame(frame)
            return
        }

        val filtered = runCatching { draw(buffer, frame.rotation, frame.timestampNs) }.getOrElse {
            Log.w(TAG, "Filter failed; sending the frame as it came", it)
            history.forget()
            null
        }
        if (filtered == null) {
            out.onFrame(frame)
            return
        }
        // Handed on, and then **let go of**.
        //
        // A buffer is born holding one reference - this side's - and anything
        // downstream that wants to keep the frame takes its own. Not releasing
        // ours left the count permanently above zero, so the release callback
        // never ran and the slot it was drawn into was never given back. With
        // three slots that is three filtered frames and then nothing: from the
        // fourth frame on, [draw] found no free slot, returned null, and every
        // frame went through untouched. The filter was not broken, it was
        // starved - and what it looked like from outside was brightness and
        // smoothing that simply did nothing.
        //
        // The frame that came in is not touched: the capturer owns that one.
        val sent = VideoFrame(filtered, frame.rotation, frame.timestampNs)
        out.onFrame(sent)
        sent.release()
    }

    private fun draw(buffer: TextureBufferImpl, rotation: Int, timestampNs: Long): VideoFrame.Buffer? {
        val width = buffer.width
        val height = buffer.height
        if (width <= 0 || height <= 0) return null

        // No context current is no GL at all: pass the frame through untouched.
        val current = EGL14.eglGetCurrentContext()
        if (current == null || current == EGL14.EGL_NO_CONTEXT) return null
        if (stale || current != madeIn) adopt(current)
        // A context where the pass keeps failing gets no more attempts: rebuilding
        // the shaders every frame to fail again would cost more than the filter is
        // worth. Plain frames until the next context.
        if (failures >= MAX_FAILURES) return null

        // Errors left over from whoever drew last on this thread - the camera's
        // own texture update - are theirs, not ours. Cleared so the check after
        // drawing reads only what this pass did. Bounded: a context that is lost
        // reports an error for ever.
        for (attempt in 0 until MAX_STALE_ERRORS) {
            if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
        }

        val oes = buffer.type == VideoFrame.TextureBuffer.Type.OES
        val clean = cleanProgram(oes) ?: return null
        val look = lookPass() ?: return null
        val slot = slots.firstOrNull { it.free } ?: return null
        val target = slot.take(width, height)

        // The capturer's transform matrix says how the texture is laid out - which
        // way up, and whether it is mirrored. Applied in the clean pass, so the
        // picture that leaves it is the right way round and everything after it
        // needs no matrix of its own.
        matrixFrom(buffer.transformMatrix)

        // The frame before, if it is one this frame can be compared with: same
        // size, same camera, same way up, and only just before it.
        val previous = history.previousFor(width, height, texMatrix, rotation, timestampNs)
        // Given back if this throws: a slot nobody returns is never drawn into again.
        val work = runCatching { history.next(width, height) }.getOrElse {
            slot.give()
            throw it
        }

        /* -- pass 1: clean, into the history ---------------------------------- */
        if (!bindTarget(work.frameBufferId)) {
            slot.give()
            history.forget()
            return null
        }
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(clean.id)

        val cameraTarget =
            if (oes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(cameraTarget, buffer.textureId)
        GLES20.glTexParameteri(cameraTarget, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(cameraTarget, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(cameraTarget, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(cameraTarget, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glUniform1i(clean.texture, 0)

        // The frame before on a unit of its own: an OES and a 2D texture on one
        // unit is something some drivers get wrong.
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previous?.textureId ?: 0)
        GLES20.glUniform1i(clean.previous, 1)
        GLES20.glUniform1f(clean.hasPrevious, if (previous != null) 1f else 0f)

        GLES20.glUniformMatrix4fv(clean.matrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(clean.texel, 1f / width, 1f / height)
        GLES20.glUniform1f(clean.smooth, CameraLook.smoothNow)
        drawQuad(clean)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(cameraTarget, 0)

        /* -- pass 2: look, into the frame sent on ---------------------------- */
        if (!bindTarget(target.frameBufferId)) {
            slot.give()
            history.forget()
            return null
        }
        GLES20.glUseProgram(look.id)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, work.textureId)
        GLES20.glUniform1i(look.texture, 0)
        GLES20.glUniformMatrix4fv(look.matrix, 1, false, IDENTITY, 0)
        GLES20.glUniform1f(look.brightness, CameraLook.brightnessNow)
        drawQuad(look)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        // Anything this pass got wrong, the original frame is sent instead.
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) {
            Log.w(TAG, "Filter pass failed with GL error $error; sending the frame as it came")
            failures++
            // Ours, and made in this very context, so deleted rather than left to
            // the context: the next frame makes a fresh set.
            slot.give()
            releaseHeld()
            return null
        }
        history.commit()

        // The output is a plain RGB texture the right way up, so its own transform
        // is the identity - the input's matrix was spent in the clean pass.
        return TextureBufferImpl(
            width,
            height,
            VideoFrame.TextureBuffer.Type.RGB,
            target.textureId,
            Matrix(),
            buffer.toI420Handler,
            buffer.yuvConverter,
            Runnable { slot.give() }
        )
    }

    /**
     * Binds [frameBufferId] to draw into, and says whether it can be.
     *
     * A framebuffer that is not complete cannot be drawn into, and a texture that
     * was not drawn into must not go downstream: the original frame goes instead.
     * Cheaper than a crash in the encoder, which is where a bad texture would
     * otherwise be found.
     */
    private fun bindTarget(frameBufferId: Int): Boolean {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frameBufferId)
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return false
        }
        return true
    }

    private fun drawQuad(program: Program) {
        quad.position(0)
        GLES20.glVertexAttribPointer(program.position, 2, GLES20.GL_FLOAT, false, STRIDE, quad)
        GLES20.glEnableVertexAttribArray(program.position)
        quad.position(2)
        GLES20.glVertexAttribPointer(program.coords, 2, GLES20.GL_FLOAT, false, STRIDE, quad)
        GLES20.glEnableVertexAttribArray(program.coords)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(program.position)
        GLES20.glDisableVertexAttribArray(program.coords)
    }

    private fun cleanProgram(oes: Boolean): Program? {
        val held = if (oes) cleanOes else cleanFlat
        if (held != null) return held
        val built = Program.build((if (oes) OES_HEADER else FLAT_HEADER) + CLEAN_FRAGMENT) ?: return null
        if (oes) cleanOes = built else cleanFlat = built
        return built
    }

    private fun lookPass(): Program? {
        lookProgram?.let { return it }
        return Program.build(FLAT_HEADER + LOOK_FRAGMENT)?.also { lookProgram = it }
    }

    /** Android's 3x3 affine matrix, as the 4x4 the shader multiplies by. */
    private fun matrixFrom(source: Matrix) {
        val values = FloatArray(9)
        source.getValues(values)
        texMatrix[0] = values[0]
        texMatrix[1] = values[3]
        texMatrix[2] = 0f
        texMatrix[3] = values[6]
        texMatrix[4] = values[1]
        texMatrix[5] = values[4]
        texMatrix[6] = 0f
        texMatrix[7] = values[7]
        texMatrix[8] = 0f
        texMatrix[9] = 0f
        texMatrix[10] = 1f
        texMatrix[11] = 0f
        texMatrix[12] = values[2]
        texMatrix[13] = values[5]
        texMatrix[14] = 0f
        texMatrix[15] = values[8]
    }

    /** One place to draw into, and whether anybody is still reading it. */
    private class Slot {
        private val buffer = GlTextureFrameBuffer(GLES20.GL_RGBA)

        @Volatile
        var free = true
            private set

        fun take(width: Int, height: Int): GlTextureFrameBuffer {
            // Taken only once it has its size: `setSize` can throw.
            buffer.setSize(width, height)
            free = false
            return buffer
        }

        /** Called when the frame drawn here is released, from whichever thread. */
        fun give() {
            free = true
        }

        /**
         * Deletes the texture, unless a frame still has it. Only in the context that
         * made it, on its thread - which is also the only one that [take]s.
         */
        fun release() {
            if (free) buffer.release()
        }
    }

    /**
     * The clean frame before this one, and somewhere to write this one: two
     * textures, used in turn.
     *
     * Only this filter ever reads or writes them, and only on the capture thread,
     * so unlike the [Slot]s there is nobody downstream to wait for. Made lazily by
     * `setSize` on first use and reused after; a new size reallocates in place.
     *
     * A frame is only blended with the one before if they are the same picture of
     * the same scene: same size, same transform (a flip to the other camera
     * changes the mirroring), same rotation, and no more than [MAX_GAP_NS] apart
     * (a flip, a pause or a dropped run of frames leaves a gap). Anything else
     * starts the history again, so nothing stale is ever blended in.
     */
    private class History {
        private val frames = arrayOf(GlTextureFrameBuffer(GLES20.GL_RGBA), GlTextureFrameBuffer(GLES20.GL_RGBA))
        private var last = 0
        private var valid = false
        private var width = 0
        private var height = 0
        private var rotation = -1
        private var lastNs = 0L
        private val matrix = FloatArray(16)

        fun previousFor(width: Int, height: Int, matrix: FloatArray, rotation: Int, timestampNs: Long): GlTextureFrameBuffer? {
            val gap = timestampNs - lastNs
            val same = valid &&
                width == this.width && height == this.height &&
                rotation == this.rotation &&
                gap in 1..MAX_GAP_NS &&
                matrix.contentEquals(this.matrix)
            this.width = width
            this.height = height
            this.rotation = rotation
            this.lastNs = timestampNs
            matrix.copyInto(this.matrix)
            if (!same) valid = false
            return if (same) frames[last] else null
        }

        fun next(width: Int, height: Int): GlTextureFrameBuffer =
            frames[1 - last].also { it.setSize(width, height) }

        /** The frame just written is the one the next frame is compared with. */
        fun commit() {
            last = 1 - last
            valid = true
        }

        fun forget() {
            valid = false
        }

        /** Deletes both textures. Only in the context that made them, on its thread. */
        fun release() {
            valid = false
            frames.forEach { runCatching { it.release() } }
        }
    }

    private class Program(
        val id: Int,
        val position: Int,
        val coords: Int,
        val texture: Int,
        val matrix: Int,
        val texel: Int,
        val brightness: Int,
        val smooth: Int,
        val previous: Int,
        val hasPrevious: Int
    ) {
        companion object {
            /** -1 for a uniform a shader does not have, which GL quietly ignores. */
            fun build(fragmentSource: String): Program? {
                val vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX) ?: return null
                val fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource) ?: run {
                    GLES20.glDeleteShader(vertex)
                    return null
                }
                val id = GLES20.glCreateProgram()
                GLES20.glAttachShader(id, vertex)
                GLES20.glAttachShader(id, fragment)
                GLES20.glLinkProgram(id)
                val linked = IntArray(1)
                GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, linked, 0)
                GLES20.glDeleteShader(vertex)
                GLES20.glDeleteShader(fragment)
                if (linked[0] == 0) {
                    Log.w(TAG, "Filter program did not link: " + GLES20.glGetProgramInfoLog(id))
                    GLES20.glDeleteProgram(id)
                    return null
                }
                return Program(
                    id = id,
                    position = GLES20.glGetAttribLocation(id, "aPosition"),
                    coords = GLES20.glGetAttribLocation(id, "aCoords"),
                    texture = GLES20.glGetUniformLocation(id, "uTexture"),
                    matrix = GLES20.glGetUniformLocation(id, "uMatrix"),
                    texel = GLES20.glGetUniformLocation(id, "uTexel"),
                    brightness = GLES20.glGetUniformLocation(id, "uBrightness"),
                    smooth = GLES20.glGetUniformLocation(id, "uSmooth"),
                    previous = GLES20.glGetUniformLocation(id, "uPrevious"),
                    hasPrevious = GLES20.glGetUniformLocation(id, "uHasPrevious")
                )
            }

            private fun compile(type: Int, source: String): Int? {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) {
                    Log.w(TAG, "Filter shader: " + GLES20.glGetShaderInfoLog(shader))
                    GLES20.glDeleteShader(shader)
                    return null
                }
                return shader
            }
        }
    }

    private companion object {
        const val TAG = "CameraFilter"

        /** Failed passes in one context before the filter stands aside in it. */
        const val MAX_FAILURES = 3

        /** How many leftover GL errors are cleared before a pass, at most. */
        const val MAX_STALE_ERRORS = 8

        /** Three is enough for a frame in the encoder and one being drawn. */
        const val SLOTS = 3
        const val STRIDE = 4 * 4

        /**
         * The longest gap between two frames that are still blended: a few frames
         * at the slowest 15 fps. A longer one is a flip, a pause, or a stall.
         */
        const val MAX_GAP_NS = 250_000_000L

        val IDENTITY = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

        /** vCoords reads the camera through its transform; vPlain reads our own upright textures. */
        val VERTEX = """
            attribute vec2 aPosition;
            attribute vec2 aCoords;
            uniform mat4 uMatrix;
            varying vec2 vCoords;
            varying vec2 vPlain;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vCoords = (uMatrix * vec4(aCoords, 0.0, 1.0)).xy;
                vPlain = aCoords;
            }
        """.trimIndent()

        val OES_HEADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
        """.trimIndent() + "\n"

        val FLAT_HEADER = """
            precision mediump float;
            uniform sampler2D uTexture;
        """.trimIndent() + "\n"

        /**
         * The clean pass: smoothing, then the frame before where nothing moved.
         *
         * **Smoothing** is a ring of eight samples around each pixel, weighted
         * down where the colour differs - a cheap stand-in for a bilateral blur.
         * The weighting is what keeps it from turning a face into a smear: edges,
         * eyes and the line of the lips differ sharply from their neighbours and
         * so keep most of their own colour, while skin, which varies slowly,
         * averages with what is next to it. The range is tighter in bright parts
         * of the picture, where detail is real, and wider in the mid-tones and
         * shadows, where most of what differs is noise.
         *
         * **Temporal**: low-light grain is different in every frame, so a still
         * wall shimmers - and the encoder, which cannot predict noise, spends its
         * bits on it and lets it flicker. Blending each pixel with the same pixel
         * of the clean frame before steadies it. Only where the two agree, so
         * anything moving - a face, a hand - takes nothing from the frame before
         * and leaves no ghost; and more in the dark, where the grain is, up to
         * half. Compared against the smoothed colour, not the raw one, so grain
         * is not itself mistaken for movement.
         */
        val CLEAN_FRAGMENT = """
            varying vec2 vCoords;
            varying vec2 vPlain;
            uniform vec2 uTexel;
            uniform float uSmooth;
            uniform sampler2D uPrevious;
            uniform float uHasPrevious;

            void main() {
                vec3 centre = texture2D(uTexture, vCoords).rgb;
                float luma = dot(centre, vec3(0.299, 0.587, 0.114));
                vec3 colour = centre;

                if (uSmooth > 0.01) {
                    vec2 r = uTexel * 2.0;
                    float range = mix(0.22, 0.12, smoothstep(0.45, 0.85, luma));
                    vec3 sum = centre;
                    float weight = 1.0;
                    vec3 s;
                    float w;

                    s = texture2D(uTexture, vCoords + vec2(-r.x, -r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(0.0, -r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(r.x, -r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(-r.x, 0.0)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(r.x, 0.0)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(-r.x, r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(0.0, r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;
                    s = texture2D(uTexture, vCoords + vec2(r.x, r.y)).rgb;
                    w = 1.0 - smoothstep(0.0, range, distance(s, centre)); sum += s * w; weight += w;

                    colour = mix(centre, sum / weight, uSmooth);
                }

                if (uHasPrevious > 0.5) {
                    vec3 previous = texture2D(uPrevious, vPlain).rgb;
                    float diff = length(colour - previous);
                    float still = 1.0 - smoothstep(0.03, 0.12, diff);
                    float dark = 1.0 - smoothstep(0.15, 0.55, luma);
                    // 0.15 on a still bright pixel, 0.5 on a still dark one,
                    // nothing at all on one that moved.
                    float k = still * (0.15 + 0.35 * dark);
                    colour = mix(colour, previous, k);
                }
                gl_FragColor = vec4(colour, 1.0);
            }
        """.trimIndent()

        /**
         * The look pass: brightness, on the clean frame.
         *
         * Mid-tones up, black point held: `c + m*c*(1 - c)` is zero at black and
         * white and largest in the middle. On its own that still steepened the
         * near-blacks - about 1.45x at the old full lift - which is the shadows'
         * grain made bigger. So the lift is also faded out below a luma of 0.30
         * and gone below 0.08: a dark background and dark hair stay as they were,
         * quiet, while a face in the mid-tones still comes up.
         *
         * No contrast boost. It used to add 9% at full lift, and contrast is a
         * multiplier on every difference - grain included. The lift only runs in
         * a dim room now, which is exactly where that hurt most.
         */
        val LOOK_FRAGMENT = """
            varying vec2 vPlain;
            uniform float uBrightness;

            void main() {
                vec3 colour = texture2D(uTexture, vPlain).rgb;
                if (uBrightness > 0.01) {
                    float luma = dot(colour, vec3(0.299, 0.587, 0.114));
                    float guard = smoothstep(0.08, 0.30, luma);
                    colour = colour + (uBrightness * 1.08 * guard) * colour * (1.0 - colour);
                    // A touch warmer as it lifts: lifted skin under a dim bulb
                    // reads grey-green otherwise.
                    colour.r *= 1.0 + uBrightness * 0.03 * guard;
                    colour.b *= 1.0 - uBrightness * 0.03 * guard;
                }
                gl_FragColor = vec4(clamp(colour, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        fun floats(vararg values: Float): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(values)
                    position(0)
                }
    }
}
