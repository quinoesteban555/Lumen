package dev.odinportal.lumen.home.screens

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** User, 2026-12-07: Surprise me has no Play / Show on Spotlight buttons on screen; A and X are in the button guide. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SurpriseHintsTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope

    @After
    fun tearDown() {
        if (::scope.isInitialized) scope.cancel()
    }

    @Test
    fun onceItLandsTheGuideNamesPlayAndShowOnSpotlight() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shell = FakeShell(games = (1..6).map { fakeGame(it) }, scope = scope)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
        compose.runOnUiThread { controller.navigate(Destination.Surprise) }
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()

        val right = controller.hints[controller.navigator.current.id]?.right.orEmpty()
        assertEquals(
            listOf(InputAction.ALT to "Spin again", InputAction.INFO to "Show on Spotlight", InputAction.CONFIRM to "Play"),
            right.map { it.action to it.label },
        )
    }
}
