package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.WireException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A decoded image: [pixels] are ARGB, row-major, `width * height` of them. */
class DecodedImage(val width: Int, val height: Int, val pixels: IntArray)

/**
 * Decodes the JFIF stream inside a Tight `JpegCompression` rectangle.
 *
 * Injected because JPEG decoding is platform work: the Android app backs it
 * with `BitmapFactory`, tests with `javax.imageio`. Implementations should
 * throw if the data cannot be decoded; the session reports that as a
 * [WireException.Malformed].
 */
fun interface JpegDecoder {
    fun decode(data: ByteArray): DecodedImage
}

/**
 * `Tight` (encoding 7), as specified in rfbproto's "Tight Encoding" and as
 * TigerVNC's `TightDecoder` reads it. This is the encoding ThinLinc's server
 * actually uses when it is offered.
 *
 * Each rectangle starts with a compression-control byte. Its low four bits
 * reset zlib streams 0-3 — even for fill and JPEG rectangles. The high four
 * bits pick the method: `1000` fill (one `TPIXEL` for the whole rectangle),
 * `1001` JPEG (a compact length and a JFIF stream), and anything with bit 7
 * clear is basic compression, with the zlib stream id in bits 4-5 and bit 6
 * saying a filter-id byte follows (copy, palette or gradient). "Basic
 * without zlib" (`1010`, `1110`) needs a pseudo-encoding this client never
 * advertises, so it is refused like any other unknown method.
 *
 * Filtered data shorter than 12 bytes is sent as is; anything longer is a
 * compact length plus zlib data, which continues the chosen stream from the
 * previous rectangle. That is why the four [Inflater]s live as long as the
 * connection, and why one decoder belongs to one session. Call [close] to
 * free their native memory.
 *
 * Like Hextile, a Tight rectangle carries no total length, so it is read
 * piece by piece straight from the [RFBByteStream].
 */
class TightDecoder(private val jpegDecoder: JpegDecoder?) {
    private val streams = Array(4) { Inflater() }

    /** Releases the zlib streams. The decoder must not be used afterwards. */
    fun close() {
        streams.forEach { it.end() }
    }

    /** Reads one Tight rectangle from [stream] and draws it. */
    suspend fun decode(
        rect: FramebufferRect,
        stream: RFBByteStream,
        framebuffer: Framebuffer,
        converter: PixelConverter,
    ) {
        if (!framebuffer.contains(rect)) {
            throw WireException.Malformed("Tight rectangle falls outside the framebuffer")
        }
        val control = readU8(stream)
        for (id in 0 until 4) {
            if ((control and (1 shl id)) != 0) streams[id].reset()
        }
        val method = control shr 4

        when {
            method == FILL -> {
                val pixel = stream.read(converter.tightPixelSize)
                framebuffer.fill(rect, converter.readTight(pixel, 0))
            }

            method == JPEG -> {
                val data = stream.read(readCompactLength(stream))
                val decoder = jpegDecoder
                    ?: throw WireException.Malformed("server sent Tight JPEG, but no JPEG decoder is available")
                val image = try {
                    decoder.decode(data)
                } catch (e: Exception) {
                    throw WireException.Malformed("undecodable Tight JPEG: ${e.message}").apply { initCause(e) }
                }
                if (image.width != rect.width || image.height != rect.height) {
                    throw WireException.Malformed(
                        "Tight JPEG is ${image.width}x${image.height}, rectangle is ${rect.width}x${rect.height}",
                    )
                }
                framebuffer.blitArgb(rect, image.pixels)
            }

            (method and 0x8) == 0 -> decodeBasic(rect, method, stream, framebuffer, converter)

            else -> throw WireException.Malformed("unsupported Tight compression method 0x${method.toString(16)}")
        }
    }

    private suspend fun decodeBasic(
        rect: FramebufferRect,
        method: Int,
        stream: RFBByteStream,
        framebuffer: Framebuffer,
        converter: PixelConverter,
    ) {
        val streamId = method and 0x3
        val filter = if ((method and 0x4) != 0) readU8(stream) else FILTER_COPY
        val tpixel = converter.tightPixelSize
        val pixelCount = rect.pixelCount

        val argb: IntArray = when (filter) {
            FILTER_COPY -> {
                val data = readData(stream, streamId, pixelCount * tpixel)
                IntArray(pixelCount) { converter.readTight(data, it * tpixel) }
            }

            FILTER_PALETTE -> {
                val colours = readU8(stream) + 1
                val paletteBytes = stream.read(colours * tpixel)
                val palette = IntArray(colours) { converter.readTight(paletteBytes, it * tpixel) }
                if (colours == 2) {
                    // One bit per pixel, most significant bit leftmost, each
                    // row padded to a whole byte.
                    val rowBytes = (rect.width + 7) / 8
                    val data = readData(stream, streamId, rowBytes * rect.height)
                    IntArray(pixelCount) {
                        val x = it % rect.width
                        val y = it / rect.width
                        val bit = (data[y * rowBytes + x / 8].toInt() shr (7 - x % 8)) and 1
                        palette[bit]
                    }
                } else {
                    val data = readData(stream, streamId, pixelCount)
                    IntArray(pixelCount) {
                        val index = data[it].toInt() and 0xFF
                        if (index >= colours) {
                            throw WireException.Malformed("Tight palette index $index, palette has $colours colours")
                        }
                        palette[index]
                    }
                }
            }

            FILTER_GRADIENT -> {
                val data = readData(stream, streamId, pixelCount * tpixel)
                gradient(data, rect.width, rect.height, converter)
            }

            else -> throw WireException.Malformed("unknown Tight filter $filter")
        }
        framebuffer.blitArgb(rect, argb)
    }

