package cl.mont.thinlic.touch

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

/** Plays one multi-finger gesture through UiAutomation, then finishes. */
class Touch : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle) {
        args = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val hover = args.getString("hover")
            val wheel = args.getString("wheel")
            if (wheel != null) wheel(wheel.split(',').map(String::toFloat))
            else if (hover != null) hover(hover.split(',').map(String::toFloat))
            else play(parse(args.getString("g")!!), args.getString("ms")?.toLong() ?: 400L)
            result.putString("result", "ok")
        } catch (e: Exception) {
            result.putString("result", "error: $e")
        }
        finish(0, result)
    }

    /** Moves a mouse pointer there without pressing: where would a click land? */
    private fun hover(p: List<Float>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1] })
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        uiAutomation.injectInputEvent(e, true)
        e.recycle()
    }

    /** A mouse wheel turn at x,y: h,v notches, Android's signs (v > 0 is up, h > 0 right). */
    private fun wheel(p: List<Float>) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = p[0]; y = p[1]
                setAxisValue(MotionEvent.AXIS_HSCROLL, p[2])
                setAxisValue(MotionEvent.AXIS_VSCROLL, p[3])
            },
        )
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        uiAutomation.injectInputEvent(e, true)
        e.recycle()
    }

    private class Finger(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    private fun parse(spec: String) = spec.split(';').map { f ->
        val (a, b) = f.split('>').map { p -> p.split(',').map(String::toFloat) }
        Finger(a[0], a[1], (b.getOrNull(0) ?: a[0]), (b.getOrNull(1) ?: a[1]))
    }

    private fun play(fingers: List<Finger>, ms: Long) {
        val ui = uiAutomation
        val down = SystemClock.uptimeMillis()
        val props = Array(fingers.size) { i ->
            MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        fun coords(t: Float) = Array(fingers.size) { i ->
            val f = fingers[i]
            MotionEvent.PointerCoords().apply {
                x = f.x1 + (f.x2 - f.x1) * t
                y = f.y1 + (f.y2 - f.y1) * t
                pressure = 1f
                size = 0.05f
            }
        }
        fun send(action: Int, count: Int, t: Float, time: Long) {
            val e = MotionEvent.obtain(
                down, time, action, count, props, coords(t), 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            ui.injectInputEvent(e, true)
            e.recycle()
        }

        send(MotionEvent.ACTION_DOWN, 1, 0f, down)
        for (i in 1 until fingers.size) {
            send(MotionEvent.ACTION_POINTER_DOWN or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), i + 1, 0f, down)
        }
        val steps = (ms / 16).coerceAtLeast(1)
        for (s in 1..steps) {
            val t = s.toFloat() / steps
            val time = down + ms * s / steps
            SystemClock.sleep(16)
            send(MotionEvent.ACTION_MOVE, fingers.size, t, time)
        }
        val end = SystemClock.uptimeMillis()
        for (i in fingers.size - 1 downTo 1) {
            send(MotionEvent.ACTION_POINTER_UP or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), i + 1, 1f, end)
        }
        send(MotionEvent.ACTION_UP, 1, 1f, end)
    }
}
