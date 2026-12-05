package cl.mont.thinlic.app.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import cl.mont.thinlic.protocol.input.KeyTransition
import cl.mont.thinlic.protocol.input.Keysym
import cl.mont.thinlic.protocol.input.ModifierLatch
import cl.mont.thinlic.protocol.input.StickyModifiers
import cl.mont.thinlic.protocol.rfb.DecodedImage
import cl.mont.thinlic.protocol.rfb.JpegDecoder
import cl.mont.thinlic.protocol.rfb.PixelFormat
import cl.mont.thinlic.protocol.rfb.PointerButtons
import cl.mont.thinlic.protocol.rfb.RFBByteStream
import cl.mont.thinlic.protocol.rfb.RFBClientMessage
import cl.mont.thinlic.protocol.rfb.RFBServerEvent
import cl.mont.thinlic.protocol.rfb.RFBSession
import cl.mont.thinlic.transport.RfbConnection
import cl.mont.thinlic.transport.ServerProfile
import cl.mont.thinlic.transport.SshTunnel
import cl.mont.thinlic.transport.VsmConnectInfo
import cl.mont.thinlic.transport.quality.AutoQuality
import cl.mont.thinlic.transport.quality.ColorDepth
import cl.mont.thinlic.transport.quality.QualityPreset
import cl.mont.thinlic.transport.quality.QualitySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Quality as the UI shows it: what was chosen, what is in force, what was measured. */
data class QualityState(
    /** Null when the advanced panel's settings match no preset. */
    val preset: QualityPreset?,
    /** The settings actually sent; under Auto, those of the step Auto picked. */
    val effective: QualitySettings,
    /** Under Auto, the step it is on. */
    val autoStep: QualityPreset?,
    val throughputKbps: Double?,
)

/**
 * Where the user is looking, in desktop pixels, so it survives anything that
 * changes the screen: folding, unfolding, rotating, split screen.
 */
data class Viewport(
    /** Screen pixels per desktop pixel. Null means "fit the whole desktop". */
    val scale: Float? = null,
    /** The desktop point at the centre of the view. */
    val centerX: Float = 0f,
    val centerY: Float = 0f,
)

/**
 * One remote desktop: the RFB message loop, the picture, and the input going
 * the other way.
 *
 * Decoding runs on an IO thread, which also copies the changed rectangles
 * into [bitmap]; the UI only redraws when [frame] ticks.
 */
