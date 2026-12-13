package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.shell.GameCollection
import org.junit.Assert.assertEquals
import org.junit.Test

/** #24: games sorted into platform tabs by themselves (Settings > Games > Platforms > Sort automatically). */
class AutoPlatformsTest {
    private fun rom(index: Int, system: String) =
        fakeGame(index, GameSource.EMULATION).copy(launchExtras = mapOf(Emulation.EXTRA_SYSTEM to system))

    private val games = listOf(
        rom(1, "ps2"),
        rom(2, "psx"),
        rom(3, "ps2"),
        fakeGame(4, GameSource.GAMENATIVE),
        fakeGame(5, GameSource.MOONLIGHT),
        fakeGame(6, GameSource.ANDROID_NATIVE),
    )

    @Test
    fun offShowsOnlyThePlayersPlatforms() {
        val mine = listOf(GameCollection("p1", "Favs", listOf("g1")))
        assertEquals(mine, withAutoPlatforms(mine, games, auto = false))
    }

    @Test
    fun eachConsoleWithRomsPcAndAndroidGetATab() {
        val tabs = platformTabs(withAutoPlatforms(emptyList(), games, auto = true), games)
        assertEquals(listOf("PlayStation", "PlayStation 2", "PC", "Android"), tabs.map { it.label })
        assertEquals(listOf("g1", "g3"), tabs[1].platform.gameIds)
        assertEquals(listOf("g4", "g5"), tabs[2].platform.gameIds)
    }

    @Test
    fun aPlayersPlatformWithTheSameNameBecomesOneTab() {
        val mine = listOf(GameCollection("p1", "playstation 2", listOf("g6")))
        val tabs = platformTabs(withAutoPlatforms(mine, games, auto = true), games)
        assertEquals(1, tabs.count { it.label.equals("PlayStation 2", ignoreCase = true) })
        val ps2 = tabs.single { it.platform.id == "p1" }
        assertEquals(setOf("g6", "g1", "g3"), ps2.platform.gameIds.toSet())
    }

    @Test
    fun consoleNamedPlatformsComeFirstInConsoleOrderThenTheRestByName() {
        val mine = listOf(
            GameCollection("a", "Zelda", listOf("g6")),
            GameCollection("b", "PlayStation 2", listOf("g6")),
            GameCollection("c", "NES", listOf("g6")),
            GameCollection("d", "Arcade sticks", listOf("g6")),
        )
        assertEquals(listOf("NES", "PlayStation 2", "Arcade sticks", "Zelda"), platformTabs(mine, games).map { it.label })
    }

    @Test
    fun platformTabsShowOneCopyOfASteamGameLikeAll() {
        val tab = platformTabs(withAutoPlatforms(emptyList(), games, auto = true), games).single { it.label == "PC" }
        assertEquals(true, oneCopyIn(tab))
        assertEquals(true, oneCopyIn(SourceTab.ALL))
        assertEquals(false, oneCopyIn(SourceTab.GAMENATIVE))
    }
}
