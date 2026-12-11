package dev.odinportal.lumen.core.pchost

import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.GameSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A host app that got a new id keeps the game Lumen already has for it (user, 2026-12-07). */
class HostIdContinuityTest {
    private fun incoming(id: String, title: String) =
        DiscoveredGame(id = id, title = title, packageName = "com.limelight", componentClass = null, source = GameSource.MOONLIGHT)

    @Test
    fun anAppWithANewIdTakesTheIdOfTheGameWithItsName() {
        val known = listOf(KnownHostGame("old-detroit", "Detroit: Become Human", 100), KnownHostGame("apex", "Apex Legends", 50))
        val now = listOf(incoming("new-detroit", "Detroit: Become Human"), incoming("apex", "Apex Legends"))

        assertEquals(mapOf("new-detroit" to "old-detroit"), HostIdContinuity.remap(now, known))
    }

    @Test
    fun aRenameInCapitalsStillMatches() {
        val known = listOf(KnownHostGame("old", "MECCHA CHAMELEON", 100))

        assertEquals(mapOf("new" to "old"), HostIdContinuity.remap(listOf(incoming("new", "Meccha Chameleon")), known))
    }

    /** What the device already had: the new id came in as its own game; the older one, with the history, wins. */
    @Test
    fun aSplitThatAlreadyHappenedGoesBackToTheOlderGame() {
        val known = listOf(KnownHostGame("old", "Detroit: Become Human", 100), KnownHostGame("new", "Detroit: Become Human", 900))

        assertEquals(mapOf("new" to "old"), HostIdContinuity.remap(listOf(incoming("new", "Detroit: Become Human")), known))
    }

    @Test
    fun noMatchWhenTheOldGameIsStillThereOrTheNameIsShared() {
        val known = listOf(KnownHostGame("a", "Doom", 100), KnownHostGame("b", "Quake", 100))
        // "a" is still on the host: the new Doom is a second app of that name
        assertTrue(HostIdContinuity.remap(listOf(incoming("a", "Doom"), incoming("c", "Doom")), known).isEmpty())
        // a newer game never gives its id to an older one
        assertTrue(HostIdContinuity.remap(listOf(incoming("old", "Quake")), listOf(KnownHostGame("old", "Quake", 10), KnownHostGame("b", "Quake", 500))).isEmpty())
    }
}
