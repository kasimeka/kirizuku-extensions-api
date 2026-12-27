package moe.shizuku.manager.ext.api

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Bytes that the host has for an extension, which Lua only holds by number: they go from where they
 * come from to where the extension sends them without passing through its memory.
 */
class ByteStreams : AutoCloseable {
    private val open = mutableMapOf<Int, InputStream>()
    private var nextId = 1
    private var isClosed = false

    /** Null, with [stream] closed, when [OPEN_MAX] are open or the extension is gone. */
    @Synchronized
    fun add(stream: InputStream): Int? {
        if (isClosed || open.size >= OPEN_MAX) {
            stream.close()
            return null
        }
        return nextId++.also { open[it] = stream }
    }

    /** The next bytes, at most [bytesMax] of them; null at the end, where it is closed. */
    @Throws(IOException::class)
    fun read(id: Int, bytesMax: Int): ByteArray? {
        val stream =
            synchronized(this) { open[id] } ?: throw FileNotFoundException("no such stream")
        val buffer = ByteArray(bytesMax)
        val count = stream.readNBytesInto(buffer)
        if (count == 0) take(id)?.close()
        return if (count == 0) null else buffer.copyOf(count)
    }

    /** Hands one over to be read to its end and closed: each is read once. */
    @Synchronized fun take(id: Int): InputStream? = open.remove(id)

    @Synchronized
    override fun close() {
        isClosed = true
        open.values.forEach { stream ->
            val _ = runCatching { stream.close() }
        }
        open.clear()
    }

    companion object {
        const val OPEN_MAX = 4
    }
}

/** Fills [buffer] as far as the stream goes, and says how far. */
internal fun InputStream.readNBytesInto(buffer: ByteArray): Int {
    var filled = 0
    while (filled < buffer.size) {
        val count = read(buffer, filled, buffer.size - filled)
        if (count < 0) break
        filled += count
    }
    return filled
}
