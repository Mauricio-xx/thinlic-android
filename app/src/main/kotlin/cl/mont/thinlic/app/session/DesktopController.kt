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
import cl.mont.thinlic.protocol.rfb.Encoding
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

/**
 * Fitting the remote desktop to this screen.
 *
 * @property scale screen pixels per remote pixel. Native pixels would make a
 *   desktop's text unreadably small on a phone, so it starts from the screen
 *   density.
 * @property supported the server has shown it can resize (ExtendedDesktopSize).
 * @property refused the server said no to the last request.
 */
data class FitState(
    val enabled: Boolean = true,
    val scale: Float = 2f,
    val supported: Boolean = false,
    val refused: Boolean = false,
) {
    /** The remote size for a view, kept even and within what X servers accept. */
    fun remoteSize(viewWidth: Int, viewHeight: Int): Pair<Int, Int> {
        fun dim(px: Int) = ((px / scale).toInt() and 1.inv()).coerceIn(320, 4096)
        return dim(viewWidth) to dim(viewHeight)
    }

    companion object {
        val SCALES = listOf(1f, 1.5f, 2f, 2.5f, 3f)

        /** About 0.8 of the density, so remote text lands near phone text size. */
        fun defaultScale(density: Float): Float = SCALES.minBy { kotlin.math.abs(it - density * 0.8f) }
    }
}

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

    /** The pointer's shape, drawn by this app; null while hidden or not yet sent. */
    class CursorImage(val bitmap: Bitmap, val hotX: Int, val hotY: Int)

    private val _cursor = MutableStateFlow<CursorImage?>(null)
    val cursor: StateFlow<CursorImage?> = _cursor.asStateFlow()

    private val _pointer = MutableStateFlow(0 to 0)

    /** Where the remote pointer is, in desktop pixels, as last sent. */
    val pointer: StateFlow<Pair<Int, Int>> = _pointer.asStateFlow()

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

    private val _fit = MutableStateFlow(FitState())
    /** Whether, and at what scale, the remote desktop follows this screen's size. */
    val fit: StateFlow<FitState> = _fit.asStateFlow()

    /** The canvas size in screen pixels, as last reported by the UI. */
    @Volatile private var viewSize: Pair<Int, Int>? = null
    private var resizeJob: Job? = null
    @Volatile private var lastRequested: Pair<Int, Int>? = null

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
        _fit.value = FitState(scale = FitState.defaultScale(context.resources.displayMetrics.density))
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
                        event.cursor?.let { c ->
                            _cursor.value = if (c.pixels.isEmpty()) null
                            else CursorImage(Bitmap.createBitmap(c.pixels, c.width, c.height, Bitmap.Config.ARGB_8888), c.hotX, c.hotY)
                        }
                        if (event.rects.isEmpty()) {
                            if (!_fit.value.supported && rfbSession.screens.isNotEmpty()) {
                                _fit.value = _fit.value.copy(supported = true)
                                requestFitSoon(0)
                            }
                            continue
                        }
                        val fb = rfbSession.framebuffer
                        val bmp = bitmap ?: continue
                        for (r in event.rects) {
                            bmp.setPixels(fb.pixels, r.y * fb.width + r.x, fb.width, r.x, r.y, r.width, r.height)
                        }
                        _frame.value++
                        measure(event.wireBytes, metered.elapsedMs())
                        // The first update tells whether the server can resize.
                        if (!_fit.value.supported && rfbSession.screens.isNotEmpty()) {
                            _fit.value = _fit.value.copy(supported = true)
                            requestFitSoon(0)
                        }
                    }
                    is RFBServerEvent.Resized -> {
                        setSize(event.width, event.height)
                        // A new size: show all of it, filling the screen.
                        _viewport.value = Viewport(null, event.width / 2f, event.height / 2f)
                        requestFitSoon()
                    }
                    is RFBServerEvent.ResizeRefused -> {
                        Log.w(TAG, "server refused resize, status ${event.status}")
                        _fit.value = _fit.value.copy(refused = true)
                    }
                    is RFBServerEvent.Clipboard -> remoteCopied(event.text)
                    RFBServerEvent.Bell -> Unit
                }
            }
        } catch (e: CancellationException) {
            ended.complete("Disconnected.")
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
        // The pointer is drawn here, where it keeps up with the finger or mouse.
    ) + Encoding.CURSOR.value

    // MARK: - Remote resolution

    /**
     * The canvas changed size: unfolding, folding, rotating, split screen.
     *
     * Only a large screen (the Fold's inner one) resizes the remote desktop.
     * On the cover screen it keeps its size and the user zooms and pans:
     * a narrow portrait desktop would make the remote window manager reflow
     * every window on each fold, and cut off the ones it cannot shrink.
     */
    fun onViewSize(width: Int, height: Int, largeScreen: Boolean) {
        if (width <= 0 || height <= 0) return
        viewSize = if (largeScreen) width to height else null
        lastRequested = null
        requestFitSoon()
    }

    fun setFit(enabled: Boolean) {
        _fit.value = _fit.value.copy(enabled = enabled, refused = false)
        lastRequested = null
        requestFitSoon(0)
    }

    fun setFitScale(scale: Float) {
        _fit.value = _fit.value.copy(scale = scale, refused = false)
        lastRequested = null
        requestFitSoon(0)
    }

    /**
     * Asks the server for a desktop the size of the canvas, divided by the
     * chosen scale. Debounced: a fold animates through many sizes, and each
     * resize makes the remote desktop relayout its windows.
     */
    private fun requestFitSoon(delayMs: Long = 400) {
        resizeJob?.cancel()
        resizeJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            val fit = _fit.value
            val (vw, vh) = viewSize ?: return@launch
            if (!fit.enabled || !fit.supported) return@launch
            val (w, h) = fit.remoteSize(vw, vh)
            val (cw, ch) = _size.value
            // Never ask twice for the same size: a server that rounds it
            // would otherwise be asked again on every resize it sends.
            if ((w == cw && h == ch) || (w to h) == lastRequested) return@launch
            lastRequested = w to h
            val message = session?.desktopSizeRequest(w, h) ?: return@launch
            Log.i(TAG, "asking for a ${w}x$h desktop for a ${vw}x$vh view")
            send(message)
        }
    }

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
        _pointer.value = pointerX to pointerY
        send(RFBClientMessage.pointerEvent(pointerX, pointerY, newButtons))
    }

    fun move(x: Float, y: Float) = pointer(x, y, buttons)

    /** Move there, then press and release [count] times. */
    fun click(x: Float, y: Float, button: PointerButtons = PointerButtons.LEFT, count: Int = 1) {
        pointer(x, y, PointerButtons.NONE)
        repeat(count) {
            pointer(x, y, button)
            pointer(x, y, PointerButtons.NONE)
        }
    }

    fun press(x: Float, y: Float, button: PointerButtons) = pointer(x, y, button)
    fun release(x: Float, y: Float) = pointer(x, y, PointerButtons.NONE)

    /** One wheel notch at a desktop point: a press and release of button 4 or 5. */
    fun scroll(x: Float, y: Float, up: Boolean) {
        pointer(x, y, if (up) PointerButtons.WHEEL_UP else PointerButtons.WHEEL_DOWN)
        pointer(x, y, PointerButtons.NONE)
    }

    /** One notch of a horizontal wheel or tilt, at a desktop point. */
    fun scrollSideways(x: Float, y: Float, left: Boolean) {
        pointer(x, y, if (left) PointerButtons.WHEEL_LEFT else PointerButtons.WHEEL_RIGHT)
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
        ended.complete("Disconnected.")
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
