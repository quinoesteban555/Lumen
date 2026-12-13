package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.home.launch.RevealGate.Next
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cover's reveal decision with made-up signals: looks, frames and the device's media sound. */
class RevealGateTest {
    private val gameNative = { RevealGate(RevealRules.forRunner(GameSource.GAMENATIVE, "app.gamenative")) }

    @Test
    fun gameSoundRevealsAGameNativeGameAtOnceThoughItsIntroIsDark() {
        // Cult of the Lamb: the X server view is up, the studio logos play on black with their music
        val gate = gameNative()
        gate.sound(false)
        assertEquals(Next.WAIT, gate.look(Look.LOADING, 0))
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 10_000))
        assertEquals(Next.WAIT, gate.frame(false))
        gate.sound(true)
        assertEquals(Next.GAME, gate.look(Look.READY, 10_150))
    }

    @Test
    fun soundBehindTheRunnersOwnScreensRevealsNothing() {
        val gate = gameNative()
        gate.sound(false)
        gate.sound(true)
        assertEquals(Next.WAIT, gate.look(Look.LOADING, 1_000))
    }

    @Test
    fun soundAlreadyPlayingWhenTheLaunchStartedIsNotTheGame() {
        // the player's music, or Lumen's own launch sound, never goes quiet: only the picture or the cap reveal
        val gate = gameNative()
        gate.sound(true)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 0))
        gate.sound(true)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 1_000))
    }

    @Test
    fun soundThatStopsAndStartsAgainCounts() {
        val gate = gameNative()
        gate.sound(true)
        gate.sound(false)
        gate.sound(true)
        assertEquals(Next.GAME, gate.look(Look.READY, 0))
    }

    @Test
    fun aSilentGameIsRevealedAFewSecondsAfterItsWindowIsUp() {
        val gate = gameNative()
        gate.sound(false)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 20_000))
        assertEquals(Next.WAIT, gate.frame(false))
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 20_000 + RevealRule.READY_CAP_MS - 1))
        assertEquals(Next.GAME, gate.look(Look.READY, 20_000 + RevealRule.READY_CAP_MS))
    }

    @Test
    fun theCapCountsFromTheLastTimeTheWindowCameUp() {
        val gate = gameNative()
        gate.sound(false)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 0))
        assertEquals(Next.WAIT, gate.look(Look.LOADING, 5_000))
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 7_000))
        assertEquals(Next.GAME, gate.look(Look.READY, 7_000 + RevealRule.READY_CAP_MS))
    }

    @Test
    fun twoPicturesInARowRevealAndABlackFrameStartsOver() {
        val gate = gameNative()
        gate.sound(false)
        gate.look(Look.READY, 0)
        assertEquals(Next.WAIT, gate.frame(true))
        assertEquals(Next.WAIT, gate.frame(false))
        assertEquals(Next.WAIT, gate.frame(true))
        assertEquals(Next.GAME, gate.frame(true))
    }

    @Test
    fun aFrameThatCannotBeLookedAtLeavesTheWindowToDecide() {
        val gate = gameNative()
        gate.look(Look.READY, 0)
        assertEquals(Next.GAME, gate.frame(null))
    }

    @Test
    fun aDialogNeedsThePlayer() {
        assertEquals(Next.PLAYER_NEEDED, gameNative().look(Look.NEEDS_PLAYER, 0))
    }

    @Test
    fun aBlackMoonlightStreamWaitsForItsPictureNotItsSound() {
        val gate = RevealGate(RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight"))
        gate.sound(false)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 0))
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 60_000))
        // Moonlight's audio opens as the stream connects
        gate.sound(true)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 60_150))
    }

    /** The PC's still desktop while Steam starts the game is no game: only a moving picture reveals the stream. */
    @Test
    fun aStillMoonlightPictureWaitsForMotion() {
        val gate = RevealGate(RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight"))
        gate.sound(false)
        assertEquals(Next.LOOK_AT_FRAME, gate.look(Look.READY, 0))
        assertEquals(Next.WAIT, gate.frame(true, null))
        repeat(5) { assertEquals(Next.WAIT, gate.frame(true, false)) }
        // the game's window: its loading screen moves
        assertEquals(Next.WAIT, gate.frame(true, true))
        assertEquals(Next.GAME, gate.frame(true, true))
    }

    @Test
    fun aStillMoonlightPictureIsShownAfterAWhile() {
        val gate = RevealGate(RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight"))
        gate.look(Look.READY, 0)
        repeat(RevealGate.STILL_PICTURES_CAP - 1) { assertEquals(Next.WAIT, gate.frame(true, false)) }
        assertEquals(Next.GAME, gate.frame(true, false))
    }

    @Test
    fun otherRunnersNeedNoMotion() {
        val gate = RevealGate(RevealRules.forRunner(GameSource.ANDROID_NATIVE, "com.example.game"))
        gate.look(Look.READY, 0)
        assertEquals(Next.WAIT, gate.frame(true, false))
        assertEquals(Next.GAME, gate.frame(true, false))
    }

    /** Measured on the device's stream of a Windows 11 desktop (dark taskbar) and of Detroit's loading screen. */
    @Test
    fun aDesktopsTaskbarIsToldFromAGamesPicture() {
        val edge = IntArray(64) { 23 }
        val icons = IntArray(64) { i -> if ((i in 24..40 && i % 3 == 0) || i == 60) 120 else 23 }
        val desktopAbove = IntArray(64) { 0 }
        assertEquals(true, GameScreenService.looksLikeTaskbar(edge, icons, desktopAbove))
        // Detroit: one flat colour to the bottom, no icons
        val game = IntArray(64) { 65 }
        assertEquals(false, GameScreenService.looksLikeTaskbar(game, game, IntArray(64) { 90 }))
        // Detroit's loading screen: its credit line at the bottom left, nothing at the right
        val credit = IntArray(64) { i -> if (i in 1..12 && i % 2 == 0) 160 else 65 }
        assertEquals(false, GameScreenService.looksLikeTaskbar(IntArray(64) { 65 }, credit, IntArray(64) { 90 }))
        // a black loading screen: flat, but nothing in it
        val black = IntArray(64) { 0 }
        assertEquals(false, GameScreenService.looksLikeTaskbar(black, black, black))
        // a picture to the edge: not flat
        assertEquals(false, GameScreenService.looksLikeTaskbar(IntArray(64) { it * 3 }, icons, desktopAbove))
    }

    @Test
    fun aPointerOrAClockIsNoMotion() {
        val still = IntArray(32 * 18) { 80 }
        val pointer = still.copyOf().also { it[100] = 250; it[101] = 250 }
        val loading = still.copyOf().also { grid -> (0 until 60).forEach { grid[200 + it] = 200 } }
        assertEquals(false, GameScreenService.moved(still, pointer))
        assertEquals(true, GameScreenService.moved(still, loading))
    }

    @Test
    fun emulatorsAndAndroidGamesRevealOnSoundAndAfterTheCapToo() {
        for (source in listOf(GameSource.EMULATION, GameSource.ANDROID_NATIVE, GameSource.DROIDDECK)) {
            val rule = RevealRules.forRunner(source, "com.retroarch.aarch64")
            val silent = RevealGate(rule).apply { sound(false) }
            assertEquals(Next.LOOK_AT_FRAME, silent.look(rule.look(WindowScan(true, false, false, 0, 0), 0), 0))
            assertEquals(Next.GAME, silent.look(Look.READY, RevealRule.READY_CAP_MS))
            val loud = RevealGate(rule).apply { sound(false); sound(true) }
            assertEquals(Next.GAME, loud.look(Look.READY, 0))
        }
    }
}
