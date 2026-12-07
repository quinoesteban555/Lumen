package dev.odinportal.lumen.home.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.modalSwitch
import dev.odinportal.lumen.home.theme.LumenMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One motion for every modal (user, 2026-12-07): in with a fade and a small rise, out with a fade in place only. */
class ModalMotionTest {
    private val motion = LumenMotion(reduced = false)

    @Test
    fun leavingIsAFadeOnlyWithNoSlideOrScale() {
        assertEquals(fadeOut(tween(ModalMotion.EXIT_MILLIS, easing = ModalMotion.ExitEasing)), ModalMotion.exit(motion))
        assertTrue("a short fade", ModalMotion.EXIT_MILLIS in 160..180)
    }

    @Test
    fun thePanelOnlyMovesWhileComingIn() {
        val rise = 30f
        assertEquals(rise, ModalMotion.panelOffsetPx(0f, entering = true, reduced = false, risePx = rise), 0.001f)
        assertEquals(0f, ModalMotion.panelOffsetPx(1f, entering = true, reduced = false, risePx = rise), 0.001f)
        // closing: it stays where it is at every point of the fade
        listOf(1f, 0.6f, 0.2f, 0f).forEach {
            assertEquals(0f, ModalMotion.panelOffsetPx(it, entering = false, reduced = false, risePx = rise), 0.001f)
        }
        // reduced motion: fades only
        assertEquals(0f, ModalMotion.panelOffsetPx(0f, entering = true, reduced = true, risePx = rise), 0.001f)
    }

    @Test
    fun gameOptionsOpenAndCloseAsAModal() {
        val home = Destination.Home
        val options = Destination.GameOptions("g1")
        assertEquals(true, modalSwitch(home, options, forward = true))
        assertEquals(false, modalSwitch(options, home, forward = false))
        assertNull(modalSwitch(options, Destination.GameName("g1"), forward = true))
        assertNull(modalSwitch(Destination.GameName("g1"), options, forward = false))
        assertNull(modalSwitch(home, Destination.Settings, forward = true))
    }
}
