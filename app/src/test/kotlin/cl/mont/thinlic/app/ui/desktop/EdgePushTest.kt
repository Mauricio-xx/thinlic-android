package cl.mont.thinlic.app.ui.desktop

import androidx.compose.ui.geometry.Offset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EdgePushTest {
    private fun push(x: Float, y: Float) = edgePush(Offset(x, y), width = 1000f, bottom = 800f, edge = 40f)

    @Test
    fun `clear of the edges does not push`() = assertNull(push(500f, 400f))

    @Test
    fun `the left edge pans towards the desktop's left, hardest at the edge`() {
        assertEquals(Offset(1f, 0f), push(0f, 400f))
        assertEquals(Offset(0.5f, 0f), push(20f, 400f))
    }

    @Test
    fun `the bottom right corner pans both ways`() = assertEquals(Offset(-1f, -1f), push(1000f, 800f))

    @Test
    fun `below the visible bottom still pans down, no harder than at the edge`() =
        assertEquals(Offset(0f, -1f), push(500f, 900f))
}
