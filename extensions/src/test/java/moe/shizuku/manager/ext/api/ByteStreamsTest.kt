package moe.shizuku.manager.ext.api

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ByteStreamsTest {
    private class Bytes : ByteArrayInputStream(byteArrayOf(1)) {
        var isClosed = false

        override fun close() {
            isClosed = true
        }
    }

    /** Gives one byte at a time, as a pipe may. */
    private class Slow(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1))
    }

    @Test
    fun `a stream is handed over once`() {
        val streams = ByteStreams()
        val bytes: InputStream = Bytes()
        val id = requireNotNull(streams.add(bytes))

        assertEquals(bytes, streams.take(id))
        assertNull(streams.take(id))
    }

    @Test
    fun `what is left open is closed with the extension, and what was handed over is not`() {
        val streams = ByteStreams()
        val handedOver = Bytes()
        val left = Bytes()
        streams.take(requireNotNull(streams.add(handedOver)))
        streams.add(left)

        streams.close()

        assertEquals(listOf(false, true), listOf(handedOver.isClosed, left.isClosed))
    }

    @Test
    fun `is read in pieces to its end, where it closes`() {
        val streams = ByteStreams()
        val bytes = Slow(byteArrayOf(1, 2, 3, 4, 5))
        val id = requireNotNull(streams.add(bytes))

        val pieces = generateSequence { streams.read(id, 2)?.toList() }.toList()

        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3, 4), listOf<Byte>(5)), pieces)
        assertThrows(IOException::class.java) { streams.read(id, 2) }
    }

    @Test
    fun `one too many, or one that comes too late, is closed at once`() {
        val streams = ByteStreams()
        repeat(ByteStreams.OPEN_MAX) { streams.add(Bytes()) }
        val tooMany = Bytes()
        assertNull(streams.add(tooMany))
        streams.close()
        val late = Bytes()
        assertNull(streams.add(late))

        assertEquals(listOf(true, true), listOf(tooMany.isClosed, late.isClosed))
    }
}
