package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.ByteWriter
import cl.mont.thinlic.protocol.wire.WireException

/**
 * An RFB pixel format. Exactly 16 bytes on the wire.
 *
 * Defined in RFC 6143 section 7.4. The server sends its own in `ServerInit`,
 * and the client may impose a different one with `SetPixelFormat` — which is
 * what we do. [BGRA32] is the default and turns into the framebuffer's ARGB
 * `Int`s with a byte shuffle; [RGB565] and [BGR233] trade colour depth for
 * bandwidth and go through a lookup table (see [PixelConverter]). Whatever
 * the format, the framebuffer itself is always ARGB.
 *
 * Unsigned wire fields are held as [Int].
 */
data class PixelFormat(
    /** Bits per pixel on the wire. RFB allows only 8, 16 or 32. */
    val bitsPerPixel: Int,
    /** Significant colour bits. Always <= [bitsPerPixel]. */
    val depth: Int,
    /** Whether multi-byte values arrive big-endian. */
    val bigEndian: Boolean,
    /** Whether colour lives in the max/shift fields or in a colour map. */
    val trueColour: Boolean,
    val redMax: Int,
    val greenMax: Int,
    val blueMax: Int,
    val redShift: Int,
    val greenShift: Int,
    val blueShift: Int,
) {
    /** Bytes per pixel. RFB guarantees [bitsPerPixel] is a multiple of 8. */
    val bytesPerPixel: Int get() = bitsPerPixel / 8

    fun write(writer: ByteWriter) {
        writer.writeUInt8(bitsPerPixel)
        writer.writeUInt8(depth)
        writer.writeBool(bigEndian)
        writer.writeBool(trueColour)
        writer.writeUInt16(redMax)
        writer.writeUInt16(greenMax)
        writer.writeUInt16(blueMax)
        writer.writeUInt8(redShift)
        writer.writeUInt8(greenShift)
        writer.writeUInt8(blueShift)
        writer.writePadding(3)
    }

    companion object {
        /** The fixed size of this structure on the wire. */
        const val WIRE_SIZE = 16

        /**
         * 32 bpp, 8 bits per channel, little-endian, high byte unused.
         *
         * This is the format the client requests. Little-endian with these
         * shifts lays each pixel out on the wire as B,G,R,X, which the
         * framebuffer turns into an Android `ARGB_8888` `Int` (see
         * [Framebuffer]) with no colour maths.
         */
        val BGRA32 = PixelFormat(
            bitsPerPixel = 32,
            depth = 24,
            bigEndian = false,
            trueColour = true,
            redMax = 255,
            greenMax = 255,
            blueMax = 255,
            redShift = 16,
            greenShift = 8,
            blueShift = 0,
        )

        /**
         * 16 bpp, 5-6-5, little-endian: half the bytes of [BGRA32], with
         * banding visible only in smooth gradients.
         */
        val RGB565 = PixelFormat(
            bitsPerPixel = 16,
            depth = 16,
            bigEndian = false,
            trueColour = true,
            redMax = 31,
            greenMax = 63,
            blueMax = 31,
            redShift = 11,
            greenShift = 5,
            blueShift = 0,
        )

        /**
         * 8 bpp, 2-3-3 with blue in the top two bits: a quarter of the bytes
         * of [BGRA32], for very slow links. The layout is the one TigerVNC
         * calls BGR233 (red in the low bits).
         */
        val BGR233 = PixelFormat(
            bitsPerPixel = 8,
            depth = 8,
            bigEndian = false,
            trueColour = true,
            redMax = 7,
            greenMax = 7,
            blueMax = 3,
            redShift = 0,
            greenShift = 3,
            blueShift = 6,
        )

        /** Reads a pixel format from the wire. */
        fun read(reader: ByteReader): PixelFormat {
            val bpp = reader.readUInt8()
            if (bpp != 8 && bpp != 16 && bpp != 32) {
                throw WireException.Malformed("invalid bitsPerPixel: $bpp, RFB allows only 8, 16 or 32")
            }
            val depth = reader.readUInt8()
            if (depth > bpp) {
                throw WireException.Malformed("depth $depth exceeds bitsPerPixel $bpp")
            }
            val format = PixelFormat(
                bitsPerPixel = bpp,
                depth = depth,
                bigEndian = reader.readBool(),
                trueColour = reader.readBool(),
                redMax = reader.readUInt16(),
                greenMax = reader.readUInt16(),
                blueMax = reader.readUInt16(),
                redShift = reader.readUInt8(),
                greenShift = reader.readUInt8(),
                blueShift = reader.readUInt8(),
            )
            reader.skip(3) // padding
            return format
        }
    }
}
