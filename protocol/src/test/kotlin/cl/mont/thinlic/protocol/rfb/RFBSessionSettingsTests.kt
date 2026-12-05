package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.ScriptedStream
import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.runSuspend
import cl.mont.thinlic.protocol.wire.WireException
import java.util.zip.Deflater
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Pixel formats, encodings, pacing and byte counts: the session's live-quality knobs. */
class RFBSessionSettingsTests {

    private fun u16(v: Int): ByteArray = bytes((v shr 8) and 0xFF, v and 0xFF)

    private fun i32(v: Int): ByteArray = ByteArray(4) { (v shr (24 - 8 * it)).toByte() }

    private fun rectHeader(x: Int, y: Int, w: Int, h: Int, encoding: Encoding): ByteArray =
        u16(x) + u16(y) + u16(w) + u16(h) + i32(encoding.value)

    private fun update(vararg rects: ByteArray): ByteArray =
        bytes(0, 0) + u16(rects.size) + rects.fold(ByteArray(0)) { acc, r -> acc + r }

    private val serverInit = ServerInit(32, 16, PixelFormat.BGRA32, "test")
    private val whole = FramebufferRect(0, 0, 32, 16)

    private fun incremental() = RFBClientMessage.framebufferUpdateRequest(whole, incremental = true)
    private fun full() = RFBClientMessage.framebufferUpdateRequest(whole, incremental = false)

    @Test
    fun testEncodingsForListsTightFirstAndJpegOnlyWhenAsked() {
        assertEquals(
            listOf(7, 1, 5, 0, -308, -223, Encoding.compressionLevel(2), Encoding.jpegQuality(6)),
            RFBSession.encodingsFor(tight = true, jpegQuality = 6, compressionLevel = 2),
        )
        assertEquals(
            listOf(1, 5, 0, -308, -223, Encoding.compressionLevel(9)),
            RFBSession.encodingsFor(tight = false, jpegQuality = null, compressionLevel = 9),
        )
    }

    @Test
    fun testStartsWithTheChosenFormatAndEncodings() {
        runSuspend {
            val encodings = RFBSession.encodingsFor(tight = true, jpegQuality = 5, compressionLevel = 1)
            val stream = ScriptedStream(ByteArray(0))
            RFBSession.start(stream, serverInit, PixelFormat.RGB565, encodings, jpegDecoder = imageIoJpegDecoder)
            assertArrayEquals(
                RFBClientMessage.setPixelFormat(PixelFormat.RGB565) + RFBClientMessage.setEncodings(encodings) + full(),
                stream.written,
            )
        }
    }

    @Test
    fun testJpegQualityIsNotAdvertisedWithoutADecoder() {
        runSuspend {
            val encodings = RFBSession.encodingsFor(tight = true, jpegQuality = 5, compressionLevel = 1)
            val stream = ScriptedStream(ByteArray(0))
            val session = RFBSession.start(stream, serverInit, encodings = encodings)
            val withoutJpeg = RFBSession.encodingsFor(tight = true, jpegQuality = null, compressionLevel = 1)
            assertEquals(withoutJpeg, session.encodings)
            assertArrayEquals(
                RFBClientMessage.setPixelFormat(PixelFormat.BGRA32) + RFBClientMessage.setEncodings(withoutJpeg) + full(),
                stream.written,
            )
        }
    }

    @Test
    fun testRejectsColourMappedFormats() {
        val colourMapped = PixelFormat.BGR233.copy(trueColour = false)
        assertThrows<IllegalArgumentException> {
            runSuspend { RFBSession.start(ScriptedStream(ByteArray(0)), serverInit, colourMapped) }
        }
        val session = runSuspend { RFBSession.start(ScriptedStream(ByteArray(0)), serverInit) }
        assertThrows<IllegalArgumentException> { session.requestSettings(colourMapped, RFBSession.ENCODINGS) }
    }

