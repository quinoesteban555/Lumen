package dev.odinportal.lumen.home.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An empty tab's hero shows the source's logo only with a fix to press (user, 2026-12-07: "Nothing played yet" alone). */
class EmptyHeroBadgeTest {
    @Test
    fun aHeroWithNothingToDoHasNoLogo() {
        assertFalse(hasFix(EmptyAction("Nothing played yet", "", null, null)))
    }

    @Test
    fun aHeroWithAFixKeepsTheLogo() {
        assertTrue(hasFix(EmptyAction("No emulator games yet", "", "Set up", {})))
    }
}
