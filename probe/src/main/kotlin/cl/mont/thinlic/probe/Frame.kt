package cl.mont.thinlic.probe

import cl.mont.thinlic.protocol.rfb.DecodedImage
import cl.mont.thinlic.protocol.rfb.JpegDecoder
import cl.mont.thinlic.protocol.rfb.PixelFormat
import cl.mont.thinlic.protocol.rfb.RFBServerEvent
import cl.mont.thinlic.protocol.rfb.RFBSession
import cl.mont.thinlic.transport.RfbConnection
import cl.mont.thinlic.transport.VsmClient
import cl.mont.thinlic.transport.reconnect
import cl.mont.thinlic.transport.sessions
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/** Tight's JPEG rectangles on the JVM. */
object ImageIoJpeg : JpegDecoder {
    override fun decode(data: ByteArray): DecodedImage {
        val img = ImageIO.read(ByteArrayInputStream(data)) ?: error("unreadable JPEG")
        return DecodedImage(img.width, img.height, img.getRGB(0, 0, img.width, img.height, null, 0, img.width))
    }
}

/**
 * Takes a *disconnected* session (refuses a connected one: taking it would
 * throw the other viewer off), runs the update loop for a while with the
 * chosen settings, and saves the picture. Env THINLIC_DEPTH=32|16|8,
 * THINLIC_JPEG=0..9|none, THINLIC_COMPRESS=0..9.
 */
suspend fun runFrame(output: String, seconds: Int) {
    val tunnel = connect()
    val (client, _) = VsmClient.connect(tunnel)
    val session = client.sessions(env("THINLIC_USER")).firstOrNull { it.isDisconnected }
        ?: fail("no disconnected session to take (a connected one would be kicked)")
    val info = client.reconnect(session)
    client.close()

    val rfb = RfbConnection.open(tunnel, info)
    val format = when (System.getenv("THINLIC_DEPTH")) {
        "16" -> PixelFormat.RGB565
        "8" -> PixelFormat.BGR233
        else -> PixelFormat.BGRA32
    }
    val jpegEnv = System.getenv("THINLIC_JPEG")
    val jpeg = if (jpegEnv == "none") null else jpegEnv?.toInt() ?: 8
    val encodings = RFBSession.encodingsFor(tight = true, jpegQuality = jpeg, compressionLevel = System.getenv("THINLIC_COMPRESS")?.toInt() ?: 2)
    val started = System.nanoTime()
    // Every read gets a deadline, so a decoder that loses its place fails
    // loudly instead of waiting for bytes that will never come.
    val traced = TracingStream(rfb.stream.withTimeout(kotlin.time.Duration.parse("3s")))
    val s = RFBSession.start(traced, rfb.serverInit, format, encodings, ImageIoJpeg)
    var updates = 0
    var bytes = 0L
    var firstFullMs = -1L
    var covered = 0L
    val deadline = System.nanoTime() + seconds * 1_000_000_000L
    run {
        while (System.nanoTime() < deadline) {
            val e = try {
                s.next(traced)
            } catch (_: cl.mont.thinlic.transport.ByteStreamException.TimedOut) {
                // An idle desktop answers an incremental request only when
                // something changes; silence here is not an error.
                println("desktop idle; stopping")
                return@run
            } catch (t: Throwable) {
                traced.dump(); throw t
            }
            if (e is RFBServerEvent.Updated && e.rects.isNotEmpty()) {
                updates++
                bytes += e.wireBytes
                covered += e.rects.sumOf { it.width.toLong() * it.height }
                if (firstFullMs < 0 && covered >= s.framebuffer.width.toLong() * s.framebuffer.height) {
                    firstFullMs = (System.nanoTime() - started) / 1_000_000
                    println("first full picture: ${firstFullMs} ms, ${bytes / 1024} KiB")
                }
            }
        }
    }
    val fb = s.framebuffer
    val img = BufferedImage(fb.width, fb.height, BufferedImage.TYPE_INT_RGB)
    img.setRGB(0, 0, fb.width, fb.height, fb.pixels, 0, fb.width)
    ImageIO.write(img, "png", File(output))
    println("${rfb.serverInit.width}x${rfb.serverInit.height} '${rfb.serverInit.name}', depth=${format.bitsPerPixel} jpeg=$jpeg")
    println("$updates updates, ${bytes / 1024} KiB in ${seconds}s -> $output")
    s.close(); rfb.close(); tunnel.close()
}

/** Remembers the last reads, to show where a decode lost its place. */
class TracingStream(private val inner: cl.mont.thinlic.protocol.rfb.RFBByteStream) : cl.mont.thinlic.protocol.rfb.RFBByteStream {
    private val recent = ArrayDeque<String>()
    var total = 0L
    override suspend fun read(count: Int): ByteArray {
        val b = inner.read(count)
        total += count
        recent.addLast("@$total read $count: " + b.take(16).joinToString(" ") { "%02x".format(it) })
        if (recent.size > 40) recent.removeFirst()
        return b
    }
    override suspend fun write(bytes: ByteArray) = inner.write(bytes)
    fun dump() = recent.forEach { System.err.println(it) }
}
