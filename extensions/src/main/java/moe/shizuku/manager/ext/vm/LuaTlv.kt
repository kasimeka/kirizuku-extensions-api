package moe.shizuku.manager.ext.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets

/** Binary TLV codec matching `manager/src/main/rust/lua/cshim/kiri_lua_shim.c` byte-for-byte. */
object LuaTlv {
    private const val TAG_NIL: Int = 0
    private const val TAG_FALSE: Int = 1
    private const val TAG_TRUE: Int = 2
    private const val TAG_INT64: Int = 3
    private const val TAG_F64: Int = 4
    private const val TAG_STR: Int = 5
    private const val TAG_BYTES: Int = 6
    private const val TAG_ARRAY: Int = 7
    private const val TAG_MAP: Int = 8

    const val DEPTH_MAX: Int = 32
    const val NODES_MAX: Int = 262_144
    const val BYTES_MAX: Int = 8 * 1024 * 1024

    private const val INT64_BYTES: Int = 8
    private const val UINT32_BYTES: Int = 4
    private const val BYTE_MASK: Int = 0xFF
    private const val BYTES_AT_FIRST: Int = 1024

    class CodecException(message: String) : IllegalArgumentException(message)

    fun encode(value: LuaValue): ByteArray {
        val out = Writer()
        val counter = Counter()
        writeValue(out, value, counter, depth = 0)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): LuaValue {
        if (bytes.size > BYTES_MAX) {
            throw CodecException("TLV payload exceeds $BYTES_MAX bytes")
        }
        val reader = Reader(bytes)
        val counter = Counter()
        val value = readValue(reader, counter, depth = 0)
        if (reader.remaining() != 0) {
            throw CodecException("trailing ${reader.remaining()} bytes in TLV payload")
        }
        return value
    }

    private class Counter {
        var nodes: Int = 0

        fun next() {
            nodes++
            if (nodes > NODES_MAX) {
                throw CodecException("TLV node count exceeds $NODES_MAX")
            }
        }
    }

    private class Writer {
        private var buffer: ByteBuffer =
            ByteBuffer.allocate(BYTES_AT_FIRST).order(ByteOrder.LITTLE_ENDIAN)

        /** The buffer with room for [extra] more bytes. */
        private fun roomFor(extra: Int): ByteBuffer {
            val used = buffer.position()
            if (extra > BYTES_MAX - used)
                throw CodecException("TLV payload exceeds $BYTES_MAX bytes")
            if (extra > buffer.remaining()) {
                val size = maxOf(buffer.capacity() * 2, used + extra).coerceAtMost(BYTES_MAX)
                val larger = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
                buffer = larger.put(buffer.array(), 0, used)
            }
            return buffer
        }

        fun tag(tag: Int) {
            val _ = roomFor(1).put(tag.toByte())
        }

        fun tagged(tag: Int, value: Long) {
            val _ = roomFor(1 + INT64_BYTES).put(tag.toByte()).putLong(value)
        }

        fun tagged(tag: Int, count: Int) {
            val _ = roomFor(1 + UINT32_BYTES).put(tag.toByte()).putInt(count)
        }

        fun tagged(tag: Int, bytes: ByteArray) {
            val _ =
                roomFor(1 + UINT32_BYTES + bytes.size)
                    .put(tag.toByte())
                    .putInt(bytes.size)
                    .put(bytes)
        }

        fun text(text: String) = tagged(TAG_STR, text.toByteArray(StandardCharsets.UTF_8))

        fun toByteArray(): ByteArray = buffer.array().copyOf(buffer.position())
    }

    private fun writeValue(
        out: Writer,
        value: LuaValue,
        counter: Counter,
        depth: Int,
    ) {
        if (depth > DEPTH_MAX) {
            throw CodecException("TLV nesting depth exceeds $DEPTH_MAX")
        }
        counter.next()
        when (value) {
            LuaValue.Nil -> out.tag(TAG_NIL)
            is LuaValue.Bool -> out.tag(if (value.value) TAG_TRUE else TAG_FALSE)
            is LuaValue.IntVal -> out.tagged(TAG_INT64, value.value)
            is LuaValue.DoubleVal ->
                out.tagged(TAG_F64, java.lang.Double.doubleToRawLongBits(value.value))
            is LuaValue.Str -> out.text(value.value)
            is LuaValue.Bytes -> out.tagged(TAG_BYTES, value.value)
            is LuaValue.Array -> {
                if (value.items.size > NODES_MAX) {
                    throw CodecException("TLV array exceeds $NODES_MAX items")
                }
                out.tagged(TAG_ARRAY, value.items.size)
                value.items.forEach { writeValue(out, it, counter, depth + 1) }
            }
            is LuaValue.MapVal -> {
                if (value.entries.size > NODES_MAX) {
                    throw CodecException("TLV map exceeds $NODES_MAX entries")
                }
                out.tagged(TAG_MAP, value.entries.size)
                value.entries.forEach { (key, entryVal) ->
                    counter.next()
                    out.text(key)
                    writeValue(out, entryVal, counter, depth + 1)
                }
            }
        }
    }

