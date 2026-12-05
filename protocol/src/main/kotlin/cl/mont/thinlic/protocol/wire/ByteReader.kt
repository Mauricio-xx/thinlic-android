package cl.mont.thinlic.protocol.wire

/** A failure while reading from the wire. */
sealed class WireException(message: String) : Exception(message) {
    /** [needed] bytes were requested but only [available] remained. */
    data class Truncated(val needed: Int, val available: Int) :
        WireException("needed $needed bytes, only $available available")

    /** A field carried a value the protocol does not allow. */
    data class Malformed(override val message: String) : WireException(message)
}

/**
 * Sequential big-endian reader over a block of bytes.
 *
 * RFB sends every integer in network order, so big-endian is the only
 * convention implemented here. Reading advances the cursor ([position]).
 *
 * Unsigned fields come back widened so they never go negative: 8 and 16 bit
 * values as [Int], 32-bit values as [Long].
 */
class ByteReader(bytes: ByteArray) {
    private val bytes: ByteArray = bytes

    /** The cursor. A failed read leaves it where it was. */
    var position: Int = 0
        private set

    /** Bytes left unread. */
    val remaining: Int get() = bytes.size - position

    /** `true` when nothing is left to read. */
    val isAtEnd: Boolean get() = remaining == 0

    // Primitives

    /** Checks that [count] bytes are there and returns the offset they start at. */
    private fun take(count: Int): Int {
        if (count < 0) throw WireException.Malformed("negative byte count: $count")
        if (remaining < count) throw WireException.Truncated(needed = count, available = remaining)
        val start = position
        position += count
        return start
    }

    fun readUInt8(): Int = bytes[take(1)].toInt() and 0xFF

    fun readInt8(): Int = bytes[take(1)].toInt()

    fun readUInt16(): Int {
        val p = take(2)
        return (u(p) shl 8) or u(p + 1)
    }

    fun readUInt32(): Long {
        val p = take(4)
        return (u(p).toLong() shl 24) or (u(p + 1).toLong() shl 16) or
            (u(p + 2).toLong() shl 8) or u(p + 3).toLong()
    }

    fun readInt32(): Int {
        val p = take(4)
        return (u(p) shl 24) or (u(p + 1) shl 16) or (u(p + 2) shl 8) or u(p + 3)
    }

    /**
     * A 24-bit big-endian integer, used by Tight's `fill` subencoding when the
     * pixel format is 32 bits wide but only three bytes carry colour.
     */
    fun readUInt24(): Int {
        val p = take(3)
        return (u(p) shl 16) or (u(p + 1) shl 8) or u(p + 2)
    }

    fun readBool(): Boolean = readUInt8() != 0

    private fun u(index: Int): Int = bytes[index].toInt() and 0xFF

    // Blocks

    fun readBytes(count: Int): ByteArray {
        val start = take(count)
        return bytes.copyOfRange(start, start + count)
    }

    /** Discards [count] bytes. RFB pads several of its headers. */
    fun skip(count: Int) {
        take(count)
    }

    /**
     * A fixed-length string, decoded as UTF-8 with a Latin-1 fallback.
     *
     * RFB desktop names carry no declared encoding. Servers settled on UTF-8
     * in practice, but older ones send Latin-1, which never fails to decode.
     */
    fun readString(length: Int): String = decodeUtf8OrLatin1(readBytes(length))

    /**
     * A string preceded by its length in a `UInt32`.
     *
     * This is how RFB sends the desktop name in `ServerInit`.
     */
    fun readLengthPrefixedString(): String {
        val length = readUInt32()
        if (length > 1L shl 20) {
            throw WireException.Malformed("implausibly long string: $length bytes")
        }
        return readString(length.toInt())
    }
}

/** Strict UTF-8, falling back to Latin-1 (which accepts every byte). */
internal fun decodeUtf8OrLatin1(raw: ByteArray): String =
    try {
        raw.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        String(raw, Charsets.ISO_8859_1)
    }

/** The Unicode code points of a string (what Swift calls `unicodeScalars`). */
fun String.codePointList(): List<Int> {
    val result = ArrayList<Int>(length)
    var i = 0
    while (i < length) {
        val cp = codePointAt(i)
        result.add(cp)
        i += Character.charCount(cp)
    }
    return result
}
