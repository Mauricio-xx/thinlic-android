package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.WireException
import kotlin.io.encoding.Base64

/**
 * VNC authentication (security type 2) and ThinLinc's session password.
 *
 * The VNC server inside a ThinLinc session does not offer `None`, even though
 * the connection already runs inside SSH: it asks for VNC authentication with
 * a per-session password. `reconnect_session` and `new_session` return that
 * password as `vncpassword`, base64 of 8 bytes, DES-encrypted under the
 * fixed key every VNC implementation uses to obfuscate stored passwords. The
 * official client writes those 8 bytes to the file it passes as
 * `-PasswordFile`, and ThinLinc's own web client decrypts them the same way
 * (tlwebaccess/server.py on the server). See docs/PROTOCOL.md.
 */
object VNCAuth {
    /**
     * The well-known key VNC uses to obfuscate stored passwords, in the bit
     * order standard DES expects. It is in every VNC source tree; it hides
     * nothing from anyone who looks.
     */
    internal val obfuscationKey: ByteArray =
        intArrayOf(0xE8, 0x4A, 0xD6, 0x60, 0xC4, 0x72, 0x1A, 0xE0).map { it.toByte() }.toByteArray()

    /** The 8-byte VNC password inside ThinLinc's `vncpassword` field. */
    fun sessionPassword(vncPasswordField: String): ByteArray {
        val data = try {
            Base64.decode(vncPasswordField)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (data == null || data.size < 8) {
            throw WireException.Malformed("vncpassword is not base64 of 8 bytes")
        }
        return DES(obfuscationKey).decrypt(data.copyOf(8))
    }

    /**
     * The 16-byte answer to the server's 16-byte challenge.
     *
     * The challenge is DES-encrypted as two blocks under the password, with
     * one VNC quirk: each key byte is used bit-reversed. The original VNC
     * code fed the key to a DES library that read bits the other way round,
     * and every implementation since has had to copy that.
     */
    fun response(challenge: ByteArray, password: ByteArray): ByteArray {
        if (challenge.size != 16) {
            throw WireException.Malformed("VNC challenge is ${challenge.size} bytes, must be 16")
        }
        // Passwords are truncated or zero-padded to exactly 8 bytes.
        val padded = password.copyOf(8)
        val des = DES(ByteArray(8) { reverseBits(padded[it]) })
        return des.encrypt(challenge.copyOfRange(0, 8)) + des.encrypt(challenge.copyOfRange(8, 16))
    }

    internal fun reverseBits(byte: Byte): Byte {
        var input = byte.toInt() and 0xFF
        var output = 0
        repeat(8) {
            output = (output shl 1) or (input and 1)
            input = input shr 1
        }
        return output.toByte()
    }
}
