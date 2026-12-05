package cl.mont.thinlic.app.ui.desktop

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.app.session.Viewport
import cl.mont.thinlic.protocol.rfb.PointerButtons
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Maps between screen pixels and desktop pixels for one view size.
 *
 * The [Viewport] is kept in desktop coordinates so it means the same thing on
 * the cover screen and the inner screen; this turns it into screen geometry
 * for whatever size the view has right now.
 */
class ViewGeometry(val view: IntSize, val desktopW: Int, val desktopH: Int, viewport: Viewport) {
    /** The whole desktop visible: the furthest out it makes sense to zoom. */
    val fitScale: Float = if (desktopW <= 0 || desktopH <= 0 || view.width <= 0) 1f
    else minOf(view.width / desktopW.toFloat(), view.height / desktopH.toFloat())

    val scale: Float = (viewport.scale ?: fitScale).coerceIn(fitScale, MAX_SCALE)
    val centerX: Float = clampCenter(viewport.centerX, desktopW, view.width)
    val centerY: Float = clampCenter(viewport.centerY, desktopH, view.height)

    /**
     * Keeps every edge of the desktop reachable and the desktop centred when
     * it is smaller than the view. The remote taskbar lives at an edge.
     */
    private fun clampCenter(center: Float, desktop: Int, viewSize: Int): Float {
        val half = viewSize / 2f / scale
        return if (desktop * scale <= viewSize) desktop / 2f else center.coerceIn(half, desktop - half)
    }

    fun toDesktop(p: Offset) = Offset(
        centerX + (p.x - view.width / 2f) / scale,
        centerY + (p.y - view.height / 2f) / scale,
    )

    /** Where the desktop lands on screen. */
    fun destination() = RectF(
        view.width / 2f - centerX * scale,
        view.height / 2f - centerY * scale,
        view.width / 2f + (desktopW - centerX) * scale,
        view.height / 2f + (desktopH - centerY) * scale,
    )

    fun viewport(): Viewport = Viewport(if (scale <= fitScale * 1.001f) null else scale, centerX, centerY)

    fun panned(dx: Float, dy: Float) = Viewport(scaleOrNull(), centerX - dx / scale, centerY - dy / scale)

    /** Zooms around a screen point, keeping the desktop point under it in place. */
    fun zoomed(factor: Float, focus: Offset, pan: Offset): Viewport {
        val anchor = toDesktop(focus)
        val newScale = (scale * factor).coerceIn(fitScale, MAX_SCALE)
        return Viewport(
            if (newScale <= fitScale * 1.001f) null else newScale,
            anchor.x - (focus.x + pan.x - view.width / 2f) / newScale + pan.x / newScale,
            anchor.y - (focus.y + pan.y - view.height / 2f) / newScale + pan.y / newScale,
        )
    }

    private fun scaleOrNull() = if (scale <= fitScale * 1.001f) null else scale

    companion object {
        const val MAX_SCALE = 4f
    }
}

/**
 * The remote desktop on screen.
 *
 * Touch gestures are split by finger count so they do not fight:
 *
 * | Gesture | Means |
 * |---|---|
 * | one finger drag | pan the view (scroll mode: wheel) |
 * | pinch | zoom |
 * | tap | left click |
 * | two-finger tap | right click |
 * | long press, then drag | left-button drag (select, move windows) |
 * | two-finger drag | scroll wheel |
 *
 * A mouse (Bluetooth, DeX) bypasses all that: it moves the remote pointer,
 * its buttons are the remote buttons and its wheel is the remote wheel.
 */
@Composable
fun DesktopCanvas(desktop: DesktopController, scrollMode: Boolean, modifier: Modifier = Modifier) {
    val frame by desktop.frame.collectAsState()
    val viewport by desktop.viewport.collectAsState()
    val size by desktop.desktopSize.collectAsState()
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val haptics = LocalHapticFeedback.current
    val config = LocalViewConfiguration.current

    val geometry = ViewGeometry(viewSize, size.first ?: 0, size.second ?: 0, viewport)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentScrollMode by rememberUpdatedState(scrollMode)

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

    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val source = remember { Rect() }

    Canvas(
        modifier
            .fillMaxSize()
            .onSizeChanged { viewSize = it }
            .pointerInput(Unit) { mouseInput(desktop) { currentGeometry } }
            .pointerInput(Unit) {
                touchInput(
                    desktop = desktop,
                    geometry = { currentGeometry },
                    scrollMode = { currentScrollMode },
                    touchSlop = config.touchSlop,
                    longPressMs = config.longPressTimeoutMillis,
                    onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                )
            },
    ) {
        frame // read so a new frame redraws
        val bitmap = desktop.bitmap ?: return@Canvas
        source.set(0, 0, bitmap.width, bitmap.height)
        // Sharp pixels when zoomed in, smoothed when shrunk to fit.
        paint.isFilterBitmap = geometry.scale < 1f
        drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, source, geometry.destination(), paint) }
    }
}

private enum class TouchMode { Undecided, Pan, Drag, Scroll, TwoFinger, Zoom, TwoFingerScroll }

