package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.CollectionOrder
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Library layout (user, 2026-12-07, after the PS5's Game Library): a grid of square tiles walked with the D-pad, the
 * count of the filter shown, a round sort button left of the grid. On the device's 16:9 screen the grid is 5 tiles wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class GameLibraryLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter

    /** Games 1 to 9 (by name, the Library's default order); 2 and 4 favourites. */
    private fun start(mode: HomeMode = HomeMode.LIBRARY) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val games = (1..9).map { fakeGame(it).copy(isFavourite = it == 2 || it == 4) }
        shell = FakeShell(games = games, scope = scope)
        shell.preferences.setHomeMode(mode)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        if (::router.isInitialized) router.reset()
        if (::scope.isInitialized) scope.cancel()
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

    private fun focused(): String? = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    @Test
    fun theGridIsFiveWideOnWideScreensAndFourOn4By3() {
        assertEquals(5, libraryGridLayout(1536f, 864f).columns)
        assertEquals(4, libraryGridLayout(1152f, 864f).columns)
    }

    @Test
    fun dPadMovesFollowTheGrid() {
        // 9 tiles, 5 a row: 0 1 2 3 4 / 5 6 7 8
        assertEquals(1, libraryGridMove(0, 9, 5, InputAction.RIGHT))
        assertNull("no wrap at a row's end", libraryGridMove(4, 9, 5, InputAction.RIGHT))
        assertNull("Left off the first column stays", libraryGridMove(5, 9, 5, InputAction.LEFT))
        assertEquals(7, libraryGridMove(2, 9, 5, InputAction.DOWN))
        assertEquals("Down onto a shorter row: its last tile", 8, libraryGridMove(4, 9, 5, InputAction.DOWN))
        assertNull(libraryGridMove(7, 9, 5, InputAction.DOWN))
        assertEquals(2, libraryGridMove(7, 9, 5, InputAction.UP))
        assertNull("Up off the first row", libraryGridMove(3, 9, 5, InputAction.UP))
        assertNull(libraryGridMove(8, 9, 5, InputAction.RIGHT))
    }

    @Test
    fun theGridOpensOnTheFirstGameAndWalksWithTheDPad() {
        start()
        assertEquals(HomeKeys.grid("g1"), focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(HomeKeys.grid("g2"), focused())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(HomeKeys.grid("g7"), focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 3)
        assertEquals("the last row ends at g9", HomeKeys.grid("g9"), focused())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(HomeKeys.grid("g4"), focused())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Up off the first row stays", HomeKeys.grid("g4"), focused())
        press(KeyEvent.KEYCODE_DPAD_LEFT, 3)
        assertEquals(HomeKeys.grid("g1"), focused())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("no sort button left of the grid any more", HomeKeys.grid("g1"), focused())
    }

    @Test
    fun xYAndAWorkAsInTheOtherLayouts() {
        start()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals(Destination.Details("g2"), controller.navigator.current.destination)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals("back on the same tile", HomeKeys.grid("g2"), focused())
        press(KeyEvent.KEYCODE_BUTTON_Y)
        assertEquals(Destination.GameOptions("g2"), controller.navigator.current.destination)
        press(KeyEvent.KEYCODE_BUTTON_B)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf("g2"), shell.launcher.launched.map { it.id })
    }

    @Test
    fun theFilterStepsAndThereIsNoCountLine() {
        start()
        // user, 2026-12-07: the tabs carry the counts; no "9 games" line over the grid
        compose.onNodeWithText("9 games").assertDoesNotExist()
        // L2 / R2 step the filters (All games, then Favourites)
        press(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals(HomeKeys.grid("g2"), focused())
    }

    @Test
    fun l3OpensTheOrdersAndAPicksOne() {
        start()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_THUMBL)
        compose.onNodeWithTag(LIBRARY_SORT_MENU_TAG).assertExists()
        assertEquals("on the order in use", HomeKeys.sortOption(CollectionOrder.NAME.ordinal), focused())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        val picked = CollectionOrder.entries[CollectionOrder.NAME.ordinal + 1]
        assertEquals(picked, shell.preferences.collectionOrder.value)
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag(LIBRARY_SORT_MENU_TAG)).fetchSemanticsNodes().isEmpty())
        assertTrue("back on the grid", focused().orEmpty().startsWith("grid:"))
        // B closes it without a change, back on the grid
        press(KeyEvent.KEYCODE_BUTTON_THUMBL)
        compose.onNodeWithTag(LIBRARY_SORT_MENU_TAG).assertExists()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(picked, shell.preferences.collectionOrder.value)
        assertTrue(focused().orEmpty().startsWith("grid:"))
        // L3 again closes it too
        press(KeyEvent.KEYCODE_BUTTON_THUMBL)
        press(KeyEvent.KEYCODE_BUTTON_THUMBL)
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag(LIBRARY_SORT_MENU_TAG)).fetchSemanticsNodes().isEmpty())
        assertTrue(focused().orEmpty().startsWith("grid:"))
    }

    @Test
    fun theMarginsAreTheSameEitherSide() {
        val layout = libraryGridLayout(1536f, 864f)
        val right = 1536f - layout.leftSu - layout.columns * layout.tileSu - (layout.columns - 1) * 16f
        assertEquals(layout.leftSu, right, 0.01f)
    }

    /** Settings > Home Screen > Layout, then B back to the home. */
    private fun setMode(mode: HomeMode) {
        compose.runOnUiThread { controller.navigate(Destination.Settings) }
        compose.waitForIdle()
        compose.runOnUiThread { controller.setHomeMode(mode) }
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_B)
    }

    /** The layout is set in Settings (View no longer switches it); back on the home, the same game is in focus. */
    @Test
    fun aLayoutChangeSwitchesBetweenSpotlightAndTheLibraryKeepingTheGame() {
        start()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 2)
        setMode(HomeMode.SPOTLIGHT)
        assertEquals(HomeKeys.tile("g3"), focused())
        setMode(HomeMode.LIBRARY)
        compose.onNodeWithTag(LIBRARY_GRID_TAG).assertExists()
        assertEquals(HomeKeys.grid("g3"), focused())
    }

    @Test
    fun viewOnTheLibraryOpensSearchNotAnotherLayout() {
        start()
        press(KeyEvent.KEYCODE_BUTTON_SELECT)
        assertEquals(HomeMode.LIBRARY, shell.preferences.homeMode.value)
        assertEquals(Destination.Search, controller.navigator.current.destination)
    }
}
