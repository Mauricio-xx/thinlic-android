package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.wire.ByteReader
import cl.mont.thinlic.protocol.wire.WireException
import java.util.concurrent.atomic.AtomicReference

/**
 * The remote pointer's shape, for the client to draw itself (the Cursor
 * pseudo-encoding), so it moves with the local mouse or finger instead of a
 * network round trip later.
 *
 * @property pixels ARGB, row by row; transparent where the server's mask is
 *   clear. Empty when the pointer is hidden.
 * @property hotX where in the image the pointer points.
 */
class RemoteCursor(val width: Int, val height: Int, val hotX: Int, val hotY: Int, val pixels: IntArray) {
    companion object {
        /** Larger than any real pointer; guards the read against a hostile size. */
        const val MAX_SIDE = 256

        /** Decodes the pixels and the 1-bit-per-pixel mask that follows them. */
        fun decode(width: Int, height: Int, hotX: Int, hotY: Int, data: ByteArray, converter: PixelConverter): RemoteCursor {
            val bpp = converter.bytesPerPixel
            val maskStart = width * height * bpp
            val maskRow = (width + 7) / 8
            val pixels = IntArray(width * height) { i ->
                val x = i % width
                val y = i / width
                val bit = (data[maskStart + y * maskRow + x / 8].toInt() shr (7 - x % 8)) and 1
                if (bit == 0) 0 else converter.read(data, i * bpp) or OPAQUE
            }
            return RemoteCursor(width, height, hotX, hotY, pixels)
        }

        fun byteCount(width: Int, height: Int, bytesPerPixel: Int) =
            width * height * bytesPerPixel + (width + 7) / 8 * height

        private const val OPAQUE = 0xFF shl 24
    }
}

/** Something the server said, after the session has applied it. */
sealed class RFBServerEvent {
    /**
     * These rectangles of the framebuffer changed. Redraw them — each one can
     * go straight to `Bitmap.setPixels` from [Framebuffer.pixels].
     *
     * @property wireBytes bytes the whole server message took on the wire,
     *   message-type byte and headers included. Summed over time, this is the
     *   bandwidth the current settings cost.
     */
    data class Updated(
        val rects: List<FramebufferRect>,
        val wireBytes: Int,
        /** The pointer's new shape, when this update changed it. */
        val cursor: RemoteCursor? = null,
    ) : RFBServerEvent()

    /**
     * The remote desktop changed size; the framebuffer was resized and its
     * contents dropped. A full update follows.
     */
    data class Resized(val width: Int, val height: Int) : RFBServerEvent()

    data object Bell : RFBServerEvent()

    /** The remote clipboard changed. Latin-1 on the wire, per RFC 6143. */
    data class Clipboard(val text: String) : RFBServerEvent()

    /**
     * The server would not resize the desktop as this client asked.
     * [status] is the ExtendedDesktopSize code: 1 prohibited, 2 out of
     * resources, 3 invalid screen layout.
     */
    data class ResizeRefused(val status: Int) : RFBServerEvent()
}

/**
 * The RFB message loop after the handshake: keeps the framebuffer current.
 *
 * Drives the cycle a VNC client lives in: ask for an update, read the
 * server's messages, decode each rectangle into the framebuffer, ask again.
 * One instance per connection, because the decoders carry state across
 * rectangles (see [RectangleDecoder], [TightDecoder]). Call [next] from one
 * coroutine at a time; [requestSettings] may be called from any thread.
 * [close] releases Tight's zlib streams.
 *
 * Pure protocol, like the handshake: the I/O comes in as an
 * [RFBByteStream], so it is tested with scripted bytes.
 */
