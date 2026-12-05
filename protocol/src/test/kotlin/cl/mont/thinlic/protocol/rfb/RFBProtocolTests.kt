package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.ByteWriter
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProtocolVersionTests {

    @Test
    fun testEncodesTheWireGreeting() {
        assertArrayEquals("RFB 003.008\n".encodeToByteArray(), ProtocolVersion.V3_8.wireBytes)
        assertEquals(ProtocolVersion.WIRE_SIZE, ProtocolVersion.V3_8.wireBytes.size)
    }

    @Test
    fun testParsesTheWireGreeting() {
        val version = ProtocolVersion.fromWireBytes("RFB 003.008\n".encodeToByteArray())
        assertEquals(ProtocolVersion.V3_8, version)
    }

    @Test
    fun testRoundTripsEveryKnownVersion() {
        for (version in listOf(ProtocolVersion.V3_3, ProtocolVersion.V3_7, ProtocolVersion.V3_8)) {
            val parsed = ProtocolVersion.fromWireBytes(version.wireBytes)
            assertEquals(version, parsed)
        }
    }

    @Test
    fun testRejectsWrongLength() {
        assertThrows<WireException> { ProtocolVersion.fromWireBytes("RFB 003.8\n".encodeToByteArray()) }
    }

    @Test
    fun testRejectsMissingNewline() {
        assertThrows<WireException> { ProtocolVersion.fromWireBytes("RFB 003.008X".encodeToByteArray()) }
    }

    @Test
    fun testRejectsNonNumericVersion() {
        assertThrows<WireException> { ProtocolVersion.fromWireBytes("RFB abc.def\n".encodeToByteArray()) }
    }

    @Test
    fun testOrdering() {
        assertTrue(ProtocolVersion.V3_3 < ProtocolVersion.V3_7)
        assertTrue(ProtocolVersion.V3_7 < ProtocolVersion.V3_8)
    }
}

class PixelFormatTests {

    @Test
    fun testWireSizeIsSixteenBytes() {
        val writer = ByteWriter()
        PixelFormat.BGRA32.write(writer)
        assertEquals(PixelFormat.WIRE_SIZE, writer.count)
    }

    @Test
    fun testRoundTrip() {
        val writer = ByteWriter()
        PixelFormat.BGRA32.write(writer)
        val reader = ByteReader(writer.bytes)
        assertEquals(PixelFormat.BGRA32, PixelFormat.read(reader))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testBGRA32LaysOutAsBGRXOnTheWire() {
        // Little-endian with these shifts puts each pixel on the wire as
        // B,G,R,X, which is what the framebuffer's ARGB conversion assumes.
        // Breaking this swaps red and blue on screen, so pin the values.
        val format = PixelFormat.BGRA32
        assertEquals(32, format.bitsPerPixel)
        assertEquals(24, format.depth)
        assertFalse(format.bigEndian)
        assertTrue(format.trueColour)
        assertEquals(0, format.blueShift)
        assertEquals(8, format.greenShift)
        assertEquals(16, format.redShift)
        assertEquals(4, format.bytesPerPixel)
    }

    @Test
    fun testRejectsInvalidBitsPerPixel() {
        // 24 is not one of RFB's three allowed widths.
        val reader = ByteReader(bytes(24, 24, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0))
        assertThrows<WireException> { PixelFormat.read(reader) }
    }

    @Test
    fun testRejectsDepthWiderThanBitsPerPixel() {
        val reader = ByteReader(bytes(16, 32, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0))
        assertThrows<WireException> { PixelFormat.read(reader) }
    }
}

class EncodingTests {

    @Test
    fun testPseudoEncodingsAreNegative() {
        assertTrue(Encoding.DESKTOP_SIZE.value < 0)
        assertTrue(Encoding.CURSOR.value < 0)
    }

    @Test
    fun testCompressionLevelRange() {
        assertEquals(-256, Encoding.compressionLevel(0))
        assertEquals(-247, Encoding.compressionLevel(9))
    }

    @Test
    fun testJPEGQualityRange() {
        assertEquals(-32, Encoding.jpegQuality(0))
        assertEquals(-23, Encoding.jpegQuality(9))
    }
}
