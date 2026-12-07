package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import dev.odinportal.lumen.core.settings.MediaConsent
import dev.odinportal.lumen.core.settings.MediaDownloads
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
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

/** Selene's dialog (`DialogLook`): the dim covers the whole screen from its first frame; only the card rises and grows. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class DialogMotionTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var controller: ShellController
    private lateinit var shell: FakeShell

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = scope)
        // (already answered: the home doesn't ask on its own)
        shell.mediaStorage.state.value = MediaDownloads(consent = MediaConsent.NOT_NOW)
        shell.settings.state.value = shell.settings.state.value.copy(reducedMotion = false)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        compose.setContent { LumenShell(controller, systemReducedMotion = false) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() = scope.cancel()

    private fun bounds(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    @Test
    fun theDimCoversTheScreenWhileTheCardRisesIntoPlace() {
        assertTrue(compose.onAllNodesWithTag(DIALOG_TAG).fetchSemanticsNodes().isEmpty())
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { controller.askMediaDownloads(unasked = false) }
        val dims = mutableListOf<androidx.compose.ui.geometry.Rect>()
        val cardTops = mutableListOf<Float>()
        repeat(8) {
            compose.mainClock.advanceTimeBy(16)
            bounds(DIALOG_TAG)?.let { dims += it }
            bounds(DIALOG_CARD_TAG)?.let { cardTops += it.top }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val restDim = bounds(DIALOG_TAG)!!
        val restTop = bounds(DIALOG_CARD_TAG)!!.top
        assertTrue("the dialog showed during the frames", dims.isNotEmpty() && cardTops.isNotEmpty())
        dims.forEach { assertEquals("the dim is never scaled: $it vs $restDim", restDim, it) }
        assertTrue("the card rises into place: $cardTops -> $restTop", cardTops.first() > restTop + 2f)
        cardTops.zipWithNext().forEach { (a, b) -> assertTrue("only rising: $cardTops", b <= a + 0.5f) }
        assertTrue("no overshoot: $cardTops", cardTops.all { it >= restTop - 0.5f })
    }

    /** An answer fades the card out where it is ([ModalMotion]): no sinking, scaling or drifting toward a corner. */
    @Test
    fun answeringFadesTheCardOutInPlace() {
        compose.runOnUiThread { controller.askMediaDownloads(unasked = false) }
        compose.waitForIdle()
        val rest = bounds(DIALOG_CARD_TAG)!!
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { controller.tapDialogAnswer(false) }
        val during = mutableListOf<androidx.compose.ui.geometry.Rect>()
        repeat(14) {
            compose.mainClock.advanceTimeBy(16)
            bounds(DIALOG_CARD_TAG)?.let { during += it }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("the card was still fading for a few frames", during.size >= 3)
        during.forEach { assertEquals("the card stays put while it fades: $it vs $rest", rest, it) }
        assertTrue("then it is gone", bounds(DIALOG_CARD_TAG) == null)
    }
}
