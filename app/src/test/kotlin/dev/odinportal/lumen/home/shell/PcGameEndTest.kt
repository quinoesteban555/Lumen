package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.core.pchost.NoPcHosts
import dev.odinportal.lumen.core.pchost.PcHosts
import dev.odinportal.lumen.core.session.EndedSession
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A PC game ending in Lumen closes its app on the PC too, so the PC isn't left streaming (user, 2026-12-07). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PcGameEndTest {
    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private val closed = mutableListOf<String>()
    private val hosts = object : PcHosts by NoPcHosts {
        override fun closeApp(appName: String) {
            closed += appName
        }
    }
    private val botw = fakeGame(1, GameSource.MOONLIGHT).copy(
        packageName = Integrations.MOONLIGHT_PACKAGE,
        title = "The Legend of Zelda: Breath of the Wild",
        launchExtras = mapOf(Integrations.MOONLIGHT_EXTRA_NAME to "PC", Integrations.MOONLIGHT_EXTRA_APP_NAME to "BotW (Cemu)"),
    )
    private val android = fakeGame(2).copy(packageName = "pkg.two")

    @After
    fun tearDown() = scope.cancel()

    private fun start() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(botw, android), scope = scope, pcHosts = hosts)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.processes.running[botw.packageName] = true
        shell.processes.running[android.packageName] = true
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun playThenItEnds(game: dev.odinportal.lumen.core.library.GameEntry) {
        controller.launch(game)
        idle()
        controller.onLumenPaused()
        controller.onLumenStopped()
        shell.processes.clock += 60_000
        shell.sessionTracker.endedOnResume = listOf(EndedSession(game.id, 60_000))
        controller.onLumenResumed()
        idle()
    }

    @Test
    fun aStreamThatEndsClosesItsAppOnThePc() {
        start()
        playThenItEnds(botw)

        assertNull(controller.runningGameId)
        assertEquals(listOf("BotW (Cemu)"), closed)
    }

    @Test
    fun aGameOnTheDeviceLeavesThePcAlone() {
        start()
        playThenItEnds(android)

        assertNull(controller.runningGameId)
        assertTrue(closed.isEmpty())
    }
}
