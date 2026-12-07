package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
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

/** The Art Book layout in the real home: A opens a section's game list, B (or Home) comes back to the same panel. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ArtBookHomeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private var router: InputRouter? = null
    private lateinit var controller: ShellController

    private val games = listOf(
        fakeGame(1, GameSource.ANDROID_NATIVE),
        fakeGame(2, GameSource.GAMENATIVE),
        fakeGame(3, GameSource.EMULATION).copy(launchExtras = mapOf(Emulation.EXTRA_SYSTEM to "snes")),
        fakeGame(4, GameSource.EMULATION).copy(launchExtras = mapOf(Emulation.EXTRA_SYSTEM to "gba")),
        fakeGame(5, GameSource.ANDROID_NATIVE),
    )

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = games, scope = scope)
        shell.preferences.setHomeMode(HomeMode.ART_BOOK)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false }).also { it.sink = controller }
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        router?.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            val active = checkNotNull(router)
            active.onKeyDown(keyCode)
            active.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    /** The game list shows exactly [ids]' cards (none: the list is closed). */
    private fun assertCards(vararg ids: String) {
        compose.waitForIdle()
        games.forEach { game ->
            val node = compose.onNodeWithTag(artBookCardTag(game.id))
            if (game.id in ids) node.assertExists() else node.assertDoesNotExist()
        }
    }

    @Test
    fun aOpensTheGameListAndBReturnsToItsPanel() {
        // panels: All games, GameNative, Android, Emulators, SNES, Game Boy Advance
        compose.onNodeWithTag(artBookPanelTag("all")).assertIsSelected()
        compose.onNodeWithTag(ART_BOOK_FOCUS_KEY).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag(artBookPanelTag("source:ANDROID")).assertIsSelected()

        press(KeyEvent.KEYCODE_BUTTON_A)
        assertCards("g1", "g5")
        compose.onNodeWithTag(artBookCardTag("g1")).assertIsSelected()
        // the Library grid isn't used
        compose.onNodeWithTag(HomeKeys.grid("g1")).assertDoesNotExist()
        // the focus stays on Art Book; Right walks the list
        compose.onNodeWithTag(ART_BOOK_FOCUS_KEY).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag(artBookCardTag("g5")).assertIsSelected()

        press(KeyEvent.KEYCODE_BUTTON_B)
        assertCards()
        compose.onNodeWithTag(artBookPanelTag("source:ANDROID")).assertIsSelected()
        compose.onNodeWithTag(ART_BOOK_FOCUS_KEY).assertIsFocused()
        assertEquals(HomeMode.ART_BOOK, shell.preferences.homeMode.value)

        // A again: the game it left
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(artBookCardTag("g5")).assertIsSelected()
        // Home closes the list on the same panel too
        compose.runOnUiThread { controller.goHome() }
        assertCards()
        compose.onNodeWithTag(artBookPanelTag("source:ANDROID")).assertIsSelected()
    }

    @Test
    fun shouldersChangeSystemWithoutLeavingTheList() {
        // Left wraps round to the last panel: Game Boy Advance
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag(artBookPanelTag("system:gba")).assertIsSelected()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertCards("g4")
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertCards("g3")
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertCards("g4")
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.onNodeWithTag(artBookPanelTag("system:gba")).assertIsSelected()
    }

    @Test
    fun movesInTheListAreHeardButNotPastItsEnd() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertCards("g1", "g5")
        fun heard(keyCode: Int): List<UiSound> {
            shell.sounds.played.clear()
            // past the move sound's spacing
            shell.now += 1_000
            press(keyCode)
            return shell.sounds.played.toList()
        }
        assertEquals(listOf(UiSound.MOVE), heard(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("the end of the list: silence", emptyList<UiSound>(), heard(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(listOf(UiSound.MOVE), heard(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(listOf(UiSound.MOVE), heard(KeyEvent.KEYCODE_BUTTON_R1))
        assertEquals(listOf(UiSound.BACK), heard(KeyEvent.KEYCODE_BUTTON_B))
    }

    @Test
    fun xOpensTheFocusedGamesDetails() {
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        press(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals(Destination.Details("g4"), controller.navigator.current.destination)
    }
}
