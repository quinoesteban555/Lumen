package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.InstalledApp
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Apps grid: six across, edges hold, the window keeps the focused row whole, and only the focused tile is named. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class AppsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter

    private fun app(n: Int) = InstalledApp("App $n", "pkg.app$n")

    private fun start(count: Int) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = scope)
        shell.preferences.setHomeMode(HomeMode.SPOTLIGHT)
        shell.systemActions.apps = (1..count).map(::app)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
        compose.runOnUiThread { controller.navigate(Destination.Apps) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("App 1").fetchSemanticsNodes().isNotEmpty() }
        shell.sounds.played.clear()
    }

    @After
    fun tearDown() {
        if (!::router.isInitialized) return
        router.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int, times: Int = 1) {
        repeat(times) {
            compose.runOnUiThread {
                router.onKeyDown(keyCode)
                router.onKeyUp(keyCode)
            }
            compose.waitForIdle()
        }
    }

    /** Only [n]'s name shows: the others are art alone. */
    private fun assertNamed(n: Int, count: Int) {
        compose.onNodeWithText("App $n").assertExists()
        (1..count).filter { it != n }.forEach { compose.onNodeWithText("App $it").assertDoesNotExist() }
    }

    private fun assertWhollyInWindow(n: Int) {
        val window = compose.onNodeWithTag(APPS_WINDOW_TAG).getUnclippedBoundsInRoot()
        val tile = compose.onNodeWithTag(appTileTag("pkg.app$n")).getUnclippedBoundsInRoot()
        assertTrue("App $n ($tile) inside the window ($window)", tile.top >= window.top && tile.bottom <= window.bottom)
    }

    @Test
    fun fiveAcrossWithEdgesThatHold() {
        start(14)
        assertNamed(1, 14)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertNamed(1, 14)
        assertTrue("an edge makes no sound", shell.sounds.played.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 4)
        assertNamed(5, 14)
        press(KeyEvent.KEYCODE_DPAD_RIGHT) // the row's end
        assertNamed(5, 14)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertNamed(10, 14)
        press(KeyEvent.KEYCODE_DPAD_DOWN) // the short last row: its last app
        assertNamed(14, 14)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertNamed(14, 14)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertNamed(9, 14)
    }

    @Test
    fun aOpensTheFocusedAppAndBGoesBack() {
        start(8)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertNamed(6, 8)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf("pkg.app6"), shell.systemActions.openedApps)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.Home, controller.navigator.current.destination)
    }

    @Test
    fun scrollingKeepsTheFocusedRowWhole() {
        start(48) // eight rows
        for (row in 1..7) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
            assertWhollyInWindow(row * APPS_COLUMNS + 1)
        }
        for (row in 6 downTo 0) {
            press(KeyEvent.KEYCODE_DPAD_UP)
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
            assertWhollyInWindow(row * APPS_COLUMNS + 1)
        }
    }

    @Test
    fun theWindowMovesOnlyWhenTheFocusLeavesItsWholeRows() {
        assertEquals(0, appsWindowStart(0, 2, 3, 8))
        assertEquals(1, appsWindowStart(0, 3, 3, 8))
        assertEquals(1, appsWindowStart(1, 2, 3, 8))
        assertEquals(1, appsWindowStart(2, 1, 3, 8))
        assertEquals(5, appsWindowStart(5, 7, 3, 8))
        assertEquals("never past the last row", 5, appsWindowStart(9, 7, 3, 8))
        assertEquals("fewer rows than the window", 0, appsWindowStart(0, 1, 3, 2))
    }
}
