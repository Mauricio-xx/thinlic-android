package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException

/**
 * Decodes one rectangle of a `FramebufferUpdate` into the framebuffer.
 *
 * Decoders are stateful on purpose: Hextile carries its background and
 * foreground colours from one tile to the next, and the zlib-based encodings
 * carry a stream across whole updates. One decoder instance therefore belongs
 * to one connection and must not be shared between them.
 */
interface RectangleDecoder {
    /**
     * @param converter the session's current pixel format. Every wire pixel
     *   is converted to ARGB through it.
     */
    fun decode(
        rect: FramebufferRect,
        reader: ByteReader,
        framebuffer: Framebuffer,
        converter: PixelConverter = PixelConverter.BGRA32,
    )
}

/**
 * `Raw`: the pixels, uncompressed, row by row (RFC 6143 section 7.7.1).
 *
 * Every server must support it and every client must implement it, so it is
 * the fallback that guarantees a session can always draw. Stateless.
 */
object RawDecoder : RectangleDecoder {
    override fun decode(rect: FramebufferRect, reader: ByteReader, framebuffer: Framebuffer, converter: PixelConverter) {
        val byteCount = rect.pixelCount * converter.bytesPerPixel
        val bytes = reader.readBytes(byteCount)
        framebuffer.blit(rect, bytes, converter)
    }
}

/**
 * `CopyRect`: four bytes naming where to copy from (RFC 6143 section 7.7.2).
 *
 * Tiny on the wire and enormous in effect — it is how a server encodes
 * scrolling and window movement without resending any pixels. Stateless.
 */
object CopyRectDecoder : RectangleDecoder {
    override fun decode(rect: FramebufferRect, reader: ByteReader, framebuffer: Framebuffer, converter: PixelConverter) {
        val sourceX = reader.readUInt16()
        val sourceY = reader.readUInt16()
        framebuffer.copy(rect, sourceX, sourceY)
    }
}

/**
 * `Hextile`: 16x16 tiles, each either raw or a background plus subrectangles
 * (RFC 6143 section 7.7.4).
 *
 * Tiles run left to right, top to bottom. The last column and row are narrower
 * when the rectangle is not a multiple of 16. Pixel values (background,
 * foreground, raw tiles, coloured subrectangles) are full pixels of the
 * session's format, `bytesPerPixel` wide.
 */
class HextileDecoder : RectangleDecoder {

    /**
     * Colours persist across tiles: a tile that does not specify them reuses
     * whatever the previous tile left behind. This is why the decoder is
     * stateful, and why reusing one across connections would corrupt output.
     */
    private var background = Pixel.BLACK
    private var foreground = Pixel.WHITE

    override fun decode(rect: FramebufferRect, reader: ByteReader, framebuffer: Framebuffer, converter: PixelConverter) {
        if (!framebuffer.contains(rect)) {
            throw WireException.Malformed("Hextile rectangle falls outside the framebuffer")
        }

        val size = TILE_SIZE
        var tileY = rect.y
        val endY = rect.y + rect.height
        val endX = rect.x + rect.width

        while (tileY < endY) {
            val tileHeight = minOf(size, endY - tileY)
            var tileX = rect.x

            while (tileX < endX) {
                val tileWidth = minOf(size, endX - tileX)
                decodeTile(FramebufferRect(tileX, tileY, tileWidth, tileHeight), reader, framebuffer, converter)
                tileX += size
            }
            tileY += size
        }
    }

    private fun decodeTile(
        tile: FramebufferRect,
        reader: ByteReader,
        framebuffer: Framebuffer,
        converter: PixelConverter,
    ) {
        val flags = reader.readUInt8()

        // Raw wins: the rest of the flags are meaningless alongside it.
        if ((flags and RAW) != 0) {
            val bytes = reader.readBytes(tile.pixelCount * converter.bytesPerPixel)
            framebuffer.blit(tile, bytes, converter)
            return
        }

        if ((flags and BACKGROUND_SPECIFIED) != 0) {
            background = converter.read(reader)
        }
        if ((flags and FOREGROUND_SPECIFIED) != 0) {
            foreground = converter.read(reader)
        }

        framebuffer.fill(tile, background)

        if ((flags and ANY_SUBRECTS) == 0) return

        val subrectCount = reader.readUInt8()
        repeat(subrectCount) {
            // A coloured subrectangle carries its own pixel; otherwise it uses
            // the tile's foreground.
            val colour = if ((flags and SUBRECTS_COLOURED) != 0) converter.read(reader) else foreground

            // Both coordinates and both dimensions are packed into one byte
            // each, four bits per value. Dimensions are stored minus one,
            // because a zero-sized subrectangle would be meaningless.
            val packedPosition = reader.readUInt8()
            val packedSize = reader.readUInt8()
            val x = packedPosition shr 4
            val y = packedPosition and 0x0F
            val width = (packedSize shr 4) + 1
            val height = (packedSize and 0x0F) + 1

            if (x + width > tile.width || y + height > tile.height) {
                throw WireException.Malformed(
                    "Hextile subrectangle $x,$y ${width}x$height " +
                        "escapes its ${tile.width}x${tile.height} tile",
                )
            }

            framebuffer.fill(FramebufferRect(tile.x + x, tile.y + y, width, height), colour)
        }
    }

    companion object {
        const val TILE_SIZE = 16

        // Tile subencoding flags.
        private const val RAW = 1 shl 0
        private const val BACKGROUND_SPECIFIED = 1 shl 1
        private const val FOREGROUND_SPECIFIED = 1 shl 2
        private const val ANY_SUBRECTS = 1 shl 3
        private const val SUBRECTS_COLOURED = 1 shl 4

        /**
         * Reads exactly the bytes one Hextile rectangle occupies on the wire.
         *
         * Hextile carries no length, so the only way to know where a rectangle
         * ends is to walk its tiles: each starts with a flags byte that says how
         * much follows. This reads tile by tile and hands back the whole block,
         * so the decoder itself can keep working on a complete buffer.
         *
         * @param bpp bytes per pixel in the session's current format.
         */
        internal suspend fun readEncodedBytes(rect: FramebufferRect, stream: RFBByteStream, bpp: Int): ByteArray {
            val size = TILE_SIZE
            val chunks = ArrayList<ByteArray>()
            var tileY = rect.y
            val endY = rect.y + rect.height
            val endX = rect.x + rect.width

            while (tileY < endY) {
                val tileHeight = minOf(size, endY - tileY)
                var tileX = rect.x
                while (tileX < endX) {
                    val tileWidth = minOf(size, endX - tileX)
                    val flags = stream.read(1)
                    chunks += flags
                    val f = flags[0].toInt() and 0xFF
                    if ((f and 1) != 0) {
                        // Raw tile: the rest of the flags do not apply.
                        chunks += stream.read(tileWidth * tileHeight * bpp)
                    } else {
                        var fixed = 0
                        if ((f and 2) != 0) fixed += bpp // background
                        if ((f and 4) != 0) fixed += bpp // foreground
                        if (fixed > 0) chunks += stream.read(fixed)
                        if ((f and 8) != 0) {
                            val count = stream.read(1)
                            chunks += count
                            val each = if ((f and 16) != 0) bpp + 2 else 2
                            chunks += stream.read((count[0].toInt() and 0xFF) * each)
                        }
                    }
                    tileX += size
                }
                tileY += size
            }

            val bytes = ByteArray(chunks.sumOf { it.size })
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(bytes, offset)
                offset += chunk.size
            }
            return bytes
        }
    }
}
