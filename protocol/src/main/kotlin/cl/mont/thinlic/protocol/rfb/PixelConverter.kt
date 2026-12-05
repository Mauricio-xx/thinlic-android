package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader

/**
 * Turns pixels in a true-colour [PixelFormat] into the framebuffer's ARGB
 * `Int`s (see [Pixel]).
 *
 * Each channel is extracted with its shift and max and scaled to 0..255 as
 * `c * 255 / max`. For 8 and 16 bpp every possible pixel value is converted
 * once, up front, into a lookup table (256 or 65536 entries), so decoding is
 * one array load per pixel. 32 bpp formats whose channels are all 8 bits wide
 * (such as [PixelFormat.BGRA32]) need no scaling and are shuffled directly.
 *
 * Building a 16 bpp converter allocates 256 KiB; build one per format change,
 * not per rectangle.
 */
class PixelConverter(val format: PixelFormat) {
    init {
        require(format.trueColour) { "colour-mapped pixel formats are not supported" }
        require(format.bitsPerPixel == 8 || format.bitsPerPixel == 16 || format.bitsPerPixel == 32) {
            "invalid bitsPerPixel: ${format.bitsPerPixel}"
        }
        require(format.redShift < 32 && format.greenShift < 32 && format.blueShift < 32) { "shift out of range" }
    }

    /** Bytes per pixel on the wire. */
    val bytesPerPixel: Int = format.bytesPerPixel

    /**
     * Whether Tight sends this format's pixels as a 3-byte `TPIXEL` (R, G, B)
     * instead of a full pixel: true colour, 32 bpp, depth 24, and every
     * channel exactly 8 bits wide (rfbproto, "Tight Encoding").
     */
    val isTight888: Boolean = format.bitsPerPixel == 32 && format.depth == 24 &&
        format.redMax == 255 && format.greenMax == 255 && format.blueMax == 255

    /** Bytes in one Tight `TPIXEL`: 3 for [isTight888] formats, else [bytesPerPixel]. */
    val tightPixelSize: Int = if (isTight888) 3 else bytesPerPixel

    private val eightBitChannels = format.redMax == 255 && format.greenMax == 255 && format.blueMax == 255

    private val lut: IntArray? = when (format.bitsPerPixel) {
        8 -> IntArray(256) { convert(it) }
        16 -> IntArray(65536) { convert(it) }
        else -> null
    }

    private fun scale(value: Int, max: Int): Int = if (max == 0) 0 else value * 255 / max

    private fun convert(value: Int): Int {
        val r = (value ushr format.redShift) and format.redMax
        val g = (value ushr format.greenShift) and format.greenMax
        val b = (value ushr format.blueShift) and format.blueMax
        if (eightBitChannels) return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        return Pixel.argb(scale(r, format.redMax), scale(g, format.greenMax), scale(b, format.blueMax))
    }

    /** The ARGB colour of a raw pixel value. */
    fun toArgb(value: Int): Int {
        val table = lut
        return if (table != null) table[value and (table.size - 1)] else convert(value)
    }

    /** The raw pixel value at [offset], honouring the format's byte order. */
    fun rawValue(bytes: ByteArray, offset: Int): Int {
        fun u(i: Int) = bytes[offset + i].toInt() and 0xFF
        return when (bytesPerPixel) {
            1 -> u(0)
            2 -> if (format.bigEndian) (u(0) shl 8) or u(1) else (u(1) shl 8) or u(0)
            else -> if (format.bigEndian) {
                (u(0) shl 24) or (u(1) shl 16) or (u(2) shl 8) or u(3)
            } else {
                (u(3) shl 24) or (u(2) shl 16) or (u(1) shl 8) or u(0)
            }
        }
    }

    /** The ARGB colour of the wire pixel at [offset]. */
    fun read(bytes: ByteArray, offset: Int): Int = toArgb(rawValue(bytes, offset))

    /** Reads one wire pixel, consuming [bytesPerPixel] bytes. */
    fun read(reader: ByteReader): Int = read(reader.readBytes(bytesPerPixel), 0)

    /** The ARGB colour of the Tight `TPIXEL` at [offset] (see [tightPixelSize]). */
    fun readTight(bytes: ByteArray, offset: Int): Int =
        if (isTight888) {
            Pixel.argb(bytes[offset].toInt(), bytes[offset + 1].toInt(), bytes[offset + 2].toInt())
        } else {
            read(bytes, offset)
        }

    companion object {
        /** The converter for the default format. */
        val BGRA32: PixelConverter by lazy { PixelConverter(PixelFormat.BGRA32) }
    }
}
