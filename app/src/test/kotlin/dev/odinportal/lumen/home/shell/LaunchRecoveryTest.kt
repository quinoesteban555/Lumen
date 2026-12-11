package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.launch.LaunchResult
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LaunchRecoveryTest {
    private val rom = fakeGame(7, GameSource.EMULATION).copy(
        launchExtras = mapOf(Emulation.EXTRA_SYSTEM to "psx", Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/psx/Game.chd"),
    )
    private val app = fakeGame(8).copy(packageName = "com.example.gone")

    private fun recovery(game: dev.odinportal.lumen.core.library.GameEntry, emulators: List<String>, apps: Set<String> = emptySet(), romUnreadable: Boolean = false) =
        LaunchRecovery.of(game, romUnreadable, { _, _ -> emulators }, { it in apps })

    @Test
    fun aRomWithoutAnyEmulatorOffersTheFirstEmulatorsStorePage() {
        val get = recovery(rom, emptyList()) as LaunchRecovery.GetApp
        assertEquals("com.github.stenzek.duckstation", get.packageName)
        assertEquals("https://play.google.com/store/apps/details?id=com.github.stenzek.duckstation", get.storeUrl)
    }

    @Test
    fun aRomWithOtherEmulatorsOffersPlayWithButAnUnreadableRomNothing() {
        assertEquals(LaunchRecovery.PlayWith, recovery(rom, listOf("a", "b")))
        assertNull(recovery(rom, listOf("a")))
        assertNull(recovery(rom, listOf("a", "b"), romUnreadable = true))
        assertNull(recovery(rom, emptyList(), romUnreadable = true))
    }

    @Test
    fun anUninstalledAppOffersItsStorePage() {
        assertEquals(LaunchRecovery.GetApp("com.example.gone", app.title), recovery(app, emptyList()))
        assertNull(recovery(app, emptyList(), apps = setOf("com.example.gone")))
        assertNull(recovery(fakeGame(9, GameSource.MOONLIGHT).copy(packageName = "x"), emptyList()))
    }

    @Test
    fun aFailedLaunchOfAGoneAppAsksToGetItAndOpensTheStore() = runTest {
        val shell = FakeShell(games = listOf(app), scope = backgroundScope)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.launcher.result = LaunchResult.Failed("Game 8 is not installed or cannot open Game 8")

        controller.launch(app)

        val dialog = controller.dialog!!
        assertEquals("Couldn't start Game 8", dialog.title)
        assertEquals("Get Game 8", dialog.yesLabel)
        controller.tapDialogAnswer(yes = true)
        assertEquals(listOf("https://play.google.com/store/apps/details?id=com.example.gone"), shell.systemActions.openedUrls)
    }

    @Test
    fun aFailedRomLaunchWithOtherEmulatorsOpensPlayWith() = runTest {
        val shell = FakeShell(games = listOf(rom), scope = backgroundScope)
        shell.library.installedEmulatorsBySystem["psx"] = listOf("com.github.stenzek.duckstation", "com.retroarch")
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.launcher.result = LaunchResult.Failed("The emulator is not installed or cannot open Game 7")

        controller.launch(rom)
        // a ROM's launch first looks whether its emulator is still open
        runCurrent()
        assertEquals("Play with…", controller.dialog!!.yesLabel)
        controller.tapDialogAnswer(yes = true)

        assertEquals(Destination.GameOptions(rom.id, playWith = true), controller.navigator.current.destination)
    }

    @Test
    fun aFailedLaunchWithNoWayOutIsStillJustANotice() = runTest {
        val shell = FakeShell(games = listOf(rom), scope = backgroundScope)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.launcher.result = LaunchResult.Failed("The file for Game 7 isn't there any more.", romUnreadable = true)

        controller.launch(rom)
        // a ROM's launch first looks whether its emulator is still open
        runCurrent()

        assertNull(controller.dialog)
        assertEquals("Game 7", controller.notice?.title)
        assertEquals("Couldn't start", controller.notice?.body)
    }
}
