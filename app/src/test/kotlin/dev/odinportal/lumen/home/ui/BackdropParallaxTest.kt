package dev.odinportal.lumen.home.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** User, 2026-12-07: tilt parallax on the background art, minimal, toggleable (Settings > Theme and Display > Parallax). */
class BackdropParallaxTest {
    @Test
    fun theArtMovesAgainstTheTilt() {
        assertEquals(0f, parallaxShift(tilt = 0f), 0.0001f)
        assertTrue("tilted right, the art slides left", parallaxShift(tilt = 1f) < 0f)
        assertTrue(parallaxShift(tilt = -1f) > 0f)
        assertEquals("never past full tilt", parallaxShift(1f), parallaxShift(3f), 0.0001f)
        assertTrue("minimal: at most 2% of the screen", kotlin.math.abs(parallaxShift(1f)) <= 0.02f)
    }

    @Test
    fun theArtNeverSlidesPastItsOwnEdge() {
        // the zoom leaves (zoom - 1) / 2 of the screen on each side; the slide must stay inside it
        for (strength in listOf(0.5f, 1f, 2f)) {
            assertTrue(kotlin.math.abs(parallaxShift(1f, strength)) <= (parallaxZoom(strength) - 1f) / 2f + 1e-6f)
        }
    }

    @Test
    fun aNewGripSettlesBackToCentre() {
        val filter = TiltFilter()
        filter.next(0f, 0f)
        var last = 0f to 0f
        // held tilted for a while: it comes back toward the middle
        repeat(2_000) { last = filter.next(pitch = 0.1f, roll = 0.1f) }
        assertTrue(kotlin.math.abs(last.first) < 0.05f && kotlin.math.abs(last.second) < 0.05f)
    }

    @Test
    fun itCanBeTurnedOffInThemeAndDisplay() {
        assertEquals(
            dev.odinportal.lumen.home.screens.SettingsGroup.LOOK,
            dev.odinportal.lumen.home.screens.settingsGroupOf(dev.odinportal.lumen.home.screens.SettingsKeys.PARALLAX),
        )
        assertEquals("Display", dev.odinportal.lumen.home.screens.settingsSectionOf(dev.odinportal.lumen.home.screens.SettingsKeys.PARALLAX))
        assertTrue(dev.odinportal.lumen.core.settings.UiSettings().parallax)
    }
}
