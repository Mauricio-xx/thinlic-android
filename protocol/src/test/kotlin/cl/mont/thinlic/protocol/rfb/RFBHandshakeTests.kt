package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.ScriptedStream
import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.runSuspend
import cl.mont.thinlic.protocol.sequence
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RFBHandshakeTests {

    private fun be32(value: Long): ByteArray = ByteArray(4) { (value shr (24 - 8 * it)).toByte() }

    private fun reason(text: String): ByteArray {
        val utf8 = text.encodeToByteArray()
        return be32(utf8.size.toLong()) + utf8
    }

    /**
     * ServerInit as the real ThinLinc server sent it: 1920x1080 and the
     * pixel format bytes recorded from that session.
     */
    private fun serverInit(name: String = "user@desktop"): ByteArray =
        bytes(0x07, 0x80, 0x04, 0x38) +
            bytes(0x20, 0x18, 0x00, 0x01, 0x00, 0xff, 0x00, 0xff, 0x00, 0xff, 0x10, 0x08, 0x00, 0, 0, 0) +
            reason(name)

    private val greeting = "RFB 003.008\n".encodeToByteArray()
    private val challenge = sequence(16)

    /** DES of `challenge` under bit-reversed "password", from openssl. */
    private val expectedResponse = bytes(
        0xb8, 0x66, 0x92, 0x41, 0x25, 0xc8, 0xee, 0xbb,
        0x9d, 0xeb, 0xc1, 0xdb, 0x61, 0xc5, 0x38, 0xe2,
    )

    @Test
    fun testAuthenticatesTheWayThinLincAsks() {
        runSuspend {
            val stream = ScriptedStream(greeting + bytes(1, 2) + challenge + be32(0) + serverInit())
            val result = RFBHandshake.perform(stream, "password".encodeToByteArray())

            assertEquals(1920, result.width)
            assertEquals(1080, result.height)
            assertEquals("user@desktop", result.name)
            assertEquals(PixelFormat.BGRA32, result.pixelFormat)

            assertArrayEquals(greeting + bytes(2) + expectedResponse + bytes(1), stream.written)
        }
    }

    @Test
    fun testPrefersNoneWhenOffered() {
        runSuspend {
            val stream = ScriptedStream(greeting + bytes(2, 2, 1) + be32(0) + serverInit())
            RFBHandshake.perform(stream, "password".encodeToByteArray())
            assertArrayEquals(greeting + bytes(1) + bytes(1), stream.written)
        }
    }

    @Test
    fun testAsksForAnExclusiveSessionWhenTold() {
        runSuspend {
            val stream = ScriptedStream(greeting + bytes(1, 1) + be32(0) + serverInit())
            RFBHandshake.perform(stream, password = null, shared = false)
            assertEquals(0.toByte(), stream.written.last())
        }
    }

    @Test
    fun testReportsTheReasonWhenNoTypeIsOffered() {
        val stream = ScriptedStream(greeting + bytes(0) + reason("Too many connections"))
        assertHandshakeFails(RFBHandshakeException.Refused("Too many connections")) {
            RFBHandshake.perform(stream, password = null)
        }
    }

    @Test
    fun testReportsTheReasonWhenAuthenticationFails() {
        val stream = ScriptedStream(greeting + bytes(1, 2) + challenge + be32(1) + reason("Authentication failure"))
        assertHandshakeFails(RFBHandshakeException.AuthenticationFailed("Authentication failure")) {
            RFBHandshake.perform(stream, "wrong".encodeToByteArray())
        }
    }

    @Test
    fun testNeedsAPasswordForVNCAuthentication() {
        val stream = ScriptedStream(greeting + bytes(1, 2))
        assertHandshakeFails(RFBHandshakeException.PasswordRequired) {
            RFBHandshake.perform(stream, password = null)
        }
    }

    @Test
    fun testRefusesSecurityTypesItCannotDo() {
        val stream = ScriptedStream(greeting + bytes(1, 19))
        assertHandshakeFails(RFBHandshakeException.NoUsableSecurityType(listOf(19))) {
            RFBHandshake.perform(stream, "password".encodeToByteArray())
        }
    }

    @Test
    fun testRefusesOlderProtocolVersions() {
        val stream = ScriptedStream("RFB 003.003\n".encodeToByteArray())
        assertHandshakeFails(RFBHandshakeException.UnsupportedVersion(ProtocolVersion.V3_3)) {
            RFBHandshake.perform(stream, password = null)
        }
    }

    private fun assertHandshakeFails(expected: RFBHandshakeException, body: suspend () -> Unit) {
        val error = assertThrows<RFBHandshakeException> { runSuspend(body) }
        assertEquals(expected, error)
    }
}
