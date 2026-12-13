package dev.odinportal.lumen.home.launch

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.privileged.DeviceSnapshot
import dev.odinportal.lumen.privileged.DeviceTuningValues
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Per-game performance profiles: applied as a game starts, undone as it ends, and after a crash on the next start. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GameProfilesTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("profiles-test", Context.MODE_PRIVATE)
        .also { it.edit().clear().commit() }
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val device = FakeDevice()
    private fun profiles() = GameProfiles(prefs, scope, device)

    @Test
    fun aGameWithAProfileGetsItAndTheDevicesOwnValuesComeBackWhenItEnds() {
        val profiles = profiles()
        profiles.gameStarted("hades")
        profiles.setActive(true, TuningProfile(performanceMode = 2, fanMode = 5, refreshRate = 120))
        profiles.gameEnded()
        device.performanceMode = 0
        device.fanMode = 4
        device.refreshRate = 60

        profiles.gameStarted("hades")
        assertEquals(listOf(2, 5, 120), listOf(device.performanceMode, device.fanMode, device.refreshRate))

        profiles.gameEnded()
        assertEquals("the values from before the game", listOf(0, 4, 60), listOf(device.performanceMode, device.fanMode, device.refreshRate))
    }

    @Test
    fun aGameWithoutAProfileChangesNothingAndWhatThePlayerSetStays() {
        val profiles = profiles()
        profiles.gameStarted("celeste")
        device.performanceMode = 1
        profiles.gameEnded()
        assertEquals(1, device.performanceMode)
        assertTrue(device.writes.isEmpty())
    }

    /**
     * Device check 2026-12-10: the switch read back off right after A (the profile was stored later, off the main
     * thread), so the next A turned it on again instead of off. Stored at once, it reads back on at once.
     */
    @Test
    fun turningItOnReadsBackOnAtOnceBeforeAnyBackgroundWork() {
        val paused = TestScope(kotlinx.coroutines.test.StandardTestDispatcher())
        val profiles = GameProfiles(prefs, paused, device)
        profiles.gameStarted("hades")
        profiles.setActive(true, TuningProfile(performanceMode = 1, fanMode = 1, refreshRate = 60))
        assertTrue(profiles.active())
    }

    @Test
    fun turningThisGameOnlyOnMidGameKeepsTheValuesTheGameStartedWith() {
        val profiles = profiles()
        profiles.gameStarted("hades")
        // changed in the panel before the switch was turned on
        device.performanceMode = 2
        profiles.setActive(true, TuningProfile(performanceMode = 2, fanMode = 4, refreshRate = 60))
        profiles.gameEnded()
        assertEquals(0, device.performanceMode)
    }

    @Test
    fun turningItOffPutsTheKeptValuesBackAtOnceAndForgetsTheProfile() {
        val profiles = profiles()
        profiles.gameStarted("hades")
        profiles.setActive(true, TuningProfile(performanceMode = 2, fanMode = 5, refreshRate = 120))
        device.performanceMode = 2
        profiles.setActive(false, TuningProfile(performanceMode = 2, fanMode = 5, refreshRate = 120))
        assertEquals(0, device.performanceMode)
        assertFalse(profiles.active())
    }

    @Test
    fun aChangeWhileTheProfileIsInForceUpdatesIt() {
        val profiles = profiles()
        profiles.gameStarted("hades")
        profiles.setActive(true, TuningProfile(performanceMode = 1, fanMode = 4, refreshRate = 60))
        profiles.tuningChanged(TuningProfile(performanceMode = 2, fanMode = 4, refreshRate = 60))
        assertEquals(2, profiles.profile("hades")?.performanceMode)
    }

    @Test
    fun valuesKeptBySessionThatNeverEndedComeBackOnTheNextStart() {
        profiles().apply {
            gameStarted("hades")
            setActive(true, TuningProfile(performanceMode = 2, fanMode = 5, refreshRate = 120))
        }
        device.performanceMode = 2
        // Lumen crashed: a new instance, no game playing
        profiles().recover(gamePlaying = false)
        assertEquals(0, device.performanceMode)
    }

    private class FakeDevice : PrivilegedGateway {
        override val state: StateFlow<PrivilegedState> = MutableStateFlow(PrivilegedState.NotInstalled)
        var performanceMode = 0
        var fanMode = 4
        var refreshRate = 60
        val writes = mutableListOf<String>()

        override fun start() = Unit
        override fun requestPermission() = Unit
        override suspend fun readSnapshot(): DeviceSnapshot? = null
        override fun stop() = Unit
        override suspend fun deviceTuning() = DeviceTuningValues(performanceMode, fanMode, null, refreshRate)
        override suspend fun setPerformanceMode(mode: Int): Boolean {
            writes += "perf $mode"
            performanceMode = mode
            return true
        }

        override suspend fun setFanMode(mode: Int): Boolean {
            writes += "fan $mode"
            fanMode = mode
            return true
        }

        override suspend fun setRefreshRate(hz: Int): Boolean {
            writes += "hz $hz"
            refreshRate = hz
            return true
        }
    }
}
