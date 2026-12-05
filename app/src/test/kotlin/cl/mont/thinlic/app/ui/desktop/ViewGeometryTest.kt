package cl.mont.thinlic.app.ui.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import cl.mont.thinlic.app.session.Viewport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ViewGeometryTest {
    private fun geometry(viewport: Viewport) = ViewGeometry(IntSize(1000, 1000), 1000, 1000, viewport)

    @Test
    fun `pinching pans and zooms at once`() {
        val g = geometry(Viewport(scale = 2f, centerX = 500f, centerY = 500f))
        val focus = Offset(400f, 300f)
        val anchor = g.toDesktop(focus)

        val after = geometry(g.zoomed(1.5f, focus, pan = Offset(60f, -40f)))

        assertEquals(3f, after.scale, 1e-4f)
        val landed = after.toDesktop(Offset(460f, 260f))
        assertEquals(anchor.x, landed.x, 1e-3f)
        assertEquals(anchor.y, landed.y, 1e-3f)
    }
}
