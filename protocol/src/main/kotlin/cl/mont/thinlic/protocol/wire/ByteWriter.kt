package cl.mont.thinlic.protocol.wire

/**
 * Sequential big-endian writer.
 *
 * The counterpart to [ByteReader], used to build the messages the client sends
 * to the server. Like the reader, it only speaks big-endian, because that is
 * all RFB uses. Values are truncated to the width being written.
 */
class ByteWriter(capacity: Int = 32) {
    private var buffer = ByteArray(maxOf(capacity, 1))

    /** Bytes written so far. */
    var count: Int = 0
        private set

    /** A copy of everything written so far. */
    val bytes: ByteArray get() = buffer.copyOf(count)

    private fun ensure(extra: Int) {
        val needed = count + extra
        if (needed > buffer.size) {
            buffer = buffer.copyOf(maxOf(needed, buffer.size * 2))
        }
    }

    private fun append(value: Int) {
        ensure(1)
        buffer[count++] = value.toByte()
    }

    // Primitives

    fun writeUInt8(value: Int) = append(value)

    fun writeInt8(value: Int) = append(value)

    fun writeUInt16(value: Int) {
        append(value ushr 8)
        append(value)
    }

    fun writeUInt32(value: Long) = writeInt32(value.toInt())

    /** Writes the 32-bit pattern of [value]; the same bytes whether read as signed or not. */
    fun writeUInt32(value: Int) = writeInt32(value)

    fun writeInt32(value: Int) {
        append(value ushr 24)
        append(value ushr 16)
        append(value ushr 8)
        append(value)
    }

    fun writeBool(value: Boolean) = writeUInt8(if (value) 1 else 0)

    // Blocks

    fun writeBytes(values: ByteArray) {
        ensure(values.size)
        values.copyInto(buffer, count)
        count += values.size
    }

    /** Writes [count] zero bytes of padding. */
    fun writePadding(count: Int) {
        ensure(count)
        buffer.fill(0, this.count, this.count + count)
        this.count += count
    }

    /** A UTF-8 string with no length prefix. */
    fun writeString(value: String) = writeBytes(value.encodeToByteArray())

    /** A string preceded by its length in a `UInt32`. */
    fun writeLengthPrefixedString(value: String) {
        val utf8 = value.encodeToByteArray()
        writeUInt32(utf8.size)
        writeBytes(utf8)
    }
}
