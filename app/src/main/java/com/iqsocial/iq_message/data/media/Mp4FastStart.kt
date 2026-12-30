package com.iqsocial.iq_message.data.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Makes sure an MP4 can start playing before all of it has arrived.
 *
 * An MP4 keeps its index (`moov`) apart from its pictures and sound (`mdat`), and a
 * player can show nothing until it has the index. With the index at the end, whoever
 * receives the video waits for the whole file first.
 *
 * Media3's own muxer tries to put it in front, and says in its documentation that it
 * does not promise to: it keeps 400,000 bytes free for the index, and a video whose
 * index outgrows that has it written at the end after all. A video that was never
 * re-encoded is laid out however the camera left it, which is nearly always index
 * last. So the finished file is looked at, whichever way it was made, and the index
 * is moved here when it is in the wrong place.
 *
 * Nothing is re-encoded and the size does not change by a byte: the same boxes in
 * another order, with the index's own pointers into the file moved along.
 */
internal object Mp4FastStart {

    enum class Result(val label: String) {
        ALREADY("already in front"),
        MOVED("moved to the front"),
        /** Not an MP4 this understands. Left exactly as it was. */
        LEFT("left as it was")
    }

    private class Box(val type: String, val start: Long, val size: Long) {
        val end get() = start + size
    }

    /** Whether the index comes before the pictures. Null when [file] is not such a file. */
    fun isFast(file: File): Boolean? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val boxes = topLevel(f)
            val index = boxes.indexOfFirst { it.type == "moov" }
            val data = boxes.indexOfFirst { it.type == "mdat" }
            if (index < 0 || data < 0) null else index < data
        }
    }.getOrNull()

    /**
     * Puts the index of [file] in front, going through [temp].
     *
     * [file] is only replaced by a copy that is whole and in the right order. On any
     * failure - no room, a layout this does not know - it is left untouched: a video
     * that starts late is still a video.
     */
    fun ensure(file: File, temp: File): Result {
        when (isFast(file)) {
            true -> return Result.ALREADY
            null -> return Result.LEFT
            false -> Unit
        }
        return try {
            val size = file.length()
            if (rewrite(file, temp) && temp.length() == size && isFast(temp) == true) {
                if (!temp.renameTo(file)) return Result.LEFT
                Result.MOVED
            } else {
                Result.LEFT
            }
        } catch (e: Exception) {
            Result.LEFT
        } finally {
            temp.delete()
        }
    }

    private fun rewrite(file: File, temp: File): Boolean = RandomAccessFile(file, "r").use { from ->
        val boxes = topLevel(from)
        val index = boxes.single { it.type == "moov" }
        val into = boxes.first { it.type == "mdat" }.start
        // Far more than the index of any video this app sends.
        if (index.size > MAX_INDEX) return false

        val moov = ByteArray(index.size.toInt())
        from.seek(index.start)
        from.readFully(moov)
        // Everything between its new place and its old one is pushed back by its size.
        if (!shift(ByteBuffer.wrap(moov), 0, moov.size, into until index.start, index.size)) return false

        temp.outputStream().use { out ->
            val source = from.channel
            fun copy(start: Long, end: Long) {
                var at = start
                while (at < end) {
                    val n = source.transferTo(at, end - at, out.channel)
                    check(n > 0) { "The file ended early" }
                    at += n
                }
            }
            copy(0, into)
            out.write(moov)
            copy(into, index.start)
            copy(index.end, file.length())
            out.fd.sync()
        }
        true
    }

    /** The boxes at the top of the file, which have to account for every byte of it. */
    private fun topLevel(f: RandomAccessFile): List<Box> {
        val length = f.length()
        val out = ArrayList<Box>()
        var at = 0L
        while (at < length) {
            require(length - at >= 8) { "Not a whole box" }
            f.seek(at)
            var size = f.readInt().toLong() and 0xFFFFFFFFL
            val name = ByteArray(4).also(f::readFully)
            var header = 8L
            if (size == 1L) {
                size = f.readLong()
                header = 16L
            } else if (size == 0L) {
                size = length - at
            }
            require(size >= header && size <= length - at) { "Not a box" }
            out += Box(String(name, Charsets.ISO_8859_1), at, size)
            at += size
        }
        return out
    }

    /**
     * Adds [by] to every pointer in the index that points into [moved].
     *
     * The pointers are one table per track, `stco` with 32 bits each or `co64` with
     * 64. False when there is something here that cannot be moved safely.
     */
    private fun shift(b: ByteBuffer, from: Int, to: Int, moved: LongRange, by: Long): Boolean {
        var at = from
        while (at < to) {
            if (to - at < 8) return false
            val size = b.getInt(at)
            if (size < 8 || size > to - at) return false
            val type = String(ByteArray(4) { b.get(at + 4 + it) }, Charsets.ISO_8859_1)
            val body = at + 8
            when (type) {
                "moov", "trak", "mdia", "minf", "stbl" ->
                    if (!shift(b, body, at + size, moved, by)) return false

                // A compressed index: its pointers cannot be reached.
                "cmov" -> return false

                "stco", "co64" -> {
                    val wide = type == "co64"
                    val width = if (wide) 8 else 4
                    if (size < 16) return false
                    val count = b.getInt(body + 4)
                    if (count < 0 || count.toLong() * width > size - 16) return false
                    for (i in 0 until count) {
                        val p = body + 8 + i * width
                        val old = if (wide) b.getLong(p) else b.getInt(p).toLong() and 0xFFFFFFFFL
                        if (old !in moved) continue
                        val new = old + by
                        if (wide) {
                            b.putLong(p, new)
                        } else {
                            if (new > 0xFFFFFFFFL) return false
                            b.putInt(p, new.toInt())
                        }
                    }
                }
            }
            at += size
        }
        return true
    }

    private const val MAX_INDEX = 64L * 1024 * 1024
}
