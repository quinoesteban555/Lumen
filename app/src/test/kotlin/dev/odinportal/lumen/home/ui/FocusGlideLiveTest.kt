package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A live gliding outline follows an item that grows in its layer (Spotlight's tiles, the Shelf's covers). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w800dp-h480dp-mdpi")
class FocusGlideLiveTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theOutlineGrowsWithTheItemsLayerAndStandsOffItsEdge() {
        val grow = mutableFloatStateOf(1f)
        lateinit var glide: GlideHighlight
        compose.setContent {
            LumenTheme(UiSettings(), reducedMotion = true) {
                glide = rememberGlideHighlight()
                Box(Modifier.size(400.dp).glideHost(glide, fill = false)) {
                    Box(
                        Modifier
                            .offset(100.dp, 50.dp)
                            .graphicsLayer {
                                scaleX = grow.floatValue
                                scaleY = grow.floatValue
                                transformOrigin = TransformOrigin(0f, 0f)
                            }
                            .size(100.dp)
                            .glideTarget(glide, "tile", focused = true, look = GlideLook(cornerPx = 4f, outsetPx = 5f, live = true, alpha = { grow.floatValue })),
                    )
                }
            }
        }
        compose.waitForIdle()
        val (rest, restCorner, _) = glide.currentWith(Float.NaN)
        assertEquals(95f, rest.left, 0.5f)
        assertEquals(45f, rest.top, 0.5f)
        assertEquals(110f, rest.width, 0.5f)
        assertEquals(9f, restCorner, 0.01f)

        compose.runOnIdle { grow.floatValue = 1.5f }
        compose.waitForIdle()
        val (grown, grownCorner, _) = glide.currentWith(Float.NaN)
        assertEquals(95f, grown.left, 0.5f)
        assertEquals(160f, grown.width, 0.5f)
        assertEquals(160f, grown.height, 0.5f)
        assertEquals(4f * 1.5f + 5f, grownCorner, 0.01f)
    }

    /**
     * User, 2026-12-07 (video): moving along Spotlight's row the outline stayed at the old tile while the new one grew,
     * then trailed it. Between live tiles it starts from the old tile as it is now and lands with the new tile's growth
     * (180 ms), not on the slower row glide (333 ms).
     */
    @Test
    fun betweenGrowingTilesTheOutlineLandsWithTheGrowth() {
        val focused = mutableStateOf("a")
        lateinit var glide: GlideHighlight
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LumenTheme(UiSettings(), reducedMotion = false) {
                glide = rememberGlideHighlight()
                Box(Modifier.size(600.dp, 300.dp).glideHost(glide, fill = false)) {
                    for ((key, left) in listOf("a" to 0, "b" to 200)) {
                        Box(
                            Modifier
                                .offset(left.dp, 0.dp)
                                .size(100.dp)
                                .glideTarget(glide, key, focused.value == key, GlideLook(live = true)),
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnUiThread { glide.currentWith(Float.NaN).let { (r, c, _) -> glide.drawn(r, c) } }
        assertEquals(0f, glide.current().left, 0.5f)

        compose.runOnUiThread { focused.value = "b" }
        // a little over the growth's 180 ms: there already
        repeat(14) {
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { glide.currentWith(Float.NaN).let { (r, c, _) -> glide.drawn(r, c) } }
        }
        assertEquals(200f, glide.current().left, 0.5f)
        assertTrue(glide.progress >= 1f)
    }
}
