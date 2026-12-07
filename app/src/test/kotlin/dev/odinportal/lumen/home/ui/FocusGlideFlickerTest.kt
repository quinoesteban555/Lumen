package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.IdleState
import dev.odinportal.lumen.home.theme.LumenMotion
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A14: the gliding outline flickered (one frame at the new item before gliding there from the old one), overshot a
 * scrolling grid, and the sheen replaced the glow rings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w800dp-h480dp-mdpi")
class FocusGlideFlickerTest {
    @get:Rule
    val compose = createComposeRule()

    private val focused = mutableStateOf("a")
    private val scroll = mutableFloatStateOf(0f)
    private val coords = HashMap<String, LayoutCoordinates>()
    private lateinit var glide: GlideHighlight

    /** Two 200 x 50 items, "a" at [aTop] and "b" at [bTop], in a list scrolled up by [scroll]. */
    private fun setUp(aTop: Int, bTop: Int) {
        compose.setContent {
            LumenTheme(UiSettings(), reducedMotion = false) {
                glide = rememberGlideHighlight()
                Box(Modifier.size(400.dp, 600.dp).glideHost(glide)) {
                    for ((key, top) in listOf("a" to aTop, "b" to bTop)) {
                        Box(
                            Modifier
                                .offset { IntOffset(0, top - scroll.floatValue.roundToInt()) }
                                .size(200.dp, 50.dp)
                                .onGloballyPositioned { coords[key] = it }
                                .glideTarget(glide, key, focused.value == key),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        draw()
        assertEquals(aTop.toFloat(), glide.current().top, 0.5f)
        assertEquals(1f, glide.shown.value, 0f)
    }

    /** What the host does each frame it draws (Robolectric doesn't draw): where it drew is where the next glide starts. */
    private fun draw() = compose.runOnUiThread {
        val (rect, corner, _) = glide.currentWith(Float.NaN)
        glide.drawn(rect, corner)
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        draw()
    }

    @Test
    fun theFrameAfterAMoveStillDrawsTheOutlineWhereItWasThenItGlidesStraightThere() {
        setUp(aTop = 0, bTop = 100)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            focused.value = "b"
            glide.report("b", coords.getValue("b"))
            // what the very next frame draws: not the new item yet (it used to jump there for a frame, then back)
            assertEquals(0f, glide.current().top, 0.5f)
        }
        var last = 0f
        repeat(30) {
            frame()
            val rect = glide.current()
            assertTrue("never hidden or at zero size", !rect.isEmpty && glide.shown.value == 1f)
            assertTrue("never back towards the old item (${rect.top} after $last)", rect.top >= last - 0.01f)
            assertTrue("never past the new item (${rect.top})", rect.top <= 100.5f)
            last = rect.top
        }
        assertEquals(100f, last, 0.5f)
    }

    @Test
    fun theOutlineKeepsPaceWithAListScrollingTheNewItemInAndNeverRunsPastIt() {
        setUp(aTop = 200, bTop = 300)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            focused.value = "b"
            glide.report("b", coords.getValue("b"))
        }
        // the list brings "b" up to where "a" was, on the row glide's curve, as a focus move scrolls a list
        var frame = 0
        var worst = 0f
        while (frame * 16.667f < 400f) {
            frame++
            val t = (frame * 16.667f / LumenMotion.GLIDE_MILLIS).coerceAtMost(1f)
            compose.runOnUiThread { scroll.floatValue = 100f * LumenMotion.GlideEasing.transform(t) }
            frame()
            worst = maxOf(worst, abs(glide.current().top - 200f))
        }
        // a start left on screen while both items scroll ran 25 px past "b" (a quarter row) and came back
        assertTrue("outline strayed $worst px from the row", worst < 6f)
        assertEquals(200f, glide.current().top, 0.5f)
    }

    @Test
    fun focusPassingThroughNoItemForAFewFramesKeepsTheOutlineShown() {
        setUp(aTop = 0, bTop = 100)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { focused.value = "" }
        repeat(4) {
            frame()
            assertEquals("no fade while the next item is on its way", 1f, glide.shown.value, 0f)
        }
        compose.runOnUiThread { focused.value = "b" }
        repeat(30) {
            frame()
            assertEquals(1f, glide.shown.value, 0f)
        }
        assertEquals(100f, glide.current().top, 0.5f)
    }

    @Test
    fun anOutlineOnARisingRowComesInWithItNotBefore() {
        // as Settings' rows and Game options' rows: the target is live inside the rise, its alpha reading the rise
        val rise = mutableFloatStateOf(0f)
        compose.setContent {
            LumenTheme(UiSettings(), reducedMotion = false) {
                glide = rememberGlideHighlight()
                Box(Modifier.size(400.dp).glideHost(glide)) {
                    Box(
                        Modifier
                            .offset(0.dp, 100.dp)
                            .graphicsLayer {
                                alpha = rise.floatValue
                                translationY = (1f - rise.floatValue) * 20f
                            }
                            .size(200.dp, 50.dp)
                            .glideTarget(glide, "row", focused = true, look = GlideLook(live = true, alpha = { rise.floatValue })),
                    )
                }
            }
        }
        compose.waitForIdle()
        val (hidden, _, hiddenAlpha) = glide.currentWith(Float.NaN)
        assertEquals("no outline before the row shows", 0f, hiddenAlpha, 0f)
        assertEquals(120f, hidden.top, 0.5f)
        compose.runOnIdle { rise.floatValue = 0.5f }
        compose.waitForIdle()
        val (half, _, halfAlpha) = glide.currentWith(Float.NaN)
        assertEquals(0.5f, halfAlpha, 0f)
        assertEquals("it rises with the row", 110f, half.top, 0.5f)
        compose.runOnIdle { rise.floatValue = 1f }
        compose.waitForIdle()
        val (up, _, upAlpha) = glide.currentWith(Float.NaN)
        assertEquals(1f, upAlpha, 0f)
        assertEquals(100f, up.top, 0.5f)
    }

    @Test
    fun theSheenSweepsShortlyAfterLandingThenRestsAndRepeats() {
        assertEquals(NO_SHEEN, sheenPhaseAt(0), 0f)
        assertEquals(NO_SHEEN, sheenPhaseAt(SHEEN_DELAY_MILLIS - 1), 0f)
        assertEquals(0f, sheenPhaseAt(SHEEN_DELAY_MILLIS), 0f)
        assertEquals(0.5f, sheenPhaseAt(SHEEN_DELAY_MILLIS + SHEEN_SWEEP_MILLIS / 2), 0.001f)
        assertEquals(NO_SHEEN, sheenPhaseAt(SHEEN_DELAY_MILLIS + SHEEN_SWEEP_MILLIS), 0f)
        assertEquals(0.5f, sheenPhaseAt(SHEEN_DELAY_MILLIS + SHEEN_PERIOD_MILLIS + SHEEN_SWEEP_MILLIS / 2), 0.001f)
    }

    @Test
    fun theSheenPlaysWhileFocused() {
        val phase = sheenAt(reduced = false, ambient = true)
        assertTrue("half way across, not $phase", phase in 0.3f..0.7f)
    }

    @Test
    fun noSheenWithReducedMotion() {
        assertEquals(NO_SHEEN, sheenAt(reduced = true, ambient = true), 0f)
    }

    @Test
    fun noSheenWhileTheScreenIsCalm() {
        assertEquals(NO_SHEEN, sheenAt(reduced = false, ambient = false), 0f)
    }

    /** The sheen's phase half way through its first sweep. */
    private fun sheenAt(reduced: Boolean, ambient: Boolean): Float {
        lateinit var sheen: FocusSheen
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LumenTheme(UiSettings(), reducedMotion = reduced) {
                CompositionLocalProvider(LocalChrome provides ChromeState(idle = IdleState(ambientActive = ambient))) {
                    sheen = rememberFocusSheen(focused = true)
                }
            }
        }
        compose.mainClock.advanceTimeBy(SHEEN_DELAY_MILLIS + SHEEN_SWEEP_MILLIS / 2)
        return sheen.phase
    }
}
