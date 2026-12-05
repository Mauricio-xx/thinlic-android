package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.ScriptedStream
import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.runSuspend
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExtendedDesktopSizeTests {
    private fun u16(v: Int) = bytes((v shr 8) and 0xFF, v and 0xFF)
    private fun u32(v: Long) = ByteArray(4) { (v shr (24 - 8 * it)).toByte() }

    /** An ExtendedDesktopSize rectangle: reason in x, status in y. */
    private fun extRect(reason: Int, status: Int, w: Int, h: Int, screenId: Long = 7) =
        u16(reason) + u16(status) + u16(w) + u16(h) + u32(Encoding.EXTENDED_DESKTOP_SIZE.value.toLong()) +
            bytes(1, 0, 0, 0) + u32(screenId) + u16(0) + u16(0) + u16(w) + u16(h) + u32(0)

    private fun update(rect: ByteArray) = bytes(0, 0) + u16(1) + rect

    private suspend fun start(script: ByteArray): Pair<RFBSession, ScriptedStream> {
        val stream = ScriptedStream(script)
        val session = RFBSession.start(
            stream, ServerInit(32, 16, PixelFormat.BGRA32, "test"),
            encodings = RFBSession.encodingsFor(tight = false, jpegQuality = null, compressionLevel = 2),
        )
        return session to stream
    }

    @Test
    fun testAdvertisesTheExtension() =
        assertTrue(Encoding.EXTENDED_DESKTOP_SIZE.value in RFBSession.encodingsFor(true, 8, 2))

    @Test
    fun testCannotAskForASizeBeforeTheServerDescribesItsScreens() = runSuspend {
        val (session, _) = start(ByteArray(0))
        assertNull(session.desktopSizeRequest(100, 50))
    }

    @Test
    fun testLearnsTheLayoutAndAsksWithTheServersScreenId() = runSuspend {
        // The server's answer to SetEncodings: same size, layout described.
        val (session, stream) = start(update(extRect(reason = 0, status = 0, w = 32, h = 16, screenId = 7)))
        assertEquals(RFBServerEvent.Updated(emptyList(), wireBytes = 4 + 12 + 4 + 16), session.next(stream))
        assertEquals(listOf(RFBScreen(7, 0, 0, 32, 16)), session.screens)

        val expected = bytes(251, 0) + u16(1280) + u16(800) + bytes(1, 0) +
            u32(7) + u16(0) + u16(0) + u16(1280) + u16(800) + u32(0)
        assertArrayEquals(expected, session.desktopSizeRequest(1280, 800))
    }

    @Test
    fun testResizesWhenTheServerAgrees() = runSuspend {
        val (session, stream) = start(update(extRect(reason = 1, status = 0, w = 64, h = 40)))
        stream.clearWritten()
        assertEquals(RFBServerEvent.Resized(64, 40), session.next(stream))
        assertEquals(64, session.framebuffer.width)
        // A new size calls for a full picture, not an incremental one.
        assertArrayEquals(
            RFBClientMessage.framebufferUpdateRequest(FramebufferRect(0, 0, 64, 40), incremental = false),
            stream.written,
        )
    }

    @Test
    fun testReportsARefusalAndKeepsTheSize() = runSuspend {
        val (session, stream) = start(update(extRect(reason = 1, status = 1, w = 32, h = 16)))
        assertEquals(RFBServerEvent.ResizeRefused(1), session.next(stream))
        assertEquals(32, session.framebuffer.width)
    }
}
