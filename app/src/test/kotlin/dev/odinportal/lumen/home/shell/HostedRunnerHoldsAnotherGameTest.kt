package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Play on a GameNative game while GameNative's task holds another game Lumen lost track of (Hades running, Play on
 * Persona 5 brought Hades back; user, 2026-12-10).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HostedRunnerHoldsAnotherGameTest {
    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private val gn = Integrations.GAMENATIVE_PACKAGE
    private val hades = fakeGame(1, GameSource.GAMENATIVE).copy(
        packageName = gn,
        title = "Hades",
        lastPlayedAtMillis = 200L,
        launchExtras = mapOf(Integrations.GAMENATIVE_EXTRA_APP_ID to "1145360", Integrations.GAMENATIVE_EXTRA_GAME_SOURCE to "STEAM"),
    )
    private val persona = fakeGame(2, GameSource.GAMENATIVE).copy(
        packageName = gn,
        title = "Persona 5",
        lastPlayedAtMillis = 100L,
        launchExtras = mapOf(Integrations.GAMENATIVE_EXTRA_APP_ID to "1687950", Integrations.GAMENATIVE_EXTRA_GAME_SOURCE to "STEAM"),
    )

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(hades, persona), scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.processes.running[gn] = true
        shell.processes.taskIds[gn] = 42
    }

    @After
    fun tearDown() = scope.cancel()

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test
    fun anotherGameAsksToCloseTheOneOpenInGameNativeInsteadOfBringingItBack() {
        controller.launch(persona)
        idle()

        assertTrue(shell.launcher.resumedTasks.isEmpty())
        assertTrue(shell.launcher.resumed.isEmpty())
        assertTrue(shell.launcher.launched.isEmpty())
        assertEquals("Close Hades?", controller.dialog?.title)
    }

    @Test
    fun closingItStartsTheGameAsked() {
        controller.launch(persona)
        idle()
        shell.processes.running[gn] = false
        shell.processes.taskIds.remove(gn)
        controller.dialog!!.answer(true)
        idle(10_000)

        assertEquals(listOf(persona), shell.launcher.launched)
        assertTrue(shell.launcher.resumedTasks.isEmpty())
        assertEquals(persona.id, controller.runningGameId)
    }

    @Test
    fun theGameOpenInGameNativeStillComesBackByItsTask() {
        controller.launch(hades)
        idle()

        assertNull(controller.dialog)
        assertEquals(listOf(hades to 42), shell.launcher.resumedTasks)
    }

    /**
     * On the device the failed Play had logged a Persona 5 session, so Persona 5 was the last played while Hades was
     * open: GameNative's open container (read as root) names the game, whatever was played last.
     */
    @Test
    fun theOpenContainerNamesTheGameEvenWhenAnotherWasPlayedLast() {
        val personaLast = persona.copy(lastPlayedAtMillis = 300L)
        shell = FakeShell(games = listOf(hades, personaLast), scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.processes.running[gn] = true
        shell.processes.taskIds[gn] = 42
        shell.processes.gameNativeContainer = "STEAM_1145360"

        controller.launch(personaLast)
        idle()

        assertTrue(shell.launcher.resumedTasks.isEmpty())
        assertEquals("Close Hades?", controller.dialog?.title)
    }

    @Test
    fun theGameInTheOpenContainerComesBackByItsTask() {
        shell.processes.gameNativeContainer = "STEAM_1687950"

        controller.launch(persona)
        idle()

        assertNull(controller.dialog)
        assertEquals(listOf(persona to 42), shell.launcher.resumedTasks)
    }
}
