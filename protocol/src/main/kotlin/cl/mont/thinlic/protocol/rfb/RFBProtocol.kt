package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.WireException

// RFB protocol constants. The numbers come from RFC 6143 and, for encodings the
// RFC does not cover, from the TigerVNC registry — TigerVNC being the base of
// the `vncviewer` that the official ThinLinc client ships.

/**
 * An RFB protocol version, as exchanged in the first 12 bytes of a
 * connection: `"RFB 003.008\n"`.
 */
data class ProtocolVersion(val major: Int, val minor: Int) : Comparable<ProtocolVersion> {

    /** The 12 bytes to send. */
    val wireBytes: ByteArray
        get() = "RFB ${major.toString().padStart(3, '0')}.${minor.toString().padStart(3, '0')}\n"
            .encodeToByteArray()

    override fun compareTo(other: ProtocolVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor })

    companion object {
        val V3_3 = ProtocolVersion(3, 3)
        val V3_7 = ProtocolVersion(3, 7)
        val V3_8 = ProtocolVersion(3, 8)

        /**
         * The version the client asks for. 3.8 is the one that defines a
         * human-readable failure reason and an always-present `SecurityResult`.
         */
        val PREFERRED = V3_8

        /** The fixed size of the greeting on the wire. */
        const val WIRE_SIZE = 12

        /** Parses the 12 bytes `"RFB 003.008\n"`. */
        fun fromWireBytes(wireBytes: ByteArray): ProtocolVersion {
            if (wireBytes.size != WIRE_SIZE) {
                throw WireException.Malformed("RFB greeting is ${wireBytes.size} bytes, must be $WIRE_SIZE")
            }
            if (wireBytes.any { it < 0 }) {
                throw WireException.Malformed("RFB greeting is not ASCII")
            }
            val text = String(wireBytes, Charsets.US_ASCII)
            // Rigid format: "RFB " + 3 digits + "." + 3 digits + "\n"
            if (!text.startsWith("RFB ") || !text.endsWith("\n")) {
                throw WireException.Malformed("unexpected RFB greeting format: ${text.quoted()}")
            }
            val parts = text.substring(4, text.length - 1).split('.')
            val major = parts.getOrNull(0)?.takeIf { it.length == 3 }?.toIntOrNull()
            val minor = parts.getOrNull(1)?.takeIf { it.length == 3 }?.toIntOrNull()
            if (parts.size != 2 || major == null || minor == null) {
                throw WireException.Malformed("unreadable RFB version: ${text.quoted()}")
            }
            return ProtocolVersion(major, minor)
        }

        private fun String.quoted() = "\"" + replace("\n", "\\n") + "\""
    }
}

/** A handshake security type (RFC 6143 section 7.1.2). */
enum class SecurityType(val value: Int) {
    /** The connection failed; the server sends a reason and closes. */
    INVALID(0),

    /**
     * No authentication. Preferred when offered, since the stream already
     * runs inside SSH, but ThinLinc's VNC server does not offer it.
     */
    NONE(1),

    /**
     * VNC's DES challenge-response, capped at an 8-byte key. This is what a
     * ThinLinc session actually asks for, with the per-session password from
     * `reconnect_session` (see [VNCAuth]).
     */
    VNC_AUTHENTICATION(2),

    /** A TLS wrapper with sub-types. The official client supports it. */
    VE_NCRYPT(19),
}

/** The outcome of the security phase (RFC 6143 section 7.1.3). */
enum class SecurityResult(val value: Long) {
    OK(0),
    FAILED(1),
}

/** Client-to-server message types (RFC 6143 section 7.5). */
enum class ClientMessageType(val value: Int) {
    SET_PIXEL_FORMAT(0),
    SET_ENCODINGS(2),
    FRAMEBUFFER_UPDATE_REQUEST(3),
    KEY_EVENT(4),
    POINTER_EVENT(5),
    CLIENT_CUT_TEXT(6),

    /** Asks the server to change the desktop size (ExtendedDesktopSize extension). */
    SET_DESKTOP_SIZE(251),
}

/** Server-to-client message types (RFC 6143 section 7.6). */
enum class ServerMessageType(val value: Int) {
    FRAMEBUFFER_UPDATE(0),
    SET_COLOUR_MAP_ENTRIES(1),
    BELL(2),
    SERVER_CUT_TEXT(3),
}

/**
 * Rectangle encodings.
 *
 * Negative values are not real encodings: they are pseudo-encodings, a way to
 * advertise capabilities inside the same `SetEncodings` list.
 */
enum class Encoding(val value: Int) {
    // Real encodings
    RAW(0),
    COPY_RECT(1),
    RRE(2),
    CORRE(4),
    HEXTILE(5),
    ZLIB(6),
    TIGHT(7),
    ZRLE(16),

    // Pseudo-encodings

    /**
     * Lets the server change resolution mid-session. This is what makes
     * rotating the phone able to resize the remote desktop.
     */
    DESKTOP_SIZE(-223),

    /** A client-drawn cursor, so it does not lag behind the network. */
    CURSOR(-239),

    /**
     * The ExtendedDesktopSize extension: the server describes its screen
     * layout and accepts `SetDesktopSize`, so the client can make the remote
     * desktop match its own screen. TigerVNC's Xvnc, which ThinLinc ships,
     * supports it.
     */
    EXTENDED_DESKTOP_SIZE(-308),

    /** Tight compression level, from -256 (0) to -247 (9). */
    COMPRESSION_LEVEL_0(-256),

    /** Tight JPEG quality, from -32 (0) to -23 (9). */
    JPEG_QUALITY_0(-32);

    companion object {
        /**
         * Tight compression level as a pseudo-encoding.
         * @param level 0 (fastest) through 9 (most compact).
         */
        fun compressionLevel(level: Int): Int {
            require(level in 0..9) { "compression level outside 0...9: $level" }
            return COMPRESSION_LEVEL_0.value + level
        }

        /**
         * Tight JPEG quality as a pseudo-encoding.
         * @param quality 0 (worst) through 9 (best).
         */
        fun jpegQuality(quality: Int): Int {
            require(quality in 0..9) { "JPEG quality outside 0...9: $quality" }
            return JPEG_QUALITY_0.value + quality
        }
    }
}