    @Test
    fun testFormatChangeWaitsForTheUpdateThenRestartsTheStream() {
        runSuspend {
            // First update in BGRA32; the second, after the change, in BGR233.
            val first = update(rectHeader(0, 0, 1, 1, Encoding.RAW) + bytes(0, 0, 255, 0))
            val second = update(rectHeader(1, 0, 2, 1, Encoding.RAW) + bytes(0x38, 0xC0))
            val stream = ScriptedStream(first + second)
            val session = RFBSession.start(stream, serverInit)
            stream.clearWritten()

            session.requestSettings(PixelFormat.BGR233, RFBSession.ENCODINGS)
            assertEquals(0, stream.written.size, "nothing may be sent while an update is outstanding")
            assertEquals(PixelFormat.BGRA32, session.pixelFormat)

            session.next(stream)
            assertEquals(Pixel.argb(255, 0, 0), session.framebuffer.pixel(0, 0))
            assertArrayEquals(
                RFBClientMessage.setPixelFormat(PixelFormat.BGR233) +
                    RFBClientMessage.setEncodings(RFBSession.ENCODINGS) +
                    full(),
                stream.written,
            )
            assertEquals(PixelFormat.BGR233, session.pixelFormat)

            stream.clearWritten()
            session.next(stream)
            assertEquals(Pixel.argb(0, 255, 0), session.framebuffer.pixel(1, 0))
            assertEquals(Pixel.argb(0, 0, 255), session.framebuffer.pixel(2, 0))
            // Settings are applied once; the loop is back to incrementals.
            assertArrayEquals(incremental(), stream.written)
        }
    }

    @Test
    fun testEncodingChangeAloneKeepsTheRequestIncremental() {
        runSuspend {
            val stream = ScriptedStream(update())
            val session = RFBSession.start(stream, serverInit)
            stream.clearWritten()
            val tight = RFBSession.encodingsFor(tight = true, jpegQuality = null, compressionLevel = 6)
            session.requestSettings(PixelFormat.BGRA32, tight)
            session.next(stream)
            assertArrayEquals(RFBClientMessage.setEncodings(tight) + incremental(), stream.written)
        }
    }

    @Test
    fun testLaterRequestReplacesAnEarlierOne() {
        runSuspend {
            val stream = ScriptedStream(update())
            val session = RFBSession.start(stream, serverInit)
            stream.clearWritten()
            session.requestSettings(PixelFormat.RGB565, RFBSession.ENCODINGS)
            session.requestSettings(PixelFormat.BGRA32, listOf(Encoding.RAW.value))
            session.next(stream)
            assertArrayEquals(RFBClientMessage.setEncodings(listOf(Encoding.RAW.value)) + incremental(), stream.written)
        }
    }

    @Test
    fun testTightIsDecodedWhenAdvertised() {
        runSuspend {
            val row = (0 until 32).fold(ByteArray(0)) { acc, _ -> acc + bytes(1, 2, 3) }
            val compressed = deflateSync(Deflater(), row)
            val tightRect = rectHeader(0, 0, 32, 1, Encoding.TIGHT) + bytes(0x00) + compactLength(compressed.size) + compressed
            val fill = rectHeader(0, 1, 32, 15, Encoding.TIGHT) + bytes(0x80, 9, 8, 7)
            val script = update(tightRect, fill) + bytes(2)
            val encodings = RFBSession.encodingsFor(tight = true, jpegQuality = null, compressionLevel = 6)
            val stream = ScriptedStream(script)
            val session = RFBSession.start(stream, serverInit, encodings = encodings)

            val event = session.next(stream)
            assertEquals(Pixel.argb(1, 2, 3), session.framebuffer.pixel(31, 0))
            assertEquals(Pixel.argb(9, 8, 7), session.framebuffer.pixel(5, 9))
            assertEquals(
                RFBServerEvent.Updated(listOf(FramebufferRect(0, 0, 32, 1), FramebufferRect(0, 1, 32, 15)), wireBytes = script.size - 1),
                event,
            )
            // Read exactly: the bell is its own message.
            assertEquals(RFBServerEvent.Bell, session.next(stream))
            assertEquals(0, stream.remaining)
            session.close()
        }
    }

