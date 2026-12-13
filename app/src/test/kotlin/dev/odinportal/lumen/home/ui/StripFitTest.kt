package dev.odinportal.lumen.home.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Strips sit between equal margins with whole items only (user, 2026-12-05). */
class StripFitTest {
    @Test
    fun wholeItemsExactlyFillTheSpaceBetweenTheMargins() {
        // Spotlight on the device: 1536 su wide, 80 su margins, 448 su shots 22 apart -> three shots of 444
        val width = StripFit.itemWidth(1536f - 160f, 448f, 22f)
        assertEquals(3, StripFit.count(1536f - 160f, 448f, 22f))
        assertEquals(1376f, 3 * width + 2 * 22f, 0.01f)
        // never fewer than one, even when the space is narrower than one item
        assertEquals(1, StripFit.count(100f, 448f, 22f))
        assertEquals(100f, StripFit.itemWidth(100f, 448f, 22f), 0.01f)
    }

    @Test
    fun aFocusedItemScrollsOnlyToTheMargin() {
        val spec = MarginBringIntoViewSpec(edgePx = 80f)
        assertEquals(0f, spec.calculateScrollDistance(offset = 100f, size = 400f, containerSize = 1920f), 0.01f)
        // past the right margin: scrolled just far enough that its right edge sits on the margin
        assertEquals(100f, spec.calculateScrollDistance(offset = 1540f, size = 400f, containerSize = 1920f), 0.01f)
        // under the left margin: back until its left edge sits on it
        assertEquals(-30f, spec.calculateScrollDistance(offset = 50f, size = 400f, containerSize = 1920f), 0.01f)
    }
}
