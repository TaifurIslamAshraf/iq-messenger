package com.iqsocial.iq_message.data.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

/** Moving an MP4's index to the front, without losing track of what it points at. */
class Mp4FastStartTest {

    @get:Rule
    val dir = TemporaryFolder()

    private fun box(type: String, body: ByteArray, wide: Boolean = false): ByteArray =
        ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).run {
                if (wide) writeInt(1) else writeInt(8 + body.size)
                write(type.toByteArray(Charsets.ISO_8859_1))
                if (wide) writeLong(16L + body.size)
                write(body)
            }
        }.toByteArray()

    private fun table(offsets: List<Long>, wide: Boolean): ByteArray =
        box(if (wide) "co64" else "stco", ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).run {
                writeInt(0)
                writeInt(offsets.size)
                offsets.forEach { if (wide) writeLong(it) else writeInt(it.toInt()) }
            }
        }.toByteArray())

    private fun moov(vararg tables: ByteArray): ByteArray =
        box("moov", box("mvhd", ByteArray(20)) + tables.fold(ByteArray(0)) { all, t ->
            all + box("trak", box("mdia", box("minf", box("stbl", box("stsz", ByteArray(12)) + t))))
        })

    /** Reads the offsets back out, by looking for the tables. */
    private fun offsets(file: ByteArray): List<Long> {
        val b = ByteBuffer.wrap(file)
        val out = ArrayList<Long>()
        for (i in 4 until file.size - 12) {
            val type = String(file, i, 4, Charsets.ISO_8859_1)
            if (type != "stco" && type != "co64") continue
            repeat(b.getInt(i + 8)) {
                out += if (type == "co64") b.getLong(i + 12 + it * 8) else b.getInt(i + 12 + it * 4).toLong()
            }
        }
        return out
    }

    private val ftyp = box("ftyp", "isom0000".toByteArray())

    private fun check(wideData: Boolean) {
        val media = ByteArray(64) { (it + 1).toByte() }
        val first = ftyp.size + if (wideData) 16L else 8L
        val points = listOf(first, first + 20)
        val more = listOf(first + 40)
        val file = File(dir.root, "v.mp4")
        file.writeBytes(ftyp + box("mdat", media, wideData) + moov(table(points, false), table(more, true)))
        val before = file.readBytes()
        val wanted = (points + more).map { before[it.toInt()] }

        assertEquals(Mp4FastStart.Result.MOVED, Mp4FastStart.ensure(file, File(dir.root, "t")))

        val after = file.readBytes()
        assertEquals("not a byte more or less", before.size, after.size)
        assertEquals(true, Mp4FastStart.isFast(file))
        assertEquals("every pointer finds what it did before", wanted, offsets(after).map { after[it.toInt()] })
        assertEquals(Mp4FastStart.Result.ALREADY, Mp4FastStart.ensure(file, File(dir.root, "t")))
        assertArrayEquals(after, file.readBytes())
    }

    @Test
    fun `an index at the end is moved and still points at the same bytes`() = check(wideData = false)

    @Test
    fun `the same with the long header Media3 writes`() = check(wideData = true)

    @Test
    fun `a file that is not an mp4 is left alone`() {
        val file = File(dir.root, "x").apply { writeBytes(ByteArray(100) { 7 }) }
        val before = file.readBytes()
        assertNull(Mp4FastStart.isFast(file))
        assertEquals(Mp4FastStart.Result.LEFT, Mp4FastStart.ensure(file, File(dir.root, "t")))
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `a damaged index is left alone, with nothing left behind`() {
        val bad = box("moov", box("trak", box("stco", ByteArray(4))))
        val file = File(dir.root, "b").apply { writeBytes(ftyp + box("mdat", ByteArray(32)) + bad) }
        val before = file.readBytes()
        assertEquals(Mp4FastStart.Result.LEFT, Mp4FastStart.ensure(file, File(dir.root, "t")))
        assertArrayEquals(before, file.readBytes())
        assertTrue(!File(dir.root, "t").exists())
    }
}
