package dev.odinportal.lumen.home.screens

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.allowHardware
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.metadata.GameMetadata
import dev.odinportal.lumen.core.session.PlayActivity
import dev.odinportal.lumen.core.session.SessionFacts
import dev.odinportal.lumen.home.fakes.FakeMetadataRepository
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import java.io.File
import java.nio.file.Files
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
import org.robolectric.annotation.GraphicsMode

/**
 * Activity at the device's 1920 x 1080 with real text measuring: no week chart, the focused game's panel clear of the
 * numbers at the left and of the covers below whatever game is focused, its logo in place of its name when it has one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w840dp-h480dp-land-369dpi")
class ActivityLayoutTest {
    private companion object {
        const val COVER_ZOOM = 1.06f
    }

    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var dir: File

    private val now = System.currentTimeMillis()
    private val minute = 60_000L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("activity").toFile()
        val context = ApplicationProvider.getApplicationContext<Application>()
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(context).allowHardware(false).build())
    }

    @After
    fun tearDown() {
        if (::router.isInitialized) router.reset()
        if (::scope.isInitialized) scope.cancel()
        dir.deleteRecursively()
    }

    private fun logoFile(): String {
        val file = File(dir, "logo.png")
        val bitmap = Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return "file:///" + file.absolutePath.replace(File.separatorChar, '/').trimStart('/')
    }

    private fun game(id: String, title: String, played: Long) = GameEntry(
        id = id,
        title = title,
        packageName = "",
        component = null,
        source = GameSource.ANDROID_NATIVE,
        lastPlayedAtMillis = if (played > 0) now - minute else null,
        totalPlayMillis = played,
        installState = InstallState.INSTALLED,
    )

    private fun start() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val games = listOf(
            game("genshin", "Genshin Impact", 26 * minute),
            game("hsr", "Honkai: Star Rail", 25 * minute),
            game("long", "The Extraordinarily Long-Named Adventures of a Squirrel in the Forest of Nuts", 17 * minute),
            game("unplayed", "Still Waiting", 0L),
        )
        val genres = listOf("Role-playing (RPG)", "Turn-based strategy (TBS)", "Adventure")
        val metadata = mapOf(
            "genshin" to GameMetadata("genshin", genres = genres, releaseDate = "2020-09-28", logoUri = logoFile()),
            "hsr" to GameMetadata("hsr", genres = genres, releaseDate = "2023-04-26"),
            "long" to GameMetadata("long", genres = listOf("Hack and slash/Beat 'em up", "Platform"), releaseDate = "2019-01-01"),
        )
        val facts = mapOf(
            "genshin" to SessionFacts(9, 12 * minute, 3 * minute),
            "hsr" to SessionFacts(12, 24 * minute, 2 * minute),
            "long" to SessionFacts(1, 17 * minute, 17 * minute),
        )
        val activity = PlayActivity(
            weekMillis = listOf(0L, 0L, 0L, 30 * minute, 40 * minute, 17 * minute, 0L),
            streakDays = 3,
            monthByGame = mapOf("genshin" to 26 * minute, "hsr" to 25 * minute, "long" to 17 * minute),
            lastMonthMillis = 0L,
            facts = facts,
        )
        val shell = FakeShell(games = games, scope = scope, metadata = FakeMetadataRepository(metadata), activity = activity)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent {
            val density = LocalDensity.current
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.requiredSize(with(density) { 1920.toDp() }, with(density) { 1080.toDp() }).testTag("activity:root")) {
                    LumenShell(controller, systemReducedMotion = true)
                }
            }
        }
        compose.runOnUiThread { controller.navigate(Destination.Activity) }
        settle()
    }

    private fun settle() {
        repeat(4) {
            compose.waitForIdle()
            Thread.sleep(50)
        }
        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        settle()
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** The top of the covers in [row] (the focused row, at the top of the page). */
    private fun coversTop(row: Int): Float {
        val covers = SemanticsMatcher("a cover of row $row") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("$ACTIVITY_COVER_TAG:$row:") == true }
        val nodes = compose.onAllNodes(covers, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        return nodes.minOf { it.boundsInRoot.top }
    }

    private fun inPanel(text: String) = compose.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ACTIVITY_PANEL_TAG)), useUnmergedTree = true)
        .fetchSemanticsNodes().size

    /** Keeps what was checked in `app/build/screenshots/` for a look (as [dev.odinportal.lumen.home.screenshots.ScreenshotTest] does). */
    private fun shot(name: String) {
        val bitmap = compose.onNodeWithTag("activity:root").captureToImage().asAndroidBitmap()
        File("build/screenshots").mkdirs()
        File("build/screenshots/activity-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertPanelClear(game: String, row: Int = 0) {
        shot(game.takeWhile { it.isLetter() }.lowercase())
        val panel = bounds(ACTIVITY_PANEL_TAG)
        val stats = bounds(ACTIVITY_STATS_TAG)
        val coversTop = coversTop(row)
        // (a focused cover grows 6 % and has its ring 5 outside: about 16 px above its top; then some air)
        assertTrue("$game: the panel ($panel) ends well above the covers ($coversTop)", panel.bottom <= coversTop - 28f)
        assertTrue("$game: the panel ($panel) starts right of the numbers ($stats)", panel.left >= stats.right + 24f)
    }

    /** QA 2026-12-05: the focused first cover's ring (5 out, a 3 stroke and its glow, zoomed 6 %) sits inside its strip's clip. */
    @Test
    fun theFirstCoversRingIsInsideItsStrip() {
        start()
        val cover = compose.onNodeWithTag("$ACTIVITY_COVER_TAG:0:0", useUnmergedTree = true).fetchSemanticsNode()
        val strip = compose.onNodeWithTag("$ACTIVITY_STRIP_TAG:0", useUnmergedTree = true).fetchSemanticsNode()
        val perSu = cover.size.width / 174f
        val ring = cover.size.width * (COVER_ZOOM - 1f) / 2f + (5f + 3f + 3f) * COVER_ZOOM * perSu
        val room = cover.positionInRoot.x - strip.positionInRoot.x
        assertTrue("room left of the first cover $room px, its ring needs $ring px", room >= ring)
    }

    @Test
    fun thereIsNoWeekChart() {
        start()
        assertEquals(0, compose.onAllNodesWithText("IN A ROW", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("NOTHING YET", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun thePanelStaysClearOfTheNumbersAndTheCoversForEveryGame() {
        start()
        assertPanelClear("Genshin Impact (logo)")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Right moves the panel to the next game", 1, inPanel("Honkai: Star Rail"))
        assertEquals(1, inPanel("Last played today  ·  12 sessions  ·  longest 24m"))
        assertEquals("genres without their short forms, and the year out of the date", 1, inPanel("Role-playing  ·  Turn-based strategy  ·  2023"))
        assertPanelClear("Honkai: Star Rail (name, genres)")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(1, inPanel("Extraordinarily"))
        assertPanelClear("a name on two lines")
    }

    @Test
    fun theLogoTakesThePlaceOfTheName() {
        start()
        assertEquals("Genshin Impact has a logo", 0, inPanel("Genshin Impact"))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Honkai: Star Rail has none: its name", 1, inPanel("Honkai: Star Rail"))
    }

    @Test
    fun theRowsStillMoveTheFocus() {
        start()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        // Most played starts on the most played game too; Right goes to the second
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(1, inPanel("#2 MOST PLAYED"))
        assertPanelClear("Most played, second game", row = 1)
    }

    /** QA 2026-12-05: the last row ("Still waiting") focused sits whole above the hint bar, not cut by it. */
    @Test
    fun theLastRowFocusedIsWholeAboveTheHintBar() {
        start()
        repeat(4) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        val covers = SemanticsMatcher("a cover") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("$ACTIVITY_COVER_TAG:") == true }
        val lastRow = compose.onAllNodes(covers, useUnmergedTree = true).fetchSemanticsNodes()
            .maxOf { it.config[SemanticsProperties.TestTag].split(':')[2].toInt() }
        val cover = compose.onNodeWithTag("$ACTIVITY_COVER_TAG:$lastRow:0", useUnmergedTree = true).fetchSemanticsNode()
        val bottom = cover.positionInRoot.y + cover.size.height
        val hints = compose.onNodeWithTag(dev.odinportal.lumen.home.ui.hintTag(dev.odinportal.lumen.home.input.InputAction.CONFIRM), useUnmergedTree = true)
            .fetchSemanticsNode().positionInRoot.y
        shot("last-row")
        assertTrue("the focused cover (bottom $bottom) ends above the hints ($hints)", bottom <= hints)
        assertTrue("its top ($cover) is on screen", cover.positionInRoot.y >= 0f)
    }
}
