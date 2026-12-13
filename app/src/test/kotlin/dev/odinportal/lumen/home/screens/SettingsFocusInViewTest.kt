package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.ui.SETTINGS_ROWS_TAG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Up / Down in a group's rows always brings the focused row whole into the list, under the group's name. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SettingsFocusInViewTest {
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
    }

    @After
    fun tearDown() {
        router.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int, settleMs: Long = 1_000) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.mainClock.advanceTimeBy(settleMs)
        compose.waitForIdle()
    }

    private fun focusedNode() = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().first()

    /**
     * User, 2026-12-07: Up on a group's first row went round to the last but stopped short of it, so the focus stayed on the
     * first row, scrolled out above the list, and its outline was drawn over the group's name. Every Up, round the ends
     * too, leaves the focused row whole inside the list.
     */
    private fun upAlwaysShowsTheFocusedRow(reduced: Boolean) {
        compose.setContent { LumenShell(controller, systemReducedMotion = reduced) }
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag(SettingsGroup.LAYOUTS.key).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val first = focusedNode().config.getOrNull(SemanticsProperties.TestTag)
        val seen = mutableSetOf<String?>()
        repeat(24) { step ->
            press(KeyEvent.KEYCODE_DPAD_UP)
            val list = compose.onNodeWithTag(SETTINGS_ROWS_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val node = focusedNode()
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val row = node.boundsInRoot
            seen += tag
            assertTrue(
                "after Up ${step + 1} $tag runs from ${row.top} to ${row.bottom}, outside the list (${list.top} to ${list.bottom})",
                !row.isEmpty && row.top >= list.top - 1f && row.bottom <= list.bottom + 1f,
            )
        }
        assertTrue("Up went round the rows", first in seen && seen.size > 3)
    }

    @Test
    fun upAlwaysShowsTheFocusedRow() = upAlwaysShowsTheFocusedRow(reduced = true)

    @Test
    fun upAlwaysShowsTheFocusedRowWithMotion() = upAlwaysShowsTheFocusedRow(reduced = false)
}
