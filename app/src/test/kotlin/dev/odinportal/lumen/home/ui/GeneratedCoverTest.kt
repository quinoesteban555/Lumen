package dev.odinportal.lumen.home.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.IdleState
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenAlpha
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.theme.su
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The generated cover a game shows while it has no art (fallback.md F-2): its colours, title, pending light and the
 * arrival of real art. [rendersEveryShape] writes `app/build/screenshots/generated-cover*.png` at the device's panel size.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w840dp-h480dp-land-369dpi")
class GeneratedCoverTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theSameTitleAlwaysGetsTheSameDarkColours() {
        val a = GeneratedCoverPalette.colors("Left 4 Dead 2", null)
        assertEquals(a, GeneratedCoverPalette.colors("Left 4 Dead 2", null))
        assertEquals("case and spacing don't change it", a, GeneratedCoverPalette.colors(" left 4 dead 2 ", null))
        val hues = listOf("House Flipper", "Injustice: Gods Among Us Ultimate Edition", "Left 4 Dead 2", "Lossless Scaling", "Hades", "Celeste")
            .map(GeneratedCoverPalette::hueOf).toSet()
        assertTrue("titles spread over the hues: $hues", hues.size >= 4)
        for ((top, bottom) in listOf(a, GeneratedCoverPalette.colors("Hades", null))) {
            assertTrue("white type reads on the top colour", luminance(top) < 0.4f)
            assertTrue("and on the bottom one, where the title sits", luminance(bottom) < 0.12f)
            assertTrue(luminance(bottom) < luminance(top))
        }
    }

    @Test
    fun theArtsDominantColourLeadsWhenLumenHasIt() {
        val red = android.graphics.Color.rgb(220, 30, 40)
        val (top, _) = GeneratedCoverPalette.colors("Persona 5 Royal", red)
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(android.graphics.Color.argb(255, (top.red * 255).toInt(), (top.green * 255).toInt(), (top.blue * 255).toInt()), hsv)
        assertTrue("red stays red: ${hsv[0]}", hsv[0] < 10f || hsv[0] > 350f)
        assertNotEquals(top, GeneratedCoverPalette.colors("Persona 5 Royal", null).first)
    }

    @Test
    fun aGameWithoutArtShowsItsTitleOnItsGeneratedCover() {
        compose.setContent { Themed { GeneratedCover(game("Left 4 Dead 2"), Modifier.size(212.su, 318.su)) } }
        compose.onNodeWithText("Left 4 Dead 2").assertExists()
    }

    @Test
    fun artArrivingWhileTheCoverShowsFadesInOverItAndArtAlreadyThereShowsAtOnce() {
        val art = mutableStateOf<String?>(null)
        val view = GameView(game("House Flipper"), null)
        compose.setContent { Themed { ArtOrGeneratedCover(view, art.value, Modifier.size(212.su, 318.su), 100, 150) } }
        compose.onNodeWithText("House Flipper").assertExists()

        art.value = sampleArt()
        compose.waitForIdle()
        // the cover stays under the arriving art while it fades in, so the face never flashes empty
        compose.onNodeWithText("House Flipper").assertExists()
    }

    @Test
    fun artPresentFromTheStartDrawsNoGeneratedCover() {
        val view = GameView(game("House Flipper"), null)
        val path = sampleArt()
        compose.setContent { Themed { ArtOrGeneratedCover(view, path, Modifier.size(212.su, 318.su), 100, 150) } }
        compose.onNodeWithText("House Flipper").assertDoesNotExist()
    }

    @Test
    fun thePendingLightRunsWhileTheArtIsOnItsWayThenStops() {
        val pending = mutableStateOf(setOf("l4d2"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Themed { CompositionLocalProvider(LocalArtPending provides pending) { GeneratedCover(game("Left 4 Dead 2"), Modifier.size(212.su, 318.su)) } }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertExists()

        // a few slow passes, then nothing: no endless animation on a game whose art never comes
        compose.mainClock.advanceTimeBy(PENDING_SWEEPS * (PENDING_SWEEP_MS + PENDING_GAP_MS) + 1_000L)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertDoesNotExist()
    }

    @Test
    fun thePendingLightStopsWhenTheGameLeavesTheQueue() {
        val pending = mutableStateOf(setOf("l4d2"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Themed { CompositionLocalProvider(LocalArtPending provides pending) { GeneratedCover(game("Left 4 Dead 2"), Modifier.size(212.su, 318.su)) } }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertExists()
        pending.value = emptySet()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertDoesNotExist()
    }

    @Test
    fun noPendingLightWithReducedMotion() {
        val pending = mutableStateOf(setOf("l4d2"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                CompositionLocalProvider(LocalArtPending provides pending) { GeneratedCover(game("Left 4 Dead 2"), Modifier.size(212.su, 318.su)) }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertDoesNotExist()
        compose.onNodeWithText("Left 4 Dead 2").assertExists()
    }

    @Test
    fun noPendingLightOnBatterySaverOrWhileTheScreenRests() {
        val pending = mutableStateOf(setOf("l4d2"))
        val chrome = mutableStateOf(ChromeState(batterySaving = true))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Themed {
                CompositionLocalProvider(LocalArtPending provides pending, LocalChrome provides chrome.value) {
                    GeneratedCover(game("Left 4 Dead 2"), Modifier.size(212.su, 318.su))
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertDoesNotExist()
        chrome.value = ChromeState(idle = IdleState(ambientActive = false))
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertDoesNotExist()
        chrome.value = ChromeState()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(pendingLightTag("l4d2")).assertExists()
    }

    /** The user's four GameNative games (2026-12-05) and others, as Collection covers, Spotlight tiles and 16:9 cards. */
    @Test
    fun rendersEveryShape() {
        val pending = mutableStateOf(setOf("injustice"))
        val covers = listOf(
            game("House Flipper", id = "houseflipper"),
            game("Injustice: Gods Among Us Ultimate Edition", id = "injustice"),
            game("Left 4 Dead 2", id = "l4d2"),
            game("Lossless Scaling", id = "lossless", installState = InstallState.NOT_INSTALLED),
            game("Persona 5 Royal", id = "p5r"),
            game("The Legend of Heroes: Trails through Daybreak II", id = "daybreak", source = GameSource.ANDROID_NATIVE),
        )
        val dominant = mapOf("p5r" to android.graphics.Color.rgb(200, 24, 40))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val density = LocalDensity.current
            Box(Modifier.requiredSize(with(density) { 1920.toDp() }, with(density) { 1080.toDp() }).testTag(ROOT)) {
                Themed {
                    CompositionLocalProvider(LocalArtPending provides pending) {
                        Column(
                            Modifier.fillMaxSize().background(Lumen.brushes.backdropBase).background(Lumen.brushes.backdrop).padding(48.su),
                            verticalArrangement = Arrangement.spacedBy(36.su),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(24.su)) {
                                covers.forEach { g ->
                                    Face(g, dominant[g.id], LumenSpacing.LIBRARY_COVER_WIDTH, LumenSpacing.LIBRARY_COVER_HEIGHT, Lumen.shapes.coverClip)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(24.su)) {
                                covers.take(5).forEach { g -> Face(g, dominant[g.id], 208f, 208f, Lumen.shapes.tileClip) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(24.su)) {
                                covers.drop(1).take(3).forEach { g -> Face(g, dominant[g.id], 426f, 240f, Lumen.shapes.tileClip) }
                            }
                        }
                    }
                }
            }
        }
        // mid-pass of the pending light on Injustice
        compose.mainClock.advanceTimeBy(900)
        val out = File("build/screenshots").apply { mkdirs() }
        val bitmap = compose.onNodeWithTag(ROOT).captureToImage().asAndroidBitmap()
        assertEquals(1920, bitmap.width)
        File(out, "generated-cover.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @androidx.compose.runtime.Composable
    private fun Face(game: GameEntry, dominant: Int?, widthSu: Float, heightSu: Float, shape: androidx.compose.ui.graphics.Shape) {
        val notInstalled = game.installState == InstallState.NOT_INSTALLED
        GeneratedCover(
            game,
            Modifier.size(widthSu.su, heightSu.su)
                .then(if (notInstalled) Modifier.graphicsLayer { alpha = LumenAlpha.NOT_INSTALLED } else Modifier)
                .clip(shape),
            dominant,
        )
    }

    @androidx.compose.runtime.Composable
    private fun Themed(content: @androidx.compose.runtime.Composable () -> Unit) =
        LumenTheme(settings = UiSettings(), reducedMotion = false, content = content)

    private fun game(
        title: String,
        id: String = title.lowercase().replace(" ", "").take(6).let { if (title == "Left 4 Dead 2") "l4d2" else it },
        source: GameSource = GameSource.GAMENATIVE,
        installState: InstallState = InstallState.INSTALLED,
    ) = GameEntry(id, title, "", null, source, null, 0L, installState = installState)

    private fun sampleArt(): String {
        val file = File("build/screenshot-art/generated-cover-sample.png").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(100, 150, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(30, 90, 160)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.absolutePath
    }

    private fun luminance(c: androidx.compose.ui.graphics.Color): Float = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

    private companion object {
        const val ROOT = "root"
    }
}
