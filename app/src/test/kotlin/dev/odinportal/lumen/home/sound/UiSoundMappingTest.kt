package dev.odinportal.lumen.home.sound

import dev.odinportal.lumen.core.launch.LaunchResult
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.ScreenInputHandler
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiSoundMappingTest {
    private fun TestScope.shell(): Pair<FakeShell, ShellController> {
        val shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = backgroundScope)
        return shell to ShellController(shell.deps, startWithOnboarding = false)
    }

    private fun FakeShell.takePlayed(): List<UiSound> = sounds.played.toList().also { sounds.played.clear() }

    @Test
    fun theGamePageOpensWithOpenPanelAndOtherScreensWithConfirm() = runTest {
        val (shell, controller) = shell()
        controller.navigate(Destination.Settings)
        shell.now += 1_000
        controller.navigate(Destination.About)
        shell.now += 1_000
        controller.navigate(Destination.Details("g1"))
        assertEquals(listOf(UiSound.CONFIRM, UiSound.CONFIRM, UiSound.OPEN_PANEL), shell.takePlayed())
    }

    @Test
    fun backClosesWithCloseAdditionalViewOnlyWhenAScreenCloses() = runTest {
        val (shell, controller) = shell()
        controller.onAction(InputAction.BACK, isRepeat = false)
        assertTrue("nothing to close on Home", shell.takePlayed().isEmpty())
        controller.navigate(Destination.Settings)
        shell.takePlayed()
        controller.onAction(InputAction.BACK, isRepeat = false)
        assertEquals(listOf(UiSound.BACK), shell.takePlayed())
    }

    @Test
    fun launchPlaysGameStartingThenGameReadyWhenTheGameIsInFront() = runTest {
        val (shell, controller) = shell()
        controller.launch(fakeGame(1))
        assertEquals(listOf(UiSound.GAME_STARTING), shell.takePlayed())
        assertEquals("metadata ingest pauses while a game runs", listOf(true), shell.metadata.pausedChanges)
        controller.onLumenPaused()
        controller.onLumenStopped()
        assertEquals(listOf(UiSound.GAME_READY), shell.takePlayed())
        controller.onLumenResumed()
        assertEquals(listOf(true, true, false), shell.metadata.pausedChanges)
        controller.onLumenStopped()
        assertTrue("no GameReady without a launch", shell.takePlayed().isEmpty())
    }

    /** Asleep (the screen off) downloads go on, with the device kept awake while they run; waking lets go (user, 2026-12-07). */
    @Test
    fun mediaDownloadsGoOnWhileTheDeviceSleeps() = runTest {
        val (shell, controller) = shell()
        controller.onLumenResumed()
        shell.metadata.pausedChanges.clear()
        shell.metadata.ingest.value = dev.odinportal.lumen.core.metadata.IngestState.Running(3, 40, "Hades")
        shell.systemActions.screenIsOn = false
        controller.onLumenPaused()
        assertEquals(listOf(false), shell.metadata.pausedChanges)
        assertEquals(listOf(true), shell.systemActions.keptAwake)

        shell.systemActions.screenIsOn = true
        controller.onLumenResumed()
        assertEquals(listOf(true, false), shell.systemActions.keptAwake)
    }

    @Test
    fun asleepWithNothingToDownloadTheDeviceIsNotKeptAwake() = runTest {
        val (shell, controller) = shell()
        controller.onLumenResumed()
        shell.systemActions.screenIsOn = false
        controller.onLumenPaused()
        assertTrue(shell.systemActions.keptAwake.isEmpty())
    }

    /** fallback.md F-1: downloads wait while Lumen is away (another app, a game), and resume when it's back. */
    @Test
    fun mediaDownloadsWaitWhileLumenIsAwayAndResumeOnItsReturn() = runTest {
        val (shell, controller) = shell()
        controller.onLumenResumed()
        shell.metadata.pausedChanges.clear()
        controller.onLumenPaused()
        assertEquals(listOf(true), shell.metadata.pausedChanges)
        controller.onLumenResumed()
        assertEquals(listOf(true, false), shell.metadata.pausedChanges)
    }

    @Test
    fun failedLaunchAlerts() = runTest {
        val (shell, controller) = shell()
        shell.launcher.result = LaunchResult.Failed("missing")
        controller.launch(fakeGame(1))
        assertEquals(listOf(UiSound.GAME_STARTING, UiSound.ALERT), shell.takePlayed())
    }

    @Test
    fun bootAndFinishingSetupSounds() = runTest {
        val (shell, controller) = shell()
        controller.playBoot()
        runCurrent()
        assertEquals(listOf(UiSound.BOOT), shell.takePlayed())
        controller.navigate(Destination.Onboarding)
        shell.takePlayed()
        controller.finishOnboarding()
        assertEquals(listOf(UiSound.LOGIN_SELECT), shell.takePlayed())
    }

    @Test
    fun viewSwitchPlaysOpenPanelOnce() = runTest {
        val (shell, controller) = shell()
        controller.setHomeMode(HomeMode.SPOTLIGHT)
        controller.setHomeMode(HomeMode.SPOTLIGHT)
        assertEquals(listOf(UiSound.OPEN_PANEL), shell.takePlayed())
    }

    @Test
    fun chosenFolderConfirmsThenChimes() = runTest {
        val (shell, controller) = shell()
        shell.folderPicker.result = "content://tree/frontend"
        controller.pickDroidDeckFolder()
        runCurrent()
        assertEquals(listOf(UiSound.CONFIRM, UiSound.SUCCESS), shell.takePlayed())
        assertEquals("content://tree/frontend", shell.library.droidDeck.value)
    }

    @Test
    fun focusMovesTickOnlyFromMovePressesAndAreThrottled() = runTest {
        val (shell, controller) = shell()
        controller.registerHandler(controller.navigator.current, ScreenInputHandler { _, _ -> controller.onFocusMoved(); true })
        controller.onFocusMoved()
        assertTrue("a focus change without a move press is silent", shell.takePlayed().isEmpty())

        controller.onAction(InputAction.RIGHT, isRepeat = false)
        assertEquals(listOf(UiSound.MOVE), shell.takePlayed())
        shell.now += UiSounds.MOVE_MIN_INTERVAL_MILLIS - 1
        controller.onAction(InputAction.RIGHT, isRepeat = true)
        assertTrue("held repeat faster than the throttle stays quiet", shell.takePlayed().isEmpty())
        shell.now += 1
        controller.onAction(InputAction.RIGHT, isRepeat = true)
        assertEquals(listOf(UiSound.MOVE), shell.takePlayed())
    }

    @Test
    fun interfaceSoundsOffOrZeroVolumeSilenceEverything() = runTest {
        val (shell, controller) = shell()
        shell.preferences.setInterfaceSounds(false)
        controller.navigate(Destination.Settings)
        controller.launch(fakeGame(1))
        assertTrue(shell.takePlayed().isEmpty())

        shell.preferences.setInterfaceSounds(true)
        shell.preferences.setSoundVolume(0)
        controller.back()
        assertTrue(shell.takePlayed().isEmpty())
    }

    @Test
    fun volumeScalesSeleneLevels() {
        val heard = mutableListOf<Float>()
        val player = object : SoundPlayer {
            override fun play(sound: UiSound, volume: Float) {
                heard += volume
            }
            override fun release() = Unit
        }
        val sounds = UiSounds(player, enabled = { true }, volumePercent = { 50 }, clock = { 0L })
        sounds.play(UiSound.CONFIRM)
        assertEquals(0.85f * 0.5f, heard.single(), 0.0001f)
    }

    @Test
    fun everySoundMapsToABundledSeleneFile() {
        val bundled = setOf(
            "navigation.wav", "activation.wav", "CloseAdditionalView.wav", "OpenPanel.wav", "Key.wav", "Success.wav",
            "Boot.wav", "Alert.wav", "LoginSelect.wav", "GameStarting.wav", "GameReady.wav",
        )
        assertEquals(bundled, UiSound.entries.map { it.asset }.toSet())
        val dir = java.io.File("src/main/assets/${UiSound.SOUND_ASSET_DIR}")
        UiSound.entries.forEach { assertTrue("${it.asset} is bundled", java.io.File(dir, it.asset).isFile) }
    }
}
