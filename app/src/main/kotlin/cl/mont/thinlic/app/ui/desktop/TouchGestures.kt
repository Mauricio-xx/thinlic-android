package cl.mont.thinlic.app.ui.desktop

import kotlin.math.abs
import kotlin.math.hypot

/** A touch position in view pixels. */
data class Point(val x: Float, val y: Float) {
    fun distanceTo(o: Point) = hypot(x - o.x, y - o.y)
}

/** What a touch gesture asks of the desktop, in view pixels. */
sealed interface Gesture {
    data class Click(val at: Point, val count: Int = 1) : Gesture
    data class RightClick(val at: Point) : Gesture
    data class DragStart(val at: Point) : Gesture
    data class DragMove(val at: Point) : Gesture
    data class DragEnd(val at: Point) : Gesture
    data class Pan(val dx: Float, val dy: Float) : Gesture

    /** A pan let go while moving, in pixels per millisecond: keep gliding. */
    data class Fling(val vx: Float, val vy: Float) : Gesture

    /** A first finger came down: stop any glide, and show the pointer there. */
    data class Touch(val at: Point) : Gesture
    data class Zoom(val factor: Float, val focus: Point, val dx: Float, val dy: Float) : Gesture

    /** One wheel notch. */
    data class Scroll(val at: Point, val up: Boolean) : Gesture
    data object Keyboard : Gesture

    /** A swipe in from the left edge: opens the toolbar. */
    data object EdgeSwipe : Gesture

    /** Cue for haptic feedback. */
    data object LongPress : Gesture
}

/**
 * Turns raw touches into desktop gestures, in the style of AVNC's
 * touchscreen mode:
 *
 * | Gesture | Means |
 * |---|---|
 * | tap | left click |
 * | double tap | double click |
 * | long press | right click |
 * | double tap, then drag | left-button drag (select, move windows) |
 * | one finger drag | pan the view, gliding on release ([oneFingerScroll]: wheel) |
 * | two-finger drag | wheel |
 * | pinch | zoom |
 * | two-finger tap | soft keyboard |
 * | swipe in from the left edge | toolbar |
 *
 * A tap is held back for the double-tap timeout: sending it at once would
 * make a double-tap-drag a click followed by a press, which the desktop reads
 * as a double-click-drag (word selection, window maximise).
 *
 * Pure: the caller feeds pressed pointers with their event time and calls
 * [onTimeout] once [deadline] passes. All times share one clock.
 */
