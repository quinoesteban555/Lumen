package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.core.session.EndedSession
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.privileged.PackageRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * A game that quits by itself (its own Quit, RetroArch closing the content, GameNative finishing) loses Now playing and
 * its session ends; the player's own ways back to Lumen (Home, double-Home, Guide, recents) keep it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GameSelfExitTest {
    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private val game1 = fakeGame(1).copy(packageName = "pkg.one")
    private val gameNative = fakeGame(2, GameSource.GAMENATIVE).copy(packageName = Integrations.GAMENATIVE_PACKAGE)

    private val open = PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = false)
    private val quit = PackageRunState(hasTask = false, hasAppProcess = true, hasChildProcess = false)
    private val gameNativePlaying = PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = true)
    private val gameNativeLibrary = PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = false)

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(game1, gameNative), scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        // usage access says the game is still open, as it does after a game finishes its activity
        shell.processes.running["pkg.one"] = true
        shell.processes.running[Integrations.GAMENATIVE_PACKAGE] = true
        shell.sessionTracker.endedOnResume = emptyList()
    }

    @After
    fun tearDown() = scope.cancel()

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun launch(game: GameEntry = game1) {
        controller.launch(game)
        idle()
        controller.onLumenPaused()
        controller.onLumenStopped()
        shell.processes.clock += 60_000
    }

    /** Lumen in front again; [home]: brought by an intent (Home with Lumen as the home app, its icon, the Guide fade). */
    private fun back(home: Boolean = false) {
        if (home) controller.onLumenIntent()
        controller.onLumenResumed()
        idle()
    }

    private fun endsOnResume(game: GameEntry = game1) {
        // the tracker ends the open session with its time in front once Lumen says nothing runs
        shell.sessionTracker.endedOnResume = listOf(EndedSession(game.id, 420_000))
    }

    @Test
    fun aGameThatQuitByItselfIsNoLongerNowPlayingAndItsSessionEnds() {
        launch()
        endsOnResume()
        back()

        assertNull(controller.runningGameId)
        assertTrue("end" in shell.gamePause.calls)
        assertEquals("lumenResumed running=null", shell.sessionTracker.calls.last())
        assertEquals("g1", controller.sessionCard?.gameId)
        assertEquals(420_000L, controller.sessionCard?.playedMillis)
        assertNull(controller.notice)
    }

    @Test
    fun theServiceSeeingTheGameGoStraightToLumenIsASelfExit() {
        launch()
        shell.frontSignals.seen = GameDeparture(homeSent = false, leftTo = LeftTo.LUMEN)
        back()

        assertNull(controller.runningGameId)
    }

    @Test
    fun homeWithLumenAsTheHomeAppKeepsNowPlaying() {
        launch()
        back(home = true)
        idle(12_000)

        assertEquals("g1", controller.runningGameId)
        assertEquals(listOf("lumenResumed running=g1"), shell.sessionTracker.calls)
    }

    @Test
    fun doubleHomeOrGuideKeepsNowPlaying() {
        launch()
        shell.gamePause.mutablePaused.value = true
        back()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun aSingleHomeTheServiceSentKeepsNowPlaying() {
        launch()
        shell.frontSignals.seen = GameDeparture(homeSent = true, leftTo = LeftTo.LUMEN)
        back()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun recentsOrTheSystemLauncherBeforeLumenKeepsNowPlaying() {
        launch()
        shell.frontSignals.seen = GameDeparture(homeSent = false, leftTo = LeftTo.OTHER)
        back()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun comingBackFromAScreenLumenOpenedIsNotASelfExit() {
        launch()
        back(home = true)
        // Lumen opened Settings (usage access, an app's page) and the player came back
        controller.onLumenPaused()
        controller.onLumenResumed()
        idle()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun aGameTheServiceSawComeBackFromRecentsThatThenQuitsIsASelfExit() {
        launch()
        shell.gamePause.mutablePaused.value = true
        back()
        // paused behind Lumen; the player goes back to the game through recents (no Resume from Lumen)
        controller.onLumenPaused()
        shell.gamePause.mutablePaused.value = false
        shell.frontSignals.onGameShown()
        shell.frontSignals.seen = GameDeparture(homeSent = false, leftTo = LeftTo.LUMEN)
        // then quits from its own menu
        back()

        assertNull(controller.runningGameId)
    }

    @Test
    fun theGameShownWhileLumenIsInFrontChangesNothing() {
        launch()
        back(home = true)
        shell.frontSignals.onGameShown()
        controller.onLumenPaused()
        controller.onLumenResumed()
        idle()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun aPrivilegedLookThatSeesTheGameStillOpenOverridesTheGuess() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        back()

        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun aPrivilegedLookThatSeesNoTaskEndsTheGameEvenAfterHome() {
        launch()
        shell.processes.runStates["pkg.one"] = quit
        endsOnResume()
        back(home = true)

        assertNull(controller.runningGameId)
        assertEquals("g1", controller.sessionCard?.gameId)
    }

    @Test
    fun aGameThatQuitRightAfterItsLaunchSaysSoWhenTheBackendSawIt() {
        controller.launch(game1)
        idle()
        controller.onLumenPaused()
        shell.processes.clock += 3_000
        shell.processes.runStates["pkg.one"] = quit
        back()

        assertNull(controller.runningGameId)
        assertEquals("Game 1", controller.notice?.title)
    }

    @Test
    fun aAfterAGuessedEndBringsTheGameBackWithTheResumeIntent() {
        launch()
        back()
        assertNull(controller.runningGameId)

        controller.launch(game1)
        idle()

        // the clearing launch intent only once (the first launch): a wrong guess never reloads the game
        assertEquals(listOf(game1), shell.launcher.launched)
        assertEquals(listOf(game1), shell.launcher.resumed)
        assertEquals("g1", controller.runningGameId)
    }

    @Test
    fun aAfterAnEndTheBackendSawIsAnOrdinaryLaunch() {
        launch()
        shell.processes.runStates["pkg.one"] = quit
        back()

        controller.launch(game1)
        idle()

        assertEquals(listOf(game1, game1), shell.launcher.launched)
        assertTrue(shell.launcher.resumed.isEmpty())
    }

    @Test
    fun whileLumenIsInFrontTheBackendLooksEveryFewSecondsUntilTheGameEnds() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        back(home = true)
        idle(7_000)
        assertEquals("g1", controller.runningGameId)
        assertTrue(shell.processes.runStateReads.size >= 3)

        // it quit while paused behind Lumen, or was killed
        shell.processes.runStates["pkg.one"] = quit
        idle(5_000)
        assertNull(controller.runningGameId)
        assertEquals("ended g1", shell.sessionTracker.calls.last())
        assertEquals("g1", controller.sessionCard?.gameId)

        // nothing is running: no more looks
        val reads = shell.processes.runStateReads.size
        idle(20_000)
        assertEquals(reads, shell.processes.runStateReads.size)
    }

    @Test
    fun theLooksStopWhenLumenLeavesTheFront() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        back(home = true)
        idle(2_000)
        controller.onLumenPaused()
        val reads = shell.processes.runStateReads.size
        idle(20_000)

        assertEquals(reads, shell.processes.runStateReads.size)
    }

    @Test
    fun resumeOfAGameTheBackendSeesEndedPlaysItAgain() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        back(home = true)
        shell.processes.runStates["pkg.one"] = quit

        controller.launch(game1)
        idle()

        assertEquals("ended g1", shell.sessionTracker.calls.first { it.startsWith("ended") })
        assertEquals(listOf(game1), shell.launcher.resumed)
    }

    @Test
    fun closeGameOnAGameAlreadyGoneJustEndsIt() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        back(home = true)
        shell.processes.runStates["pkg.one"] = quit

        controller.closeRunningGame()
        idle()

        assertNull(controller.runningGameId)
        assertNull(controller.closingGame)
        assertNull(controller.notice)
        assertEquals("ended g1", shell.sessionTracker.calls.last())
    }

    @Test
    fun gameNativeOnItsWayToTheGameIsNotTakenForEnded() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        launch(gameNative)
        // Home during GameNative's sign-in or cloud sync
        back(home = true)
        idle(12_000)

        assertEquals("g2", controller.runningGameId)
    }

    @Test
    fun gameNativeBackOnItsLibraryAfterTheGameEndsIt() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativePlaying
        launch(gameNative)
        back(home = true)
        assertEquals("g2", controller.runningGameId)

        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        idle(2_000)
        assertEquals("one look on its library is not enough", "g2", controller.runningGameId)
        shell.processes.clock += 5_000
        idle(5_000)

        assertNull(controller.runningGameId)
    }

    @Test
    fun gameNativeFinishingBackToLumenEndsItThoughItsProcessStays() {
        launch(gameNative)
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = PackageRunState(hasTask = false, hasAppProcess = true, hasChildProcess = false)
        back(home = true)

        assertNull(controller.runningGameId)
    }

    @Test
    fun gameNativeGoingBackToItsLibraryWhileInFrontEndsItAndTheCardWaitsForLumen() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativePlaying
        launch(gameNative)
        back(home = true)
        // back to the game, then the game ends inside GameNative, which stays on its library
        controller.launch(gameNative)
        idle()
        controller.onLumenPaused()
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        shell.sessionTracker.playedWhenEnded = 900_000
        shell.frontSignals.onGameWindowChanged()
        idle(2_000)
        assertEquals("looked again before it counts", "g2", controller.runningGameId)
        shell.processes.clock += 5_000
        idle(4_000)

        assertNull(controller.runningGameId)
        assertEquals("ended g2", shell.sessionTracker.calls.last())
        assertNull(controller.sessionCard)

        back(home = true)
        assertEquals("g2", controller.sessionCard?.gameId)
        assertEquals(900_000L, controller.sessionCard?.playedMillis)
    }

    /**
     * Regression (user, 2026-12-05: "Couldn't start BALL x PIT / It closed as soon as it opened"): Lumen coming forward
     * while GameNative is still signing in, syncing or booting the game (its task there, none of the game's processes
     * yet) keeps the game Now playing, with no failure notice.
     */
    @Test
    fun lumenInFrontWhileGameNativeIsStillLaunchingKeepsTheGame() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        controller.launch(gameNative)
        idle()
        controller.onLumenPaused()
        shell.processes.clock += 3_000
        back()
        idle(12_000)

        assertEquals("g2", controller.runningGameId)
        assertNull(controller.notice)
    }

    /** GameNative's processes can all be gone for a moment between its steps: one look like that ends nothing. */
    @Test
    fun aMomentWithoutTheGamesProcessesBetweenGameNativesStepsEndsNothing() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativePlaying
        launch(gameNative)
        back(home = true)
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        idle(2_000)
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativePlaying
        shell.processes.clock += 5_000
        idle(5_000)
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        shell.processes.clock += 1_000
        idle(5_000)

        assertEquals("g2", controller.runningGameId)
    }

    /** A game that ends inside its runner right after the launch ended; it didn't fail to start (the runner stays open). */
    @Test
    fun gameNativeBackOnItsLibrarySoonAfterTheLaunchIsNoFailure() {
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativePlaying
        controller.launch(gameNative)
        idle()
        controller.onLumenPaused()
        shell.processes.clock += 1_000
        back(home = true)
        shell.processes.runStates[Integrations.GAMENATIVE_PACKAGE] = gameNativeLibrary
        idle(2_000)
        shell.processes.clock += 4_000
        idle(5_000)

        assertNull(controller.runningGameId)
        assertNull("no \"Couldn't start\"", controller.notice)
    }

    /** Without Shizuku, Lumen's own guess that GameNative closed is never a "Couldn't start". */
    @Test
    fun aGuessedEndRightAfterAGameNativeLaunchIsNoFailure() {
        controller.launch(gameNative)
        idle()
        controller.onLumenPaused()
        shell.processes.clock += 3_000
        back()

        assertNull(controller.runningGameId)
        assertNull(controller.notice)
    }

    @Test
    fun aWindowChangeOfAnOrdinaryGameDoesNotLook() {
        shell.processes.runStates["pkg.one"] = open
        launch()
        val reads = shell.processes.runStateReads.size
        shell.frontSignals.onGameWindowChanged()
        idle(2_000)

        assertEquals(reads, shell.processes.runStateReads.size)
    }
}
