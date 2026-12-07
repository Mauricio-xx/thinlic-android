package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.ScriptedStream
import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.runSuspend
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RFBSessionTests {

    private fun u16(v: Int): ByteArray = bytes((v shr 8) and 0xFF, v and 0xFF)

    private fun i32(v: Int): ByteArray = ByteArray(4) { (v shr (24 - 8 * it)).toByte() }

    private fun rectHeader(x: Int, y: Int, w: Int, h: Int, encoding: Encoding): ByteArray =
        u16(x) + u16(y) + u16(w) + u16(h) + i32(encoding.value)

    private fun update(vararg rects: ByteArray): ByteArray =
        bytes(0, 0) + u16(rects.size) + rects.fold(ByteArray(0)) { acc, r -> acc + r }

    /** B, G, R, unused: how bgra32 lands on the wire. */
    private fun px(r: Int, g: Int, b: Int): ByteArray = bytes(b, g, r, 0)

    private fun repeated(count: Int, chunk: ByteArray): ByteArray =
        (0 until count).fold(ByteArray(0)) { acc, _ -> acc + chunk }

    private fun serverInit(w: Int, h: Int) = ServerInit(w, h, PixelFormat.BGRA32, "test")

    private suspend fun start(script: ByteArray, width: Int = 32, height: Int = 16): Pair<RFBSession, ScriptedStream> {
        val stream = ScriptedStream(script)
        val session = RFBSession.start(stream, serverInit(width, height))
        return session to stream
    }

    @Test
    fun testOpensByImposingTheFormatAndAskingForEverything() {
        runSuspend {
            val (_, stream) = start(ByteArray(0))
            val expected = RFBClientMessage.setPixelFormat(PixelFormat.BGRA32) +
                RFBClientMessage.setEncodings(RFBSession.ENCODINGS) +
                RFBClientMessage.framebufferUpdateRequest(FramebufferRect(0, 0, 32, 16), incremental = false)
            assertArrayEquals(expected, stream.written)
        }
    }

    @Test
    fun testDrawsARawRectangleAndAsksForTheNextIncrementally() {
        runSuspend {
            val pixels = repeated(4, px(10, 20, 30))
            val (session, stream) = start(update(rectHeader(1, 1, 2, 2, Encoding.RAW) + pixels))
            stream.clearWritten()

            val event = session.next(stream)
            // 4 header + 12 rectangle header + 4 pixels * 4 bytes.
            assertEquals(RFBServerEvent.Updated(listOf(FramebufferRect(1, 1, 2, 2)), wireBytes = 32), event)
            assertEquals(Pixel.argb(red = 10, green = 20, blue = 30), session.framebuffer.pixel(x = 2, y = 2))
            assertEquals(Pixel.BLACK, session.framebuffer.pixel(x = 0, y = 0))

            assertArrayEquals(
                RFBClientMessage.framebufferUpdateRequest(FramebufferRect(0, 0, 32, 16), incremental = true),
                stream.written,
            )
        }
    }

    /**
     * Two tiles side by side in one 32x16 rectangle: one raw, one a
     * background with a coloured subrectangle. Reading it right means
     * finding where the first tile ends with no length to go on.
     */
    @Test
    fun testReadsHextileFromTheStreamTileByTile() {
        runSuspend {
            val rawTile = bytes(1) + repeated(256, px(255, 0, 0))
            // background, any subrects, coloured: 2 + 8 + 16
            val painted = bytes(26) + px(0, 0, 255) + bytes(1) + px(0, 255, 0) + bytes(0x00, 0x11)
            val script = update(rectHeader(0, 0, 32, 16, Encoding.HEXTILE) + rawTile + painted) + bytes(2)
            val (session, stream) = start(script)

            session.next(stream)
            assertEquals(Pixel.argb(255, 0, 0), session.framebuffer.pixel(x = 5, y = 5))
            assertEquals(Pixel.argb(0, 255, 0), session.framebuffer.pixel(x = 16, y = 0))
            assertEquals(Pixel.argb(0, 255, 0), session.framebuffer.pixel(x = 17, y = 1))
            assertEquals(Pixel.argb(0, 0, 255), session.framebuffer.pixel(x = 18, y = 2))

            // The bell after it is read as a message of its own: nothing was
            // over- or under-read.
            val next = session.next(stream)
            assertEquals(RFBServerEvent.Bell, next)
            assertEquals(0, stream.remaining)
        }
    }

    @Test
    fun testCopiesWithCopyRect() {
        runSuspend {
            val red = repeated(4, px(255, 0, 0))
            val script = update(
                rectHeader(0, 0, 2, 2, Encoding.RAW) + red,
                rectHeader(10, 10, 2, 2, Encoding.COPY_RECT) + u16(0) + u16(0),
            )
            val (session, stream) = start(script)
            val event = session.next(stream)
            assertEquals(
                RFBServerEvent.Updated(
                    listOf(FramebufferRect(0, 0, 2, 2), FramebufferRect(10, 10, 2, 2)),
                    wireBytes = 4 + (12 + 16) + (12 + 4),
                ),
                event,
            )
            assertEquals(Pixel.argb(255, 0, 0), session.framebuffer.pixel(x = 11, y = 11))
        }
    }

    @Test
    fun testResizesAndAsksForAFullPicture() {
        runSuspend {
            val (session, stream) = start(update(rectHeader(0, 0, 64, 48, Encoding.DESKTOP_SIZE)))
            stream.clearWritten()
            val event = session.next(stream)
            assertEquals(RFBServerEvent.Resized(width = 64, height = 48), event)
            assertEquals(64, session.framebuffer.width)
            assertArrayEquals(
                RFBClientMessage.framebufferUpdateRequest(FramebufferRect(0, 0, 64, 48), incremental = false),
                stream.written,
            )
        }
    }

    @Test
    fun testReadsTheRemoteClipboard() {
        runSuspend {
            val text = "hola ".encodeToByteArray() + bytes(0xF1) // ñ in Latin-1
            val (session, stream) = start(bytes(3, 0, 0, 0) + i32(text.size) + text)
            val event = session.next(stream)
            assertEquals(RFBServerEvent.Clipboard("hola ñ"), event)
        }
    }

    /** A 9x2 pointer: past one mask byte per row, so the row padding counts. */
    @Test
    fun testReadsThePointerShapeWithItsMask() {
        runSuspend {
            val pixels = repeated(18, px(255, 0, 0))
            // Row 0: only the first and the ninth pixel shown; row 1: all but the last.
            val mask = bytes(0b1000_0000, 0b1000_0000, 0b1111_1111, 0b0000_0000)
            val stream = ScriptedStream(update(rectHeader(3, 1, 9, 2, Encoding.CURSOR) + pixels + mask))
            val session = RFBSession.start(stream, serverInit(32, 16), encodings = RFBSession.ENCODINGS + Encoding.CURSOR.value)

            val event = session.next(stream) as RFBServerEvent.Updated
            val cursor = event.cursor!!
            assertEquals(listOf(9, 2, 3, 1), listOf(cursor.width, cursor.height, cursor.hotX, cursor.hotY))
            val red = Pixel.argb(red = 255, green = 0, blue = 0)
            assertEquals(red, cursor.pixels[0])
            assertEquals(0, cursor.pixels[1])
            assertEquals(red, cursor.pixels[8])
            assertEquals(red, cursor.pixels[9 + 7])
            assertEquals(0, cursor.pixels[9 + 8])
            assertEquals(emptyList<FramebufferRect>(), event.rects)
        }
    }

    @Test
    fun testRefusesAnEncodingItDidNotOffer() {
        val (session, stream) = runSuspend { start(update(rectHeader(0, 0, 1, 1, Encoding.TIGHT))) }
        assertThrows<WireException> { runSuspend { session.next(stream) } }
    }

    @Test
    fun testRefusesAnUnknownMessage() {
        val (session, stream) = runSuspend { start(bytes(150)) }
        assertThrows<WireException> { runSuspend { session.next(stream) } }
    }
}
