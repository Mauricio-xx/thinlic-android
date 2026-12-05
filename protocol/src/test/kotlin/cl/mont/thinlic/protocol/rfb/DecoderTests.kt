package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Wire bytes for an ARGB pixel in `bgra32` order: B, G, R, unused. */
private fun pixelBytes(pixel: Int): ByteArray = bytes(pixel and 0xFF, (pixel shr 8) and 0xFF, (pixel shr 16) and 0xFF, 0)

private val red = Pixel.argb(255, 0, 0)
private val green = Pixel.argb(0, 255, 0)
private val blue = Pixel.argb(0, 0, 255)

class RawDecoderTests {

    @Test
    fun testDecodesPixelsInOrder() {
        val fb = Framebuffer(width = 2, height = 1)
        val reader = ByteReader(pixelBytes(red) + pixelBytes(green))

        RawDecoder.decode(FramebufferRect(x = 0, y = 0, width = 2, height = 1), reader, fb)

        assertEquals(red, fb.pixel(x = 0, y = 0))
        assertEquals(green, fb.pixel(x = 1, y = 0))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testThrowsOnTruncatedData() {
        val fb = Framebuffer(width = 2, height = 1)
        val reader = ByteReader(pixelBytes(red)) // one pixel short

        assertThrows<WireException> {
            RawDecoder.decode(FramebufferRect(x = 0, y = 0, width = 2, height = 1), reader, fb)
        }
    }
}

class CopyRectDecoderTests {

    @Test
    fun testReadsSourceCoordinatesAndCopies() {
        val fb = Framebuffer(width = 4, height = 1)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 1, height = 1), red)

        // Source x=0, y=0 as two big-endian UInt16s.
        val reader = ByteReader(bytes(0, 0, 0, 0))
        CopyRectDecoder.decode(FramebufferRect(x = 3, y = 0, width = 1, height = 1), reader, fb)

        assertEquals(red, fb.pixel(x = 3, y = 0))
        assertTrue(reader.isAtEnd, "CopyRect consumes exactly 4 bytes")
    }

    @Test
    fun testRejectsOutOfBoundsSource() {
        val fb = Framebuffer(width = 4, height = 1)
        val reader = ByteReader(bytes(0, 9, 0, 0)) // source x = 9
        assertThrows<WireException> {
            CopyRectDecoder.decode(FramebufferRect(x = 0, y = 0, width = 1, height = 1), reader, fb)
        }
    }
}

class HextileDecoderTests {

    private val bgSpecified = 1 shl 1
    private val fgSpecified = 1 shl 2
    private val anySubrects = 1 shl 3
    private val subrectsColoured = 1 shl 4
    private val rawFlag = 1 shl 0