class RFBSession private constructor(
    val framebuffer: Framebuffer,
    jpegDecoder: JpegDecoder?,
    private val pacer: (suspend () -> Unit)?,
) : AutoCloseable {

    private val hextile = HextileDecoder()
    private val tight = TightDecoder(jpegDecoder)
    private val jpegAvailable = jpegDecoder != null

    /** The format updates currently arrive in. */
    var pixelFormat: PixelFormat = PixelFormat.BGRA32
        private set
    private var converter = PixelConverter.BGRA32

    /** The encodings last advertised with `SetEncodings`. */
    var encodings: List<Int> = emptyList()
        private set

    private class Settings(val pixelFormat: PixelFormat, val encodings: List<Int>)

    private val pending = AtomicReference<Settings?>(null)

    /**
     * The server's screen layout, once it has sent one. Non-empty means it
     * speaks ExtendedDesktopSize and will take [desktopSizeRequest].
     */
    @Volatile
    var screens: List<RFBScreen> = emptyList()
        private set

    private val wholeScreen: FramebufferRect
        get() = FramebufferRect(
            x = 0,
            y = 0,
            width = framebuffer.width.coerceAtMost(0xFFFF),
            height = framebuffer.height.coerceAtMost(0xFFFF),
        )

    private fun updateRequest(incremental: Boolean): ByteArray =
        RFBClientMessage.framebufferUpdateRequest(wholeScreen, incremental)

    /** JPEG quality is only worth advertising when a decoder can read the result. */
    private fun usable(encodings: List<Int>): List<Int> =
        if (jpegAvailable) encodings else encodings.filterNot { it in JPEG_QUALITY_RANGE }

    /**
     * `SetPixelFormat` (when [format] differs from the current one) plus
     * `SetEncodings`, and adopts both: the server applies them to the next
     * update it sends.
     */
    private fun applySettings(format: PixelFormat, encodings: List<Int>, force: Boolean): ByteArray {
        var bytes = ByteArray(0)
        if (force || format != pixelFormat) {
            converter = if (format == PixelFormat.BGRA32) PixelConverter.BGRA32 else PixelConverter(format)
            pixelFormat = format
            bytes += RFBClientMessage.setPixelFormat(format)
        }
        this.encodings = usable(encodings)
        return bytes + RFBClientMessage.setEncodings(this.encodings)
    }

    /**
     * Changes pixel format and encodings mid-session, for example from an
     * auto-quality loop.
     *
     * Nothing is sent now. The settings are held until [next] has read a
     * whole framebuffer update and is about to ask for the next one: at that
     * point no request is outstanding, so no update in the old format can
     * still be in flight. Then it sends `SetPixelFormat` (only if the format
     * changed), `SetEncodings`, and the update request — non-incremental
     * after a format change, since the server must restart its picture in
     * the new format, incremental otherwise. A later call before then
     * replaces an earlier one.
     *
     * @throws IllegalArgumentException for a colour-mapped or invalid format.
     */
    fun requestSettings(pixelFormat: PixelFormat, encodings: List<Int>) {
        PixelConverter(pixelFormat) // validates; cheap next to a network round trip
        pending.set(Settings(pixelFormat, encodings))
    }

    /**
     * Reads and applies one server message.
     *
     * After a framebuffer update it asks for the next one, incremental, so
     * the loop keeps itself going: the caller just calls this again. Before
     * that request it runs the pacer (except after a resize, whose full
     * refresh is wanted at once) and applies any settings from
     * [requestSettings].
     */
    suspend fun next(stream: RFBByteStream): RFBServerEvent {
        val counted = CountingStream(stream)
        val type = counted.read(1)[0].toInt() and 0xFF
        when (type) {
            ServerMessageType.FRAMEBUFFER_UPDATE.value -> {
                val event = readUpdate(counted)
                val resized = event is RFBServerEvent.Resized
                if (!resized) pacer?.invoke()
                val settings = pending.getAndSet(null)
                if (settings == null) {
                    // After a resize the server owes us a full picture of the new size.
                    stream.write(updateRequest(incremental = !resized))
                } else {
                    val formatChanged = settings.pixelFormat != pixelFormat
                    val prefix = applySettings(settings.pixelFormat, settings.encodings, force = false)
                    stream.write(prefix + updateRequest(incremental = !resized && !formatChanged))
                }
                return event
            }

            ServerMessageType.SET_COLOUR_MAP_ENTRIES.value -> {
                // Only sent for colour-mapped formats, which this client never
                // asks for. Skip it whole rather than misread what follows.
                val header = ByteReader(counted.read(5))
                header.skip(3)
                val count = header.readUInt16()
                counted.read(count * 6)
                return RFBServerEvent.Updated(emptyList(), counted.count)
            }

            ServerMessageType.BELL.value -> return RFBServerEvent.Bell

            ServerMessageType.SERVER_CUT_TEXT.value -> {
                val header = ByteReader(counted.read(7))
                header.skip(3)
                val length = header.readUInt32()
                if (length > 1L shl 24) {
                    throw WireException.Malformed("implausibly long clipboard: $length bytes")
                }
                val bytes = counted.read(length.toInt())
                return RFBServerEvent.Clipboard(String(bytes, Charsets.ISO_8859_1))
            }

            // Every other message type needs a capability this client has
            // not advertised, so one arriving means the stream is out of step.
            else -> throw WireException.Malformed("unexpected server message type $type")
        }
    }

    private suspend fun readUpdate(stream: CountingStream): RFBServerEvent {
        val header = ByteReader(stream.read(3))
        header.skip(1)
        val count = header.readUInt16()

        val changed = ArrayList<FramebufferRect>()
        var resizedTo: Pair<Int, Int>? = null
        var refused: Int? = null
        var cursor: RemoteCursor? = null
        repeat(count) {
            val rectHeader = ByteReader(stream.read(12))
            val rect = FramebufferRect.read(rectHeader)
            val encoding = rectHeader.readInt32()
            // Raw is always allowed (RFC 6143 section 7.7.1); anything else
            // must have been advertised.
            if (encoding != Encoding.RAW.value && encoding !in encodings) {
                throw WireException.Malformed("server used encoding $encoding, which was not offered")
            }

            when (encoding) {
                Encoding.RAW.value -> {
                    // Checked before sizing the read: a hostile rectangle must
                    // not make us wait for gigabytes (or overflow the count).
                    requireInside(rect)
                    val reader = ByteReader(stream.read(rect.pixelCount * converter.bytesPerPixel))
                    RawDecoder.decode(rect, reader, framebuffer, converter)
                }
                Encoding.COPY_RECT.value -> {
                    val reader = ByteReader(stream.read(4))
                    CopyRectDecoder.decode(rect, reader, framebuffer, converter)
                }
                Encoding.HEXTILE.value -> {
                    requireInside(rect)
                    val reader = ByteReader(HextileDecoder.readEncodedBytes(rect, stream, converter.bytesPerPixel))
                    hextile.decode(rect, reader, framebuffer, converter)
                }
                Encoding.TIGHT.value -> tight.decode(rect, stream, framebuffer, converter)
                Encoding.EXTENDED_DESKTOP_SIZE.value -> {
                    // x is why it was sent (0 server, 1 this client asked,
                    // 2 another client asked), y the result of a request.
                    val header = ByteReader(stream.read(4))
                    val count = header.readUInt8()
                    val layout = ByteReader(stream.read(count * RFBScreen.WIRE_SIZE))
                    val status = rect.y
                    if (status != 0) {
                        if (rect.x == 1) refused = status
                        return@repeat
                    }
                    screens = List(count) { RFBScreen.read(layout) }
                    if (rect.width != framebuffer.width || rect.height != framebuffer.height) {
                        framebuffer.resize(rect.width, rect.height)
                        resizedTo = rect.width to rect.height
                        changed.clear()
                    }
                    return@repeat
                }
                Encoding.CURSOR.value -> {
                    // A pseudo-rectangle: the position is the hotspot, the
                    // size the image's.
                    if (rect.width > RemoteCursor.MAX_SIDE || rect.height > RemoteCursor.MAX_SIDE) {
                        throw WireException.Malformed("cursor of ${rect.width}x${rect.height} is too large")
                    }
                    val data = stream.read(RemoteCursor.byteCount(rect.width, rect.height, converter.bytesPerPixel))
                    cursor = RemoteCursor.decode(rect.width, rect.height, rect.x, rect.y, data, converter)
                    return@repeat
                }
                Encoding.DESKTOP_SIZE.value -> {
                    // A pseudo-rectangle: its size is the new desktop size and it
                    // carries no pixels.
                    framebuffer.resize(rect.width, rect.height)
                    resizedTo = rect.width to rect.height
                    changed.clear()
                    return@repeat
                }
                else -> throw WireException.Malformed("server used encoding $encoding, which this client cannot decode")
            }
            changed.add(rect)
        }

        resizedTo?.let { (width, height) -> return RFBServerEvent.Resized(width, height) }
        refused?.let { if (changed.isEmpty()) return RFBServerEvent.ResizeRefused(it) }
        return RFBServerEvent.Updated(changed, stream.count, cursor)
    }

    private fun requireInside(rect: FramebufferRect) {
        if (!framebuffer.contains(rect)) {
            throw WireException.Malformed(
                "rectangle ${rect.x},${rect.y} ${rect.width}x${rect.height} " +
                    "falls outside the ${framebuffer.width}x${framebuffer.height} framebuffer",
            )
        }
    }

    /**
     * The `SetDesktopSize` message for a single screen of [width] x [height],
     * or null while the server has not shown it supports resizing. Safe to
     * call from any thread; the caller sends it whenever it likes, since the
     * answer arrives as an ordinary update.
     */
    fun desktopSizeRequest(width: Int, height: Int): ByteArray? {
        val current = screens.firstOrNull() ?: return null
        // Keep the server's own screen id, as the extension asks.
        return RFBClientMessage.setDesktopSize(
            width, height, listOf(RFBScreen(current.id, 0, 0, width, height, current.flags)),
        )
    }

    /** Releases the Tight decoder's zlib streams. */
    override fun close() {
        tight.close()
    }

    /** Counts the bytes read through it, for [RFBServerEvent.Updated.wireBytes]. */
    private class CountingStream(private val inner: RFBByteStream) : RFBByteStream {
        var count = 0
            private set

        override suspend fun read(count: Int): ByteArray = inner.read(count).also { this.count += it.size }

        override suspend fun write(bytes: ByteArray) = inner.write(bytes)
    }

    companion object {
        private val JPEG_QUALITY_RANGE = Encoding.jpegQuality(0)..Encoding.jpegQuality(9)

        /**
         * The default encodings, in preference order: no Tight, so the server
         * picks Hextile. See [encodingsFor] for lists that use Tight.
         */
        val ENCODINGS: List<Int> = listOf(
            Encoding.COPY_RECT.value,
            Encoding.HEXTILE.value,
            Encoding.RAW.value,
            Encoding.DESKTOP_SIZE.value,
        )

        /**
         * An encoding list in this client's preference order: Tight first (when
         * [tight]), then CopyRect, Hextile, Raw, DesktopSize, the Tight
         * compression level and, when [jpegQuality] is not null, the JPEG
         * quality. Advertising a quality is what allows the server to send
         * JPEG at all.
         *
         * @param jpegQuality 0 (worst) through 9 (best), or null for no JPEG.
         * @param compressionLevel 0 (fastest) through 9 (most compact).
         */
        fun encodingsFor(tight: Boolean, jpegQuality: Int?, compressionLevel: Int): List<Int> = buildList {
            if (tight) add(Encoding.TIGHT.value)
            add(Encoding.COPY_RECT.value)
            add(Encoding.HEXTILE.value)
            add(Encoding.RAW.value)
            add(Encoding.EXTENDED_DESKTOP_SIZE.value)
            add(Encoding.DESKTOP_SIZE.value)
            add(Encoding.compressionLevel(compressionLevel))
            if (jpegQuality != null) add(Encoding.jpegQuality(jpegQuality))
        }

        /**
         * Sets up the session and asks for the first, full update.
         *
         * The pixel format is imposed even when the server's own already
         * matches, as ThinLinc's does: the decoders assume the format this
         * client chose, and a server is free to start with anything.
         *
         * @param pixelFormat a true-colour format, such as [PixelFormat.BGRA32],
         *   [PixelFormat.RGB565] or [PixelFormat.BGR233].
         * @param encodings what to advertise, in preference order. JPEG quality
         *   pseudo-encodings are dropped when [jpegDecoder] is null.
         * @param jpegDecoder decodes Tight's JPEG rectangles; null means JPEG
         *   is never advertised.
         * @param pacer runs right before each update request that follows a
         *   regular update (not a resize). The caller can delay there to cap
         *   the frame rate; this module itself has no timer.
         */
        suspend fun start(
            stream: RFBByteStream,
            serverInit: ServerInit,
            pixelFormat: PixelFormat = PixelFormat.BGRA32,
            encodings: List<Int> = ENCODINGS,
            jpegDecoder: JpegDecoder? = null,
            pacer: (suspend () -> Unit)? = null,
        ): RFBSession {
            PixelConverter(pixelFormat) // validates before anything is sent
            val session = RFBSession(Framebuffer(serverInit.width, serverInit.height), jpegDecoder, pacer)
            stream.write(
                session.applySettings(pixelFormat, encodings, force = true) +
                    session.updateRequest(incremental = false),
            )
            return session
        }
    }
}
