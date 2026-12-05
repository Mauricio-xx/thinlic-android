package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException

/**
 * What the handshake needs from a connection: exact-length reads and writes.
 *
 * Kept this small so the handshake lives in the protocol module, free of any
 * networking library, and tests can drive it with scripted bytes. The
 * transport module supplies the real one over a forwarded SSH channel.
 */
interface RFBByteStream {
    /** Exactly [count] bytes, waiting for as many reads as that takes. */
    suspend fun read(count: Int): ByteArray

    suspend fun write(bytes: ByteArray)
}

/**
 * The server's description of the desktop, sent once the handshake is done
 * (RFC 6143 section 7.3.2).
 */
data class ServerInit(
    val width: Int,
    val height: Int,
    val pixelFormat: PixelFormat,
    val name: String,
) {
    companion object {
        /** Bytes before the name: width, height, pixel format, name length. */
        const val HEADER_SIZE = 4 + PixelFormat.WIRE_SIZE + 4
    }
}

/** Why the RFB handshake failed. The message is fit to show to the user. */
sealed class RFBHandshakeException(message: String) : Exception(message) {
    /** Older than 3.8, which this client does not speak. */
    data class UnsupportedVersion(val version: ProtocolVersion) :
        RFBHandshakeException("The VNC server speaks RFB ${version.major}.${version.minor}; 3.8 is required.")

    /** The server offered no security type, and said why. */
    data class Refused(val reason: String) :
        RFBHandshakeException("The VNC server refused the connection: $reason")

    /** Nothing offered that this client can do. [offered] holds the type numbers. */
    data class NoUsableSecurityType(val offered: List<Int>) :
        RFBHandshakeException("The VNC server offered no supported security type (offered $offered).")

    /** The server wants VNC authentication and no password was supplied. */
    data object PasswordRequired :
        RFBHandshakeException("The VNC server asked for a password and none was available.")

    /** Authentication was rejected. */
    data class AuthenticationFailed(val reason: String) :
        RFBHandshakeException(
            if (reason.isEmpty()) {
                "The VNC server rejected the session password."
            } else {
                "The VNC server rejected the session password: $reason"
            },
        )
}

/**
 * The RFB 3.8 handshake, from the version greeting to `ServerInit`.
 *
 * Measured against a real ThinLinc 4.18 server: it greets with 3.8, offers
 * only VNC authentication (type 2), and accepts the per-session password
 * from `reconnect_session`'s `vncpassword` (see [VNCAuth]).
 */
object RFBHandshake {
    /**
     * Chooses what to answer from the offered security types.
     *
     * `None` wins when offered: the stream already runs inside SSH, so VNC's
     * DES adds nothing. ThinLinc does not offer it, so VNC authentication is
     * what actually happens. VeNCrypt is not implemented.
     *
     * @param offered the security type numbers, 0 through 255.
     */
    fun chooseSecurity(offered: List<Int>, havePassword: Boolean): SecurityType? {
        if (SecurityType.NONE.value in offered) return SecurityType.NONE
        if (SecurityType.VNC_AUTHENTICATION.value in offered && havePassword) {
            return SecurityType.VNC_AUTHENTICATION
        }
        return null
    }

    /**
     * Runs the handshake.
     *
     * @param password the 8-byte VNC password, or null if there is none.
     * @param shared the ClientInit flag. The official client sends shared
     *   (`-Shared=1`) and so does this, but ThinLinc's Xvnc ignores it: every
     *   newly authenticated viewer replaces the one already attached ("Your
     *   connection has been replaced" in the session's xinit.log). Connecting
     *   always takes the session over.
     */
    suspend fun perform(stream: RFBByteStream, password: ByteArray?, shared: Boolean = true): ServerInit {
        val version = ProtocolVersion.fromWireBytes(stream.read(ProtocolVersion.WIRE_SIZE))
        if (version < ProtocolVersion.V3_8) throw RFBHandshakeException.UnsupportedVersion(version)
        stream.write(ProtocolVersion.V3_8.wireBytes)

        val count = stream.read(1)[0].toInt() and 0xFF
        if (count == 0) {
            throw RFBHandshakeException.Refused(readReason(stream))
        }
        val offered = stream.read(count).map { it.toInt() and 0xFF }
        val choice = chooseSecurity(offered, havePassword = password != null)
        if (choice == null) {
            if (SecurityType.VNC_AUTHENTICATION.value in offered) {
                throw RFBHandshakeException.PasswordRequired
            }
            throw RFBHandshakeException.NoUsableSecurityType(offered)
        }
        stream.write(byteArrayOf(choice.value.toByte()))

        if (choice == SecurityType.VNC_AUTHENTICATION && password != null) {
            val challenge = stream.read(16)
            stream.write(VNCAuth.response(challenge, password))
        }

        // In 3.8 SecurityResult comes even after None, and a failure carries
        // a reason.
        val result = ByteReader(stream.read(4))
        if (result.readUInt32() != SecurityResult.OK.value) {
            throw RFBHandshakeException.AuthenticationFailed(readReason(stream))
        }

        stream.write(byteArrayOf(if (shared) 1 else 0))

        val header = ByteReader(stream.read(ServerInit.HEADER_SIZE))
        val width = header.readUInt16()
        val height = header.readUInt16()
        val format = PixelFormat.read(header)
        val nameLength = header.readUInt32()
        if (nameLength > 1L shl 16) {
            throw WireException.Malformed("implausibly long desktop name: $nameLength bytes")
        }
        val nameReader = ByteReader(stream.read(nameLength.toInt()))
        val name = nameReader.readString(nameLength.toInt())
        return ServerInit(width, height, format, name)
    }

    /** A `UInt32` length and that many bytes of text: how 3.8 says why. */
    private suspend fun readReason(stream: RFBByteStream): String {
        val length = ByteReader(stream.read(4)).readUInt32()
        if (length > 1L shl 16) {
            throw WireException.Malformed("implausibly long failure reason: $length bytes")
        }
        return ByteReader(stream.read(length.toInt())).readString(length.toInt())
    }
}
