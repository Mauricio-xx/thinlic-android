package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.ScriptedStream
import cl.mont.thinlic.protocol.bytes
import cl.mont.thinlic.protocol.runSuspend
import cl.mont.thinlic.protocol.wire.WireException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import javax.imageio.ImageIO
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** A [JpegDecoder] backed by `javax.imageio`, standing in for Android's `BitmapFactory`. */
internal val imageIoJpegDecoder = JpegDecoder { data ->
    val image = ImageIO.read(ByteArrayInputStream(data)) ?: error("not a JPEG")
    DecodedImage(image.width, image.height, image.getRGB(0, 0, image.width, image.height, null, 0, image.width))
}

/** A solid-colour JPEG of the given size. */
internal fun solidJpeg(width: Int, height: Int, rgb: Int): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, rgb)
    val out = ByteArrayOutputStream()
    check(ImageIO.write(image, "jpg", out))
    return out.toByteArray()
}

/** Tight's compact length, encoded independently of the decoder under test. */
internal fun compactLength(length: Int): ByteArray = when {
    length < 0x80 -> bytes(length)
    length < 0x4000 -> bytes(0x80 or (length and 0x7F), length shr 7)
    else -> bytes(0x80 or (length and 0x7F), 0x80 or ((length shr 7) and 0x7F), length shr 14)
}

/** Compresses [data] on [deflater]'s stream with a sync flush, as a Tight server does per rectangle. */
internal fun deflateSync(deflater: Deflater, data: ByteArray): ByteArray {
    deflater.setInput(data)
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(256)
    while (true) {
        val n = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
        out.write(buffer, 0, n)
        if (n < buffer.size) break
    }
    return out.toByteArray()
}

/** Filtered data as a Tight server sends it: raw under 12 bytes, else compact length plus zlib. */
internal fun tightData(deflater: Deflater, data: ByteArray): ByteArray {
    if (data.size < 12) return data
    val compressed = deflateSync(deflater, data)
    return compactLength(compressed.size) + compressed
}

class TightDecoderTests {

    private fun rgb(r: Int, g: Int, b: Int) = bytes(r, g, b)

    private fun decode(
        script: ByteArray,
        rect: FramebufferRect,
        fb: Framebuffer,
        decoder: TightDecoder = TightDecoder(null),
        converter: PixelConverter = PixelConverter.BGRA32,
    ): ScriptedStream {
        val stream = ScriptedStream(script)
        runSuspend { decoder.decode(rect, stream, fb, converter) }
        return stream
    }

    @Test
    fun testCompactLengthVectors() {
        val vectors = listOf(
            bytes(0x00) to 0,
            bytes(0x7F) to 127,
            bytes(0x80, 0x01) to 128,
            bytes(0x90, 0x4E) to 10000, // the spec's own example
            bytes(0xFF, 0x7F) to 16383,
            bytes(0x80, 0x80, 0x01) to 16384,
            bytes(0xFF, 0xFF, 0xFF) to 4194303,
        )
        for ((encoded, value) in vectors) {
            val stream = ScriptedStream(encoded)
            assertEquals(value, runSuspend { TightDecoder.readCompactLength(stream) })
            assertEquals(0, stream.remaining)
            assertTrue(encoded.contentEquals(compactLength(value)))
        }
    }

