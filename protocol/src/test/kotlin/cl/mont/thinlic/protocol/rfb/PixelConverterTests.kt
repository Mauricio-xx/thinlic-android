package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.ByteWriter
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PixelConverterTests {

    private val rgb565 = PixelConverter(PixelFormat.RGB565)
    private val bgr233 = PixelConverter(PixelFormat.BGR233)

    @Test
    fun testRGB565MatchesTheRequestedLayout() {
        val format = PixelFormat.RGB565
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16, format.depth)
        assertFalse(format.bigEndian)
        assertTrue(format.trueColour)
        assertEquals(listOf(31, 63, 31), listOf(format.redMax, format.greenMax, format.blueMax))
        assertEquals(listOf(11, 5, 0), listOf(format.redShift, format.greenShift, format.blueShift))
    }

    @Test
    fun testBGR233MatchesTheRequestedLayout() {
        val format = PixelFormat.BGR233
        assertEquals(8, format.bitsPerPixel)
        assertEquals(8, format.depth)
        assertTrue(format.trueColour)
        assertEquals(listOf(7, 7, 3), listOf(format.redMax, format.greenMax, format.blueMax))
        assertEquals(listOf(0, 3, 6), listOf(format.redShift, format.greenShift, format.blueShift))
    }

    @Test
    fun testNewFormatsRoundTripOnTheWire() {
        for (format in listOf(PixelFormat.RGB565, PixelFormat.BGR233)) {
            val writer = ByteWriter()
            format.write(writer)
            assertEquals(format, PixelFormat.read(ByteReader(writer.bytes)))
        }
    }

    @Test
    fun testRGB565ConvertsPrimariesAndScalesChannels() {
        assertEquals(Pixel.argb(255, 0, 0), rgb565.toArgb(0xF800))
        assertEquals(Pixel.argb(0, 255, 0), rgb565.toArgb(0x07E0))
        assertEquals(Pixel.argb(0, 0, 255), rgb565.toArgb(0x001F))
        assertEquals(Pixel.BLACK, rgb565.toArgb(0x0000))
        assertEquals(Pixel.WHITE, rgb565.toArgb(0xFFFF))
        // c * 255 / max, truncated: red 16 of 31 is 131, green 32 of 63 is 129.
        assertEquals(Pixel.argb(131, 129, 0), rgb565.toArgb((16 shl 11) or (32 shl 5)))
    }

    @Test
    fun testBGR233ConvertsPrimariesAndScalesChannels() {
        assertEquals(Pixel.argb(255, 0, 0), bgr233.toArgb(0x07))
        assertEquals(Pixel.argb(0, 255, 0), bgr233.toArgb(0x38))
        assertEquals(Pixel.argb(0, 0, 255), bgr233.toArgb(0xC0))
        assertEquals(Pixel.WHITE, bgr233.toArgb(0xFF))
        // 1 of 7 is 36, 1 of 3 is 85.
        assertEquals(Pixel.argb(36, 36, 85), bgr233.toArgb(0x01 or (1 shl 3) or (1 shl 6)))
    }

    @Test
    fun testRGB565ReadsLittleEndian() {
        assertEquals(Pixel.argb(255, 0, 0), rgb565.read(bytes(0x00, 0xF8), 0))
    }

    @Test
    fun testBigEndianFormatsAreHonoured() {
        val bigEndian565 = PixelConverter(PixelFormat.RGB565.copy(bigEndian = true))
        assertEquals(Pixel.argb(255, 0, 0), bigEndian565.read(bytes(0xF8, 0x00), 0))
        val bigEndian32 = PixelConverter(PixelFormat.BGRA32.copy(bigEndian = true))
        // (R << 16) | (G << 8) | B, most significant byte first: X, R, G, B.
        assertEquals(Pixel.argb(1, 2, 3), bigEndian32.read(bytes(0, 1, 2, 3), 0))
    }

    @Test
    fun testOther32BitLayoutsAreConvertedGenerically() {
        // Red in the low byte: R, G, B, X in memory.
        val rgbx = PixelConverter(PixelFormat.BGRA32.copy(redShift = 0, blueShift = 16))
        assertEquals(Pixel.argb(10, 20, 30), rgbx.read(bytes(10, 20, 30, 0), 0))
        // 10 bits per channel scales down to 8.
        val deep = PixelConverter(
            PixelFormat.BGRA32.copy(depth = 30, redMax = 1023, greenMax = 1023, blueMax = 1023, redShift = 20, greenShift = 10),
        )
        assertEquals(Pixel.argb(255, 0, 127), deep.toArgb((1023 shl 20) or 511))
    }

    @Test
    fun testTightPixelSizeDependsOnTheFormat() {
        assertTrue(PixelConverter.BGRA32.isTight888)
        assertEquals(3, PixelConverter.BGRA32.tightPixelSize)
        assertEquals(2, rgb565.tightPixelSize)
        assertEquals(1, bgr233.tightPixelSize)
        // 32 bpp but depth 32 is not the packed case.
        assertEquals(4, PixelConverter(PixelFormat.BGRA32.copy(depth = 32)).tightPixelSize)
    }

    @Test
    fun testRejectsColourMappedFormats() {
        assertThrows<IllegalArgumentException> { PixelConverter(PixelFormat.BGR233.copy(trueColour = false)) }
    }

    @Test
    fun testRawDecodesRGB565() {
        val fb = Framebuffer(2, 1)
        val reader = ByteReader(bytes(0x00, 0xF8, 0x1F, 0x00))
        RawDecoder.decode(FramebufferRect(0, 0, 2, 1), reader, fb, rgb565)
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(1, 0))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testRawDecodesBGR233() {
        val fb = Framebuffer(3, 1)
        val reader = ByteReader(bytes(0x07, 0x38, 0xC0))
        RawDecoder.decode(FramebufferRect(0, 0, 3, 1), reader, fb, bgr233)
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(0, 255, 0), fb.pixel(1, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(2, 0))
    }

    @Test
    fun testBlitRejectsWrongByteCountForTheFormat() {
        val fb = Framebuffer(2, 2)
        // Four bytes are two RGB565 pixels, not the four the rectangle needs.
        assertThrows<WireException> { fb.blit(FramebufferRect(0, 0, 2, 2), bytes(0, 0, 0, 0), rgb565) }
    }

    @Test
    fun testHextileReadsPixelsOfTheSessionFormat() {
        val fb = Framebuffer(4, 4)
        val decoder = HextileDecoder()
        // Background red, foreground blue, one 1x1 subrectangle at 1,1: each
        // colour is two bytes in RGB565.
        val reader = ByteReader(bytes(2 or 4 or 8, 0x00, 0xF8, 0x1F, 0x00, 1, 0x11, 0x00))
        decoder.decode(FramebufferRect(0, 0, 4, 4), reader, fb, rgb565)
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(1, 1))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testBlitArgbForcesOpaqueAlpha() {
        val fb = Framebuffer(1, 1)
        fb.blitArgb(FramebufferRect(0, 0, 1, 1), intArrayOf(0x00123456))
        assertEquals(0xFF123456.toInt(), fb.pixel(0, 0))
    }
}
