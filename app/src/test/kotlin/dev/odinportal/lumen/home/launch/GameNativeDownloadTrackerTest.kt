package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.home.launch.GameNativeDownloadTracker.Shown
import org.junit.Assert.assertEquals
import org.junit.Test

/** GameNative's download notification (`NotificationHelper.trackDownload`) as it changes, and what Lumen makes of it. */
class GameNativeDownloadTrackerTest {
    private val tracker = GameNativeDownloadTracker()
    private val steam = "0|app.gamenative|1|null|10123"
    private val summary = "0|app.gamenative|100|null|10123"

    private fun shown(text: String?, key: String = steam) = listOf(Shown(key, text))

    @Test
    fun reachingTheEndTurnsTheNotificationBackToConnected() {
        assertEquals(emptyList<String>(), tracker.update(shown("Downloading Hades · 12%")))
        assertEquals(emptyList<String>(), tracker.update(shown("Downloading Hades · 99%")))
        // GameNative shows its idle text at 100 %, never "100%"
        assertEquals(listOf("Hades"), tracker.update(shown("Connected")))
        assertEquals("only once", emptyList<String>(), tracker.update(shown("Connected")))
    }

    @Test
    fun theNotificationGoingAwayAfterTheLastPercentIsAFinishedDownload() {
        tracker.update(shown("Downloading Portal 2 · 99%"))
        assertEquals(listOf("Portal 2"), tracker.update(emptyList()))
    }

    @Test
    fun aPauseOrCancelPartWayIsNothing() {
        tracker.update(shown("Downloading Hades · 45%"))
        assertEquals(emptyList<String>(), tracker.update(shown("Download paused – waiting for Wi-Fi/LAN")))
        tracker.update(shown("Downloading Hades · 60%"))
        assertEquals(emptyList<String>(), tracker.update(emptyList()))
    }

    @Test
    fun theNextGameInTheSameNotificationFinishesTheLastOne() {
        tracker.update(shown("Downloading Hades · 99%"))
        assertEquals(listOf("Hades"), tracker.update(shown("Downloading Celeste · 0%")))
        tracker.update(shown("Downloading Celeste · 40%"))
        assertEquals(emptyList<String>(), tracker.update(shown("Downloading Hades · 1%")))
    }

    @Test
    fun theGroupSummaryRepeatingTheTextCountsOnce() {
        tracker.update(listOf(Shown(steam, "Downloading Hades · 99%"), Shown(summary, "Downloading Hades · 99%")))
        assertEquals(listOf("Hades"), tracker.update(listOf(Shown(steam, "Connected"), Shown(summary, "Connected"))))
    }

    @Test
    fun aLostListenerForgetsWhatItSaw() {
        tracker.update(shown("Downloading Hades · 99%"))
        tracker.reset()
        assertEquals(emptyList<String>(), tracker.update(shown("Connected")))
    }

    @Test
    fun parsesGameNativesProgressText() {
        assertEquals("Hades II" to 7, GameNativeDownloadTracker.progress("Downloading Hades II · 7%"))
        assertEquals(null, GameNativeDownloadTracker.progress("Syncing cloud saves…"))
    }
}
