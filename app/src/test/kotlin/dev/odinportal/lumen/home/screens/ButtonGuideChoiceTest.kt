package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.odinportal.lumen.core.settings.ButtonGuide
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.ui.ChoiceListKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > Theme and Display > Controls > Button guide: Always on, Hide after 2.5 seconds or Off, in [ButtonGuide]'s order. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ButtonGuideChoiceTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        controller.navigate(Destination.Settings)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        router.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    private fun focused(): String? = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    private fun goToTheRow() {
        repeat(SettingsGroup.entries.size) { if (focused() != SettingsGroup.LOOK.key) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(SettingsGroup.LOOK.key, focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(40) { if (focused() != SettingsKeys.HINTS_AUTO_HIDE) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(SettingsKeys.HINTS_AUTO_HIDE, focused())
    }

    @Test
    fun theThreeChoicesMapToTheButtonGuideInOrder() {
        assertEquals("button_guide", SettingsKeys.HINTS_AUTO_HIDE)
        assertEquals(ButtonGuide.AUTO_HIDE, shell.settings.state.value.buttonGuide)
        goToTheRow()

        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(ChoiceListKeys.LIST).assertExists()
        compose.onNodeWithTag(ChoiceListKeys.option(0)).assertExists()
        compose.onNodeWithText("Always on").assertExists()
        compose.onNodeWithText("Off").assertExists()
        compose.onNodeWithTag(ChoiceListKeys.option(3)).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(ButtonGuide.OFF, shell.settings.state.value.buttonGuide)

        press(KeyEvent.KEYCODE_BUTTON_A)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(ButtonGuide.ALWAYS, shell.settings.state.value.buttonGuide)

        press(KeyEvent.KEYCODE_BUTTON_A)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(ButtonGuide.AUTO_HIDE, shell.settings.state.value.buttonGuide)
    }
}
