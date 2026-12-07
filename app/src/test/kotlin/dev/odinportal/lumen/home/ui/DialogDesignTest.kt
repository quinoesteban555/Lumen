package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import dev.odinportal.lumen.core.metadata.IngestState
import dev.odinportal.lumen.core.settings.MediaConsent
import dev.odinportal.lumen.core.settings.MediaDownloads
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.NoticeKind
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.ShellDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The question card and the notice (user, 2026-12-05: "improve the design"): which answer is focused and what each press
 * does, and the layout rules: nothing clipped however long the title, equal answers, capped line counts, no word left
 * alone on a last line, a notice as wide as its text and clear of the download card. Real text layout (native graphics).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w840dp-h480dp-land-369dpi")
class DialogDesignTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private var answered: Boolean? = null

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = scope)
        // (already answered: the home doesn't ask on its own)
        shell.mediaStorage.state.value = MediaDownloads(consent = MediaConsent.NOT_NOW)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() = scope.cancel()

    private fun ask(title: String = "Remove Game 1?", body: String = "The game stays installed.", warning: Boolean = true, yes: String = "Remove") {
        compose.runOnUiThread {
            controller.openDialog(
                ShellDialog(
                    icon = LumenIcon.DELETE,
                    title = title,
                    body = body,
                    yesLabel = yes,
                    noLabel = "Keep it",
                    warning = warning,
                    widthSu = ShellDialog.WIDTH,
                    onYes = { answered = true },
                    onNo = { answered = false },
                ),
            )
        }
        compose.waitForIdle()
    }

    private fun press(action: InputAction) {
        compose.runOnUiThread { controller.onAction(action, isRepeat = false) }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun layout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        return results.single()
    }

    @Test
    fun theSafeAnswerIsFocusedFirstAndLeftRightMoveBetweenTheAnswers() {
        ask()
        compose.onNodeWithTag(DIALOG_NO_TAG).assertIsSelected()
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsNotSelected()
        press(InputAction.RIGHT)
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsSelected()
        compose.onNodeWithTag(DIALOG_NO_TAG).assertIsNotSelected()
        press(InputAction.RIGHT) // already on the last answer: stays
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsSelected()
        press(InputAction.LEFT)
        compose.onNodeWithTag(DIALOG_NO_TAG).assertIsSelected()
        assertNull("moving never answers", answered)
    }

    @Test
    fun aAnswersTheFocusedAnswer() {
        ask()
        press(InputAction.RIGHT)
        press(InputAction.CONFIRM)
        assertEquals(true, answered)
        assertNull(controller.dialog)
        compose.onNodeWithTag(DIALOG_TAG).assertDoesNotExist()
    }

    @Test
    fun bAnswersSafelyEvenWithYesFocused() {
        ask()
        press(InputAction.RIGHT)
        press(InputAction.BACK)
        assertEquals(false, answered)
        assertNull(controller.dialog)
    }

    @Test
    fun homeAnswersAsB() {
        ask()
        press(InputAction.RIGHT)
        compose.runOnUiThread { controller.goHome() }
        compose.waitForIdle()
        assertEquals(false, answered)
        assertNull(controller.dialog)
    }

    @Test
    fun aTapOnAnAnswerAnswersIt() {
        ask()
        compose.onNodeWithTag(DIALOG_YES_TAG).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(true, answered)
    }

    @Test
    fun upAndDownMoveBetweenTheSwitchesAndTheAnswers() {
        compose.runOnUiThread { controller.askMediaDownloads(unasked = false) }
        compose.waitForIdle()
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsSelected() // Download is where it starts
        press(InputAction.UP)
        compose.onNodeWithTag(DIALOG_SWITCH_TAG + 1).assertIsSelected()
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsNotSelected()
        compose.onNodeWithTag(DIALOG_NO_TAG).assertIsNotSelected()
        press(InputAction.UP)
        compose.onNodeWithTag(DIALOG_SWITCH_TAG + 0).assertIsSelected()
        compose.onNodeWithTag(DIALOG_SWITCH_TAG + 1).assertIsNotSelected()
        press(InputAction.CONFIRM)
        assertFalse("A toggles the focused switch", controller.dialog!!.switches[0].checked)
        press(InputAction.LEFT) // Left/Right only move between the answers
        compose.onNodeWithTag(DIALOG_SWITCH_TAG + 0).assertIsSelected()
        press(InputAction.DOWN)
        press(InputAction.DOWN)
        compose.onNodeWithTag(DIALOG_YES_TAG).assertIsSelected()
    }

    @Test
    fun aLongTitleWrapsInsideTheCardAndNothingIsClipped() {
        ask(
            title = "Remove The Legend of Heroes: Trails through Daybreak II Deluxe Edition and every one of its downloadable extras?",
            body = "The game stays installed.",
        )
        val card = bounds(DIALOG_CARD_TAG)
        val title = bounds(DIALOG_TITLE_TAG)
        val body = bounds(DIALOG_BODY_TAG)
        val no = bounds(DIALOG_NO_TAG)
        val yes = bounds(DIALOG_YES_TAG)
        val titleLayout = layout(DIALOG_TITLE_TAG)
        assertEquals("capped at three lines", DIALOG_TITLE_MAX_LINES, titleLayout.lineCount)
        assertEquals("the node is as tall as its lines", titleLayout.size.height.toFloat(), title.height, 1f)
        listOf(title, body, no, yes).forEach { assertTrue("$it inside the card $card", card.contains(it)) }
        assertTrue("title above the line", title.bottom <= body.top)
        assertTrue("line above the answers", body.bottom <= no.top)
    }

    @Test
    fun theAnswersAreEqualAndSpanTheCard() {
        ask(yes = "Remove everything from this device")
        val card = bounds(DIALOG_CARD_TAG)
        val no = bounds(DIALOG_NO_TAG)
        val yes = bounds(DIALOG_YES_TAG)
        // (laid-out sizes: the focused answer is drawn 3 % larger)
        val noSize = compose.onNodeWithTag(DIALOG_NO_TAG).fetchSemanticsNode().size
        val yesSize = compose.onNodeWithTag(DIALOG_YES_TAG).fetchSemanticsNode().size
        assertEquals("equal height", noSize.height, yesSize.height)
        assertEquals("equal width (to a rounding pixel)", noSize.width.toFloat(), yesSize.width.toFloat(), 1f)
        assertEquals("level", no.center.y, yes.center.y, 0.5f)
        assertTrue("the safe answer on the left", no.right < yes.left)
        assertTrue("together they span most of the card", yes.right - no.left > card.width * 0.85f)
    }

    @Test
    fun aLongLineIsCappedAtFourLines() {
        ask(
            body = "Its playtime, favourites and screenshots stay in Activity and Captures, and a library update may bring the game " +
                "back later. Lumen does not touch the game's own files or saves, so nothing in the game itself is lost when it " +
                "goes, and you can add it again whenever you like from the source it came from.",
        )
        val body = layout(DIALOG_BODY_TAG)
        assertEquals(DIALOG_BODY_MAX_LINES, body.lineCount)
        assertTrue("ellipsised, not cut off", body.hasVisualOverflow || body.isLineEllipsized(DIALOG_BODY_MAX_LINES - 1))
        assertTrue(bounds(DIALOG_CARD_TAG).contains(bounds(DIALOG_BODY_TAG)))
    }

    @Test
    fun noWordIsLeftAloneOnTheLastLine() {
        val bodies = listOf(
            "It leaves your library. The game itself stays installed, with its saves and settings.",
            "Android asks once more before it restarts, and anything unsaved in a game is lost.",
            "Covers, backgrounds, logos and screenshots from Steam and IGDB, a few megabytes per game.",
        )
        bodies.forEach { text ->
            ask(body = text)
            val body = layout(DIALOG_BODY_TAG)
            if (body.lineCount >= 2) {
                val widths = (0 until body.lineCount).map { body.getLineRight(it) - body.getLineLeft(it) }
                assertTrue("\"$text\" ends on a short line: $widths", widths.last() >= widths.max() * 0.4f)
            }
            press(InputAction.BACK)
        }
    }

    @Test
    fun aNoticeHasNoAppLabel() {
        compose.runOnUiThread { controller.showNotice("BALL x PIT", "Couldn't start") }
        compose.waitForIdle()
        compose.onNodeWithText("Lumen").assertDoesNotExist()
        compose.onNodeWithText("Couldn't start").assertExists()
    }

    /** User, 2026-12-07 ("too much text", the PS5's): one line each; later as long as the PS5's bar, under half the screen. */
    @Test
    fun aNoticeIsCompactWithOneLineEach() {
        compose.runOnUiThread {
            controller.showNotice(
                "A game with a long name",
                "Your settings are saved and Lumen uses them from the next time it opens.",
                NoticeKind.DONE,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Your settings are saved", substring = true).assertExists()
        val long = bounds(NOTICE_TAG)
        // user, 2026-12-07: never cut off with "…"; a long line wraps to a second one instead
        assertTrue("the message wraps, at most two lines", layout(NOTICE_BODY_TAG).lineCount <= 2)
        layout(NOTICE_BODY_TAG).let { assertTrue("the message is whole", !it.isLineEllipsized(it.lineCount - 1)) }
        layout(NOTICE_TITLE_TAG).let { assertTrue("the title is whole", !it.isLineEllipsized(it.lineCount - 1)) }
        val root = compose.onRoot().fetchSemanticsNode().size
        assertTrue("narrow: ${long.width} of ${root.width}", long.width < root.width * 0.45f)
    }

    /** User, 2026-12-07: two notices overlapped. A second one waits; only one is ever drawn. */
    @Test
    fun twoNoticesNeverOverlap() {
        compose.runOnUiThread {
            controller.showNotice("Portal 2", "Updated", NoticeKind.DONE)
            controller.showNotice("SteamGridDB", "Square art needs a key", NoticeKind.INFO)
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(NOTICE_TAG).assertCountEquals(1)
        compose.onNodeWithText("Portal 2").assertExists()
        compose.onNodeWithText("SteamGridDB").assertDoesNotExist()
        assertEquals(listOf("SteamGridDB"), controller.queuedNotices.map { it.title })
    }

    /** User, 2026-12-07 (PS5's): with a body, the title is a small dim line above it and the body is the message. */
    @Test
    fun aNoticeShowsItsTitleSmallAboveTheMessage() {
        compose.runOnUiThread { controller.showNotice("Portal 2", "Updated", NoticeKind.DONE) }
        compose.waitForIdle()
        val title = bounds(NOTICE_TITLE_TAG)
        val message = bounds(NOTICE_BODY_TAG)
        assertTrue("the title sits above the message: $title, $message", title.bottom <= message.top + 1f)
        assertTrue("the title is the smaller line", title.height < message.height)
    }

    @Test
    fun aNoticeWithoutABodyShowsItsTitleAsTheMessage() {
        compose.runOnUiThread { controller.showNotice("PIN set", "", NoticeKind.DONE) }
        compose.waitForIdle()
        compose.onNodeWithTag(NOTICE_BODY_TAG).assertDoesNotExist()
        assertEquals(1, layout(NOTICE_TITLE_TAG).lineCount)
    }

    /** User, 2026-12-07 (PS5's): a notice about a game shows the game's own picture in place of the kind's mark. */
    @Test
    fun aNoticeAboutAGameShowsItsPicture() {
        val art = java.io.File.createTempFile("tile", ".png").apply { deleteOnExit() }.absolutePath
        compose.runOnUiThread { controller.showNotice("Portal 2", "Updated", NoticeKind.DONE, art = art) }
        compose.waitForIdle()
        assertEquals(art, controller.notice?.art)
        compose.onNodeWithTag(NOTICE_TITLE_TAG).assertExists()
    }

    /** QA 2026-12-05: a question's hints were drawn under its dim and looked greyed out; they come after it, on top. */
    @Test
    fun aQuestionsHintsAreDrawnOverItsDim() {
        ask()
        val tags = compose.onAllNodes(
            androidx.compose.ui.test.SemanticsMatcher("tagged") {
                it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } != null
            },
        ).fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }
        val dim = tags.indexOf(DIALOG_TAG)
        val hint = tags.indexOfFirst { it.startsWith("hint:") }
        assertTrue("the dim ($dim) and a hint ($hint) show: $tags", dim >= 0 && hint >= 0)
        assertTrue("the hints come after the dim: $tags", hint > dim)
    }

    private fun hintRects(): List<Rect> = compose.onAllNodes(
        androidx.compose.ui.test.SemanticsMatcher("a hint") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.startsWith("hint:") == true
        },
    ).fetchSemanticsNodes().map { it.boundsInRoot }

    /**
     * User, 2026-12-06: a notice sits top right like the other cards. 2026-12-07 ("two notifications showing up"): one
     * at a time; with the download card up, the notice takes its place and the card steps aside until it has gone.
     */
    @Test
    fun aNoticeSitsTopRightInTheDownloadCardsPlace() {
        compose.runOnUiThread { controller.showNotice("Couldn't load Steam art", "Steam didn't answer.") }
        compose.waitForIdle()
        val alone = bounds(NOTICE_TAG)
        val root = compose.onRoot().fetchSemanticsNode().size
        assertTrue("top half: $alone", alone.bottom < root.height / 2f)
        assertTrue("right side: $alone", alone.right > root.width * 0.9f && alone.left > root.width / 2f)
        shell.mediaStorage.state.value = MediaDownloads(consent = MediaConsent.ALLOWED)
        shell.metadata.ingest.value = IngestState.Running(done = 1, total = 4, currentTitle = "Game 1")
        compose.waitForIdle()
        compose.onNodeWithTag(DOWNLOAD_CARD_TAG).assertDoesNotExist()
        assertEquals("in the same place", alone.top, bounds(NOTICE_TAG).top, 0.5f)
    }

    private fun Rect.contains(other: Rect): Boolean =
        other.left >= left - 0.5f && other.top >= top - 0.5f && other.right <= right + 0.5f && other.bottom <= bottom + 0.5f
}