class TouchGestures(
    private val touchSlop: Float,
    private val doubleTapSlop: Float,
    private val longPressMs: Long,
    private val doubleTapMs: Long,
    /** Touches starting this close to the left edge can open the toolbar. */
    private val edgeWidth: Float = 0f,
    private val oneFingerScroll: () -> Boolean = { false },
) {
    private sealed interface State
    private data object Idle : State
    private class Down(val start: Point, val time: Long) : State
    private class TapPending(val at: Point, val upTime: Long) : State
    private class SecondDown(val tap: Point, val start: Point) : State
    private class Pan(var last: Point, var lastTime: Long) : State {
        /** Recent positions with their times, for the release velocity. */
        val trail = ArrayDeque<Pair<Long, Point>>()
    }
    private class OneScroll(var last: Point, val at: Point, var rest: Float = 0f) : State
    private class Drag(var last: Point) : State
    private class TwoDown(val time: Long, val tap: Boolean, val span: Float, val centroid: Point) : State
    private class Zoom(var span: Float, var centroid: Point) : State
    private class TwoScroll(var centroid: Point, var rest: Float = 0f) : State

    /** Acted already; waits for every finger to lift. */
    private data object Spent : State

    private var state: State = Idle

    /** When [onTimeout] has something to do, or null. */
    val deadline: Long?
        get() = when (val s = state) {
            is Down -> s.time + longPressMs
            is TapPending -> s.upTime + doubleTapMs
            else -> null
        }

    fun onTimeout(time: Long): List<Gesture> {
        val s = state
        return when {
            s is Down && time >= s.time + longPressMs -> {
                state = Spent
                listOf(Gesture.LongPress, Gesture.RightClick(s.start))
            }
            s is TapPending && time >= s.upTime + doubleTapMs -> {
                state = Idle
                listOf(Gesture.Click(s.at))
            }
            else -> emptyList()
        }
    }

    /** The fingers now down, in a stable order, at [time]. Empty when all lifted. */
    fun onPointers(pointers: List<Point>, time: Long): List<Gesture> {
        val out = onTimeout(time).toMutableList()
        step(pointers, time, out)
        return out
    }

    private fun step(p: List<Point>, time: Long, out: MutableList<Gesture>) {
        when (val s = state) {
            Idle -> if (p.isNotEmpty()) {
                out += Gesture.Touch(p[0])
                state = if (p.size == 1) Down(p[0], time) else twoDown(p, time, tap = true)
            }
            is Down -> when {
                p.isEmpty() -> state = TapPending(s.start, time)
                p.size >= 2 -> state = twoDown(p, time, tap = true)
                p[0].distanceTo(s.start) > touchSlop && s.start.x < edgeWidth &&
                    p[0].x - s.start.x > abs(p[0].y - s.start.y) -> {
                    out += Gesture.EdgeSwipe
                    state = Spent
                }
                p[0].distanceTo(s.start) > touchSlop -> {
                    state = if (oneFingerScroll()) OneScroll(s.start, s.start) else Pan(s.start, s.time)
                    step(p, time, out)
                }
            }
            is TapPending -> when {
                p.isEmpty() -> Unit
                p.size == 1 && p[0].distanceTo(s.at) <= doubleTapSlop -> state = SecondDown(s.at, p[0])
                else -> {
                    out += Gesture.Click(s.at)
                    state = Idle
                    step(p, time, out)
                }
            }
            is SecondDown -> when {
                p.isEmpty() -> {
                    out += Gesture.Click(s.tap, count = 2)
                    state = Idle
                }
                p.size >= 2 -> {
                    out += Gesture.Click(s.tap)
                    state = twoDown(p, time, tap = false)
                }
                p[0].distanceTo(s.start) > touchSlop -> {
                    out += Gesture.DragStart(s.start)
                    state = Drag(s.start)
                    step(p, time, out)
                }
            }
            is Pan -> when {
                p.isEmpty() -> {
                    fling(s, time)?.let { out += it }
                    state = Idle
                }
                p.size >= 2 -> state = twoDown(p, time, tap = false)
                else -> {
                    out += Gesture.Pan(p[0].x - s.last.x, p[0].y - s.last.y)
                    s.last = p[0]
                    s.lastTime = time
                    s.trail.addLast(time to p[0])
                    while (s.trail.size > 2 && time - s.trail.first().first > FLING_WINDOW_MS) s.trail.removeFirst()
                }
            }
            is OneScroll -> when {
                p.isEmpty() -> state = Idle
                else -> {
                    s.rest = notches(s.rest + p[0].y - s.last.y, s.at, out)
                    s.last = p[0]
                }
            }
            is Drag -> when {
                p.isEmpty() -> {
                    out += Gesture.DragEnd(s.last)
                    state = Idle
                }
                p[0] != s.last -> {
                    out += Gesture.DragMove(p[0])
                    s.last = p[0]
                }
            }
            is TwoDown -> when {
                p.isEmpty() -> {
                    if (s.tap && time - s.time < longPressMs) out += Gesture.Keyboard
                    state = Idle
                }
                // One finger lifted first: still a tap if the other follows.
                p.size < 2 -> Unit
                // Decide once, after enough travel: fingers spreading is a zoom
                // (which also pans), fingers moving together a scroll. A pinch
                // that drifts is still a pinch.
                maxOf(abs(span(p) - s.span), centroid(p).distanceTo(s.centroid)) > touchSlop * 2 -> {
                    val spread = abs(span(p) - s.span)
                    state = if (spread >= centroid(p).distanceTo(s.centroid) / 2) Zoom(s.span, s.centroid)
                    else TwoScroll(s.centroid)
                    step(p, time, out)
                }
            }
            is Zoom -> when {
                p.isEmpty() -> state = Idle
                p.size < 2 -> state = Spent
                else -> {
                    val span = span(p)
                    val c = centroid(p)
                    if (s.span > 0f) out += Gesture.Zoom(span / s.span, s.centroid, c.x - s.centroid.x, c.y - s.centroid.y)
                    s.span = span
                    s.centroid = c
                }
            }
            is TwoScroll -> when {
                p.isEmpty() -> state = Idle
                p.size < 2 -> state = Spent
                else -> {
                    val c = centroid(p)
                    s.rest = notches(s.rest + c.y - s.centroid.y, c, out)
                    s.centroid = c
                }
            }
            Spent -> if (p.isEmpty()) state = Idle
        }
    }

    /** The release velocity of a pan, if the finger was still moving fast when lifted. */
    private fun fling(s: Pan, upTime: Long): Gesture.Fling? {
        val (t0, p0) = s.trail.firstOrNull() ?: return null
        // Held still before lifting: no glide.
        if (upTime - s.lastTime > FLING_WINDOW_MS) return null
        val dt = (s.lastTime - t0).toFloat()
        if (dt <= 0f) return null
        val vx = (s.last.x - p0.x) / dt
        val vy = (s.last.y - p0.y) / dt
        return if (hypot(vx, vy) >= MIN_FLING_PX_PER_MS) Gesture.Fling(vx, vy) else null
    }

    private fun twoDown(p: List<Point>, time: Long, tap: Boolean) = TwoDown(time, tap, span(p), centroid(p))

    private fun span(p: List<Point>) = p[0].distanceTo(p[1])
    private fun centroid(p: List<Point>) = Point((p[0].x + p[1].x) / 2, (p[0].y + p[1].y) / 2)

    /**
     * Turns finger travel into wheel notches; returns the travel left over.
     * Natural scrolling: content follows the finger, so dragging up scrolls down.
     */
    private fun notches(travel: Float, at: Point, out: MutableList<Gesture>): Float {
        var rest = travel
        while (abs(rest) >= NOTCH_PX) {
            val fingerDown = rest > 0
            out += Gesture.Scroll(at, up = fingerDown)
            rest -= if (fingerDown) NOTCH_PX else -NOTCH_PX
        }
        return rest
    }

    companion object {
        /** Pixels of finger travel per wheel notch, about a mouse wheel's detent. */
        const val NOTCH_PX = 48f
        private const val FLING_WINDOW_MS = 100L
        private const val MIN_FLING_PX_PER_MS = 0.5f
    }
}
