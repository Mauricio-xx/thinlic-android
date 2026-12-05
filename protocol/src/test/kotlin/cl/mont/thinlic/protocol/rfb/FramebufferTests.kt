package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FramebufferTests {

    private val red = Pixel.argb(255, 0, 0)
    private val green = Pixel.argb(0, 255, 0)

    @Test
    fun testStartsBlack() {
        val fb = Framebuffer(width = 4, height = 3)
        assertEquals(4 * 3, fb.pixels.size)
        assertEquals(Pixel.BLACK, fb.pixel(x = 0, y = 0))
        // Opaque black, not transparent: alpha is always 0xFF.
        assertTrue(fb.pixels.all { it == 0xFF000000.toInt() })
    }

    @Test
    fun testFillSetsOnlyTheRectangle() {
        val fb = Framebuffer(width = 4, height = 4)
        fb.fill(FramebufferRect(x = 1, y = 1, width = 2, height = 2), red)

        assertEquals(red, fb.pixel(x = 1, y = 1))
        assertEquals(red, fb.pixel(x = 2, y = 2))
        // Outside stays untouched.
        assertEquals(Pixel.BLACK, fb.pixel(x = 0, y = 0))
        assertEquals(Pixel.BLACK, fb.pixel(x = 3, y = 3))
        assertEquals(Pixel.BLACK, fb.pixel(x = 1, y = 0))
    }

    @Test
    fun testStorageIsArgbSoABitmapCanTakeItDirectly() {
        // Pinning the storage order: Bitmap.setPixels is handed this array
        // as-is, so a change here silently swaps red and blue on screen.
        val fb = Framebuffer(width = 1, height = 1)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 1, height = 1), red)
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt()), fb.pixels) // A, R, G, B
    }

    @Test
    fun testBlitCopiesRowByRow() {
        val fb = Framebuffer(width = 2, height = 2)
        // Two pixels on the wire (B, G, R, unused): green then red.
        val source = bytes(
            0, 255, 0, 0, 0, 0, 255, 0,
        )
        fb.blit(FramebufferRect(x = 0, y = 0, width = 2, height = 1), source)
        assertEquals(green, fb.pixel(x = 0, y = 0))
        assertEquals(red, fb.pixel(x = 1, y = 0))
        assertEquals(Pixel.BLACK, fb.pixel(x = 0, y = 1))
    }

    @Test
    fun testBlitRejectsWrongByteCount() {
        val fb = Framebuffer(width = 4, height = 4)
        assertThrows<WireException> {
            fb.blit(FramebufferRect(x = 0, y = 0, width = 2, height = 2), bytes(0, 0, 0, 0))
        }
    }

    @Test
    fun testWritesOutsideTheBufferAreRefused() {
        val fb = Framebuffer(width = 4, height = 4)
        // A server must not be able to write past the edge, by bug or intent.
        assertThrows<WireException> {
            fb.fill(FramebufferRect(x = 3, y = 3, width = 2, height = 2), red)
        }
        assertThrows<WireException> {
            fb.fill(FramebufferRect(x = 0, y = 0, width = 5, height = 1), red)
        }
    }

    @Test
    fun testEmptyRectangleIsANoOp() {
        val fb = Framebuffer(width = 4, height = 4)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 0, height = 4), red)
        assertEquals(Pixel.BLACK, fb.pixel(x = 0, y = 0))
    }

    @Test
    fun testPixelOutOfBoundsIsNil() {
        val fb = Framebuffer(width = 2, height = 2)
        assertNull(fb.pixel(x = 2, y = 0))
        assertNull(fb.pixel(x = 0, y = 2))
        assertNull(fb.pixel(x = -1, y = 0))
    }

    @Test
    fun testResizeClearsContents() {
        val fb = Framebuffer(width = 2, height = 2)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 2, height = 2), red)
        fb.resize(width = 3, height = 1)
        assertEquals(3, fb.width)
        assertEquals(1, fb.height)
        assertEquals(3, fb.pixels.size)
        assertEquals(Pixel.BLACK, fb.pixel(x = 0, y = 0))
    }

    // CopyRect

    @Test
    fun testCopyMovesPixels() {
        val fb = Framebuffer(width = 4, height = 2)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 2, height = 1), red)
        fb.copy(FramebufferRect(x = 2, y = 1, width = 2, height = 1), sourceX = 0, sourceY = 0)

        assertEquals(red, fb.pixel(x = 2, y = 1))
        assertEquals(red, fb.pixel(x = 3, y = 1))
        // The source is left in place; CopyRect copies, it does not move.
        assertEquals(red, fb.pixel(x = 0, y = 0))
    }

    @Test
    fun testCopyHandlesOverlapCorrectly() {
        // Overlap is the normal case, not the edge case: it is how a server
        // encodes scrolling. A naive in-place copy reads pixels it has already
        // overwritten and smears the result.
        val fb = Framebuffer(width = 4, height = 1)
        fb.fill(FramebufferRect(x = 0, y = 0, width = 1, height = 1), red)
        fb.fill(FramebufferRect(x = 1, y = 0, width = 1, height = 1), green)

        // Shift the two-pixel run one to the right, onto itself.
        fb.copy(FramebufferRect(x = 1, y = 0, width = 2, height = 1), sourceX = 0, sourceY = 0)

        assertEquals(red, fb.pixel(x = 1, y = 0))
        assertEquals(green, fb.pixel(x = 2, y = 0))
    }

    @Test
    fun testCopyRejectsSourceOutsideTheBuffer() {
        val fb = Framebuffer(width = 4, height = 4)
        assertThrows<WireException> {
            fb.copy(FramebufferRect(x = 0, y = 0, width = 2, height = 2), sourceX = 3, sourceY = 3)
        }
        assertThrows<WireException> {
            fb.copy(FramebufferRect(x = 0, y = 0, width = 2, height = 2), sourceX = -1, sourceY = 0)
        }
    }
}

class PixelTests {

    @Test
    fun testReadsBGRA32ByteOrder() {
        // Wire order for bgra32 is B, G, R, unused.
        val reader = ByteReader(bytes(10, 20, 30, 255))
        val pixel = Pixel.readBGRA32(reader)
        assertEquals(Pixel.argb(red = 30, green = 20, blue = 10), pixel)
        assertEquals(0xFF1E140A.toInt(), pixel)
        assertTrue(reader.isAtEnd, "the unused high byte must be consumed")
    }

    @Test
    fun testReadRejectsTruncatedInput() {
        val reader = ByteReader(bytes(1, 2, 3))
        assertThrows<WireException> { Pixel.readBGRA32(reader) }
    }
}
