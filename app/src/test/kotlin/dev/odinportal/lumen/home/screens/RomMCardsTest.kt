package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.romm.RomMApi
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.ui.GameView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The RomM tab draws its platforms and games as Spotlight's cards (user, 2026-12-07), the other tabs Lumen's tiles. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class RomMCardsTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private var router: InputRouter? = null

    private fun remote(index: Int, system: String) = fakeGame(index, GameSource.EMULATION).copy(
        launchExtras = mapOf(Emulation.EXTRA_SYSTEM to system, RomMApi.EXTRA_ROM_ID to "$index"),
        installState = InstallState.NOT_INSTALLED,
    )

    private val games = listOf(fakeGame(1, GameSource.ANDROID_NATIVE), remote(2, "snes"), remote(3, "ps2"), remote(4, "ps2"))

    private fun start(games: List<dev.odinportal.lumen.core.library.GameEntry> = this.games) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shell = FakeShell(games = games, scope = scope)
        shell.preferences.setHomeMode(HomeMode.LIBRARY)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false }).also { it.sink = controller }
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        router?.reset()
        if (::scope.isInitialized) scope.cancel()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            val active = checkNotNull(router)
            active.onKeyDown(keyCode)
            active.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    @Test
    fun theRomMTabsPlatformsAndGamesAreCards() {
        start()
        // All: Lumen's own tiles
        compose.onNodeWithTag(libraryCardTag(HomeKeys.grid("g1")), useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag(HomeKeys.tab(SourceTab.ROMM), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(libraryCardTag(HomeKeys.shelf("snes")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(libraryCardTag(HomeKeys.shelf("ps2")), useUnmergedTree = true).assertExists()

        press(KeyEvent.KEYCODE_BUTTON_R2) // Platforms -> SNES
        compose.onNodeWithTag(libraryCardTag(HomeKeys.grid("g2")), useUnmergedTree = true).assertExists()
    }

    @Test
    fun cardsKeepTheirArtBrightWhereTilesDimAGameNotOnTheDevice() {
        val notHere = GameView(remote(2, "snes"), null)
        assertTrue(libraryTileDimmed(notHere, dimNotInstalled = true, card = false))
        assertFalse(libraryTileDimmed(notHere, dimNotInstalled = true, card = true))
        assertFalse(libraryTileDimmed(GameView(fakeGame(1), null), dimNotInstalled = true, card = false))
    }

    @Test
    fun aMadeUpCoverIsntNamedTwice() {
        // the made-up cover prints the name large; the focused caption leaves it out (user, 2026-12-08)
        assertFalse(libraryCaptionShowsTitle(GameView(remote(2, "x360"), null)))
        val cover = "romm:/assets/romm/resources/roms/1/2/cover/big.png"
        val withArt = remote(3, "x360")
        val meta = dev.odinportal.lumen.core.metadata.GameMetadata(gameId = withArt.id, coverUri = cover, squareUri = cover)
        assertTrue(libraryCaptionShowsTitle(GameView(withArt, meta)))
    }

    @Test
    fun aTappedLetterSelectsItsFirstGameEvenOffScreen() {
        // user, 2026-12-08: a tap on G scrolled to the Gs but the game before stayed selected
        val many = (10 until 50).map { remote(it, "snes").copy(title = "Alpha $it") }
        val zelda = remote(60, "snes").copy(title = "Zelda")
        start(many + zelda)
        compose.onNodeWithTag(HomeKeys.tab(SourceTab.ROMM), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_R2) // Platforms -> SNES
        compose.onNodeWithTag(HomeKeys.rail('Z'), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(libraryCardTag(HomeKeys.grid(zelda.id)), useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun r3FromAGameDownALettersRowsLeavesTheGridWhereItIs() {
        // user, 2026-12-08: R3 on an I game a few rows down jumped to the first I game
        val alphas = (10 until 50).map { remote(it, "snes").copy(title = "Alpha $it") }
        start(alphas + remote(60, "snes").copy(title = "Zelda"))
        compose.onNodeWithTag(HomeKeys.tab(SourceTab.ROMM), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_R2) // Platforms -> SNES
        repeat(4) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        val deep = alphas[20]
        val tile = libraryCardTag(HomeKeys.grid(deep.id))
        compose.onNodeWithTag(tile, useUnmergedTree = true).assertIsFocused()

        press(KeyEvent.KEYCODE_BUTTON_THUMBR)
        compose.onNodeWithTag(HomeKeys.rail('A'), useUnmergedTree = true).assertIsFocused()
        compose.onNodeWithTag(tile, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(libraryCardTag(HomeKeys.grid(alphas.first().id)), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun r3BrowsesTheLettersAPicksOneAndBGoesBack() {
        // user, 2026-12-08: R3 to the rail, the stick through the letters, A to go there, B back to the game before
        val alphas = (10 until 50).map { remote(it, "snes").copy(title = "Alpha $it") }
        val mario = remote(55, "snes").copy(title = "Mario")
        val zelda = remote(60, "snes").copy(title = "Zelda")
        start(alphas + mario + zelda)
        compose.onNodeWithTag(HomeKeys.tab(SourceTab.ROMM), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_R2) // Platforms -> SNES
        val first = libraryCardTag(HomeKeys.grid(alphas.first().id))
        compose.onNodeWithTag(first, useUnmergedTree = true).assertIsFocused()

        press(KeyEvent.KEYCODE_BUTTON_THUMBR)
        compose.onNodeWithTag(HomeKeys.rail('A'), useUnmergedTree = true).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag(HomeKeys.rail('Z'), useUnmergedTree = true).assertIsFocused()
        // B: back to the game focus came from
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.waitForIdle()
        compose.onNodeWithTag(first, useUnmergedTree = true).assertIsFocused()

        // A: the letter's first game
        press(KeyEvent.KEYCODE_BUTTON_THUMBR)
        press(KeyEvent.KEYCODE_DPAD_DOWN) // M
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.waitForIdle()
        compose.onNodeWithTag(libraryCardTag(HomeKeys.grid(mario.id)), useUnmergedTree = true).assertIsFocused()
    }
}
