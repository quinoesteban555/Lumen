package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings' scroll fades make way for the focused row at a list's edge, so it is never dimmed (user, 2026-12-07). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-mdpi")
class SettingsEdgeFadeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aFadeGivesWayOnlyAsFarAsTheFocusedRowReachesIntoIt() {
        assertEquals(30f, edgeFadeCut(Rect(0f, 10f, 100f, 60f), 300f, 40f, top = true), 0.01f)
        assertEquals(0f, edgeFadeCut(Rect(0f, 10f, 100f, 60f), 300f, 40f, top = false), 0f)
        // the screenshot: a row 3 px into the bottom fade keeps the rest of the fade under it (it used to drop it all)
        assertEquals(3f, edgeFadeCut(Rect(0f, 200f, 100f, 263f), 300f, 40f, top = false), 0.01f)
        assertEquals(40f, edgeFadeCut(Rect(0f, 250f, 100f, 300f), 300f, 40f, top = false), 0.01f)
        assertEquals(0f, edgeFadeCut(Rect(0f, 100f, 100f, 200f), 300f, 40f, top = true), 0f)
        assertEquals(0f, edgeFadeCut(null, 300f, 40f, top = true), 0f)
    }

    @Test
    fun theRowsFadeStartsUnderTheFocusedRowAndKeepsSomeLength() {
        // fade from 200 (300 - 100) to 280 (300 - 20)
        assertEquals(0f, fadeShiftFor(Rect(0f, 100f, 100f, 180f), 300f, 100f, 20f), 0f)
        assertEquals(20f, fadeShiftFor(Rect(0f, 140f, 100f, 220f), 300f, 100f, 20f), 0.01f)
        assertEquals(48f, fadeShiftFor(Rect(0f, 200f, 100f, 290f), 300f, 100f, 20f), 0.01f)
        assertEquals(0f, fadeShiftFor(null, 300f, 100f, 20f), 0f)
    }

    @Test
    fun theFadeAtAnEndDropsWhileTheFocusedRowLiesInIt() {
        val focused = mutableIntStateOf(0)
        lateinit var fades: EdgeFades
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                val glide = rememberGlideHighlight()
                fades = rememberEdgeFades(glide, 40f) { 0 }
                val dp = with(LocalDensity.current) { 100f.toDp() }
                Box(Modifier.height(dp * 3).fillMaxWidth().glideHost(glide).onSizeChanged { fades.heightPx = it.height.toFloat() }) {
                    Column {
                        repeat(3) { i -> Box(Modifier.height(dp).fillMaxWidth().glideTarget(glide, i, focused = focused.intValue == i)) }
                    }
                }
            }
        }
        fun settle() {
            compose.mainClock.advanceTimeBy(EDGE_FADE_MILLIS * 3L)
            compose.waitForIdle()
        }
        settle()
        assertEquals("the first row at the top: no top fade", 40f, fades.top.value, 0f)
        assertEquals(0f, fades.bottom.value, 0f)

        focused.intValue = 1
        settle()
        assertEquals("in the middle: both fades", 0f, fades.top.value, 0f)
        assertEquals(0f, fades.bottom.value, 0f)

        focused.intValue = 2
        settle()
        assertEquals(0f, fades.top.value, 0f)
        assertEquals("the last row at the bottom: no bottom fade", 40f, fades.bottom.value, 0f)
    }

    /**
     * User, 2026-12-07: the categories' bottom fade vanished under a row clear of it. The fade followed where the row was
     * when the focus moved (mid-rise, or before the list scrolled), not where it came to rest.
     */
    @Test
    fun theFadesFollowWhereTheFocusedRowIsNowNotWhereItWasWhenFocused() {
        val lift = mutableFloatStateOf(120f)
        lateinit var fades: EdgeFades
        lateinit var scroll: ScrollState
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                val glide = rememberGlideHighlight()
                scroll = rememberScrollState()
                fades = rememberEdgeFades(glide, 40f) { scroll.value }
                val dp = with(LocalDensity.current) { 100f.toDp() }
                // reported from inside a rise, as Settings' rows are: the look's alpha reads the rise
                val look = remember { GlideLook(live = true, alpha = { 1f - lift.floatValue / 1000f }) }
                Box(Modifier.height(dp * 3).fillMaxWidth().glideHost(glide).onSizeChanged { fades.heightPx = it.height.toFloat() }) {
                    Column(Modifier.verticalScroll(scroll)) {
                        repeat(6) { i ->
                            Box(
                                Modifier
                                    .graphicsLayer { translationY = if (i == 1) lift.floatValue else 0f }
                                    .glideTarget(glide, i, focused = i == 1, look = look)
                                    .height(dp)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
        fun settle() {
            compose.mainClock.advanceTimeBy(EDGE_FADE_MILLIS * 3L)
            compose.waitForIdle()
        }
        settle()
        assertEquals("mid-rise the row reaches into the bottom fade", 40f, fades.bottom.value, 0f)

        lift.floatValue = 0f
        settle()
        assertEquals("risen, the row (100 to 200) is clear of the fade (260 on)", 0f, fades.bottom.value, 0f)

        compose.runOnIdle { runBlocking { scroll.scrollTo(80) } }
        settle()
        assertEquals("scrolled, the row (20 to 120) reaches into the top fade", 20f, fades.top.value, 0.5f)
    }
}
