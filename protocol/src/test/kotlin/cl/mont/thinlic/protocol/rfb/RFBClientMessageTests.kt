package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.input.Keysym
import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.ByteWriter
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Bytes `from` through `to`, inclusive, like Swift's `bytes[from...to]`. */
private fun ByteArray.slice(from: Int, to: Int): ByteArray = copyOfRange(from, to + 1)

/** One byte, unsigned. */
private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

/**
 * Byte layouts pinned against RFC 6143 section 7.5. These are wire formats, so
 * the exact bytes are the contract — a server will not forgive a shifted field.
 */
class RFBClientMessageTests {

    @Test
    fun testSetPixelFormatLayout() {
        val msg = RFBClientMessage.setPixelFormat(PixelFormat.BGRA32)
        // 1 type + 3 padding + 16 pixel format
        assertEquals(20, msg.size)
        assertEquals(0, msg.u(0))
        assertArrayEquals(bytes(0, 0, 0), msg.slice(1, 3))
        assertEquals(32, msg.u(4)) // bitsPerPixel
        assertEquals(24, msg.u(5)) // depth
    }

    @Test
    fun testSetEncodingsLayout() {
        val msg = RFBClientMessage.setEncodings(
            listOf(Encoding.TIGHT.value, Encoding.COPY_RECT.value, Encoding.RAW.value),
        )
        // 1 type + 1 padding + 2 count + 3 * 4
        assertEquals(16, msg.size)
        assertEquals(2, msg.u(0))
        assertEquals(0, msg.u(1))
        assertArrayEquals(bytes(0, 3), msg.slice(2, 3)) // count, big-endian
        assertArrayEquals(bytes(0, 0, 0, 7), msg.slice(4, 7)) // tight
        assertArrayEquals(bytes(0, 0, 0, 1), msg.slice(8, 11)) // copyRect
        assertArrayEquals(bytes(0, 0, 0, 0), msg.slice(12, 15)) // raw
    }

    @Test
    fun testSetEncodingsCarriesNegativePseudoEncodings() {
        val msg = RFBClientMessage.setEncodings(listOf(Encoding.DESKTOP_SIZE.value))
        assertArrayEquals(bytes(0xFF, 0xFF, 0xFF, 0x21), msg.slice(4, 7))
    }

    @Test
    fun testSetEncodingsAcceptsEmptyList() {
        val msg = RFBClientMessage.setEncodings(emptyList())
        assertArrayEquals(bytes(2, 0, 0, 0), msg)
    }

    @Test
    fun testFramebufferUpdateRequestLayout() {
        val rect = FramebufferRect(x = 0, y = 0, width = 1920, height = 1080)
        val msg = RFBClientMessage.framebufferUpdateRequest(rect, incremental = true)
        assertEquals(10, msg.size)
        assertEquals(3, msg.u(0))
        assertEquals(1, msg.u(1)) // incremental
        assertArrayEquals(bytes(0, 0), msg.slice(2, 3)) // x
        assertArrayEquals(bytes(0, 0), msg.slice(4, 5)) // y
        assertArrayEquals(bytes(0x07, 0x80), msg.slice(6, 7)) // 1920
        assertArrayEquals(bytes(0x04, 0x38), msg.slice(8, 9)) // 1080
    }

    @Test
    fun testFullRefreshIsNotIncremental() {
        val rect = FramebufferRect(x = 0, y = 0, width = 800, height = 600)
        val msg = RFBClientMessage.framebufferUpdateRequest(rect, incremental = false)
        assertEquals(0, msg.u(1))
    }

    @Test
    fun testKeyEventLayout() {
        val msg = RFBClientMessage.keyEvent(keysym = Keysym.ESCAPE, down = true)
        assertEquals(8, msg.size)
        assertEquals(4, msg.u(0))
        assertEquals(1, msg.u(1)) // down
        assertArrayEquals(bytes(0, 0), msg.slice(2, 3))
        assertArrayEquals(bytes(0x00, 0x00, 0xFF, 0x1B), msg.slice(4, 7)) // Escape
    }

    @Test
    fun testKeyEventRelease() {
        val msg = RFBClientMessage.keyEvent(keysym = Keysym.ESCAPE, down = false)
        assertEquals(0, msg.u(1))
    }

    @Test
    fun testPointerEventLayout() {
        val msg = RFBClientMessage.pointerEvent(x = 100, y = 200, buttons = PointerButtons.LEFT)
        assertEquals(6, msg.size)
        assertEquals(5, msg.u(0))
        assertEquals(0b0000_0001, msg.u(1))
        assertArrayEquals(bytes(0, 100), msg.slice(2, 3))
        assertArrayEquals(bytes(0, 200), msg.slice(4, 5))
    }

    @Test
    fun testPointerButtonMaskCombines() {
        val both = PointerButtons.LEFT or PointerButtons.RIGHT
        assertEquals(0b0000_0101, both.rawValue)
        val msg = RFBClientMessage.pointerEvent(x = 0, y = 0, buttons = both)
        assertEquals(0b0000_0101, msg.u(1))
    }

    @Test
    fun testPointerReleaseSendsEmptyMask() {
        val msg = RFBClientMessage.pointerEvent(x = 0, y = 0, buttons = PointerButtons.NONE)
        assertEquals(0, msg.u(1))
    }

    @Test
    fun testClientCutTextLayout() {
        val msg = RFBClientMessage.clientCutText("hi")
        // 1 type + 3 padding + 4 length + 2 text
        assertEquals(10, msg.size)
        assertEquals(6, msg.u(0))
        assertArrayEquals(bytes(0, 0, 0), msg.slice(1, 3))
        assertArrayEquals(bytes(0, 0, 0, 2), msg.slice(4, 7))
        assertArrayEquals("hi".encodeToByteArray(), msg.slice(8, 9))
    }

    @Test
    fun testClientCutTextEncodesLatin1NotUTF8() {
        // U+00F1 is one byte in Latin-1 but two in UTF-8. The field is Latin-1,
        // so a UTF-8 encoding here would corrupt every accented paste.
        val msg = RFBClientMessage.clientCutText("\u00F1")
        assertArrayEquals(bytes(0, 0, 0, 1), msg.slice(4, 7))
        assertEquals(0xF1, msg.u(8))
    }

    @Test
    fun testClientCutTextSubstitutesCharactersOutsideLatin1() {
        val msg = RFBClientMessage.clientCutText("\u4E2D") // CJK
        assertArrayEquals(bytes(0, 0, 0, 1), msg.slice(4, 7))
        assertEquals('?'.code, msg.u(8))
    }
}

class FramebufferRectTests {

    @Test
    fun testRoundTrip() {
        val rect = FramebufferRect(x = 10, y = 20, width = 30, height = 40)
        val writer = ByteWriter()
        rect.write(writer)
        assertEquals(8, writer.count)

        val reader = ByteReader(writer.bytes)
        assertEquals(rect, FramebufferRect.read(reader))
    }

    @Test
    fun testPixelCountAndEmptiness() {
        assertEquals(20, FramebufferRect(0, 0, 4, 5).pixelCount)
        assertTrue(FramebufferRect(0, 0, 0, 5).isEmpty)
        assertTrue(FramebufferRect(0, 0, 5, 0).isEmpty)
        assertFalse(FramebufferRect(0, 0, 1, 1).isEmpty)
    }
}
