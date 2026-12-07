package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.settings.TextSize
import dev.odinportal.lumen.core.settings.UiSize
import dev.odinportal.lumen.core.steam.GameAchievement
import dev.odinportal.lumen.core.steam.GameAchievements
import dev.odinportal.lumen.core.steam.SteamAccountState
import dev.odinportal.lumen.core.steam.SteamAchievementInfo
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.FakeSteamAccount
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/** Selene's hub list scroll and her PeekScroller fade. */
class AchievementsHubRulesTest {
    @Test
    fun theHubListStaysPutWhileTheFocusIsClearOfTheEdges() {
        // 726 tall: rows 0..3 end above the foot band (616), row 4 (528..652) reaches into it
        (0..3).forEach { assertEquals("row $it", 0f, hubListOffset(0f, it, 10), 0.01f) }
        assertEquals(36f, hubListOffset(0f, 4, 10), 0.01f)
    }

    @Test
    fun theHubListNeverScrollsPastItsEnds() {
        // ten rows: 1320 of content, 594 to scroll
        assertEquals(594f, hubListOffset(0f, 9, 10), 0.01f)
        assertEquals(0f, hubListOffset(500f, 0, 10), 0.01f)
        // five rows fit (660 < 726): never scrolls
        (0..4).forEach { assertEquals(0f, hubListOffset(0f, it, 5), 0.01f) }
        assertEquals(0f, hubListOffset(0f, 0, 0), 0.01f)
    }

    @Test
    fun goingUpTheHubListKeepsSixtySixAboveTheFocus() {
        assertEquals(396f - 66f, hubListOffset(594f, 3, 10), 0.01f)
    }

    @Test
    fun theHubOffsetIsStableOnceSettled() {
        var offset = 0f
        for (focus in (0 until 30) + (29 downTo 0)) {
            offset = hubListOffset(offset, focus, 30)
            assertEquals("focus $focus", offset, hubListOffset(offset, focus, 30), 0.001f)
            val top = focus * HUB_ROW_PITCH - offset
            assertTrue("focus $focus is in sight", top >= 0f && top + HUB_ROW_HEIGHT <= HUB_LIST_HEIGHT)
        }
    }

    @Test
    fun aListAtBothEndsIsSolid() {
        assertTrue(peekFadeStops(726f, 110f, above = false, below = false).all { it.second == 1f })
    }

    @Test
    fun moreRowsBelowFadeTheFootOverTheBand() {
        val stops = peekFadeStops(726f, 110f, above = false, below = true)
        assertEquals(1f, stops.first().second)
        assertEquals(0f, stops.last().second)
        assertEquals(1f - 110f / 726f, stops[3].first, 1e-5f)
        assertEquals(0x70 / 255f, stops[4].second, 1e-5f)
        assertTrue("offsets ascend", stops.zipWithNext().all { (a, b) -> a.first <= b.first })
    }

    @Test
    fun moreRowsAboveFadeTheTopOverPointSixBand() {
        val stops = peekFadeStops(726f, 110f, above = true, below = false)
        assertEquals(0f, stops.first().second)
        assertEquals(66f / 726f, stops[2].first, 1e-5f)
        assertEquals(1f, stops.last().second)
        // a short list caps the bands (top 30 %, foot 45 %)
        val short = peekFadeStops(100f, 110f, above = true, below = true)
        assertEquals(0.3f, short[2].first, 1e-5f)
        assertEquals(0.55f, short[3].first, 1e-5f)
    }
}

