package cl.mont.thinlic.protocol.wire

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.rfb.Encoding
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ByteReaderTests {

    @Test
    fun testReadsBigEndianIntegers() {
        val reader = ByteReader(bytes(0x12, 0x34, 0x56, 0x78, 0x9A))
        assertEquals(0x1234_5678L, reader.readUInt32())
        assertEquals(0x9A, reader.readUInt8())
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testReadUInt16IsBigEndian() {
        val reader = ByteReader(bytes(0x01, 0x00))
        assertEquals(256, reader.readUInt16())
    }

    @Test
    fun testReadUInt24() {
        val reader = ByteReader(bytes(0xAB, 0xCD, 0xEF))
        assertEquals(0xABCDEF, reader.readUInt24())
    }

    @Test
    fun testSignedValuesUseTwosComplement() {
        // Encodings are signed, and the pseudo-encodings are all negative.
        val reader = ByteReader(bytes(0xFF, 0xFF, 0xFF, 0x21))
        assertEquals(-223, reader.readInt32()) // Encoding.DESKTOP_SIZE
    }

    @Test
    fun testTruncatedReadThrowsWithCounts() {
        val reader = ByteReader(bytes(0x01, 0x02))
        val error = assertThrows<WireException> { reader.readUInt32() }
        assertEquals(WireException.Truncated(needed = 4, available = 2), error)
    }

    @Test
    fun testFailedReadDoesNotAdvanceCursor() {
        val reader = ByteReader(bytes(0x01, 0x02))
        assertThrows<WireException> { reader.readUInt32() }
        // The cursor must stay put, so a retry with more bytes buffered works.
        assertEquals(0, reader.position)
        assertEquals(2, reader.remaining)
    }

    @Test
    fun testReadStringFallsBackToLatin1OnInvalidUTF8() {
        // 0xFF is never valid on its own in UTF-8, but is y-diaeresis in Latin-1.
        val reader = ByteReader(bytes(0xFF))
        assertEquals("\u00FF", reader.readString(1))
    }

    @Test
    fun testReadLengthPrefixedStringRejectsAbsurdLength() {
        val reader = ByteReader(bytes(0xFF, 0xFF, 0xFF, 0xFF))
        assertThrows<WireException> { reader.readLengthPrefixedString() }
    }

    @Test
    fun testSkipAdvancesWithoutReturning() {
        val reader = ByteReader(bytes(0x00, 0x00, 0x00, 0x2A))
        reader.skip(3)
        assertEquals(42, reader.readUInt8())
    }
}

class ByteWriterTests {

    @Test
    fun testWritesBigEndianIntegers() {
        val writer = ByteWriter()
        writer.writeUInt32(0x1234_5678)
        assertArrayEquals(bytes(0x12, 0x34, 0x56, 0x78), writer.bytes)
    }

    @Test
    fun testWriteInt32EncodesNegativesAsTwosComplement() {
        val writer = ByteWriter()
        writer.writeInt32(Encoding.DESKTOP_SIZE.value)
        assertArrayEquals(bytes(0xFF, 0xFF, 0xFF, 0x21), writer.bytes)
    }

    @Test
    fun testPaddingIsZeroed() {
        val writer = ByteWriter()
        writer.writePadding(3)
        assertArrayEquals(bytes(0, 0, 0), writer.bytes)
    }

    @Test
    fun testRoundTripsThroughReader() {
        val writer = ByteWriter()
        writer.writeUInt16(513)
        writer.writeUInt32(0xDEAD_BEEFL)
        writer.writeLengthPrefixedString("thinlinc")

        val reader = ByteReader(writer.bytes)
        assertEquals(513, reader.readUInt16())
        assertEquals(0xDEAD_BEEFL, reader.readUInt32())
        assertEquals("thinlinc", reader.readLengthPrefixedString())
        assertTrue(reader.isAtEnd)
    }
}