class DesktopController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val tunnel: SshTunnel,
    private val info: VsmConnectInfo,
    val profile: ServerProfile,
) {
    private val _frame = MutableStateFlow(0L)
    /** Ticks after every change to [bitmap]. */
    val frame: StateFlow<Long> = _frame.asStateFlow()

    @Volatile var bitmap: Bitmap? = null
        private set

    private val _size = MutableStateFlow(info.width to info.height)
    val desktopSize: StateFlow<Pair<Int?, Int?>> = _size.asStateFlow()

    private val _viewport = MutableStateFlow(Viewport())
    val viewport: StateFlow<Viewport> = _viewport.asStateFlow()

    private val modifiersState = StickyModifiers()
    private val _modifiers = MutableStateFlow(snapshotModifiers())
    /** Latched and locked modifiers, for the key bar. */
    val modifiers: StateFlow<Map<ModifierLatch, ModifierMode>> = _modifiers.asStateFlow()

    enum class ModifierMode { Off, Latched, Locked }

    private val auto = AutoQuality(initial = QualityPreset.Good)
    private val _quality = MutableStateFlow(
        QualityState(QualityPreset.Auto, auto.current.settings, auto.current, null),
    )
    val quality: StateFlow<QualityState> = _quality.asStateFlow()

    private val running = CompletableDeferred<Unit>()
    private val ended = CompletableDeferred<String>()
    private var connection: RfbConnection? = null
    private var session: RFBSession? = null
    private var loop: Job? = null

    /** Input in the order it happened, written by one coroutine. */
    private val outbox = Channel<ByteArray>(Channel.UNLIMITED)
    private var pointerX = 0
    private var pointerY = 0
    private var buttons = PointerButtons.NONE
    private var lastRequestAt = 0L

    init {
        loop = scope.launch(Dispatchers.IO) { run() }
    }

    suspend fun awaitRunning() {
        // Either it runs, or it ended first and that is the error.
        val first = kotlinx.coroutines.selects.select {
            running.onAwait { null }
            ended.onAwait { it }
        }
        if (first != null) throw Ended(first)
    }

    /** The desktop ended before it ran; [reason] is already worded for the user. */
    class Ended(val reason: String) : Exception(reason)

    suspend fun awaitEnded(): String = ended.await()

    private suspend fun run() {
        try {
            val rfb = RfbConnection.open(tunnel, info)
            connection = rfb
            val init = rfb.serverInit
            setSize(init.width, init.height)
            Log.i(TAG, "desktop ${init.width}x${init.height} '${init.name}'")

            val settings = _quality.value.effective
            val metered = MeteredStream(rfb.stream)
            val rfbSession = RFBSession.start(
                stream = metered,
                serverInit = init,
                pixelFormat = settings.colorDepth.pixelFormat,
                encodings = encodingsFor(settings),
                jpegDecoder = AndroidJpegDecoder,
                pacer = { pace() },
            )
            session = rfbSession
            scope.launch(Dispatchers.IO) { writeInput(rfb) }
            running.complete(Unit)

            while (true) {
                metered.startMeasuring()
                when (val event = rfbSession.next(metered)) {
                    is RFBServerEvent.Updated -> {
                        if (event.rects.isEmpty()) continue
                        val fb = rfbSession.framebuffer
                        val bmp = bitmap ?: continue
                        for (r in event.rects) {
                            bmp.setPixels(fb.pixels, r.y * fb.width + r.x, fb.width, r.x, r.y, r.width, r.height)
                        }
                        _frame.value++
                        measure(event.wireBytes, metered.elapsedMs())
                    }
                    is RFBServerEvent.Resized -> setSize(event.width, event.height)
                    is RFBServerEvent.Clipboard -> remoteCopied(event.text)
                    RFBServerEvent.Bell -> Unit
                }
            }
        } catch (e: CancellationException) {
            ended.complete("Desconectado.")
        } catch (e: Throwable) {
            Log.w(TAG, "desktop ended", e)
            ended.complete(SessionManager.describe(e))
        }
    }

    private fun setSize(width: Int, height: Int) {
        if (bitmap?.width != width || bitmap?.height != height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        _size.value = width to height
        val v = _viewport.value
        if (v.centerX == 0f && v.centerY == 0f) _viewport.value = v.copy(centerX = width / 2f, centerY = height / 2f)
        _frame.value++
    }

    // MARK: - Quality

    /** Caps the frame rate by waiting before each incremental update request. */
    private suspend fun pace() {
        val gap = _quality.value.effective.minFrameIntervalMs
        val wait = lastRequestAt + gap - SystemClock.elapsedRealtime()
        if (wait > 0) delay(wait)
        lastRequestAt = SystemClock.elapsedRealtime()
    }

    private fun measure(wireBytes: Int, millis: Long) {
        val q = _quality.value
        val changed = auto.record(wireBytes, millis)
        if (q.preset != QualityPreset.Auto) {
            _quality.value = q.copy(throughputKbps = auto.throughputKbps)
            return
        }
        if (changed != null) {
            Log.i(TAG, "auto quality -> ${changed.name} at ${auto.throughputKbps?.toInt()} kbit/s")
            apply(QualityState(QualityPreset.Auto, changed.settings, changed, auto.throughputKbps))
        } else {
            _quality.value = q.copy(throughputKbps = auto.throughputKbps)
        }
    }

    /** Chooses a preset; under [QualityPreset.Auto] the measured step applies. */
    fun setPreset(preset: QualityPreset) {
        val settings = if (preset == QualityPreset.Auto) auto.current.settings else preset.settings
        apply(QualityState(preset, settings, auto.current.takeIf { preset == QualityPreset.Auto }, auto.throughputKbps))
    }

    /** Hand-tuned settings, from the advanced panel. Leaves Auto. */
    fun setCustom(settings: QualitySettings) {
        val matching = QualityPreset.ladder.firstOrNull { it.settings == settings }
        apply(QualityState(matching, settings, null, auto.throughputKbps))
    }

    private fun apply(state: QualityState) {
        _quality.value = state
        // Sent by the session at the next update boundary, when nothing is in
        // flight in the old format.
        session?.requestSettings(state.effective.colorDepth.pixelFormat, encodingsFor(state.effective))
    }

    private fun encodingsFor(s: QualitySettings): List<Int> = RFBSession.encodingsFor(
        tight = true,
        // JPEG needs full colour; the server ignores it otherwise.
        jpegQuality = s.jpegQuality.takeIf { s.colorDepth == ColorDepth.Full },
        compressionLevel = s.compressionLevel,
    )

    // MARK: - Viewport

    fun setViewport(viewport: Viewport) {
        _viewport.value = viewport
    }

    // MARK: - Input

    private suspend fun writeInput(rfb: RfbConnection) {
        for (bytes in outbox) {
            try {
                rfb.stream.write(bytes)
            } catch (_: Throwable) {
                break
            }
        }
    }

    private fun send(bytes: ByteArray) {
        if (bytes.isNotEmpty() && running.isCompleted && !ended.isCompleted) outbox.trySend(bytes)
    }

    private fun clampX(x: Float) = x.toInt().coerceIn(0, ((_size.value.first ?: 1) - 1).coerceAtLeast(0))
    private fun clampY(y: Float) = y.toInt().coerceIn(0, ((_size.value.second ?: 1) - 1).coerceAtLeast(0))

    private fun pointer(x: Float, y: Float, newButtons: PointerButtons) {
        pointerX = clampX(x); pointerY = clampY(y); buttons = newButtons
        send(RFBClientMessage.pointerEvent(pointerX, pointerY, newButtons))
    }

    fun move(x: Float, y: Float) = pointer(x, y, buttons)

    /** Move there, press, release. */
    fun click(x: Float, y: Float, button: PointerButtons = PointerButtons.LEFT) {
        pointer(x, y, PointerButtons.NONE)
        pointer(x, y, button)
        pointer(x, y, PointerButtons.NONE)
    }

    fun press(x: Float, y: Float, button: PointerButtons) = pointer(x, y, button)
    fun release(x: Float, y: Float) = pointer(x, y, PointerButtons.NONE)

    /** One wheel notch at a desktop point: a press and release of button 4 or 5. */
    fun scroll(x: Float, y: Float, up: Boolean) {
        pointer(x, y, if (up) PointerButtons.WHEEL_UP else PointerButtons.WHEEL_DOWN)
        pointer(x, y, PointerButtons.NONE)
    }

    /** One notch where the pointer already is, for the scroll strip. */
    fun scroll(up: Boolean) = scroll(pointerX.toFloat(), pointerY.toFloat(), up)

    fun type(text: String) {
        if (text == "\n") return key(Keysym.RETURN)
        sendTransitions(modifiersState.transitionsForText(text))
    }

    /** A key from the key bar or the soft keyboard: press and release, with latched modifiers. */
    fun key(keysym: Int) = sendTransitions(modifiersState.transitionsForKeysym(keysym))

    /** A key from a hardware keyboard, which has real press and release. */
    fun rawKey(keysym: Int, down: Boolean) = send(RFBClientMessage.keyEvent(keysym, down))

    fun toggle(modifier: ModifierLatch) {
        modifiersState.toggleLatch(modifier)
        _modifiers.value = snapshotModifiers()
    }

    fun lock(modifier: ModifierLatch) {
        modifiersState.lock(modifier)
        _modifiers.value = snapshotModifiers()
    }

    private fun sendTransitions(transitions: List<KeyTransition>) {
        if (transitions.isEmpty()) return
        send(transitions.map { it.wireBytes }.reduce { a, b -> a + b })
        _modifiers.value = snapshotModifiers()
    }

    private fun snapshotModifiers() = ModifierLatch.entries.associateWith {
        when {
            modifiersState.isLocked(it) -> ModifierMode.Locked
            modifiersState.isLatched(it) -> ModifierMode.Latched
            else -> ModifierMode.Off
        }
    }

    // MARK: - Clipboard

    /** Copy on the remote desktop lands on the phone's clipboard. */
    private suspend fun remoteCopied(text: String) {
        if (text.isEmpty()) return
        withContext(Dispatchers.Main) {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("ThinLinc", text))
        }
    }

    /** Ctrl+C, or Ctrl+Shift+C in a terminal, where Ctrl+C interrupts instead. */
    fun copyShortcut(terminal: Boolean) = shortcut('c', terminal)

    /**
     * Hands the phone's clipboard to the remote desktop, then presses Ctrl+V
     * (or Ctrl+Shift+V). RFB carries clipboard text as Latin-1, so characters
     * outside it arrive as `?`.
     */
    fun pasteShortcut(terminal: Boolean) {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (!text.isNullOrEmpty()) send(RFBClientMessage.clientCutText(text))
        shortcut('v', terminal)
    }

    private fun shortcut(letter: Char, terminal: Boolean) {
        // With Shift held, X expects the shifted keysym: 'C', not 'c'.
        val keysym = Keysym.unicode(if (terminal) letter.uppercaseChar() else letter)
        val held = buildList { add(Keysym.CONTROL_LEFT); if (terminal) add(Keysym.SHIFT_LEFT) }
        val transitions = held.map { KeyTransition(it, true) } +
            KeyTransition(keysym, true) + KeyTransition(keysym, false) +
            held.reversed().map { KeyTransition(it, false) }
        sendTransitions(transitions)
    }

    // MARK: - Ending

    /**
     * Releases anything held so nothing stays stuck for whoever connects
     * next, then closes. Call off the main thread.
     */
    suspend fun closeAndWait() {
        if (!ended.isCompleted) {
            val releases = modifiersState.releaseAll()
            if (releases.isNotEmpty()) send(releases.map { it.wireBytes }.reduce { a, b -> a + b })
            if (buttons != PointerButtons.NONE) pointer(pointerX.toFloat(), pointerY.toFloat(), PointerButtons.NONE)
        }
        outbox.close()
        // Give the releases a moment to go out, but no more: on a stalled
        // link the write never finishes, and closing must still close.
        withTimeoutOrNull(1000) { while (!outbox.isEmpty) delay(50) }
        ended.complete("Desconectado.")
        loop?.cancel()
        connection?.close()
        session?.close()
    }

    /**
     * Times each update from its first byte to its last, so idle waiting for
     * the desktop to change is not counted as a slow link.
     */
    private class MeteredStream(private val inner: RFBByteStream) : RFBByteStream {
        private var firstByteAt = 0L
        private var measuring = false

        fun startMeasuring() {
            measuring = true
        }

        fun elapsedMs(): Long = SystemClock.elapsedRealtime() - firstByteAt

        override suspend fun read(count: Int): ByteArray {
            val bytes = inner.read(count)
            if (measuring) {
                firstByteAt = SystemClock.elapsedRealtime()
                measuring = false
            }
            return bytes
        }

        override suspend fun write(bytes: ByteArray) = inner.write(bytes)
    }

    /** Tight's JPEG rectangles, decoded by the platform. */
    private object AndroidJpegDecoder : JpegDecoder {
        override fun decode(data: ByteArray): DecodedImage {
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                ?: throw IllegalArgumentException("unreadable JPEG rectangle")
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            bmp.recycle()
            return DecodedImage(bmp.width, bmp.height, pixels)
        }
    }

    companion object {
        private const val TAG = "Desktop"
    }
}

/** The RFB pixel format for a colour depth. */
val ColorDepth.pixelFormat: PixelFormat
    get() = when (this) {
        ColorDepth.Full -> PixelFormat.BGRA32
        ColorDepth.High -> PixelFormat.RGB565
        ColorDepth.Low -> PixelFormat.BGR233
    }
