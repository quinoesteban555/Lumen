package dev.odinportal.lumen.home.launch

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.core.library.GameNativeInstallStore
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallEvidence
import dev.odinportal.lumen.core.library.InstallEvidenceSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.home.fakes.fakeGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each signal reaching the store: downloads (by title or by the install Lumen asked for), launches, pages seen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GameNativeDetectorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var now = 1_000L
    private val store by lazy { GameNativeInstallStore(java.io.File(temp.root, "installs.txt")) { now } }

    private fun steam(index: Int, title: String, appId: Int, state: InstallState = InstallState.UNKNOWN) =
        fakeGame(index, GameSource.GAMENATIVE).copy(
            title = title,
            installState = state,
            launchExtras = mapOf(Integrations.GAMENATIVE_EXTRA_APP_ID to "$appId", Integrations.GAMENATIVE_EXTRA_GAME_SOURCE to "STEAM"),
        )

    private val games = mutableListOf(steam(1, "Hades", 1145360), steam(2, "Portal 2", 620), fakeGame(3))
    private var serviceOn = true

    private val detector by lazy {
        GameNativeDetector(
            ApplicationProvider.getApplicationContext(),
            store,
            games = { games },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clock = { now },
            gameNativeInstalled = { true },
            serviceRunning = { serviceOn },
            io = Dispatchers.Unconfined,
        )
    }

    private fun verdict(appId: Int): InstallEvidence? = store.evidence()[appId]

    @Test
    fun onlyOwnedGameNativeSteamGamesAreCandidates() {
        assertEquals(listOf(GnCandidate(1145360, "Hades"), GnCandidate(620, "Portal 2")), detector.candidates())
    }

    @Test
    fun aFinishedDownloadIsMatchedByItsTitle() {
        detector.downloadFinished("HADES")
        assertEquals(InstallEvidence(true, InstallEvidenceSource.DOWNLOAD, 1_000), verdict(1145360))
    }

    @Test
    fun aDownloadGameNativeDoesntNameGoesToTheInstallLumenAskedFor() {
        detector.downloadFinished("your game")
        assertNull("no request: nothing to pin it on", verdict(620))
        detector.installRequested(games[1])
        detector.downloadFinished("your game")
        assertEquals(true, verdict(620)?.installed)
    }

    @Test
    fun launchesAndPagesSeenAreRecorded() {
        detector.launched(games[0])
        assertEquals(InstallEvidenceSource.LAUNCH, verdict(1145360)?.source)
        now += 1
        detector.sighted(listOf(GnSighting(620, false, GnSighting.Why.PAGE_INSTALL)))
        assertEquals(InstallEvidence(false, InstallEvidenceSource.SCREEN, 1_001), verdict(620))
        // another app's game is never recorded
        detector.launched(games[2])
        assertEquals(setOf(1145360, 620), store.evidence().keys)
    }

    @Test
    fun theFirstScanIsDueOnlyWhileGamesAreUnknownAndNotAfterItRan() {
        assertTrue(detector.autoScanDue())
        serviceOn = false
        assertFalse("Lumen's service is off", detector.autoScanDue())
        serviceOn = true
        store.recordScan(setOf(1145360), setOf(1145360, 620))
        assertFalse(detector.autoScanDue())
    }

    @Test
    fun failedScansAreRetriedRarelyAndAtMostThreeTimes() {
        store.scanAttempted(now)
        assertFalse("just tried", detector.autoScanDue())
        now += 7 * 60 * 60 * 1000L
        assertTrue(detector.autoScanDue())
        store.scanAttempted(now)
        store.scanAttempted(now)
        now += 7 * 60 * 60 * 1000L
        assertFalse(detector.autoScanDue())
    }

    @Test
    fun noScanWhenEveryGameIsKnown() {
        games.replaceAll { if (it.source == GameSource.GAMENATIVE) it.copy(installState = InstallState.INSTALLED) else it }
        assertFalse(detector.autoScanDue())
    }
}
