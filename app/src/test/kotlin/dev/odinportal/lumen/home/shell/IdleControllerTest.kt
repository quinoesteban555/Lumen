package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.settings.IdleScreenAfter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IdleControllerTest {
    private fun TestScope.idle(): IdleController =
        IdleController(backgroundScope, clock = { testScheduler.currentTime }).also { it.start() }

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun hintsHideTwoAndAHalfSecondsAfterTheLastInput() = runTest {
        val idle = idle()
        advance(2_499)
        assertTrue(idle.state.value.hintsVisible)
        advance(1)
        assertFalse(idle.state.value.hintsVisible)
    }

    @Test
    fun hintsStayWhenAutoHideIsOff() = runTest {
        val idle = idle()
        advance(3_000)
        assertFalse(idle.state.value.hintsVisible)
        idle.setButtonGuide(dev.odinportal.lumen.core.settings.ButtonGuide.ALWAYS)
        assertTrue(idle.state.value.hintsVisible)
        advance(60_000)
        assertTrue(idle.state.value.hintsVisible)
        idle.setButtonGuide(dev.odinportal.lumen.core.settings.ButtonGuide.AUTO_HIDE)
        idle.onInput()
        advance(2_500)
        assertFalse(idle.state.value.hintsVisible)
    }

    @Test
    fun offNeverShowsTheGuideEvenOnInput() = runTest {
        val idle = idle()
        assertTrue(idle.state.value.hintsVisible)
        idle.setButtonGuide(dev.odinportal.lumen.core.settings.ButtonGuide.OFF)
        assertFalse(idle.state.value.hintsVisible)
        idle.onInput()
        assertFalse(idle.state.value.hintsVisible)
        idle.setButtonGuide(dev.odinportal.lumen.core.settings.ButtonGuide.AUTO_HIDE)
        assertTrue("just after input it shows again", idle.state.value.hintsVisible)
    }

    @Test
    fun theGuideStillHidesWhilePausedButSeen() = runTest {
        val idle = idle()
        idle.pause()
        idle.onInput()
        assertTrue(idle.state.value.hintsVisible)
        advance(2_500)
        assertFalse("paused under an overlay, the guide still goes", idle.state.value.hintsVisible)
    }

    @Test
    fun inputShowsHintsAndRestartsTheTimer() = runTest {
        val idle = idle()
        advance(10_000)
        assertFalse(idle.state.value.hintsVisible)

        val wasAsleep = idle.onInput()
        assertFalse("hidden hints alone do not swallow input", wasAsleep)
        assertTrue(idle.state.value.hintsVisible)

        advance(2_499)
        assertTrue(idle.state.value.hintsVisible)
        advance(1)
        assertFalse(idle.state.value.hintsVisible)
    }

    @Test
    fun inputLongAfterTheLastThresholdStillRestartsFromZero() = runTest {
        val idle = idle()
        advance(30_000)
        idle.onInput()
        advance(8_000)
        assertFalse(idle.state.value.hintsVisible)
    }

    @Test
    fun calmDimAndIdleScreenFollowTheirThresholds() = runTest {
        val idle = idle().apply { setIdleScreenAfter(dev.odinportal.lumen.core.settings.IdleScreenAfter.MIN_10) }
        advance(45_000)
        assertFalse(idle.state.value.ambientActive)
        assertTrue(idle.state.value.chromeDimmed)
        assertFalse(idle.state.value.screenDimmed)

        advance(75_000)
        assertTrue(idle.state.value.screenDimmed)
        assertFalse(idle.state.value.idleScreen)

        advance(480_000)
        assertTrue(idle.state.value.idleScreen)
        assertFalse(idle.state.value.idleScreenExpired)

        advance(20 * 60_000L)
        assertTrue(idle.state.value.idleScreenExpired)

        assertTrue("waking input is swallowed", idle.onInput())
        assertEquals(true, idle.state.value.hintsVisible)
        assertFalse(idle.state.value.idleScreen)
        assertFalse(idle.state.value.screenDimmed)
    }

    @Test
    fun theIdleScreenSettingMovesTheIdleScreenAndNeverKeepsOnlyTheDim() = runTest {
        val idle = idle()
        idle.setIdleScreenAfter(IdleScreenAfter.MIN_5)
        advance(5 * 60_000L - 1)
        assertFalse(idle.state.value.idleScreen)
        advance(1)
        assertTrue(idle.state.value.idleScreen)

        idle.onInput()
        idle.setIdleScreenAfter(IdleScreenAfter.NEVER)
        advance(60 * 60_000L)
        assertTrue("the dim stays", idle.state.value.screenDimmed)
        assertFalse(idle.state.value.idleScreen)

        // turned on again while idle: counted from the last input, so it shows at once
        idle.setIdleScreenAfter(IdleScreenAfter.MIN_20)
        runCurrent()
        assertTrue(idle.state.value.idleScreen)
    }

    @Test
    fun dimmingAdvancesThePixelOrbit() = runTest {
        val idle = idle()
        val before = idle.state.value.orbitStep
        advance(120_000)
        assertEquals(before + 1, idle.state.value.orbitStep)
    }

    @Test
    fun pausedControllerDoesNoWork() = runTest {
        val idle = idle()
        idle.pause()
        advance(60_000)
        // nothing calms, dims or starts the idle screen (only the button guide still goes: theGuideStillHidesWhilePausedButSeen)
        val state = idle.state.value
        assertFalse(state.chromeDimmed || state.screenDimmed || state.idleScreen)
    }

    @Test
    fun pauseTurnsAmbientOffAndResumeRestoresIt() = runTest {
        val idle = idle()
        assertTrue(idle.state.value.ambientActive)
        idle.pause()
        assertFalse(idle.state.value.ambientActive)
        assertTrue(idle.state.value.hintsVisible)

        advance(60_000)
        assertFalse(idle.state.value.ambientActive)

        idle.start()
        assertTrue(idle.state.value.ambientActive)
    }

    /** The screensaver is off by default (user, 2026-12-05): idle time only calms and dims. */
    @Test
    fun theIdleScreenIsOffByDefault() = runTest {
        val idle = idle()
        advance(30 * 60_000L)
        assertTrue(idle.state.value.screenDimmed)
        assertFalse(idle.state.value.idleScreen)
    }

}
