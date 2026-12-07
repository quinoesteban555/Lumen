package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import dev.odinportal.lumen.core.metadata.GameMetadata
import dev.odinportal.lumen.core.settings.LibrarySettings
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Collection's trailer box (Selene's `LibraryStage`): a move fades the video out over 250 ms instead of cutting it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class LibraryTrailerTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var shell: FakeShell

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // (only g1 has a trailer: moving on to g2 leaves nothing playing)
        val trailers = mapOf("g1" to GameMetadata(gameId = "g1", trailers = listOf(Trailer("Trailer", null, "https://example.test/g1.mpd", null, null))))
        shell = FakeShell(
            games = (1..4).map { fakeGame(it) },
            scope = scope,
            metadata = FakeMetadataRepository(trailers),
            trailerPolicy = TrailerPolicy(delayMillis = 0L),
            trailerPlayers = FakeTrailerPlayers(autoFirstFrame = true),
        )
        shell.preferences.setHomeMode(HomeMode.SHELF)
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

    private fun boxes(): Int = compose.onAllNodesWithTag(LIBRARY_TRAILER_TAG).fetchSemanticsNodes().size

    @Test
    fun aMoveFadesTheTrailerOutInsteadOfCuttingIt() {
        compose.onNodeWithTag("cover:g1").assertIsFocused()
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals("g1's trailer plays in its box", 1, boxes())

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            router.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT)
            router.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        val shown = (1..30).map {
            compose.mainClock.advanceTimeBy(16)
            boxes()
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("cover:g2").assertIsFocused()
        assertTrue("the box stays while the video fades (250 ms): $shown", shown.take(12).all { it == 1 })
        assertEquals("then it goes: $shown", 0, shown.last())
    }

    /** Settings > Library > Trailers off: no trailer plays over the Collection, and turning it off stops the one playing. */
    @Test
    fun withLibraryTrailersOffNoTrailerPlays() {
        compose.onNodeWithTag("cover:g1").assertIsFocused()
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals(1, boxes())

        compose.runOnUiThread { shell.settings.state.value = shell.settings.state.value.copy(library = LibrarySettings(trailers = false)) }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        assertEquals("turned off: the playing trailer goes", 0, boxes())
        compose.onNodeWithTag("cover:g1").assertIsFocused()
    }
}