    private class Reader(data: ByteArray) {
        private val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        private val decoder = StandardCharsets.UTF_8.newDecoder()

        fun remaining(): Int = buffer.remaining()

        private fun require(n: Int) {
            if (n < 0 || remaining() < n) {
                throw CodecException("truncated TLV payload")
            }
        }

        fun readByte(): Int {
            require(1)
            return buffer.get().toInt() and BYTE_MASK
        }

        fun readU32Le(): Int {
            require(UINT32_BYTES)
            return buffer.getInt()
        }

        fun readU64Le(): Long {
            require(INT64_BYTES)
            return buffer.getLong()
        }

        fun readBytes(n: Int): ByteArray {
            require(n)
            return ByteArray(n).also {
                val _ = buffer.get(it)
            }
        }

        /** A string of Lua can hold any bytes, which decoded as text would be lost. */
        fun readTextOrBytes(n: Int): LuaValue {
            require(n)
            val start = buffer.position()
            val end = start + n
            val bytes = buffer.array()
            val text =
                if ((start until end).all { bytes[it] >= 0 }) {
                    String(bytes, start, n, StandardCharsets.ISO_8859_1)
                } else {
                    decoded(bytes, start, n) ?: return LuaValue.Bytes(readBytes(n))
                }
            val _ = buffer.position(end)
            return LuaValue.Str(text)
        }

        private fun decoded(bytes: ByteArray, start: Int, n: Int): String? =
            try {
                decoder.decode(ByteBuffer.wrap(bytes, start, n)).toString()
            } catch (_: CharacterCodingException) {
                null
            }
    }

    private fun readValue(reader: Reader, counter: Counter, depth: Int): LuaValue {
        if (depth > DEPTH_MAX) {
            throw CodecException("TLV nesting depth exceeds $DEPTH_MAX")
        }
        counter.next()
        return when (val tag = reader.readByte()) {
            TAG_NIL -> LuaValue.Nil
            TAG_FALSE -> LuaValue.Bool(false)
            TAG_TRUE -> LuaValue.Bool(true)
            TAG_INT64 -> LuaValue.IntVal(reader.readU64Le())
            TAG_F64 -> LuaValue.DoubleVal(java.lang.Double.longBitsToDouble(reader.readU64Le()))
            TAG_STR -> {
                val len = reader.readU32Le()
                if (len < 0 || len > BYTES_MAX)
                    throw CodecException("TLV string length out of bounds: $len")
                reader.readTextOrBytes(len)
            }
            TAG_BYTES -> {
                val len = reader.readU32Le()
                if (len < 0 || len > BYTES_MAX)
                    throw CodecException("TLV bytes length out of bounds: $len")
                LuaValue.Bytes(reader.readBytes(len))
            }
            TAG_ARRAY -> {
                val count = reader.readU32Le()
                if (count < 0 || count > NODES_MAX)
                    throw CodecException("TLV array count out of bounds: $count")
                val items = ArrayList<LuaValue>(count)
                repeat(count) { items.add(readValue(reader, counter, depth + 1)) }
                LuaValue.Array(items)
            }
            TAG_MAP -> {
                val count = reader.readU32Le()
                if (count < 0 || count > NODES_MAX)
                    throw CodecException("TLV map count out of bounds: $count")
                val map = LinkedHashMap<String, LuaValue>(count)
                repeat(count) {
                    val key = readValue(reader, counter, depth + 1)
                    val value = readValue(reader, counter, depth + 1)
                    val keyStr =
                        when (key) {
                            is LuaValue.Str -> key.value
                            is LuaValue.IntVal -> key.value.toString()
                            is LuaValue.Bool -> key.value.toString()
                            else -> throw CodecException("unsupported TLV map key: $key")
                        }
                    map[keyStr] = value
                }
                LuaValue.MapVal(map)
            }
            else -> throw CodecException("unknown TLV tag: $tag")
        }
    }
}