/** The hub on screen, at the default and at the largest UI and text sizes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class AchievementsHubScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private var scope: CoroutineScope? = null
    private lateinit var router: InputRouter
    private lateinit var controller: ShellController

    private val persona = fakeGame(1, GameSource.GAMENATIVE).copy(id = "gamenative:STEAM:1687950", title = "Persona 5 Royal")
    private val detroit = fakeGame(2, GameSource.GAMENATIVE).copy(id = "gamenative:STEAM:1222140", title = "Detroit: Become Human")

    private fun achievement(name: String, percent: Double, unlocked: Boolean) =
        GameAchievement(SteamAchievementInfo(name, name, "Words about $name", null, null, false, percent), unlocked, 0L)

    @After
    fun tearDown() {
        if (scope != null) router.reset()
        scope?.cancel()
    }

    private fun start(achievements: (Int) -> GameAchievements, large: Boolean, destination: Destination) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { this.scope = it }
        val steam = FakeSteamAccount(SteamAccountState.SignedIn("p", "1", 1))
        steam.achievementsFor = { achievements(it) }
        val shell = FakeShell(games = listOf(persona, detroit), scope = scope, steam = steam)
        if (large) shell.settings.state.value = shell.settings.state.value.copy(uiSize = UiSize.LARGE, textSize = TextSize.P150)
        shell.preferences.setHomeMode(HomeMode.SHELF)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        controller.navigate(destination)
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteractionsProvider.bounds(text: String, substring: Boolean = false): Rect =
        onNodeWithText(text, substring = substring).fetchSemanticsNode().boundsInRoot

    private fun waitFor(text: String, substring: Boolean = false) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    // ---- the hub: Selene's five figures, and the focus as before ----

    // (playerKnown false: the unlocks are taken as given, without the seen-store file, whose rename over an existing file
    // fails on a Windows test host)
    private fun hubSets(): (Int) -> GameAchievements = { appId ->
        if (appId == 1687950) {
            // every one unlocked: a platinum, two gold, a silver
            GameAchievements(listOf(achievement("g1", 3.0, true), achievement("g2", 2.0, true), achievement("s", 10.0, true)), playerKnown = false, playerError = null)
        } else {
            GameAchievements(List(4) { achievement("b$it", 50.0, true) } + achievement("left", 50.0, false), playerKnown = false, playerError = null)
        }
    }

    private fun assertTheHubHeader(large: Boolean) {
        start(hubSets(), large, Destination.AchievementsHub)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("$HUB_ROW_TAG${detroit.id}").fetchSemanticsNodes().isNotEmpty() }
        val list = compose.bounds("Your games")
        listOf("EARNED" to "7", "PLATINUM" to "1", "GOLD" to "2", "SILVER" to "1", "BRONZE" to "4").forEach { (label, value) ->
            val under = compose.bounds(label)
            assertTrue("$label sits above the list", under.bottom <= list.top)
            val figures = compose.onAllNodesWithText(value).fetchSemanticsNodes().map { it.boundsInRoot }
                .filter { it.bottom <= under.top + 1f && it.bottom >= under.top - under.height * 3 }
            assertTrue(
                "$label has its figure $value over it (figures $figures, label $under)",
                figures.any { abs(it.center.x - under.center.x) <= it.height },
            )
        }
        assertTrue("no earned-of-total figure", compose.onAllNodesWithText(" / ", substring = true).fetchSemanticsNodes().isEmpty())
        // the order at the right above the list, Y as Order in the hints
        compose.onNodeWithText(HubSort.LAST_UNLOCKED.label).assertExists()
        compose.onNodeWithText("Order").assertExists()
    }

    @Test
    fun theHubHeaderShowsSelenesFiveFigures() = assertTheHubHeader(large = false)

    @Test
    fun atTheLargestSizesTheHubHeaderStillShowsThem() = assertTheHubHeader(large = true)

    @Test
    fun unlocksSteamWouldNotGiveAreExplainedInsteadOfShownAtZero() {
        // device 2026-12-06: Steam refused to renew the sign-in, and every game read 0% with 0 earned
        val expired = "Your Steam sign-in expired. Sign out, then sign in again. (Steam didn't renew the sign-in: HTTP 200 (eresult 15))"
        start(
            { GameAchievements(listOf(achievement("a", 50.0, false), achievement("b", 5.0, false)), playerKnown = false, playerError = expired) },
            large = false,
            Destination.AchievementsHub,
        )
        waitFor("Your unlocks couldn't be read: Your Steam sign-in expired", substring = true)
        val status = compose.onAllNodesWithTag(HUB_STATUS_TAG).fetchSemanticsNodes().single()
        assertTrue("the whole reason fits on screen", status.positionInRoot.x + status.size.width <= compose.onRoot().fetchSemanticsNode().size.width)
        listOf(persona, detroit).forEach {
            assertTrue("no 0% row for ${it.title}", compose.onAllNodesWithTag("$HUB_ROW_TAG${it.id}").fetchSemanticsNodes().isEmpty())
        }
        assertTrue("no totals", compose.onAllNodesWithText("EARNED").fetchSemanticsNodes().isEmpty())
        assertTrue("not called empty", compose.onAllNodesWithText("None of your Steam games", substring = true).fetchSemanticsNodes().isEmpty())
    }

    private fun assertTheWholeSentenceFits(message: String, large: Boolean) {
        start(
            { GameAchievements(listOf(achievement("a", 50.0, false)), playerKnown = false, playerError = message) },
            large = large,
            Destination.AchievementsHub,
        )
        waitFor(message)
        compose.onAllNodesWithText("Your unlocks couldn't be read", substring = true).fetchSemanticsNodes().let { assertTrue("no lead-in", it.isEmpty()) }
        val status = compose.onAllNodesWithTag(HUB_STATUS_TAG).fetchSemanticsNodes().single()
        val root = compose.onRoot().fetchSemanticsNode().size
        assertTrue("it fits across", status.positionInRoot.x + status.size.width <= root.width)
        assertTrue("it fits down", status.positionInRoot.y + status.size.height <= root.height)
        assertTrue("no 0% rows", compose.onAllNodesWithTag("$HUB_ROW_TAG${persona.id}").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aRefusedRenewalAsksToSignInAgain() =
        assertTheWholeSentenceFits(dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN, large = false)

    @Test
    fun aRefusedRenewalStillFitsAtTheLargestSizes() =
        assertTheWholeSentenceFits(dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN, large = true)

    @Test
    fun aRefusalIsNotKeptAsReadSoTheNextVisitAsksAgain() {
        var refused = true
        val sets = hubSets()
        start(
            { appId ->
                if (refused) {
                    GameAchievements(listOf(achievement("a", 50.0, false)), playerKnown = false, playerError = dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN)
                } else {
                    sets(appId)
                }
            },
            large = false,
            Destination.AchievementsHub,
        )
        waitFor(dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN)
        compose.waitUntil(5_000) { !controller.achievementsHub.state.value.running }
        assertEquals(0L, controller.achievementsHub.state.value.loadedAt)

        refused = false
        compose.runOnUiThread { controller.achievementsHub.load() }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("$HUB_ROW_TAG${persona.id}").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aPrivateProfileSaysHowToFixIt() =
        assertTheWholeSentenceFits(dev.odinportal.lumen.core.steam.SteamPlayerErrors.PRIVATE_PROFILE, large = false)

    @Test
    fun aGameWhoseUnlocksWereRefusedIsLeftOutWhileTheOthersShow() {
        start(
            { appId ->
                if (appId == 1687950) {
                    GameAchievements(listOf(achievement("won", 50.0, true)), playerKnown = false, playerError = null)
                } else {
                    GameAchievements(listOf(achievement("a", 50.0, false)), playerKnown = false, playerError = "HTTP 500")
                }
            },
            large = false,
            Destination.AchievementsHub,
        )
        waitFor("Your unlocks couldn't be read: HTTP 500")
        assertEquals(1, compose.onAllNodesWithTag("$HUB_ROW_TAG${persona.id}").fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodesWithTag("$HUB_ROW_TAG${detroit.id}").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theHubFocusMovesDownAndOpensThatGame() {
        start(hubSets(), large = false, Destination.AchievementsHub)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("$HUB_ROW_TAG${detroit.id}").fetchSemanticsNodes().isNotEmpty() }
        // the complete game first (Last unlocked: no times yet, then the share)
        val first = compose.onAllNodesWithTag("$HUB_ROW_TAG${persona.id}").fetchSemanticsNodes().single().boundsInRoot
        val second = compose.onAllNodesWithTag("$HUB_ROW_TAG${detroit.id}").fetchSemanticsNodes().single().boundsInRoot
        assertTrue("rows in order and apart", second.top >= first.bottom)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN) // (the last row: stays)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.Achievements(detroit.id), controller.navigator.current.destination)
    }
}
