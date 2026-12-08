package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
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

    private fun start() {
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
}
