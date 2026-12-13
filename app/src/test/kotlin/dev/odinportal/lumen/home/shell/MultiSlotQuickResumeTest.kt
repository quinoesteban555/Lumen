package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Multi-slot Quick Resume: launching a second game keeps the first frozen in the background (a slot) instead of ending
 * it, launching a suspended game brings its live task back, games that can't be suspended are ended, and the oldest slot
 * beyond the cap is released.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MultiSlotQuickResumeTest {
    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private val game1 = fakeGame(1).copy(packageName = "pkg.one")
    private val game2 = fakeGame(2).copy(packageName = "pkg.two")
    private val game3 = fakeGame(3).copy(packageName = "pkg.three")
    private val game4 = fakeGame(4).copy(packageName = "pkg.four")
    private val stream = fakeGame(5, GameSource.MOONLIGHT).copy(packageName = "pkg.stream")

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(game1, game2, game3, game4, stream), scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        for (g in listOf(game1, game2, game3, game4, stream)) shell.processes.running[g.packageName] = true
    }

    @After
    fun tearDown() = scope.cancel()

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    /** Launch [game], then simulate double-Home so it is paused and frozen behind Lumen. */
    private fun launchAndPause(game: GameEntry) {
        controller.launch(game)
        idle()
        shell.gamePause.pauseFrozen()
    }

    @Test
    fun launchingASecondGameKeepsTheFirstSuspended() {
        launchAndPause(game1)

        controller.launch(game2)
        idle()

        assertEquals("g2", controller.runningGameId)
        assertEquals(listOf("g1"), controller.suspendedGames.map { it.gameId })
        // the first game was detached (kept frozen), not ended
        assertTrue(shell.gamePause.calls.contains("detach"))
        assertFalse(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun relaunchingASuspendedGameBringsItBackAndSuspendsTheOther() {
        launchAndPause(game1)
        controller.launch(game2)
        idle()
        // double-Home out of game2, then go back to the suspended game1
        shell.gamePause.pauseFrozen()
        shell.launcher.resumed.clear()

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertEquals(listOf("g2"), controller.suspendedGames.map { it.gameId })
        // game1 came back via its still-alive task (resume), not a fresh launch
        assertTrue(shell.launcher.resumed.contains(game1))
    }

    @Test
    fun aGameThatCannotBeSuspendedIsEndedNotKept() {
        launchAndPause(stream)

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertTrue(controller.suspendedGames.isEmpty())
        assertTrue(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun aGameNativeGameIsKeptSuspendedWhenNativeChildrenCanBeFrozen() {
        // the root cgroup freezer is available (ADR-0021): GameNative becomes a real suspendable slot
        shell.gamePause.freezesNativeChildren = true
        val hosted = fakeGame(6, GameSource.GAMENATIVE).copy(packageName = dev.odinportal.lumen.core.library.Integrations.GAMENATIVE_PACKAGE)
        shell.library.replaceAll(listOf(game1, hosted))
        shell.processes.running[hosted.packageName] = true
        launchAndPause(hosted)

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertEquals(listOf("g6"), controller.suspendedGames.map { it.gameId })
        assertTrue(shell.gamePause.calls.contains("detach"))
        assertFalse(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun aGameNativeGameIsEndedWhenNativeChildrenCannotBeFrozen() {
        // no root freezer: GameNative can't be truly suspended, so it is ended on switch (today's honest behaviour)
        shell.gamePause.freezesNativeChildren = false
        val hosted = fakeGame(6, GameSource.GAMENATIVE).copy(packageName = dev.odinportal.lumen.core.library.Integrations.GAMENATIVE_PACKAGE)
        shell.library.replaceAll(listOf(game1, hosted))
        shell.processes.running[hosted.packageName] = true
        launchAndPause(hosted)

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertTrue(controller.suspendedGames.isEmpty())
        assertTrue(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun switchingFromARunningUnpausedGameKeepsItSuspended() {
        // single Home takes the player to Lumen without a pause (the device collapses its double-press-to-home to one Home);
        // launching a different game should still keep the first as a slot
        controller.launch(game1)
        idle()

        controller.launch(game2)
        idle()

        assertEquals("g2", controller.runningGameId)
        assertEquals(listOf("g1"), controller.suspendedGames.map { it.gameId })
        assertTrue(shell.gamePause.calls.contains("suspendForSwitch"))
        assertFalse(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun switchingFromARunningGameNativeKeepsItWhenChildrenCanBeFrozen() {
        shell.gamePause.freezesNativeChildren = true
        val hosted = fakeGame(6, GameSource.GAMENATIVE).copy(packageName = dev.odinportal.lumen.core.library.Integrations.GAMENATIVE_PACKAGE)
        shell.library.replaceAll(listOf(game1, hosted))
        shell.processes.running[hosted.packageName] = true
        controller.launch(hosted)
        idle()

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertEquals(listOf("g6"), controller.suspendedGames.map { it.gameId })
        assertTrue(shell.gamePause.calls.contains("suspendForSwitch"))
        assertFalse(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun switchingFromARunningGameNativeEndsItWhenChildrenCannotBeFrozen() {
        shell.gamePause.freezesNativeChildren = false
        val hosted = fakeGame(6, GameSource.GAMENATIVE).copy(packageName = dev.odinportal.lumen.core.library.Integrations.GAMENATIVE_PACKAGE)
        shell.library.replaceAll(listOf(game1, hosted))
        shell.processes.running[hosted.packageName] = true
        controller.launch(hosted)
        idle()

        controller.launch(game1)
        idle()

        assertEquals("g1", controller.runningGameId)
        assertTrue(controller.suspendedGames.isEmpty())
        assertTrue(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun aSecondGameNativeGameAsksToCloseTheOpenOneInsteadOfResumingIt() {
        // GameNative runs one game at a time: its live task is the open game, so it must not be "resumed" as the new one
        shell.gamePause.freezesNativeChildren = true
        val gn = dev.odinportal.lumen.core.library.Integrations.GAMENATIVE_PACKAGE
        val hades = fakeGame(6, GameSource.GAMENATIVE).copy(packageName = gn)
        val pit = fakeGame(7, GameSource.GAMENATIVE).copy(packageName = gn)
        shell.library.replaceAll(listOf(game1, hades, pit))
        shell.processes.running[gn] = true
        shell.processes.taskIds[gn] = 71
        controller.launch(hades)
        idle()
        shell.launcher.resumedTasks.clear()
        shell.launcher.launched.clear()

        controller.launch(pit)
        idle()

        assertEquals("Close ${hades.title}?", controller.dialog?.title)
        assertEquals("g6", controller.runningGameId)
        assertTrue(shell.launcher.resumedTasks.isEmpty())
        assertTrue(shell.launcher.launched.isEmpty())
    }

    @Test
    fun theQuickPanelOffersTheKeptGamesAndSwitchesToOne() {
        controller.launch(game1)
        idle()
        controller.launch(game2)
        idle()
        assertEquals(listOf(SwitchTarget("g1", game1.title)), shell.gamePause.openGames())

        // the panel took the player to Lumen (paused, not frozen yet), then asked for game1
        shell.gamePause.pauseFrozen()
        shell.gamePause.canDetach = false
        shell.gamePause.onSwitchRequested("g1")
        idle()

        assertEquals("g1", controller.runningGameId)
        assertEquals(listOf("g2"), controller.suspendedGames.map { it.gameId })
        assertFalse(shell.gamePause.calls.contains("end"))
    }

    @Test
    fun theOldestSlotIsReleasedBeyondTheCap() {
        // cap is 2 background slots: open g1, g2, g3 behind g4 -> g1 (oldest) released
        launchAndPause(game1)
        controller.launch(game2); idle()
        shell.gamePause.pauseFrozen()
        controller.launch(game3); idle()
        shell.gamePause.pauseFrozen()
        controller.launch(game4); idle()

        assertEquals("g4", controller.runningGameId)
        assertEquals(listOf("g2", "g3"), controller.suspendedGames.map { it.gameId })
        assertTrue(shell.gamePause.calls.contains("releaseSlot pkg.one"))
    }
}