    @Test
    fun testTightJpegThroughTheSession() {
        runSuspend {
            val jpeg = solidJpeg(32, 16, 0x0000FF)
            val script = update(rectHeader(0, 0, 32, 16, Encoding.TIGHT) + bytes(0x90) + compactLength(jpeg.size) + jpeg)
            val encodings = RFBSession.encodingsFor(tight = true, jpegQuality = 8, compressionLevel = 6)
            val stream = ScriptedStream(script)
            val session = RFBSession.start(stream, serverInit, encodings = encodings, jpegDecoder = imageIoJpegDecoder)
            session.next(stream)
            val pixel = session.framebuffer.pixel(16, 8)!!
            assertEquals(true, (pixel and 0xFF) > 200 && ((pixel shr 16) and 0xFF) < 40, "expected blue, got ${pixel.toUInt().toString(16)}")
        }
    }

    @Test
    fun testHextileFromTheStreamInRGB565() {
        runSuspend {
            // One raw 16x16 tile of red (2 bytes per pixel), then a bell.
            val rawTile = bytes(1) + (0 until 256).fold(ByteArray(0)) { acc, _ -> acc + bytes(0x00, 0xF8) }
            val script = update(rectHeader(0, 0, 16, 16, Encoding.HEXTILE) + rawTile) + bytes(2)
            val stream = ScriptedStream(script)
            val session = RFBSession.start(stream, serverInit, PixelFormat.RGB565)
            session.next(stream)
            assertEquals(Pixel.argb(255, 0, 0), session.framebuffer.pixel(15, 15))
            assertEquals(RFBServerEvent.Bell, session.next(stream))
            assertEquals(0, stream.remaining)
        }
    }

    @Test
    fun testPacerRunsBeforeTheIncrementalRequest() {
        runSuspend {
            lateinit var stream: ScriptedStream
            val writtenWhenPaced = mutableListOf<Int>()
            stream = ScriptedStream(update() + update())
            val session = RFBSession.start(stream, serverInit, pacer = { writtenWhenPaced += stream.written.size })
            stream.clearWritten()
            session.next(stream)
            assertEquals(listOf(0), writtenWhenPaced, "the request must not go out before the pacer returns")
            assertArrayEquals(incremental(), stream.written)
            session.next(stream)
            assertEquals(2, writtenWhenPaced.size)
        }
    }

    @Test
    fun testPacerDoesNotDelayTheRefreshAfterAResize() {
        runSuspend {
            var paced = 0
            val stream = ScriptedStream(update(rectHeader(0, 0, 64, 48, Encoding.DESKTOP_SIZE)))
            val session = RFBSession.start(stream, serverInit, pacer = { paced++ })
            session.next(stream)
            assertEquals(0, paced)
        }
    }

    @Test
    fun testWireBytesCountTheWholeMessage() {
        runSuspend {
            val stream = ScriptedStream(update() + update(rectHeader(0, 0, 1, 1, Encoding.COPY_RECT) + u16(1) + u16(1)))
            val session = RFBSession.start(stream, serverInit)
            assertEquals(RFBServerEvent.Updated(emptyList(), wireBytes = 4), session.next(stream))
            assertEquals(
                RFBServerEvent.Updated(listOf(FramebufferRect(0, 0, 1, 1)), wireBytes = 4 + 12 + 4),
                session.next(stream),
            )
        }
    }

    @Test
    fun testEncodingsDroppedByASettingsChangeAreRefused() {
        runSuspend {
            val stream = ScriptedStream(update() + update(rectHeader(0, 0, 1, 1, Encoding.COPY_RECT) + u16(0) + u16(0)))
            val session = RFBSession.start(stream, serverInit)
            session.requestSettings(PixelFormat.BGRA32, listOf(Encoding.RAW.value))
            session.next(stream)
            assertThrows<WireException> { runSuspend { session.next(stream) } }
        }
    }
}
