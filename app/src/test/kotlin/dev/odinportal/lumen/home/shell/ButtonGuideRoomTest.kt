package dev.odinportal.lumen.home.shell

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import dev.odinportal.lumen.core.settings.ButtonGuide
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.theme.LumenSpacing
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

/** With the button guide off the screens keep only a small foot, not the guide's whole band; on, its full height. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ButtonGuideRoomTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        LumenSpacing.hintRoom.floatValue = LumenSpacing.HINT_BAR_FULL
        scope.cancel()
    }

    @Test
    fun theFootFollowsTheButtonGuideSetting() {
        val shell = FakeShell(games = emptyList(), scope = scope)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
        assertEquals(LumenSpacing.HINT_BAR_FULL, LumenSpacing.HINT_BAR_HEIGHT, 0f)

        shell.settings.state.value = shell.settings.state.value.copy(buttonGuide = ButtonGuide.OFF)
        compose.waitForIdle()
        assertEquals(LumenSpacing.HINT_BAR_OFF_ROOM, LumenSpacing.HINT_BAR_HEIGHT, 0f)

        shell.settings.state.value = shell.settings.state.value.copy(buttonGuide = ButtonGuide.ALWAYS)
        compose.waitForIdle()
        assertEquals(LumenSpacing.HINT_BAR_FULL, LumenSpacing.HINT_BAR_HEIGHT, 0f)
    }
}
