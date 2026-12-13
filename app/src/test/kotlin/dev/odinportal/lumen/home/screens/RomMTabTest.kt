package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.romm.RomMApi
import dev.odinportal.lumen.home.ui.GameView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RomM's games not on the device have their own tab (NeoStation's): its Platforms, then each console's games. */
class RomMTabTest {
    private fun rom(id: String, system: String, remote: Boolean) = GameEntry(
        id = id, title = id, packageName = "", component = null, source = GameSource.EMULATION,
        lastPlayedAtMillis = null, totalPlayMillis = 0,
        launchExtras = mapOf(Emulation.EXTRA_SYSTEM to system) + if (remote) mapOf(RomMApi.EXTRA_ROM_ID to "1") else emptyMap(),
        installState = if (remote) InstallState.NOT_INSTALLED else InstallState.INSTALLED,
    )

    private val bully = rom("bully", "ps2", remote = false)
    private val remotePs2 = listOf(rom("romm:a:1", "ps2", true), rom("romm:a:2", "ps2", true))
    private val remoteSnes = rom("romm:a:3", "snes", true)
    private val library = listOf(bully) + remotePs2 + remoteSnes

    @Test
    fun theServersGamesLeaveEmulatorsAndAllForTheirOwnTab() {
        assertEquals(listOf(bully), library.filter(SourceTab.EMULATION::matches))
        assertEquals(listOf(bully), library.filter(SourceTab.ALL::matches))
        assertEquals(remotePs2 + remoteSnes, library.filter(SourceTab.ROMM::matches))
        assertTrue(SourceTab.ROMM in visibleSourceTabs(library, emptySet()))
        assertFalse(SourceTab.ROMM in visibleSourceTabs(listOf(bully), emptySet()))
        // the Emulators tab's consoles are its own ROMs' only (just PS2 here: none, as with one console)
        assertTrue(systemFilters(library).isEmpty())
    }

    @Test
    fun theTabOpensOnItsPlatformsThenEachConsole() {
        val filters = rommFilters(library)
        // in Lumen's console order
        assertEquals(listOf("Platforms", "SNES", "PlayStation 2"), filters.map { it.label })
        assertEquals(RomMPlatforms, filters.first())
        val shelves = rommShelves(library.filter(SourceTab.ROMM::matches).map { GameView(it, null) })
        assertEquals(listOf("snes" to 1, "ps2" to 2), shelves.map { it.systemId to it.count })
        assertFalse(RomMPlatforms.matches(GameView(remoteSnes, null)))
        // Platforms counts its consoles, not games (it holds none)
        val inTab = library.filter(SourceTab.ROMM::matches).map { GameView(it, null) }
        assertEquals(listOf(2, 1, 2), libraryCounts(filters, inTab))
    }
}
