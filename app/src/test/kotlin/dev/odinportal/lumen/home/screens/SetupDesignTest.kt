package dev.odinportal.lumen.home.screens

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.home.images.AppIcons
import dev.odinportal.lumen.home.theme.LumenScale
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The setup cards' real app icons with their fallback, the row's fit inside the screen, and the empty tabs' QR size. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SetupDesignTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        AppIcons.clear()
    }

    private fun installFakeApp(pkg: String) {
        val packages = shadowOf(context.packageManager)
        packages.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = ApplicationInfo().apply { packageName = pkg } })
        packages.setApplicationIcon(pkg, AdaptiveIconDrawable(ColorDrawable(0xFF7C4DFF.toInt()), ColorDrawable(android.graphics.Color.TRANSPARENT)))
    }

    private fun item(pkg: String?) = SetupItem(
        key = "gamenative",
        title = "GameNative",
        icon = SetupIcon.GAMENATIVE,
        about = "",
        ready = false,
        optional = false,
        readyWord = "Connected",
        missingWord = "Not exporting yet",
        action = "Open GameNative",
        run = {},
        iconPackage = pkg,
    )

    @Test
    fun anInstalledAppIsDrawnFromItsOwnIconInFullColour() {
        installFakeApp(Integrations.GAMENATIVE_PACKAGE)
        val tile = AppIcons.load(context, Integrations.GAMENATIVE_PACKAGE)
        assertNotNull(tile)
        val pixels = IntArray(tile!!.width * tile.height)
        tile.readPixels(pixels)
        // the adaptive icon's background colour fills the tile's corner
        assertEquals(0xFF7C4DFF.toInt(), pixels[0])

        compose.setContent { LumenTheme(dev.odinportal.lumen.core.settings.UiSettings(), reducedMotion = true) { SetupIconTile(item(Integrations.GAMENATIVE_PACKAGE), 64f) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTagCount(SETUP_APP_ICON_TAG) == 1 }
        compose.onNodeWithTag(SETUP_GLYPH_TAG).assertDoesNotExist()
    }

    @Test
    fun aMissingAppFallsBackToLumensGlyph() {
        assertNull(AppIcons.load(context, "not.installed.app"))
        compose.setContent { LumenTheme(dev.odinportal.lumen.core.settings.UiSettings(), reducedMotion = true) { SetupIconTile(item("not.installed.app"), 64f) } }
        compose.waitForIdle()
        compose.onNodeWithTag(SETUP_GLYPH_TAG).assertExists()
        compose.onNodeWithTag(SETUP_APP_ICON_TAG).assertDoesNotExist()
    }

    /** At 1080p (and every canvas the form factors cover) five cards, the focused one grown, stay inside the margins. */
    @Test
    fun fiveCardsFitInsideTheMarginsWithTheFocusedOneGrown() {
        val canvases = listOf(
            LumenScale.from(1920, 1080, 2.3f, 1.25f, 1f),
            LumenScale.from(1280, 720, 2f, 1.25f, 1f),
            LumenScale.from(1280, 960, 2.7f, 1.25f, 1f),
            LumenScale.from(1240, 1080, 2.6f, 1.41f, 1f),
            LumenScale.from(1334, 750, 2f, 1.5f, 1f),
        )
        for (scale in canvases) {
            for (count in 3..5) {
                val fit = setupRowFit(count, scale)
                val row = count * fit.cardSu + (count - 1) * fit.gapSu
                val grown = row + fit.cardSu * 0.06f
                val margin = scale.byWidth(40f, 80f)
                assertTrue("$count cards on ${scale.viewWidthSu} su: $grown > ${scale.viewWidthSu - 2 * margin}", grown <= scale.viewWidthSu - 2 * margin + 0.01f)
            }
        }
        // the device keeps near full-size cards
        assertTrue(setupRowFit(5, LumenScale.from(1920, 1080, 2.3f, 1.25f, 1f)).cardSu >= 240f)
    }

    /** The empty tab's code is about a third of the old plate: 300-360 px on the device, the sign-in screen's under 480. */
    @Test
    fun theQrCardIsCompactOnASixInchScreen() {
        val odin = LumenScale.from(1920, 1080, 2.3f, 1.25f, 1f)
        val inline = odin.px(signInFit(odin, inline = true).qr)
        assertTrue("inline code card $inline px", inline in 300f..360f)
        val screen = odin.px(signInFit(odin).qr)
        assertTrue("sign-in code card $screen px", screen in 300f..480f)
        // whole pixels per module and at least a 2-module quiet zone either side
        val modules = 29
        val code = qrCodePx(inline, modules)
        assertEquals(0, code % modules)
        assertTrue((inline - code) / 2f >= 2f * code / modules)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
}
