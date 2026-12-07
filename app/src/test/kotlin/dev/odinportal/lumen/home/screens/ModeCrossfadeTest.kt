package dev.odinportal.lumen.home.screens

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spotlight <-> Collection is Selene's live crossfade (device tour 2026-12-05: the switch cut to the bare background for a
 * frame): mid-switch both views are drawn, and once it is over only the new one is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ModeCrossfadeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter

    @After
    fun tearDown() {
        router.reset()
        scope.cancel()
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theViewBeingLeftFadesOutWhileTheNewOneComesIn() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shell = FakeShell(games = (1..6).map { fakeGame(it) }, scope = scope)
        shell.preferences.setHomeMode(HomeMode.SPOTLIGHT)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = false) }
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        assertTrue(shown(SPOTLIGHT_ROW_TAG))

        compose.mainClock.autoAdvance = false
        // the layout is changed in Settings > Home Screen > Layout (View opens Search)
        compose.runOnUiThread { controller.setHomeMode(HomeMode.SHELF) }
        compose.mainClock.advanceTimeBy(80)
        assertTrue("Collection comes in", shown(LIBRARY_ROW_TAG))
        assertTrue("Spotlight is still there, fading out", shown(SPOTLIGHT_ROW_TAG))

        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(shown(LIBRARY_ROW_TAG))
        assertTrue("Spotlight is gone once the fade is over", !shown(SPOTLIGHT_ROW_TAG))
    }
}
