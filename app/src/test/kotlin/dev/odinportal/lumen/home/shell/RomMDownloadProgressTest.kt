package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.romm.RomMApi
import dev.odinportal.lumen.core.romm.RomMState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A RomM download showed no progress anywhere: its game's page and the "Still downloading" notice now say how far. */
class RomMDownloadProgressTest {
    private fun game(rom: Int) = GameEntry(
        id = "romm:$rom", title = "Game $rom", packageName = "", component = null, source = GameSource.EMULATION,
        lastPlayedAtMillis = null, totalPlayMillis = 0, launchExtras = mapOf(RomMApi.EXTRA_ROM_ID to rom.toString()),
    )

    @Test
    fun theDownloadingGameShowsHowFarAndOthersDont() {
        val state = RomMState(downloading = "Game 7", downloadingRom = 7, progress = 0.426f)
        assertEquals("Downloading · 42%", rommProgressLabel(rommDownloadOf(state, game(7))!!))
        assertNull(rommDownloadOf(state, game(8)))
        assertNull("nothing downloading", rommDownloadOf(RomMState(), game(7)))
        assertEquals("Unpacking · 80%", rommProgressLabel(state.copy(unpacking = true, progress = 0.8f)))
    }
}
