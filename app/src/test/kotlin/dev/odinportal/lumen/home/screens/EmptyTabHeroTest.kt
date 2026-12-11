package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.pchost.FoundHost
import dev.odinportal.lumen.core.pchost.HostAddress
import dev.odinportal.lumen.core.pchost.PcHostState
import dev.odinportal.lumen.core.pchost.PcHostSummary
import dev.odinportal.lumen.home.fakes.FakePcHosts
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.FakeSourceApps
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The empty Moonlight tab sets up PC streaming itself; the empty GameNative tab's Steam code stays compact. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class EmptyTabHeroTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private var router: InputRouter? = null
    private val hosts = FakePcHosts()

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        router?.reset()
        scope.cancel()
    }

    private fun start(installed: Set<GameSource>) {
        shell = FakeShell(games = listOf(fakeGame(1)), scope = scope, sourceApps = FakeSourceApps(installed), pcHosts = hosts)
        shell.preferences.setHomeMode(HomeMode.SHELF)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false }).also { it.sink = controller }
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            val active = checkNotNull(router) { "start() first" }
            active.onKeyDown(keyCode)
            active.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    /** Tabs: Android, All, Moonlight. */
    private fun openMoonlightTab() {
        start(setOf(GameSource.MOONLIGHT))
        press(KeyEvent.KEYCODE_BUTTON_R1)
    }

    private val current get() = controller.navigator.current.destination

    @Test
    fun noPcFoundYetSearchesAndASetsUpPcStreaming() {
        openMoonlightTab()
        assertTrue("the network is searched while the tab is shown", hosts.discovering)
        compose.onNodeWithText("Play your PC games here").assertExists()
        compose.onNodeWithTag(PC_HERO_CARD_TAG).assertExists()
        compose.onNodeWithTag(HomeKeys.EMPTY_ACTION).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.PcStreaming, current)
        // the PC streaming screen searches now; leaving it to the tab keeps the tab searching
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(Destination.Home, current)
        assertTrue("still searching back on the tab", hosts.discovering)
    }

    @Test
    fun aPcFoundOnTheNetworkIsNamedAndASignsInToIt() {
        hosts.foundFlow.value = listOf(FoundHost("tonky", HostAddress("192.168.1.20")))
        openMoonlightTab()
        compose.onNodeWithText("Found tonky").assertExists()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.PcStreamingLogin("192.168.1.20", "tonky"), current)
    }

    @Test
    fun aPcWithoutGamesOffersToAddTheSteamGamesAndNothingIsSearched() {
        hosts.stateFlow.value = PcHostState(loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = false), reachable = true, games = 0)
        openMoonlightTab()
        compose.runOnUiThread { shell.steam.state.value = dev.odinportal.lumen.core.steam.SteamAccountState.SignedIn("player", "7656", gameCount = 3) }
        compose.waitForIdle()
        assertFalse("nothing searched once a PC is set up", hosts.discovering)
        compose.onNodeWithText("No games on tonky yet").assertExists()
        assertTrue(compose.onAllNodesWithText("Add installed games").fetchSemanticsNodes().isNotEmpty())
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(true), hosts.steamSwitches)
        assertEquals(Destination.Home, current)
    }

    /** The PC's Steam client wasn't found: the reason is the body and A tries again. */
    @Test
    fun steamClosedOnThePcSaysSoAndATriesAgain() {
        hosts.stateFlow.value = PcHostState(
            loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = true), reachable = true, games = 0,
            steam = dev.odinportal.lumen.core.pchost.SteamAddState(0, 0, 0, running = false, error = "Open Steam on tonky to add its games."),
        )
        openMoonlightTab()
        compose.runOnUiThread { shell.steam.state.value = dev.odinportal.lumen.core.steam.SteamAccountState.SignedIn("player", "7656", gameCount = 3) }
        compose.waitForIdle()
        compose.onNodeWithText("Open Steam on tonky to add its games.").assertExists()
        assertTrue(compose.onAllNodesWithText("Add installed games").fetchSemanticsNodes().isNotEmpty())
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(true), hosts.steamSwitches)
    }

    @Test
    fun addingTheSteamGamesShowsHowFarItGot() {
        hosts.stateFlow.value = PcHostState(
            loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = true), reachable = true, games = 0,
            steam = dev.odinportal.lumen.core.pchost.SteamAddState(3, 12, 3, running = true),
        )
        openMoonlightTab()
        compose.onNodeWithText("Adding installed games to tonky").assertExists()
        compose.onNodeWithText("3 of 12").assertExists()
    }

    @Test
    fun afterTheSteamGamesWereTriedSyncNowIsOffered() {
        hosts.stateFlow.value = PcHostState(
            loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = true), reachable = true, games = 0,
            steam = dev.odinportal.lumen.core.pchost.SteamAddState(0, 0, 0, running = false),
        )
        openMoonlightTab()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, hosts.syncs)
    }

    @Test
    fun anOfflinePcSaysSo() {
        hosts.stateFlow.value = PcHostState(loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = false), reachable = false)
        openMoonlightTab()
        compose.onNodeWithText("tonky is offline").assertExists()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, hosts.syncs)
    }

    /** The empty GameNative tab's code: at most a third of the screen's height (360 px on the device's 1080). */
    @Test
    fun theSteamCodeOnAnEmptyTabIsCompact() {
        start(setOf(GameSource.GAMENATIVE))
        // tabs: GameNative, All, Android
        press(KeyEvent.KEYCODE_BUTTON_L1)
        compose.onNodeWithText("Add your Steam games").assertExists()
        val code = compose.onNodeWithTag(SteamSignInKeys.QR).fetchSemanticsNode()
        val screen = compose.onRoot().fetchSemanticsNode().size
        assertTrue("code ${code.size.width} px on a ${screen.height} px screen", code.size.width <= screen.height / 3)
        assertEquals(code.size.width, code.size.height)
        compose.onNodeWithText("Steam Guard > Scan a QR code").assertExists()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRoot() = onNode(androidx.compose.ui.test.isRoot())

    /** Lumen signed out of Steam: A goes to the Steam sign-in (and turns the adding on) instead of doing nothing. */
    @Test
    fun signedOutOfSteamTheButtonGoesToTheSignIn() {
        openMoonlightTab()
        val action = moonlightSetup(
            controller,
            PcHostState(loaded = true, host = PcHostSummary("tonky", "192.168.1.20", "uuid", autoAddSteam = false), reachable = true, games = 0),
            emptyList(),
            steamSignedIn = false,
        )
        assertEquals("Sign in to Steam", action.label)
        compose.runOnUiThread { action.run?.invoke() }
        compose.waitForIdle()
        assertEquals(listOf(true), hosts.steamSwitches)
        assertEquals(Destination.SteamSignIn, current)
    }

    /** One action: shown once, in the bottom bar, not again as a pill in the middle; A still does it. */
    @Test
    fun aSingleActionIsOnlyInTheBottomBar() {
        openMoonlightTab()
        assertEquals(1, compose.onAllNodesWithText("Set up").fetchSemanticsNodes().size)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.PcStreaming, current)
    }
}
