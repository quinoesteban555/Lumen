package dev.odinportal.lumen.home.launch

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.odinportal.lumen.core.library.GameSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Whether the frame under the launch cover is the game's picture yet, per runner. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FramePictureTest {
    /** Near-black with a lit block over [columns] x [rows] of the 32 x 18 sample grid. */
    private fun frame(columns: Int, rows: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(16, 16, 16))
        canvas.drawRect(0f, 0f, columns * 10f, rows * 10f, Paint().apply { color = Color.rgb(200, 200, 200) })
        return bitmap
    }

    @Test
    fun aDarkDesktopStreamedByMoonlightIsAPicture() {
        // seen on the device (2026-12-06): a dark-themed Windows desktop had 32 of 576 samples lit, and the cover stayed 45 s
        val darkDesktop = frame(columns = 16, rows = 2)
        val moonlight = RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight").litShare
        assertTrue(GameScreenService.showsPicture(darkDesktop, moonlight))
        assertFalse("still black for the rest", GameScreenService.showsPicture(darkDesktop))
    }

    @Test
    fun aBlackStreamIsNotYetAPictureAndASplashLogoStaysBlackForOtherRunners() {
        val moonlight = RevealRules.forRunner(GameSource.MOONLIGHT, "com.limelight").litShare
        assertFalse(GameScreenService.showsPicture(frame(0, 0), moonlight))
        val splashLogo = frame(columns = 4, rows = 2)
        assertFalse(GameScreenService.showsPicture(splashLogo, RevealRules.forRunner(GameSource.GAMENATIVE, "app.gamenative").litShare))
        assertFalse(GameScreenService.showsPicture(splashLogo, RevealRules.forRunner(GameSource.EMULATION, "com.retroarch.aarch64").litShare))
        assertTrue(GameScreenService.showsPicture(frame(32, 18)))
    }

    @Test
    fun aStudioLogoOnBlackInGameNativesXServerViewIsTheGame() {
        // a game's intro (Cult of the Lamb's studio logos): 24 of 576 samples lit held the cover through it
        val studioLogo = frame(columns = 8, rows = 3)
        assertTrue(GameScreenService.showsPicture(studioLogo, RevealRules.forRunner(GameSource.GAMENATIVE, "app.gamenative").litShare))
        assertFalse(GameScreenService.showsPicture(studioLogo, RevealRules.forRunner(GameSource.EMULATION, "com.retroarch.aarch64").litShare))
    }
}
