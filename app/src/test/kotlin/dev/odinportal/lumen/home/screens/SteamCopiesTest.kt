package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.ui.GameView
import org.junit.Assert.assertEquals
import org.junit.Test

class SteamCopiesTest {
    private fun view(id: String, source: GameSource, state: InstallState) =
        GameView(fakeGame(0, source).copy(id = id, installState = state), null)

    @Test
    fun allKeepsTheInstalledCopyOfAnOwnedSteamGameElseGameNatives() {
        val games = listOf(
            view("gamenative:STEAM:620", GameSource.GAMENATIVE, InstallState.NOT_INSTALLED),
            view("droiddeck:STEAM:620", GameSource.DROIDDECK, InstallState.INSTALLED),
            view("gamenative:STEAM:730", GameSource.GAMENATIVE, InstallState.NOT_INSTALLED),
            view("droiddeck:STEAM:730", GameSource.DROIDDECK, InstallState.NOT_INSTALLED),
            view("droiddeck:EPIC:42", GameSource.DROIDDECK, InstallState.INSTALLED),
            view("g1", GameSource.ANDROID_NATIVE, InstallState.INSTALLED),
        )

        assertEquals(
            listOf("droiddeck:STEAM:620", "gamenative:STEAM:730", "droiddeck:EPIC:42", "g1"),
            oneCopyPerGame(games).map { it.entry.id },
        )
    }

    @Test
    fun allPrefersGameNativesNotInstalledCopyOverADroidDeckCopyOfUnknownState() {
        val games = listOf(
            view("droiddeck:STEAM:620", GameSource.DROIDDECK, InstallState.UNKNOWN),
            view("gamenative:STEAM:620", GameSource.GAMENATIVE, InstallState.NOT_INSTALLED),
        )

        assertEquals(listOf("gamenative:STEAM:620"), oneCopyPerGame(games).map { it.entry.id })
    }

    /** Hiding a Steam game hides its other source's copy too (device check 2026-12-05: Aimlabs stayed in All). */
    @Test
    fun aHiddenSteamGameIsHiddenInEverySource() {
        val gn = fakeGame(0, GameSource.GAMENATIVE).copy(id = "gamenative:STEAM:714010", isHidden = true)
        val dd = fakeGame(0, GameSource.DROIDDECK).copy(id = "droiddeck:STEAM:714010")
        val other = fakeGame(1, GameSource.ANDROID_NATIVE)
        assertEquals(listOf(other.id), withoutHiddenCopies(listOf(dd, other), listOf(gn)).map { it.id })
    }

}
