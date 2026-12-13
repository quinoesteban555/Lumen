package dev.odinportal.lumen.home.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** A tab strip wider than its room keeps the chosen tab in view (user, 2026-12-08: Xbox 360 and Atari 2600 off screen). */
class TabScrollTest {
    @Test
    fun theChosenTabScrollsIntoViewAndAStripThatFitsStaysPut() {
        // every tab fits: no scroll
        assertEquals(0, tabScrollFor(x = 900f, w = 200f, viewport = 1500f, max = 0))
        // a tab past the edge comes to the middle
        assertEquals(1250, tabScrollFor(x = 1900f, w = 200f, viewport = 1500f, max = 1400))
        // the last one stops at the strip's end, the first at its start
        assertEquals(1400, tabScrollFor(x = 2700f, w = 200f, viewport = 1500f, max = 1400))
        assertEquals(0, tabScrollFor(x = 0f, w = 200f, viewport = 1500f, max = 1400))
    }
}
