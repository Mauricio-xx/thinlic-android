package cl.mont.thinlic.app.ui.desktop

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TouchGesturesTest {
    private var scrollMode = false
    private val g = TouchGestures(touchSlop = 8f, doubleTapSlop = 100f, longPressMs = 400, doubleTapMs = 300, edgeWidth = 30f) { scrollMode }
    private val out = mutableListOf<Gesture>()

    private fun at(t: Long, vararg p: Pair<Float, Float>) {
        out += g.onPointers(p.map { Point(it.first, it.second) }, t).filter { it !is Gesture.Touch }
    }

    private fun up(t: Long) = at(t)
    private fun tick(t: Long) {
        out += g.onTimeout(t)
    }

    @Test
    fun `tap clicks only after the double-tap timeout`() {
        at(0, 10f to 10f)
        up(50)
        assertTrue(out.isEmpty())
        assertEquals(350L, g.deadline)
        tick(350)
        assertEquals(listOf(Gesture.Click(Point(10f, 10f))), out)
        assertNull(g.deadline)
    }

    @Test
    fun `double tap is one double click`() {
        at(0, 10f to 10f); up(50)
        at(150, 14f to 12f); up(200)
        assertEquals(listOf(Gesture.Click(Point(10f, 10f), count = 2)), out)
    }

    @Test
    fun `double tap then drag holds the left button without a click first`() {
        at(0, 10f to 10f); up(50)
        at(150, 10f to 10f)
        at(160, 30f to 10f)
        at(170, 60f to 10f)
        up(180)
        assertEquals(
            listOf(
                Gesture.DragStart(Point(10f, 10f)),
                Gesture.DragMove(Point(30f, 10f)),
                Gesture.DragMove(Point(60f, 10f)),
                Gesture.DragEnd(Point(60f, 10f)),
            ),
            out,
        )
    }

    @Test
    fun `second tap far away is two single clicks`() {
        at(0, 10f to 10f); up(50)
        at(150, 500f to 500f)
        assertEquals(listOf(Gesture.Click(Point(10f, 10f))), out)
        up(200); tick(500)
        assertEquals(Gesture.Click(Point(500f, 500f)), out.last())
    }

    @Test
    fun `tap after the timeout passed without a tick still clicks once`() {
        at(0, 10f to 10f); up(50)
        at(1000, 12f to 10f)
        assertEquals(listOf(Gesture.Click(Point(10f, 10f))), out)
    }

    @Test
    fun `long press is a right click with haptics, and later movement is ignored`() {
        at(0, 10f to 10f)
        assertEquals(400L, g.deadline)
        tick(399)
        assertTrue(out.isEmpty())
        tick(400)
        assertEquals(listOf(Gesture.LongPress, Gesture.RightClick(Point(10f, 10f))), out)
        at(500, 80f to 80f); up(600)
        assertEquals(2, out.size)
    }

    @Test
    fun `drag pans by the full travel, slop included`() {
        at(0, 110f to 10f)
        at(10, 130f to 10f)
        at(20, 130f to 50f)
        up(300) // held still first, so no glide
        assertEquals(listOf(Gesture.Pan(20f, 0f), Gesture.Pan(0f, 40f)), out)
        assertNull(g.deadline)
    }

    @Test
    fun `small jitter is still a tap`() {
        at(0, 10f to 10f)
        at(10, 14f to 13f)
        up(20); tick(400)
        assertEquals(listOf(Gesture.Click(Point(10f, 10f))), out)
    }

    @Test
    fun `scroll mode turns a drag into wheel notches`() {
        scrollMode = true
        at(0, 10f to 200f)
        at(10, 10f to 100f) // finger up 100 px: two notches down
        up(20)
        assertEquals(listOf(Gesture.Scroll(Point(10f, 200f), up = false), Gesture.Scroll(Point(10f, 200f), up = false)), out)
    }

    @Test
    fun `two-finger tap opens the keyboard`() {
        at(0, 10f to 10f, 100f to 10f)
        at(30, 100f to 10f)
        up(60)
        assertEquals(listOf(Gesture.Keyboard), out)
    }

    @Test
    fun `slow two-finger hold is not a keyboard tap`() {
        at(0, 10f to 10f, 100f to 10f)
        up(900)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `two fingers moving together scroll`() {
        at(0, 10f to 200f, 100f to 200f)
        at(10, 10f to 250f, 100f to 250f)
        up(20)
        assertEquals(listOf(Gesture.Scroll(Point(55f, 250f), up = true)), out)
    }

    @Test
    fun `pinch zooms around the centroid`() {
        at(0, 0f to 0f, 100f to 0f)
        at(10, 0f to 0f, 200f to 0f)
        up(20)
        assertEquals(listOf(Gesture.Zoom(2f, Point(50f, 0f), 50f, 0f)), out)
    }

    @Test
    fun `a pan that gains a finger becomes a pinch, never a keyboard tap`() {
        at(0, 110f to 10f)
        at(10, 140f to 10f)
        at(20, 140f to 10f, 240f to 10f)
        up(30)
        assertEquals(listOf(Gesture.Pan(30f, 0f)), out)
    }

    @Test
    fun `swipe right from the left edge opens the toolbar instead of panning`() {
        at(0, 5f to 300f)
        at(10, 40f to 305f)
        at(20, 90f to 305f)
        up(30)
        assertEquals(listOf(Gesture.EdgeSwipe), out)
    }

    @Test
    fun `vertical drag from the edge still pans, and a tap there still clicks`() {
        at(0, 5f to 300f)
        at(10, 8f to 340f)
        up(20)
        assertEquals(listOf(Gesture.Pan(3f, 40f)), out)
        out.clear()
        at(500, 5f to 300f); up(520); tick(900)
        assertEquals(listOf(Gesture.Click(Point(5f, 300f))), out)
    }

    @Test
    fun `a fast pan glides on release, a slow or stopped one does not`() {
        at(0, 200f to 200f)
        at(10, 220f to 200f)
        at(20, 240f to 200f)
        up(25)
        assertEquals(Gesture.Fling(2f, 0f), out.last())

        out.clear()
        at(1000, 200f to 200f)
        at(1010, 220f to 200f)
        at(1020, 240f to 200f)
        up(1300)
        assertTrue(out.none { it is Gesture.Fling })
    }

    @Test
    fun `every new touch tells the caller where it landed`() {
        assertEquals(listOf(Gesture.Touch(Point(200f, 200f))), g.onPointers(listOf(Point(200f, 200f)), 0))
    }

    @Test
    fun `a pinch that drifts sideways still zooms`() {
        at(0, 100f to 500f, 300f to 500f)
        at(10, 90f to 530f, 330f to 530f) // spread 40, centroid moved 30
        up(20)
        assertTrue(out.first() is Gesture.Zoom)
    }
}