    @Test
    fun testFillReadsAThreeBytePixelInRGBOrder() {
        // 32 bpp depth 24: TPIXEL is R, G, B — unlike the B, G, R, X of a full pixel.
        val fb = Framebuffer(4, 4)
        val stream = decode(bytes(0x80) + rgb(0x10, 0x20, 0x30), FramebufferRect(1, 1, 2, 2), fb)
        assertEquals(Pixel.argb(0x10, 0x20, 0x30), fb.pixel(1, 1))
        assertEquals(Pixel.argb(0x10, 0x20, 0x30), fb.pixel(2, 2))
        assertEquals(Pixel.BLACK, fb.pixel(0, 0))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testFillInOtherFormatsUsesAFullPixel() {
        val fb = Framebuffer(2, 2)
        val stream = decode(bytes(0x80, 0x00, 0xF8), FramebufferRect(0, 0, 2, 2), fb, converter = PixelConverter(PixelFormat.RGB565))
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(1, 1))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testShortCopyDataIsSentUncompressed() {
        // 3 pixels * 3 bytes = 9 bytes, under the 12-byte threshold: no length, no zlib.
        val fb = Framebuffer(3, 1)
        val data = rgb(255, 0, 0) + rgb(0, 255, 0) + rgb(0, 0, 255)
        val stream = decode(bytes(0x00) + data, FramebufferRect(0, 0, 3, 1), fb)
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(0, 255, 0), fb.pixel(1, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(2, 0))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testCopyDataOfTwelveBytesOrMoreIsZlibCompressed() {
        val fb = Framebuffer(4, 2)
        val data = (0 until 8).fold(ByteArray(0)) { acc, i -> acc + rgb(i * 10, i * 20, i * 30) }
        val stream = decode(bytes(0x00) + tightData(Deflater(), data), FramebufferRect(0, 0, 4, 2), fb)
        assertEquals(Pixel.argb(0, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(70, 140, 210), fb.pixel(3, 1))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testExplicitCopyFilterByte() {
        val fb = Framebuffer(1, 1)
        // Bit 6 set: a filter-id byte follows; 0 is the copy filter.
        decode(bytes(0x40, 0) + rgb(1, 2, 3), FramebufferRect(0, 0, 1, 1), fb)
        assertEquals(Pixel.argb(1, 2, 3), fb.pixel(0, 0))
    }

    @Test
    fun testZlibStreamContinuesAcrossRectangles() {
        // The second rectangle's zlib data only inflates against the
        // dictionary the first one built, so it needs the same Inflater.
        val decoder = TightDecoder(null)
        val fb = Framebuffer(4, 2)
        val deflater = Deflater()
        val row = (0 until 4).fold(ByteArray(0)) { acc, _ -> acc + rgb(9, 8, 7) }
        // Stream 1: bits 4-5 = 01.
        decode(bytes(0x10) + tightData(deflater, row), FramebufferRect(0, 0, 4, 1), fb, decoder)
        decode(bytes(0x10) + tightData(deflater, row), FramebufferRect(0, 1, 4, 1), fb, decoder)
        assertEquals(Pixel.argb(9, 8, 7), fb.pixel(3, 1))
    }

    @Test
    fun testResetBitsRestartAStream() {
        val decoder = TightDecoder(null)
        val fb = Framebuffer(4, 2)
        val first = (0 until 4).fold(ByteArray(0)) { acc, _ -> acc + rgb(1, 1, 1) }
        val second = (0 until 4).fold(ByteArray(0)) { acc, _ -> acc + rgb(2, 2, 2) }
        decode(bytes(0x00) + tightData(Deflater(), first), FramebufferRect(0, 0, 4, 1), fb, decoder)
        // A fresh server-side stream: without honouring bit 0 the new zlib
        // header would be read as a continuation and fail.
        decode(bytes(0x01) + tightData(Deflater(), second), FramebufferRect(0, 1, 4, 1), fb, decoder)
        assertEquals(Pixel.argb(2, 2, 2), fb.pixel(0, 1))
    }

    @Test
    fun testResetBitsApplyEvenToFillRectangles() {
        val decoder = TightDecoder(null)
        val fb = Framebuffer(4, 2)
        val row = (0 until 4).fold(ByteArray(0)) { acc, _ -> acc + rgb(5, 5, 5) }
        decode(bytes(0x00) + tightData(Deflater(), row), FramebufferRect(0, 0, 4, 1), fb, decoder)
        decode(bytes(0x81) + rgb(0, 0, 0), FramebufferRect(0, 0, 1, 1), fb, decoder) // fill, reset stream 0
        decode(bytes(0x00) + tightData(Deflater(), row), FramebufferRect(0, 1, 4, 1), fb, decoder)
        assertEquals(Pixel.argb(5, 5, 5), fb.pixel(3, 1))
    }

    @Test
    fun testTwoColourPaletteUsesOneBitPerPixelWithRowsPadded() {
        // 10 pixels wide: each row is two bytes, the last six bits padding.
        val fb = Framebuffer(10, 2)
        val red = rgb(255, 0, 0)
        val blue = rgb(0, 0, 255)
        val rows = bytes(0b1000_0000, 0b0100_0000, 0b0000_0001, 0b1000_0000)
        val stream = decode(bytes(0x40, 1, 1) + red + blue + rows, FramebufferRect(0, 0, 10, 2), fb)
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(0, 0))
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(1, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(9, 0))
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(8, 0))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(7, 1))
        assertEquals(Pixel.argb(0, 0, 255), fb.pixel(8, 1))
        assertEquals(Pixel.argb(255, 0, 0), fb.pixel(9, 1))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testLargerPaletteUsesOneBytePerPixel() {
        val fb = Framebuffer(4, 4)
        val indices = ByteArray(16) { (it % 3).toByte() }
        val palette = rgb(10, 0, 0) + rgb(0, 20, 0) + rgb(0, 0, 30)
        val stream = decode(
            bytes(0x40, 1, 2) + palette + tightData(Deflater(), indices),
            FramebufferRect(0, 0, 4, 4),
            fb,
        )
        assertEquals(Pixel.argb(10, 0, 0), fb.pixel(0, 0))
        assertEquals(Pixel.argb(0, 20, 0), fb.pixel(1, 0))
        assertEquals(Pixel.argb(0, 0, 30), fb.pixel(2, 0))
        assertEquals(Pixel.argb(10, 0, 0), fb.pixel(3, 0))
        assertEquals(Pixel.argb(10, 0, 0), fb.pixel(3, 3)) // index 15 % 3 = 0
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testPaletteIndexOutOfRangeIsRejected() {
        val fb = Framebuffer(2, 2)
        val palette = rgb(1, 1, 1) + rgb(2, 2, 2) + rgb(3, 3, 3)
        assertThrows<WireException> {
            decode(bytes(0x40, 1, 2) + palette + bytes(0, 1, 2, 3), FramebufferRect(0, 0, 2, 2), fb)
        }
    }

    /** The gradient filter as the spec writes it, from the encoder's side. */
    private fun gradientEncode(components: Array<IntArray>, width: Int, height: Int, max: IntArray): Array<IntArray> {
        fun v(x: Int, y: Int, c: Int) = if (x < 0 || y < 0) 0 else components[y * width + x][c]
        return Array(width * height) { i ->
            val x = i % width
            val y = i / width
            IntArray(3) { c ->
                val p = (v(x - 1, y, c) + v(x, y - 1, c) - v(x - 1, y - 1, c)).coerceIn(0, max[c])
                (v(x, y, c) - p) and max[c]
            }
        }
    }

    @Test
    fun testGradientFilterWithThreeBytePixels() {
        val width = 4
        val height = 3
        val image = Array(width * height) { i -> intArrayOf((i * 37) % 256, (255 - i * 11) % 256, (i * i) % 256) }
        val diffs = gradientEncode(image, width, height, intArrayOf(255, 255, 255))
        val data = diffs.fold(ByteArray(0)) { acc, d -> acc + bytes(d[0], d[1], d[2]) }
        val fb = Framebuffer(width, height)
        val stream = decode(bytes(0x40, 2) + tightData(Deflater(), data), FramebufferRect(0, 0, width, height), fb)
        for (i in image.indices) {
            assertEquals(Pixel.argb(image[i][0], image[i][1], image[i][2]), fb.pixel(i % width, i / width), "pixel $i")
        }
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testGradientFilterWithRGB565Pixels() {
        val converter = PixelConverter(PixelFormat.RGB565)
        val width = 3
        val height = 3
        val max = intArrayOf(31, 63, 31)
        val image = Array(width * height) { i -> intArrayOf((i * 7) % 32, (i * 13) % 64, 31 - i) }
        val diffs = gradientEncode(image, width, height, max)
        val data = diffs.fold(ByteArray(0)) { acc, d ->
            val value = (d[0] shl 11) or (d[1] shl 5) or d[2]
            acc + bytes(value and 0xFF, value shr 8) // little-endian
        }
        val fb = Framebuffer(width, height)
        decode(bytes(0x40, 2) + tightData(Deflater(), data), FramebufferRect(0, 0, width, height), fb, converter = converter)
        for (i in image.indices) {
            val expected = converter.toArgb((image[i][0] shl 11) or (image[i][1] shl 5) or image[i][2])
            assertEquals(expected, fb.pixel(i % width, i / width), "pixel $i")
        }
    }

    @Test
    fun testJpegGoesThroughTheInjectedDecoder() {
        val jpeg = solidJpeg(16, 8, 0xC86432) // 200, 100, 50
        val fb = Framebuffer(20, 10)
        val stream = decode(
            bytes(0x90) + compactLength(jpeg.size) + jpeg,
            FramebufferRect(2, 1, 16, 8),
            fb,
            TightDecoder(imageIoJpegDecoder),
        )
        val pixel = fb.pixel(10, 5)!!
        assertEquals(0xFF, pixel ushr 24)
        assertTrue(abs(((pixel shr 16) and 0xFF) - 200) <= 8, "red ${(pixel shr 16) and 0xFF}")
        assertTrue(abs(((pixel shr 8) and 0xFF) - 100) <= 8, "green ${(pixel shr 8) and 0xFF}")
        assertTrue(abs((pixel and 0xFF) - 50) <= 8, "blue ${pixel and 0xFF}")
        assertEquals(Pixel.BLACK, fb.pixel(0, 0))
        assertEquals(0, stream.remaining)
    }

    @Test
    fun testJpegWithoutADecoderIsRejected() {
        val jpeg = solidJpeg(2, 2, 0)
        assertThrows<WireException> {
            decode(bytes(0x90) + compactLength(jpeg.size) + jpeg, FramebufferRect(0, 0, 2, 2), Framebuffer(2, 2))
        }
    }

    @Test
    fun testJpegOfTheWrongSizeIsRejected() {
        val jpeg = solidJpeg(4, 4, 0)
        assertThrows<WireException> {
            decode(
                bytes(0x90) + compactLength(jpeg.size) + jpeg,
                FramebufferRect(0, 0, 2, 2),
                Framebuffer(4, 4),
                TightDecoder(imageIoJpegDecoder),
            )
        }
    }

    @Test
    fun testUndecodableJpegIsAWireError() {
        assertThrows<WireException> {
            decode(bytes(0x90, 3, 1, 2, 3), FramebufferRect(0, 0, 1, 1), Framebuffer(1, 1), TightDecoder(imageIoJpegDecoder))
        }
    }

    @Test
    fun testUnknownCompressionMethodIsRejected() {
        // 1010 is "basic without zlib", which this client never advertises.
        assertThrows<WireException> { decode(bytes(0xA0, 0, 0, 0), FramebufferRect(0, 0, 1, 1), Framebuffer(1, 1)) }
    }

    @Test
    fun testUnknownFilterIsRejected() {
        assertThrows<WireException> { decode(bytes(0x40, 3, 0, 0, 0), FramebufferRect(0, 0, 1, 1), Framebuffer(1, 1)) }
    }

    @Test
    fun testCorruptZlibIsAWireError() {
        val garbage = ByteArray(20) { 0x55 }
        assertThrows<WireException> {
            decode(bytes(0x00) + compactLength(garbage.size) + garbage, FramebufferRect(0, 0, 4, 1), Framebuffer(4, 1))
        }
    }

    @Test
    fun testRectangleOutsideTheFramebufferIsRejected() {
        assertThrows<WireException> { decode(bytes(0x80, 0, 0, 0), FramebufferRect(0, 0, 4, 4), Framebuffer(2, 2)) }
    }
}
