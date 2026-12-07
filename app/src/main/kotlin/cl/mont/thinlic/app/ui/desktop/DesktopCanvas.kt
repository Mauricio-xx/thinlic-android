package cl.mont.thinlic.app.ui.desktop

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.app.session.Viewport
import cl.mont.thinlic.protocol.rfb.PointerButtons
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.withFrameMillis

/**
 * Maps between screen pixels and desktop pixels for one view size.
 *
 * The [Viewport] is kept in desktop coordinates so it means the same thing on
 * the cover screen and the inner screen; this turns it into screen geometry
 * for whatever size the view has right now.
 */
class ViewGeometry(
    val view: IntSize,
    val desktopW: Int,
    val desktopH: Int,
    viewport: Viewport,
    /** Pixels along the bottom hidden by the soft keyboard and the keys above it. */
    obscuredBottom: Int = 0,
    /**
     * Pixels along the bottom covered by the key bar alone. The view stays
     * where it is, but may be pushed up this far to bring the desktop's
     * bottom edge (the taskbar) out from under the keys.
     */
    private val overlayBottom: Int = 0,
) {
    /** The part of the view the desktop can be seen in, and its vertical middle. */
    private val visibleH: Int = (view.height - obscuredBottom).coerceAtLeast(1)
    private val midY: Float = visibleH / 2f

    /** The whole desktop visible: the furthest out it makes sense to zoom. */
    val fitScale: Float = if (desktopW <= 0 || desktopH <= 0 || view.width <= 0) 1f
    else minOf(view.width / desktopW.toFloat(), view.height / desktopH.toFloat())

    /** Zoom is free between half the fitted size and well past 1:1, as in AVNC. */
    val minScale: Float = fitScale * MIN_ZOOM
    val maxScale: Float = maxOf(fitScale * MAX_ZOOM, MAX_SCALE)

    val scale: Float = (viewport.scale ?: fitScale).coerceIn(minScale, maxScale)
    val centerX: Float = clampCenter(viewport.centerX, desktopW, view.width)
    val centerY: Float = clampCenterY(viewport.centerY)

    /**
     * Keeps every edge of the desktop reachable, and the desktop centred in
     * the visible area when it is smaller, as AVNC does.
     */
    private fun clampCenter(center: Float, desktop: Int, viewSize: Int): Float {
        val half = viewSize / 2f / scale
        return if (desktop * scale <= viewSize) desktop / 2f else center.coerceIn(half, desktop - half)
    }

    /**
     * Like [clampCenter], but the bottom edge may also rise to the top of the
     * key bar: at the high end the desktop's bottom sits just above it.
     */
    private fun clampCenterY(center: Float): Float {
        val h = desktopH.toFloat()
        val low = minOf(midY / scale, h / 2)
        val high = maxOf(h - (midY - overlayBottom) / scale, h / 2)
        return center.coerceIn(low, high)
    }

    fun toDesktop(p: Offset) = Offset(
        centerX + (p.x - view.width / 2f) / scale,
        centerY + (p.y - midY) / scale,
    )

    /** Where the desktop lands on screen. */
    fun destination() = RectF(
        view.width / 2f - centerX * scale,
        midY - centerY * scale,
        view.width / 2f + (desktopW - centerX) * scale,
        midY + (desktopH - centerY) * scale,
    )

    fun viewport(): Viewport = Viewport(scaleOrNull(), centerX, centerY)

    fun panned(dx: Float, dy: Float) = Viewport(scaleOrNull(), centerX - dx / scale, centerY - dy / scale)

    /**
     * Zooms and pans in one step, as two fingers do: the desktop point under
     * [focus] ends up under [focus] + [pan], at the new scale.
     */
    fun zoomed(factor: Float, focus: Offset, pan: Offset): Viewport {
        val anchor = toDesktop(focus)
        val newScale = (scale * factor).coerceIn(minScale, maxScale)
        return Viewport(
            nullIfFit(newScale),
            anchor.x - (focus.x + pan.x - view.width / 2f) / newScale,
            anchor.y - (focus.y + pan.y - midY) / newScale,
        )
    }

    private fun scaleOrNull() = nullIfFit(scale)

    /** At the fitted size, kept as "fit" so it follows the view through a fold. */
    private fun nullIfFit(s: Float) = if (abs(s / fitScale - 1f) < FIT_SNAP) null else s

    companion object {
        /** Screen pixels per desktop pixel that zoom can always reach. */
        const val MAX_SCALE = 4f
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 5f
        private const val FIT_SNAP = 0.001f
    }
}

/**
 * The remote desktop on screen. Touch goes through [TouchGestures] (AVNC's
 * touchscreen style); a mouse (Bluetooth, DeX) bypasses it: it moves the
 * remote pointer, its buttons are the remote buttons and its wheel is the
 * remote wheel.
 */
