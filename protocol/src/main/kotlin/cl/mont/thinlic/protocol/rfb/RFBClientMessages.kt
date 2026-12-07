package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.ByteWriter
import cl.mont.thinlic.protocol.wire.codePointList

/**
 * Pointer buttons, as a bit mask (RFC 6143 section 7.5.5).
 *
 * A phone has no physical buttons, so the touch layer synthesises these values
 * from gestures. The wheel is sent as an instantaneous click: set the bit and
 * release it immediately after.
 */
@JvmInline
value class PointerButtons(val rawValue: Int) {
    infix fun or(other: PointerButtons) = PointerButtons(rawValue or other.rawValue)

    operator fun contains(other: PointerButtons) = (rawValue and other.rawValue) == other.rawValue

    companion object {
        val NONE = PointerButtons(0)
        val LEFT = PointerButtons(1 shl 0)
        val MIDDLE = PointerButtons(1 shl 1)
        val RIGHT = PointerButtons(1 shl 2)
        val WHEEL_UP = PointerButtons(1 shl 3)
        val WHEEL_DOWN = PointerButtons(1 shl 4)

        /** Buttons 6 and 7, the horizontal wheel, as X numbers them. */
        val WHEEL_LEFT = PointerButtons(1 shl 5)
        val WHEEL_RIGHT = PointerButtons(1 shl 6)
    }
}

/**
 * A rectangle in framebuffer coordinates.
 *
 * Every field is a `UInt16` on the wire; [write] truncates to that width.
 */
data class FramebufferRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val isEmpty: Boolean get() = width == 0 || height == 0

    /**
     * `width * height`. Can overflow for a hostile 65535x65535 rectangle, so
     * check it against the framebuffer ([Framebuffer.contains]) before using it
     * to size a read.
     */
    val pixelCount: Int get() = width * height

    fun write(writer: ByteWriter) {
        writer.writeUInt16(x)
        writer.writeUInt16(y)
        writer.writeUInt16(width)
        writer.writeUInt16(height)
    }

    companion object {
        fun read(reader: ByteReader) = FramebufferRect(
            x = reader.readUInt16(),
            y = reader.readUInt16(),
            width = reader.readUInt16(),
            height = reader.readUInt16(),
        )
    }
}

/**
 * Encoder for the messages the client sends to the server.
 *
 * These are stateless and return bytes, so they can be tested without a socket.
 */
object RFBClientMessage {

    /** `SetPixelFormat`: imposes a pixel format (RFC 6143 section 7.5.1). */
    fun setPixelFormat(format: PixelFormat): ByteArray {
        val w = ByteWriter(20)
        w.writeUInt8(ClientMessageType.SET_PIXEL_FORMAT.value)
        w.writePadding(3)
        format.write(w)
        return w.bytes
    }

    /**
     * `SetEncodings`: advertises the supported encodings, in preference order
     * (RFC 6143 section 7.5.2).
     *
     * Order matters: the server uses the first one it can produce.
     * Pseudo-encodings go in the same list even though they are not encodings.
     */
    fun setEncodings(encodings: List<Int>): ByteArray {
        val w = ByteWriter(4 + encodings.size * 4)
        w.writeUInt8(ClientMessageType.SET_ENCODINGS.value)
        w.writePadding(1)
        w.writeUInt16(encodings.size)
        for (encoding in encodings) {
            w.writeInt32(encoding)
        }
        return w.bytes
    }

    /**
     * `FramebufferUpdateRequest` (RFC 6143 section 7.5.3).
     *
     * @param incremental `false` asks for the whole contents of the rectangle;
     *   `true` asks only for what changed. After the first full refresh we
     *   always ask for incrementals, which is what keeps traffic down.
     */
    fun framebufferUpdateRequest(rect: FramebufferRect, incremental: Boolean): ByteArray {
        val w = ByteWriter(10)
        w.writeUInt8(ClientMessageType.FRAMEBUFFER_UPDATE_REQUEST.value)
        w.writeBool(incremental)
        rect.write(w)
        return w.bytes
    }

    /**
     * `KeyEvent` (RFC 6143 section 7.5.4).
     *
     * @param keysym an X11 keysym. See `Keysym`.
     * @param down `true` on press, `false` on release. Both must always be
     *   sent: a missing release leaves the key stuck on the server, and with
     *   Ctrl or Alt that breaks the whole session.
     */
    fun keyEvent(keysym: Int, down: Boolean): ByteArray {
        val w = ByteWriter(8)
        w.writeUInt8(ClientMessageType.KEY_EVENT.value)
        w.writeBool(down)
        w.writePadding(2)
        w.writeUInt32(keysym)
        return w.bytes
    }

    /** `PointerEvent` (RFC 6143 section 7.5.5). */
    fun pointerEvent(x: Int, y: Int, buttons: PointerButtons): ByteArray {
        val w = ByteWriter(6)
        w.writeUInt8(ClientMessageType.POINTER_EVENT.value)
        w.writeUInt8(buttons.rawValue)
        w.writeUInt16(x)
        w.writeUInt16(y)
        return w.bytes
    }

    /**
     * `ClientCutText`: sends the clipboard to the server
     * (RFC 6143 section 7.5.6).
     *
     * The protocol defines this field as Latin-1, not UTF-8. Characters with
     * no Latin-1 equivalent are replaced with `?`, which is what other
     * clients do. One byte per Unicode code point, not per UTF-16 unit.
     */
    fun clientCutText(text: String): ByteArray {
        val latin1 = text.codePointList()
            .map { if (it <= 0xFF) it.toByte() else '?'.code.toByte() }
            .toByteArray()
        val w = ByteWriter(8 + latin1.size)
        w.writeUInt8(ClientMessageType.CLIENT_CUT_TEXT.value)
        w.writePadding(3)
        w.writeUInt32(latin1.size)
        w.writeBytes(latin1)
        return w.bytes
    }

    /**
     * `SetDesktopSize` (ExtendedDesktopSize extension): asks the server to
     * resize the desktop to [width] x [height], laid out as [screens]. The
     * server answers with an ExtendedDesktopSize rectangle saying whether it
     * did.
     */
    fun setDesktopSize(width: Int, height: Int, screens: List<RFBScreen>): ByteArray {
        val w = ByteWriter(8 + screens.size * RFBScreen.WIRE_SIZE)
        w.writeUInt8(ClientMessageType.SET_DESKTOP_SIZE.value)
        w.writePadding(1)
        w.writeUInt16(width)
        w.writeUInt16(height)
        w.writeUInt8(screens.size)
        w.writePadding(1)
        screens.forEach { it.write(w) }
        return w.bytes
    }
}

/**
 * One screen of the remote desktop's layout (ExtendedDesktopSize extension).
 * A single-monitor desktop has one, covering the whole framebuffer.
 */
data class RFBScreen(val id: Long, val x: Int, val y: Int, val width: Int, val height: Int, val flags: Long = 0) {
    fun write(w: ByteWriter) {
        w.writeUInt32(id)
        w.writeUInt16(x); w.writeUInt16(y); w.writeUInt16(width); w.writeUInt16(height)
        w.writeUInt32(flags)
    }

    companion object {
        const val WIRE_SIZE = 16

        fun read(r: ByteReader) = RFBScreen(
            id = r.readUInt32(), x = r.readUInt16(), y = r.readUInt16(),
            width = r.readUInt16(), height = r.readUInt16(), flags = r.readUInt32(),
        )
    }
}
