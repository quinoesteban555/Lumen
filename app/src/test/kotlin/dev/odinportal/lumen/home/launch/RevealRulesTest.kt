package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.library.GameSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RevealRulesTest {
    // Seen on the device (GameNative, BALL x PIT and Brotato, 2026-12-05)
    private val syncDialog = WindowScan(fullScreen = false, progressBar = true, fullSurface = false, texts = 1, clickables = 0)
    private val library = WindowScan(fullScreen = true, progressBar = false, fullSurface = false, texts = 38, clickables = 27)
    private val splash = WindowScan(fullScreen = true, progressBar = false, fullSurface = false, texts = 3, clickables = 1)
    private val xServer = WindowScan(fullScreen = true, progressBar = false, fullSurface = false, texts = 0, clickables = 0)
    private val saveConflict = WindowScan(fullScreen = false, progressBar = false, fullSurface = false, texts = 4, clickables = 2)

    @Test
    fun gameNativeKeepsTheCoverThroughItsOwnScreensUntilTheXServerViewIsAlone() {
        val rule = RevealRules.forRunner(GameSource.GAMENATIVE, "app.gamenative")
        assertEquals(Look.LOADING, rule.look(syncDialog, 0))
        assertEquals(Look.LOADING, rule.look(library, 3_000))
        assertEquals(Look.LOADING, rule.look(splash, 3_100))
        assertEquals(Look.LOADING, rule.look(splash, 20_000))
        assertEquals(Look.READY, rule.look(xServer, 21_000))
    }

    @Test
    fun aGameNativeDialogWithButtonsNeedsThePlayer() {
        val rule = RevealRules.forRunner(GameSource.GAMENATIVE, "app.gamenative")
        assertEquals(Look.LOADING, rule.look(syncDialog, 0))
        assertEquals(Look.NEEDS_PLAYER, rule.look(saveConflict, 2_000))
    }

    @Test
    fun gameNativeStayingOnItsLibraryLeavesThePlayerToIt() {
        val rule = GameNativeReveal(libraryGraceMs = 8_000)
        assertEquals(Look.LOADING, rule.look(library, 1_000))
        assertEquals(Look.LOADING, rule.look(library, 8_999))
        assertEquals(Look.NEEDS_PLAYER, rule.look(library, 9_000))
    }

    @Test
    fun passingThroughTheLibraryRestartsItsGrace() {
        val rule = GameNativeReveal(libraryGraceMs = 8_000)
        assertEquals(Look.LOADING, rule.look(library, 0))
        assertEquals(Look.LOADING, rule.look(splash, 5_000))
        assertEquals(Look.LOADING, rule.look(library, 10_000))
        assertEquals(Look.LOADING, rule.look(library, 17_000))
    }

    @Test
    fun emulatorsAndAndroidGamesAreReadyWhenTheirWindowIsUp() {
        for (source in listOf(GameSource.EMULATION, GameSource.ANDROID_NATIVE, GameSource.DROIDDECK)) {
            assertEquals(Look.READY, RevealRules.forRunner(source, "com.retroarch.aarch64").look(xServer, 0))
        }
    }

    @Test
    fun moonlightWaitsForTheStreamSurface() {
        val rule = RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight")
        assertEquals(Look.LOADING, rule.look(library, 0))
        assertEquals(Look.NEEDS_PLAYER, rule.look(saveConflict, 0))
        assertTrue(rule.look(xServer.copy(fullSurface = true), 0) == Look.READY)
    }

    @Test
    fun moonlightsStreamViewIsReadyThoughItIsNotNamedASurface() {
        // Seen on the device (Moonlight 12.2, 2026-12-06): com.limelight.Game's surfaceView reads as android.view.View
        val stream = WindowScan(fullScreen = true, progressBar = false, fullSurface = false, texts = 0, clickables = 0)
        val connecting = WindowScan(fullScreen = false, progressBar = true, fullSurface = false, texts = 1, clickables = 0)
        val rule = RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight")
        assertEquals(Look.LOADING, rule.look(connecting, 0))
        assertEquals(Look.READY, rule.look(stream, 1_000))
        assertEquals(Look.LOADING, rule.look(stream.copy(progressBar = true), 1_000))
        assertEquals("its app list is not the stream", Look.LOADING, rule.look(library, 1_000))
    }
}