@Composable
fun DesktopCanvas(
    desktop: DesktopController,
    scrollMode: Boolean,
    /** A physical mouse drives the desktop: hide Android's pointer, follow it at the edges. */
    mouseMode: Boolean,
    /** Pixels along the bottom covered by the soft keyboard and the keys on it. */
    obscuredBottom: Int,
    /** Pixels along the bottom covered by the key bar when the keyboard is closed. */
    overlayBottom: Int,
    onKeyboard: () -> Unit,
    onEdgeSwipe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val frame by desktop.frame.collectAsState()
    val viewport by desktop.viewport.collectAsState()
    val size by desktop.desktopSize.collectAsState()
    val cursor by desktop.cursor.collectAsState()
    val pointer by desktop.pointer.collectAsState()
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val haptics = LocalHapticFeedback.current
    val config = LocalViewConfiguration.current
    val density = LocalDensity.current
    val context = LocalContext.current

    val geometry = ViewGeometry(viewSize, size.first ?: 0, size.second ?: 0, viewport, obscuredBottom, overlayBottom)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentScrollMode by rememberUpdatedState(scrollMode)
    val currentOnKeyboard by rememberUpdatedState(onKeyboard)
    val currentOnEdgeSwipe by rememberUpdatedState(onEdgeSwipe)
    val edgePx = with(LocalDensity.current) { EDGE_WIDTH.toPx() }
    val exclusionPx = with(LocalDensity.current) { EDGE_EXCLUSION_HEIGHT.toPx() }
    val gestures = remember {
        TouchGestures(
            touchSlop = config.touchSlop,
            // Tighter than Android's 100 dp: two quick taps on neighbouring
            // buttons are two clicks, not a double click on the first.
            doubleTapSlop = with(density) { DOUBLE_TAP_SLOP.toPx() },
            longPressMs = config.longPressTimeoutMillis,
            doubleTapMs = config.doubleTapTimeoutMillis,
            edgeWidth = edgePx,
            oneFingerScroll = { currentScrollMode },
        )
    }

    // After a fold or unfold the same desktop point stays centred; only a
    // zoom that no longer makes sense (smaller than fitting) is dropped.
    // Large regardless of rotation: the inner screen, not the cover one.
    val largeScreen = LocalConfiguration.current.smallestScreenWidthDp >= 600
    LaunchedEffect(viewSize, largeScreen) {
        if (viewSize != IntSize.Zero) {
            desktop.setViewport(currentGeometry.viewport())
            // On the inner screen the remote desktop follows the new shape.
            desktop.onViewSize(viewSize.width, viewSize.height, largeScreen)
        }
    }

    val scope = rememberCoroutineScope()
    var glide by remember { mutableStateOf<Job?>(null) }

    // When the soft keyboard opens, lift the desktop by the height it covers,
    // as AVNC does, so what was at the bottom stays in sight; it settles back
    // when the keyboard closes. Zoom is untouched.
    var lastObscured by remember { mutableStateOf(obscuredBottom) }
    LaunchedEffect(obscuredBottom) {
        val delta = obscuredBottom - lastObscured
        lastObscured = obscuredBottom
        // Half comes from the visible middle moving up; the pan adds the rest.
        if (delta != 0) desktop.setViewport(currentGeometry.panned(0f, -delta / 2f))
    }

    // A ring where the last click landed, fading out.
    var mark by remember { mutableStateOf<Pair<Offset, Long>?>(null) }
    var markAlpha by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(mark) {
        val start = mark?.second ?: return@LaunchedEffect
        do {
            val t = (withFrameMillis { SystemClock.uptimeMillis() } - start) / MARK_MS.toFloat()
            markAlpha = (1f - t).coerceIn(0f, 1f)
        } while (t < 1f)
    }
    val markColor = Color.White

    // In mouse mode, holding the pointer against an edge of the view pans
    // that way, faster the closer it gets, so a zoomed desktop is reachable
    // without fingers. The remote pointer follows the desktop under it.
    var mouseAt by remember { mutableStateOf<Offset?>(null) }
    val followPx = with(density) { MOUSE_EDGE.toPx() }
    val visibleBottom by rememberUpdatedState(viewSize.height - maxOf(obscuredBottom, overlayBottom).toFloat())
    LaunchedEffect(mouseMode) {
        if (!mouseMode) return@LaunchedEffect
        snapshotFlow { mouseAt?.let { edgePush(it, viewSize.width.toFloat(), visibleBottom, followPx) } }
            .distinctUntilChanged()
            .collectLatest { push ->
                if (push == null) return@collectLatest
                var last = withFrameMillis { it }
                while (true) {
                    val now = withFrameMillis { it }
                    val step = (now - last) * MOUSE_EDGE_SPEED
                    last = now
                    desktop.setViewport(currentGeometry.panned(push.x * step, push.y * step))
                    mouseAt?.let { currentGeometry.toDesktop(it) }?.let { desktop.move(it.x, it.y) }
                }
            }
    }
    val hiddenPointer = remember(context) {
        PointerIcon(android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_NULL))
    }

    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val source = remember { Rect() }
    val cursorRect = remember { RectF() }
    val cursorPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }

    Canvas(
        modifier
            .fillMaxSize()
            .onSizeChanged { viewSize = it }
            // Keep the system back gesture off the middle of the left edge,
            // where a swipe opens the toolbar. Android caps this height.
            .systemGestureExclusion {
                val mid = it.size.height / 2f
                androidx.compose.ui.geometry.Rect(0f, mid - exclusionPx / 2, edgePx, mid + exclusionPx / 2)
            }
            // The remote desktop draws its own pointer; two would confuse.
            .then(if (mouseMode) Modifier.pointerHoverIcon(hiddenPointer, overrideDescendants = true) else Modifier)
            .pointerInput(Unit) { mouseInput(desktop, { mouseAt = it }) { currentGeometry } }
            .pointerInput(Unit) {
                touchInput(gestures) { gesture ->
                    when (gesture) {
                        Gesture.EdgeSwipe -> return@touchInput currentOnEdgeSwipe()
                        is Gesture.Touch -> return@touchInput run {
                            glide?.cancel()
                            // The remote pointer jumps under the finger at once,
                            // so the click target shows before the click lands.
                            currentGeometry.toDesktop(Offset(gesture.at.x, gesture.at.y)).let { desktop.move(it.x, it.y) }
                        }
                        is Gesture.Click, is Gesture.RightClick -> {
                            val at = if (gesture is Gesture.Click) gesture.at else (gesture as Gesture.RightClick).at
                            mark = Offset(at.x, at.y) to SystemClock.uptimeMillis()
                        }
                        is Gesture.Fling -> return@touchInput run {
                            glide?.cancel()
                            glide = scope.launch { glide(gesture) { dx, dy -> desktop.setViewport(currentGeometry.panned(dx, dy)) } }
                        }
                        else -> Unit
                    }
                    perform(gesture, desktop, currentGeometry, currentOnKeyboard) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            },
    ) {
        frame // read so a new frame redraws
        val bitmap = desktop.bitmap ?: return@Canvas
        source.set(0, 0, bitmap.width, bitmap.height)
        // Sharp pixels when zoomed in, smoothed when shrunk to fit.
        paint.isFilterBitmap = geometry.scale < 1f
        val dest = geometry.destination()
        drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, source, dest, paint) }
        cursor?.let { c ->
            // Grows with the desktop, but not to a giant arrow when zoomed far in.
            val s = geometry.scale.coerceIn(1f, CURSOR_MAX_SCALE)
            val x = dest.left + (pointer.first + 0.5f) * geometry.scale - c.hotX * s
            val y = dest.top + (pointer.second + 0.5f) * geometry.scale - c.hotY * s
            cursorRect.set(x, y, x + c.bitmap.width * s, y + c.bitmap.height * s)
            drawIntoCanvas { it.nativeCanvas.drawBitmap(c.bitmap, null, cursorRect, cursorPaint) }
        }
        mark?.let { (at, _) ->
            if (markAlpha > 0f) {
                val r = MARK_RADIUS.toPx()
                drawCircle(Color.Black.copy(alpha = 0.5f * markAlpha), r, at, style = Stroke(4.dp.toPx()))
                drawCircle(markColor.copy(alpha = markAlpha), r, at, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/**
 * Keeps a released pan moving, slowing down exponentially, one step per
 * display frame.
 */
private suspend fun glide(fling: Gesture.Fling, pan: (Float, Float) -> Unit) {
    var vx = fling.vx
    var vy = fling.vy
    var last = withFrameMillis { it }
    while (hypot(vx, vy) > 0.02f) {
        val now = withFrameMillis { it }
        val dt = (now - last).toFloat()
        last = now
        pan(vx * dt, vy * dt)
        val decay = exp(-dt / GLIDE_TIME_CONSTANT_MS)
        vx *= decay
        vy *= decay
    }
}

private const val GLIDE_TIME_CONSTANT_MS = 325f

/**
 * Which way, and how hard, a mouse at [at] pushes against the view's edges:
 * each axis from -1 to 1, null when clear of them. Positive pans towards the
 * left or top of the desktop, as [ViewGeometry.panned] does.
 */
internal fun edgePush(at: Offset, width: Float, bottom: Float, edge: Float): Offset? {
    fun axis(pos: Float, end: Float) = when {
        pos < edge -> (edge - pos) / edge
        pos > end - edge -> -(pos - (end - edge)) / edge
        else -> 0f
    }.coerceIn(-1f, 1f)
    val push = Offset(axis(at.x, width), axis(at.y, bottom))
    return if (push == Offset.Zero) null else push
}

/** How close to an edge the mouse pans the view, and how fast at the edge itself. */
private val MOUSE_EDGE = 32.dp
private const val MOUSE_EDGE_SPEED = 1.5f // screen pixels per millisecond

private const val CURSOR_MAX_SCALE = 2f

private val DOUBLE_TAP_SLOP = 40.dp
private val MARK_RADIUS = 14.dp
private const val MARK_MS = 350L

private val EDGE_WIDTH = 24.dp
private val EDGE_EXCLUSION_HEIGHT = 200.dp

/**
 * Feeds touches to [gestures], waking for its timers. Event times and timer
 * times are both uptime, the clock touch events carry.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.touchInput(
    gestures: TouchGestures,
    perform: (Gesture) -> Unit,
) = awaitPointerEventScope {
    while (true) {
        val deadline = gestures.deadline
        val event = if (deadline == null) awaitPointerEvent()
        else withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(1)) { awaitPointerEvent() }

        val result = if (event == null) {
            gestures.onTimeout(SystemClock.uptimeMillis())
        } else {
            val touches = event.changes.filter { it.type != PointerType.Mouse }
            if (touches.isEmpty()) continue
            touches.forEach(PointerInputChange::consume)
            val pressed = touches.filter { it.pressed }.map { Point(it.position.x, it.position.y) }
            gestures.onPointers(pressed, touches.maxOf { it.uptimeMillis })
        }
        result.forEach(perform)
    }
}

private fun perform(
    gesture: Gesture,
    desktop: DesktopController,
    g: ViewGeometry,
    onKeyboard: () -> Unit,
    onLongPress: () -> Unit,
) {
    fun desk(p: Point) = g.toDesktop(Offset(p.x, p.y))
    when (gesture) {
        is Gesture.Click -> desk(gesture.at).let { desktop.click(it.x, it.y, PointerButtons.LEFT, gesture.count) }
        is Gesture.RightClick -> desk(gesture.at).let { desktop.click(it.x, it.y, PointerButtons.RIGHT) }
        is Gesture.DragStart -> desk(gesture.at).let { desktop.press(it.x, it.y, PointerButtons.LEFT) }
        is Gesture.DragMove -> desk(gesture.at).let { desktop.press(it.x, it.y, PointerButtons.LEFT) }
        is Gesture.DragEnd -> desk(gesture.at).let { desktop.release(it.x, it.y) }
        is Gesture.Pan -> desktop.setViewport(g.panned(gesture.dx, gesture.dy))
        is Gesture.Zoom -> desktop.setViewport(
            g.zoomed(gesture.factor, Offset(gesture.focus.x, gesture.focus.y), Offset(gesture.dx, gesture.dy)),
        )
        is Gesture.Scroll -> desk(gesture.at).let { desktop.scroll(it.x, it.y, gesture.up) }
        Gesture.Keyboard -> onKeyboard()
        Gesture.EdgeSwipe, is Gesture.Touch, is Gesture.Fling -> Unit
        Gesture.LongPress -> onLongPress()
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.mouseInput(
    desktop: DesktopController,
    /** Where the mouse is over the view, or null once it leaves. */
    onMouse: (Offset?) -> Unit,
    geometry: () -> ViewGeometry,
) = awaitPointerEventScope {
    var wheel = 0f
    var sideways = 0f
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
        onMouse(if (event.type == PointerEventType.Exit) null else change.position)
        val d = geometry().toDesktop(change.position)
        when (event.type) {
            PointerEventType.Scroll -> {
                // Fractions (touchpads, smooth wheels) add up to whole notches.
                wheel += change.scrollDelta.y
                while (abs(wheel) >= 1f) {
                    desktop.scroll(d.x, d.y, up = wheel < 0)
                    wheel -= if (wheel < 0) -1f else 1f
                }
                sideways += change.scrollDelta.x
                while (abs(sideways) >= 1f) {
                    desktop.scrollSideways(d.x, d.y, left = sideways < 0)
                    sideways -= if (sideways < 0) -1f else 1f
                }
            }
            else -> {
                var mask = 0
                if (event.buttons.isPrimaryPressed) mask = mask or PointerButtons.LEFT.rawValue
                if (event.buttons.isTertiaryPressed) mask = mask or PointerButtons.MIDDLE.rawValue
                if (event.buttons.isSecondaryPressed) mask = mask or PointerButtons.RIGHT.rawValue
                desktop.press(d.x, d.y, PointerButtons(mask))
            }
        }
        change.consume()
    }
}
