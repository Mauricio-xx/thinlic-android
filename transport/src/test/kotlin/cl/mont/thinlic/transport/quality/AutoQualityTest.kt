package cl.mont.thinlic.transport.quality

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AutoQualityTest {
    private var now = 0L
    private fun auto(initial: QualityPreset = QualityPreset.Good) = AutoQuality({ now }, initial)

    /** One update of [bytes] at [kbps]. */
    private fun AutoQuality.feed(kbps: Int, bytes: Int = 200_000) = record(bytes, (bytes * 8L / kbps))

    @Test fun thresholds() {
        assertEquals(QualityPreset.Lan, AutoQuality.presetFor(50_000.0))
        assertEquals(QualityPreset.Good, AutoQuality.presetFor(8_000.0))
        assertEquals(QualityPreset.Mobile, AutoQuality.presetFor(2_000.0))
        assertEquals(QualityPreset.Poor, AutoQuality.presetFor(300.0))
    }

    @Test fun smallUpdatesSayNothingAboutBandwidth() {
        val a = auto()
        assertNull(a.record(2_000, 500))
        assertNull(a.throughputKbps)
    }

    @Test fun dropsQualityQuicklyOnASlowLink() {
        val a = auto()
        now = 5_000
        assertNull(a.feed(500))
        assertEquals(QualityPreset.Mobile, a.feed(500))
    }

    @Test fun dropsOneStepAtATime() {
        val a = auto(QualityPreset.Lan)
        now = 5_000
        a.feed(300); val first = a.feed(300)
        assertEquals(QualityPreset.Good, first)
    }

    @Test fun waitsLongerBeforeRaisingQuality() {
        val a = auto(QualityPreset.Poor)
        now = 1_000
        repeat(10) { assertNull(a.feed(50_000)) } // too soon after the last change
        now = 11_000
        assertEquals(QualityPreset.Mobile, a.feed(50_000))
    }

    @Test fun aSingleSpikeDoesNotFlap() {
        val a = auto()
        now = 5_000
        a.feed(6_000); a.feed(6_000)
        assertNull(a.feed(500)) // one bad sample pulls the average but not over the line twice
        assertEquals(QualityPreset.Good, a.current)
    }

    @Test fun frameInterval() {
        assertEquals(100L, QualitySettings(maxFps = 10).minFrameIntervalMs)
        assertEquals(0L, QualitySettings(maxFps = null).minFrameIntervalMs)
    }
}
