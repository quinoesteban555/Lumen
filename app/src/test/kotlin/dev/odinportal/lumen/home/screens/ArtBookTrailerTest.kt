package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import dev.odinportal.lumen.core.metadata.GameMetadata
import dev.odinportal.lumen.core.metadata.Trailer
import dev.odinportal.lumen.home.fakes.FakeMetadataRepository
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.FakeTrailerPlayers
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.media.TrailerPolicy
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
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

/** Art Book's game list: the resting game's trailer comes in behind the list, after the Trailer delay, and goes on a move. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ArtBookTrailerTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var shell: FakeShell

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // only g1 has a trailer
        val trailers = mapOf("g1" to GameMetadata(gameId = "g1", trailers = listOf(Trailer("Trailer", null, "https://example.test/g1.mpd", null, null))))
        shell = FakeShell(
            games = (1..3).map { fakeGame(it) },
            scope = scope,
            metadata = FakeMetadataRepository(trailers),
            trailerPolicy = TrailerPolicy(delayMillis = 0L),
            trailerPlayers = FakeTrailerPlayers(autoFirstFrame = true),
        )
        shell.preferences.setHomeMode(HomeMode.ART_BOOK)
        shell.settings.state.value = shell.settings.state.value.copy(reducedMotion = false)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { shell.preferences.swapConfirmBack.value })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = false) }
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

    private fun trailers(): Int = compose.onAllNodesWithTag(ART_BOOK_TRAILER_TAG).fetchSemanticsNodes().size

    @Test
    fun theRestingGamesTrailerPlaysBehindTheListAndGoesOnAMove() {
        compose.onNodeWithTag(artBookPanelTag("all")).assertIsSelected()
        assertEquals("none on the carousel", 0, trailers())
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(artBookCardTag("g1")).assertIsSelected()
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals("g1's trailer plays behind the list", 1, trailers())

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.onNodeWithTag(artBookCardTag("g2")).assertIsSelected()
        assertEquals("g2 has none: the trailer went", 0, trailers())

        // back: it plays again; B closes the list and the trailer with it
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals(1, trailers())
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals(0, trailers())
    }
}