    /**
     * Undoes the gradient filter. Each colour component was sent as the
     * difference from a prediction, `left + above - aboveLeft` clamped to
     * `0..max`, with pixels outside the rectangle counting as zero; the
     * value is `(difference + prediction) mod (max + 1)`.
     *
     * For 3-byte `TPIXEL`s the components are the R, G, B bytes; otherwise
     * they are extracted from each full pixel with the format's shifts and
     * maxima, which is how TigerVNC treats 16 bpp (the spec allows the filter
     * only at 16 and 32 bpp).
     */
    private fun gradient(data: ByteArray, width: Int, height: Int, converter: PixelConverter): IntArray {
        val format = converter.format
        val tpixel = converter.tightPixelSize
        val max = if (converter.isTight888) {
            intArrayOf(255, 255, 255)
        } else {
            intArrayOf(format.redMax, format.greenMax, format.blueMax)
        }
        val shift = intArrayOf(format.redShift, format.greenShift, format.blueShift)

        var previousRow = IntArray(width * 3)
        var thisRow = IntArray(width * 3)
        val result = IntArray(width * height)

        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = (y * width + x) * tpixel
                val raw = if (converter.isTight888) 0 else converter.rawValue(data, offset)
                for (c in 0 until 3) {
                    val left = if (x > 0) thisRow[(x - 1) * 3 + c] else 0
                    val above = previousRow[x * 3 + c]
                    val aboveLeft = if (x > 0) previousRow[(x - 1) * 3 + c] else 0
                    val prediction = (left + above - aboveLeft).coerceIn(0, max[c])
                    val difference = if (converter.isTight888) {
                        data[offset + c].toInt() and 0xFF
                    } else {
                        raw ushr shift[c]
                    }
                    thisRow[x * 3 + c] = (difference + prediction) and max[c]
                }
                val r = thisRow[x * 3]
                val g = thisRow[x * 3 + 1]
                val b = thisRow[x * 3 + 2]
                result[y * width + x] = if (converter.isTight888) {
                    Pixel.argb(r, g, b)
                } else {
                    converter.toArgb((r shl shift[0]) or (g shl shift[1]) or (b shl shift[2]))
                }
            }
            val swap = previousRow
            previousRow = thisRow
            thisRow = swap
        }
        return result
    }

    /** Filtered data: raw when under 12 bytes, otherwise zlib on [streamId]. */
    private suspend fun readData(stream: RFBByteStream, streamId: Int, size: Int): ByteArray {
        if (size < MIN_TO_COMPRESS) return stream.read(size)
        val compressed = stream.read(readCompactLength(stream))
        return inflate(streams[streamId], compressed, size)
    }

    companion object {
        private const val FILL = 0x8
        private const val JPEG = 0x9
        private const val FILTER_COPY = 0
        private const val FILTER_PALETTE = 1
        private const val FILTER_GRADIENT = 2

        /** Filtered data shorter than this is sent without zlib. */
        const val MIN_TO_COMPRESS = 12

        private suspend fun readU8(stream: RFBByteStream): Int = stream.read(1)[0].toInt() and 0xFF

        /**
         * A length in one to three bytes: seven bits per byte, least
         * significant first, the high bit of the first two meaning "more
         * follows", and the third byte contributing a full eight bits. 10000
         * is `90 4E`; the maximum is 4194303.
         */
        suspend fun readCompactLength(stream: RFBByteStream): Int {
            var b = readU8(stream)
            var length = b and 0x7F
            if ((b and 0x80) != 0) {
                b = readU8(stream)
                length = length or ((b and 0x7F) shl 7)
                if ((b and 0x80) != 0) {
                    b = readU8(stream)
                    length = length or (b shl 14)
                }
            }
            return length
        }

        /**
         * Inflates exactly [size] bytes from [compressed], continuing [inflater]'s
         * stream. The server ends each rectangle with a sync flush, whose empty
         * block may still be unread when the output is full; it is consumed
         * here so the next rectangle's input does not replace it.
         */
        internal fun inflate(inflater: Inflater, compressed: ByteArray, size: Int): ByteArray {
            val out = ByteArray(size)
            try {
                inflater.setInput(compressed)
                var produced = 0
                while (produced < size) {
                    val n = inflater.inflate(out, produced, size - produced)
                    if (n == 0) throw WireException.Malformed("Tight zlib data ended after $produced of $size bytes")
                    produced += n
                }
                val scratch = ByteArray(16)
                while (inflater.remaining > 0 && !inflater.finished()) {
                    val before = inflater.remaining
                    if (inflater.inflate(scratch) > 0) {
                        throw WireException.Malformed("Tight zlib data holds more than the $size bytes expected")
                    }
                    if (inflater.remaining == before) break
                }
            } catch (e: DataFormatException) {
                throw WireException.Malformed("corrupt Tight zlib data: ${e.message}").apply { initCause(e) }
            }
            return out
        }
    }
}