/** Pixels of finger travel per wheel notch, about a mouse wheel's detent. */
private const val NOTCH_PX = 48f

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.touchInput(
    desktop: DesktopController,
    geometry: () -> ViewGeometry,
    scrollMode: () -> Boolean,
    touchSlop: Float,
    longPressMs: Long,
    onLongPress: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    if (down.type == PointerType.Mouse) return@awaitEachGesture
    val start = down.position
    val startTime = down.uptimeMillis
    var mode = TouchMode.Undecided
    var maxFingers = 1
    var last = start
    var scrollAccumulator = 0f
    var startSpan = 0f
    var lastSpan = 0f
    var startCentroid = Offset.Zero
    var lastCentroid = Offset.Zero

    while (true) {
        // Same clock as the touch event: uptime, not wall time.
        val remaining = longPressMs - (android.os.SystemClock.uptimeMillis() - startTime).coerceAtLeast(0)
        val event = if (mode == TouchMode.Undecided && maxFingers == 1) {
            withTimeoutOrNull(remaining.coerceAtLeast(1)) { awaitPointerEvent() }
        } else {
            awaitPointerEvent()
        }

        // Held still past the long-press time: grab with the left button.
        if (event == null) {
            mode = TouchMode.Drag
            onLongPress()
            val d = geometry().toDesktop(last)
            desktop.press(d.x, d.y, PointerButtons.LEFT)
            continue
        }

        val pressed = event.changes.filter { it.pressed && it.type != PointerType.Mouse }
        if (pressed.isEmpty()) {
            val g = geometry()
            when {
                mode == TouchMode.Undecided && maxFingers == 1 -> {
                    val d = g.toDesktop(start)
                    desktop.click(d.x, d.y)
                }
                mode == TouchMode.TwoFinger -> {
                    val d = g.toDesktop(startCentroid)
                    desktop.click(d.x, d.y, PointerButtons.RIGHT)
                }
                mode == TouchMode.Drag -> {
                    val d = g.toDesktop(last)
                    desktop.release(d.x, d.y)
                }
            }
            event.changes.forEach(PointerInputChange::consume)
            return@awaitEachGesture
        }

        if (pressed.size >= 2) {
            val a = pressed[0].position
            val b = pressed[1].position
            val centroid = Offset((a.x + b.x) / 2, (a.y + b.y) / 2)
            val span = hypot(a.x - b.x, a.y - b.y)
            if (maxFingers < 2 && mode != TouchMode.Drag) {
                maxFingers = 2
                mode = TouchMode.TwoFinger
                startSpan = span; lastSpan = span
                startCentroid = centroid; lastCentroid = centroid
            }
            when (mode) {
                TouchMode.TwoFinger -> {
                    // Decide once: fingers spreading is a zoom, moving together a scroll.
                    if (abs(span - startSpan) > touchSlop * 2) mode = TouchMode.Zoom
                    else if ((centroid - startCentroid).getDistance() > touchSlop) mode = TouchMode.TwoFingerScroll
                }
                TouchMode.Zoom -> {
                    if (lastSpan > 0f) {
                        desktop.setViewport(geometry().zoomed(span / lastSpan, lastCentroid, centroid - lastCentroid))
                    }
                }
                TouchMode.TwoFingerScroll -> {
                    scrollAccumulator += centroid.y - lastCentroid.y
                    scrollAccumulator = emitNotches(scrollAccumulator, desktop, geometry().toDesktop(centroid))
                }
                else -> Unit
            }
            lastSpan = span
            lastCentroid = centroid
            event.changes.forEach(PointerInputChange::consume)
            continue
        }

        val p = pressed[0].position
        when (mode) {
            TouchMode.Undecided -> if ((p - start).getDistance() > touchSlop && maxFingers == 1) {
                mode = if (scrollMode()) TouchMode.Scroll else TouchMode.Pan
            }
            TouchMode.Pan -> desktop.setViewport(geometry().panned(p.x - last.x, p.y - last.y))
            TouchMode.Scroll -> {
                scrollAccumulator += p.y - last.y
                scrollAccumulator = emitNotches(scrollAccumulator, desktop, geometry().toDesktop(start))
            }
            TouchMode.Drag -> {
                val d = geometry().toDesktop(p)
                desktop.press(d.x, d.y, PointerButtons.LEFT)
            }
            else -> Unit
        }
        last = p
        event.changes.forEach(PointerInputChange::consume)
    }
}

/**
 * Turns finger travel into wheel notches. Natural scrolling: content follows
 * the finger, so dragging up scrolls down.
 */
private fun emitNotches(accumulated: Float, desktop: DesktopController, at: Offset): Float {
    var rest = accumulated
    while (abs(rest) >= NOTCH_PX) {
        val fingerDown = rest > 0
        desktop.scroll(at.x, at.y, up = fingerDown)
        rest -= if (fingerDown) NOTCH_PX else -NOTCH_PX
    }
    return rest
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.mouseInput(
    desktop: DesktopController,
    geometry: () -> ViewGeometry,
) = awaitPointerEventScope {
    var wheel = 0f
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
        val d = geometry().toDesktop(change.position)
        when (event.type) {
            PointerEventType.Scroll -> {
                wheel += change.scrollDelta.y
                while (abs(wheel) >= 1f) {
                    desktop.scroll(d.x, d.y, up = wheel < 0)
                    wheel -= if (wheel < 0) -1f else 1f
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