    @Test
    fun testBackgroundOnlyTileFillsFlat() {
        val fb = Framebuffer(width = 4, height = 4)
        val decoder = HextileDecoder()
        val reader = ByteReader(bytes(bgSpecified) + pixelBytes(red))

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 4, height = 4), reader, fb)

        assertEquals(red, fb.pixel(x = 0, y = 0))
        assertEquals(red, fb.pixel(x = 3, y = 3))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testRawTileIgnoresOtherFlags() {
        val fb = Framebuffer(width = 2, height = 1)
        val decoder = HextileDecoder()
        // Raw set alongside backgroundSpecified: raw wins and no pixel is read
        // as a background colour.
        val reader = ByteReader(bytes(rawFlag or bgSpecified) + pixelBytes(red) + pixelBytes(green))

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 2, height = 1), reader, fb)

        assertEquals(red, fb.pixel(x = 0, y = 0))
        assertEquals(green, fb.pixel(x = 1, y = 0))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testSubrectangleUsesForegroundAndUnpacksItsGeometry() {
        val fb = Framebuffer(width = 8, height = 8)
        val decoder = HextileDecoder()

        // One subrectangle at x=1, y=2, 3 wide, 4 tall. Position packs x and y
        // four bits each; size packs width-1 and height-1.
        val position = (1 shl 4) or 2
        val size = ((3 - 1) shl 4) or (4 - 1)
        val reader = ByteReader(
            bytes(bgSpecified or fgSpecified or anySubrects) +
                pixelBytes(red) +
                pixelBytes(green) +
                bytes(1, position, size),
        )

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 8, height = 8), reader, fb)

        // Background everywhere the subrectangle does not reach.
        assertEquals(red, fb.pixel(x = 0, y = 0))
        // The subrectangle spans x 1...3, y 2...5.
        assertEquals(green, fb.pixel(x = 1, y = 2))
        assertEquals(green, fb.pixel(x = 3, y = 5))
        // Just outside it on every side.
        assertEquals(red, fb.pixel(x = 0, y = 2))
        assertEquals(red, fb.pixel(x = 4, y = 2))
        assertEquals(red, fb.pixel(x = 1, y = 1))
        assertEquals(red, fb.pixel(x = 1, y = 6))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testColouredSubrectanglesCarryTheirOwnPixel() {
        val fb = Framebuffer(width = 4, height = 4)
        val decoder = HextileDecoder()

        val position = 0
        val size = 0 // 1x1
        val reader = ByteReader(
            bytes(bgSpecified or anySubrects or subrectsColoured) +
                pixelBytes(red) +
                bytes(1) + pixelBytes(blue) + bytes(position, size),
        )

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 4, height = 4), reader, fb)

        assertEquals(blue, fb.pixel(x = 0, y = 0))
        assertEquals(red, fb.pixel(x = 1, y = 0))
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testColoursPersistAcrossTiles() {
        // A tile that specifies no colour reuses the previous tile's. This is
        // the reason the decoder holds state, so it needs covering.
        val fb = Framebuffer(width = 32, height = 16)
        val decoder = HextileDecoder()

        // 32x16 splits into two 16x16 tiles. Only the first names a background.
        val reader = ByteReader(bytes(bgSpecified) + pixelBytes(red) + bytes(0))

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 32, height = 16), reader, fb)

        assertEquals(red, fb.pixel(x = 0, y = 0))
        assertEquals(red, fb.pixel(x = 20, y = 8), "the second tile reused the background")
        assertTrue(reader.isAtEnd)
    }

    @Test
    fun testPartialTilesAtTheEdges() {
        // 20x20 is not a multiple of 16, so the right column and bottom row are
        // narrower: tiles of 16x16, 4x16, 16x4 and 4x4.
        val fb = Framebuffer(width = 20, height = 20)
        val decoder = HextileDecoder()

        var encoded = ByteArray(0)
        repeat(4) {
            encoded += bytes(bgSpecified) + pixelBytes(red)
        }
        val reader = ByteReader(encoded)

        decoder.decode(FramebufferRect(x = 0, y = 0, width = 20, height = 20), reader, fb)

        assertEquals(red, fb.pixel(x = 19, y = 19))
        assertEquals(red, fb.pixel(x = 0, y = 19))
        assertTrue(reader.isAtEnd, "exactly four tiles were consumed")
    }

    @Test
    fun testRejectsSubrectangleEscapingItsTile() {
        val fb = Framebuffer(width = 4, height = 4)
        val decoder = HextileDecoder()

        // x=3 with width 4 runs past the 4-wide tile.
        val position = (3 shl 4) or 0
        val size = ((4 - 1) shl 4) or 0
        val reader = ByteReader(
            bytes(bgSpecified or fgSpecified or anySubrects) +
                pixelBytes(red) +
                pixelBytes(green) +
                bytes(1, position, size),
        )

        assertThrows<WireException> {
            decoder.decode(FramebufferRect(x = 0, y = 0, width = 4, height = 4), reader, fb)
        }
    }

    @Test
    fun testRejectsRectangleOutsideTheFramebuffer() {
        val fb = Framebuffer(width = 4, height = 4)
        val decoder = HextileDecoder()
        val reader = ByteReader(bytes(bgSpecified) + pixelBytes(red))

        assertThrows<WireException> {
            decoder.decode(FramebufferRect(x = 0, y = 0, width = 8, height = 8), reader, fb)
        }
    }
}
