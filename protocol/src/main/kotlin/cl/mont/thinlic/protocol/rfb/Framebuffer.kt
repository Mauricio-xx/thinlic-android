package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException

/**
 * Colours in the framebuffer's storage order: an Android `ARGB_8888` [Int],
 * `0xAARRGGBB`, with alpha always `0xFF` because RFB has no transparency.
 */
object Pixel {
    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()

    /** An opaque colour from its channels, each 0 through 255. */
    fun argb(red: Int, green: Int, blue: Int): Int =
        (0xFF shl 24) or ((red and 0xFF) shl 16) or ((green and 0xFF) shl 8) or (blue and 0xFF)

    /**
     * One pixel of [PixelFormat.BGRA32] wire bytes at [offset]: four
     * little-endian bytes of `(R << 16) | (G << 8) | B`, which land on the
     * wire as B, G, R, unused.
     */
    fun fromBGRX(bytes: ByteArray, offset: Int): Int =
        (0xFF shl 24) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset].toInt() and 0xFF)

    /** Reads one pixel in [PixelFormat.BGRA32], consuming all four bytes. */
    fun readBGRA32(reader: ByteReader): Int {
        val blue = reader.readUInt8()
        val green = reader.readUInt8()
        val red = reader.readUInt8()
        reader.readUInt8() // unused high byte
        return argb(red, green, blue)
    }
}

/**
 * The remote screen's pixel buffer.
 *
 * Storage is one [Int] per pixel in Android's `ARGB_8888` order (see [Pixel]),
 * row-major with a stride of [width], so the UI can hand [pixels] straight to
 * `Bitmap.setPixels(pixels, offset, width, x, y, w, h)` — for the whole screen
 * or for just the rectangles an update reports — with no per-pixel
 * conversion. The client requests [PixelFormat.BGRA32], whose B, G, R, X wire
 * bytes decode into this order with a byte shuffle.
 *
 * Not thread-safe: one connection writes it, and the UI must copy out of it on
 * the same thread or under the caller's own lock.
 */
class Framebuffer(width: Int, height: Int) {
    var width: Int = width
        private set
    var height: Int = height
        private set

    /**
     * Row-major, `width * height` ARGB pixels. [resize] replaces this array,
     * so do not hold on to it across a resize.
     */
    var pixels: IntArray = allocate(width, height)
        private set

    /**
     * Resizes the buffer, discarding its contents.
     *
     * Called when the server sends a `DesktopSize` pseudo-rectangle, which is
     * what happens when the remote resolution changes mid-session. The content
     * is dropped because the next update will be a full refresh anyway.
     */
    fun resize(width: Int, height: Int) {
        pixels = allocate(width, height)
        this.width = width
        this.height = height
    }

    /**
     * `true` if the rectangle lies entirely inside the buffer.
     *
     * Every write checks this. A server that reports a rectangle past the edge
     * — through a bug or deliberately — must not be able to write outside the
     * buffer, so bounds are enforced here rather than trusted.
     */
    fun contains(rect: FramebufferRect): Boolean =
        rect.x >= 0 && rect.y >= 0 && rect.width >= 0 && rect.height >= 0 &&
            rect.x.toLong() + rect.width <= width && rect.y.toLong() + rect.height <= height

    private fun validate(rect: FramebufferRect) {
        if (!contains(rect)) {
            throw WireException.Malformed(
                "rectangle ${rect.x},${rect.y} ${rect.width}x${rect.height} " +
                    "falls outside the ${width}x$height framebuffer",
            )
        }
    }

    // Reading

    /** The pixel at a point, or `null` when out of bounds. */
    fun pixel(x: Int, y: Int): Int? {
        if (x < 0 || y < 0 || x >= width || y >= height) return null
        return pixels[y * width + x]
    }

    // Writing

    /** Fills a rectangle with one colour. */
    fun fill(rect: FramebufferRect, colour: Int) {
        validate(rect)
        if (rect.isEmpty) return
        for (y in rect.y until rect.y + rect.height) {
            val offset = y * width + rect.x
            pixels.fill(colour, offset, offset + rect.width)
        }
    }

