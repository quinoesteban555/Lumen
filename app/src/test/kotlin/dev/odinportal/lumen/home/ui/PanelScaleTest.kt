package dev.odinportal.lumen.home.ui

import dev.odinportal.lumen.core.settings.UiSize
import dev.odinportal.lumen.home.screenshots.Panel
import dev.odinportal.lumen.home.theme.LumenScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The UI size follows the panel's physical size: the device (and any 6" 1080p panel) keeps exactly the sizes it had,
 * smaller handhelds grow it so letters keep about the same physical size, never past the largest canvas designed for.
 */
class PanelScaleTest {
    private fun scaleOn(panel: Panel, size: UiSize = UiSize.DEFAULT) = LumenScale.uiScaleFor(size.scale, panel.heightInches)

    /** Millimetres one su measures on [panel] at the scale chosen for it. */
    private fun suMm(panel: Panel, size: UiSize = UiSize.DEFAULT) = scaleOn(panel, size) * panel.heightPx / 1080f / panel.ppi * 25.4f

    @Test
    fun theDeviceAndSixInchPanelsKeepEveryUiSize() {
        for (panel in listOf(Panel.ODIN_3_PORTAL, Panel.SIX_INCH_1080)) {
            for (size in UiSize.entries) assertEquals("${panel.label} $size", size.scale, scaleOn(panel, size), 0f)
        }
    }

    @Test
    fun smallerPanelsGrowTheDefaultUpToTheLargestCanvas() {
        val rp5 = scaleOn(Panel.RP5)
        val nearSquare = scaleOn(Panel.NEAR_SQUARE)
        val hd720 = scaleOn(Panel.HD_720)
        assertTrue("RP5 $rp5", rp5 > 1.3f && rp5 < 1.4f)
        assertTrue("3.92in $nearSquare > RP5", nearSquare > rp5)
        assertTrue("5in 720p $hd720 > 3.92in", hd720 > nearSquare)
        assertEquals(LumenScale.MAX_UI_SCALE, scaleOn(Panel.RP4_PRO), 0f)
        assertEquals(LumenScale.MAX_UI_SCALE, scaleOn(Panel.FOUR_THREE), 0f)
        assertEquals(LumenScale.MAX_UI_SCALE, scaleOn(Panel.VGA_4IN), 0f)
    }

    @Test
    fun lettersStayWithinAFifthOfTheSixInchSize() {
        val reference = suMm(Panel.SIX_INCH_1080)
        for (panel in listOf(Panel.RP5, Panel.RP4_PRO, Panel.HD_720, Panel.NEAR_SQUARE, Panel.FOUR_THREE, Panel.VGA_4IN)) {
            val mm = suMm(panel)
            assertTrue("${panel.label}: ${mm / reference} of the 6-inch size", mm >= reference * 0.85f)
        }
    }

    @Test
    fun largeIsNeverSmallerThanDefaultAndCompactGrowsToo() {
        for (panel in listOf(Panel.RP5, Panel.NEAR_SQUARE, Panel.RP4_PRO)) {
            assertTrue(scaleOn(panel, UiSize.LARGE) >= scaleOn(panel, UiSize.DEFAULT))
            assertTrue(scaleOn(panel, UiSize.DEFAULT) > scaleOn(panel, UiSize.COMPACT))
            assertTrue(scaleOn(panel, UiSize.COMPACT) > UiSize.COMPACT.scale)
            assertTrue(scaleOn(panel, UiSize.LARGE) <= LumenScale.MAX_UI_SCALE)
        }
    }

    @Test
    fun anUnknownPanelSizeChangesNothing() {
        assertEquals(1.25f, LumenScale.uiScaleFor(1.25f, null), 0f)
        assertEquals(1.25f, LumenScale.uiScaleFor(1.25f, 0f), 0f)
    }

    @Test
    fun thePhysicalHeightComesFromTheRealPixelDensity() {
        // the device: 1080 px tall (468.3 dp at 369 dpi), 319 x 321 real dpi: 3.37"
        assertEquals(3.375f, LumenScale.physicalHeightInches(468, 369, 318.98f, 320.84f)!!, 0.01f)
        // a display that reports no density, or one far off its logical density, tells nothing
        assertNull(LumenScale.physicalHeightInches(468, 369, 0f, 0f))
        assertNull(LumenScale.physicalHeightInches(468, 369, 1000f, 1000f))
        assertNull(LumenScale.physicalHeightInches(0, 369, 320f, 320f))
    }
}