    /**
     * Copies wire pixels into a rectangle, converting them to ARGB.
     *
     * [source] must hold exactly `rect.width * rect.height` pixels of
     * [converter]'s format, row by row — `* 4` bytes in the default
     * [PixelFormat.BGRA32] (B, G, R, unused per pixel).
     */
    fun blit(rect: FramebufferRect, source: ByteArray, converter: PixelConverter = PixelConverter.BGRA32) {
        validate(rect)
        val bpp = converter.bytesPerPixel
        val expected = rect.pixelCount * bpp
        if (source.size != expected) {
            throw WireException.Malformed(
                "blit needs $expected bytes for ${rect.width}x${rect.height}, got ${source.size}",
            )
        }
        if (rect.isEmpty) return

        var sourceOffset = 0
        if (converter.format == PixelFormat.BGRA32) {
            // The common case, kept free of the converter's indirection.
            for (row in 0 until rect.height) {
                var destination = (rect.y + row) * width + rect.x
                repeat(rect.width) {
                    pixels[destination++] = Pixel.fromBGRX(source, sourceOffset)
                    sourceOffset += BYTES_PER_PIXEL
                }
            }
            return
        }
        for (row in 0 until rect.height) {
            var destination = (rect.y + row) * width + rect.x
            repeat(rect.width) {
                pixels[destination++] = converter.read(source, sourceOffset)
                sourceOffset += bpp
            }
        }
    }

    /**
     * Copies already-converted ARGB pixels into a rectangle, forcing alpha to
     * `0xFF`. [source] holds exactly `rect.width * rect.height` pixels, row by
     * row; this is how Tight's decoded JPEG and filtered data land.
     */
    fun blitArgb(rect: FramebufferRect, source: IntArray) {
        validate(rect)
        if (source.size != rect.pixelCount) {
            throw WireException.Malformed(
                "blit needs ${rect.pixelCount} pixels for ${rect.width}x${rect.height}, got ${source.size}",
            )
        }
        if (rect.isEmpty) return
        var sourceOffset = 0
        for (row in 0 until rect.height) {
            var destination = (rect.y + row) * width + rect.x
            repeat(rect.width) {
                pixels[destination++] = source[sourceOffset++] or (0xFF shl 24)
            }
        }
    }

    /**
     * Moves a rectangle from elsewhere in the same buffer (`CopyRect`).
     *
     * Source and destination may overlap, which happens constantly — it is how
     * a server encodes scrolling and window drags. Rows are copied through a
     * snapshot so an overlap cannot read pixels this call already overwrote.
     */
    fun copy(rect: FramebufferRect, sourceX: Int, sourceY: Int) {
        validate(rect)
        val source = FramebufferRect(sourceX, sourceY, rect.width, rect.height)
        if (sourceX < 0 || sourceY < 0 || !contains(source)) {
            throw WireException.Malformed(
                "CopyRect source $sourceX,$sourceY ${rect.width}x${rect.height} " +
                    "falls outside the ${width}x$height framebuffer",
            )
        }
        if (rect.isEmpty) return

        val snapshot = IntArray(rect.pixelCount)
        for (row in 0 until rect.height) {
            val offset = (sourceY + row) * width + sourceX
            pixels.copyInto(snapshot, row * rect.width, offset, offset + rect.width)
        }
        for (row in 0 until rect.height) {
            val destination = (rect.y + row) * width + rect.x
            snapshot.copyInto(pixels, destination, row * rect.width, (row + 1) * rect.width)
        }
    }

    companion object {
        /** Bytes per pixel on the wire in [PixelFormat.BGRA32]; other formats ask their [PixelConverter]. */
        const val BYTES_PER_PIXEL = 4

        private fun allocate(width: Int, height: Int): IntArray {
            require(width >= 0 && height >= 0) { "negative framebuffer size" }
            require(width.toLong() * height <= Int.MAX_VALUE) { "framebuffer too large: ${width}x$height" }
            return IntArray(width * height).also { it.fill(Pixel.BLACK) }
        }
    }
}
