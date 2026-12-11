package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.launch.StickLightFade.Frame
import dev.odinportal.lumen.home.launch.StickLightFade.Lights
import dev.odinportal.lumen.privileged.DeviceSnapshot
import dev.odinportal.lumen.privileged.DeviceSwitch
import dev.odinportal.lumen.privileged.DeviceTuningValues
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import dev.odinportal.lumen.privileged.ServiceInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sticks' lights fade out at screen off, stay dark for the chosen time after a wake, then fade in (user, 2026-12-09),
 * ending exactly where the device's own settings app puts them, so handing back to it doesn't flicker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StickLightFadeTest {
    private class Root(var lightsOn: Boolean = true) : PrivilegedGateway {
        val calls = mutableListOf<String>()
        override val state = MutableStateFlow<PrivilegedState>(PrivilegedState.Connected(ServiceInfo(0, 1, "pserver", 1)))
        var started = false
        override fun start() {
            started = true
        }
        override fun stop() = Unit
        override fun requestPermission() = Unit
        override suspend fun readSnapshot(): DeviceSnapshot? = null
        override suspend fun stickLights(): DeviceTuningValues {
            calls += "root read"
            return DeviceTuningValues(0, 4, 2, stickLights = lightsOn, lightTenths = 5, lightRgb = 0xFF2020)
        }
        override suspend fun setDeviceSwitch(switch: DeviceSwitch, on: Boolean): Boolean {
            calls += "switch $switch $on"
            if (switch == DeviceSwitch.STICK_LIGHTS) lightsOn = on
            return true
        }
        override suspend fun playStickLightFrames(frames: IntArray, enableFirst: Boolean, disableAfter: Boolean): Boolean {
            calls += "root frames ${frames.first()}..${frames.last()}"
            return true
        }
    }

    private class Leds(var writable: Boolean = true) : StickLightFade.LedWriter {
        val frames = mutableListOf<Frame>()
        val enabledFrames = mutableListOf<Boolean>()
        val enables = mutableListOf<Boolean>()
        /** Everything written, in order: "on", "off", or a frame's left colour. */
        val log = mutableListOf<String>()
        override fun frame(left: Int, right: Int, enable: Boolean): Boolean = writable.also {
            if (it) {
                if (enable) log += "on"
                frames += Frame(left, right)
                enabledFrames += enable
                log += Integer.toHexString(left)
            }
        }
        override fun enable(on: Boolean): Boolean = writable.also {
            if (it) {
                enables += on
                log += if (on) "on" else "off"
            }
        }
    }

    private class Parked : StickLightFade.Parked {
        var value = false
        override fun get() = value
        override fun set(parked: Boolean) {
            value = parked
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val root = Root()
    private val leds = Leds()
    private val parked = Parked()
    // a wake delay, so the lights park; At once has its own tests
    private val settings = MutableStateFlow(UiSettings(stickLightWakeDelayMs = 1000))
    // a red left stick and a cyan right one at 10 %, as the device's settings app would write them
    private var local: Lights? = StickLightFade.lights("1,1", "#FFFF2020,#FF2BE0D8", "0.1")
    private var now = 0L
    private val fade = StickLightFade(
        scope, root, settings, parked, leds, readLights = { local?.copy(on = root.lightsOn) }, io = dispatcher,
        sleep = { now += it }, clock = { now },
    )

    private val red = 0x190303
    private val cyan = 0x041615

    @Test
    fun theTargetIsWhatTheDeviceWritesItself() {
        // each channel times the brightness, cut (not rounded): the device's r1.e
        assertEquals(0x190303, StickLightFade.lightTarget(0xFF2020, 0.1f))
        assertEquals(0x2B0505, StickLightFade.lightTarget(0xFF2020, 0.17f))
        assertEquals(Lights(true, red, cyan), local)
        assertEquals(false, StickLightFade.lights("0,0", "#FF2020,#FF2020", "0.5")?.on)
        assertNull(StickLightFade.lights("1,1", "#FF2020", "0.5"))
        assertNull(StickLightFade.lights("1,1", "#FF2020,#FF2020", null))
        assertNull(StickLightFade.lights(null, "#FF2020,#FF2020", "0.5"))
    }

    @Test
    fun framesEaseEvenlyToEachStickExactly() {
        val up = StickLightFade.fadeFrames(Frame(0xFF0000, 0x00FF00), fadingIn = true, StickLightFade.IN_MS)
        assertEquals(Frame(0, 0), up.first())
        assertEquals(Frame(0xFF0000, 0x00FF00), up.last())
        val reds = up.map { it.left shr 16 }
        assertEquals("rises without going back", reds.sorted(), reds)
        // halfway through it is well under half the driver value: near dark, small steps look big
        assertTrue(reds[reds.size / 2] < 0x80 / 2)
        val down = StickLightFade.fadeFrames(Frame(red, cyan), fadingIn = false, StickLightFade.OUT_MS)
        assertEquals(Frame(red, cyan), down.first())
        assertEquals(Frame(0, 0), down.last())
    }

    @Test
    fun theDisplayGoingOffFadesWithTheScreenAndTheLateBroadcastAddsNothing() {
        fade.onDisplayOff()
        scope.advanceUntilIdle()
        assertTrue(parked.value)
        assertEquals(Frame(red, cyan), leds.frames.first())
        assertEquals(Frame(0, 0), leds.frames.last())
        // ahead of the device's own cut: the drivers are on, so no slow switch-on at all
        assertTrue(leds.enabledFrames.none { it })
        assertEquals(listOf(false), leds.enables)
        assertEquals(listOf("switch STICK_LIGHTS false"), root.calls)
        // the fade takes the time it says
        assertTrue(now in StickLightFade.OUT_MS..StickLightFade.OUT_MS + StickLightFade.FRAME_MS)

        val written = leds.log.size
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertEquals(written, leds.log.size)
        assertEquals(listOf("switch STICK_LIGHTS false"), root.calls)
    }

    @Test
    fun aLateBroadcastFadeSwitchesOnOverTheDevicesCut() {
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertTrue(parked.value)
        assertEquals(Frame(red, cyan), leds.frames.first())
        assertEquals(Frame(0, 0), leds.frames.last())
        // switched on at the start and once more after the device's own cut, never on every frame (each takes 40 ms)
        val reenable = (StickLightFade.REENABLE_MS / StickLightFade.FRAME_MS).toInt()
        assertEquals(listOf(0, reenable), leds.enabledFrames.withIndex().filter { it.value }.map { it.index })
        assertEquals(listOf(false), leds.enables)
        assertEquals("no root read before the fade", listOf("switch STICK_LIGHTS false"), root.calls)
    }

    @Test
    fun wakeWaitsTheChosenTimeThenFadesInToTheDevicesValueAndRestores() {
        fade.onScreenOff()
        scope.advanceUntilIdle()
        leds.frames.clear()
        leds.log.clear()
        root.calls.clear()

        settings.value = UiSettings(stickLightWakeDelayMs = 1000)
        fade.onScreenOn()
        scope.advanceTimeBy(900)
        scope.runCurrent()
        assertTrue("dark for the first second", leds.frames.isEmpty() && root.calls.isEmpty())
        scope.advanceUntilIdle()
        assertEquals(Frame(0, 0), leds.frames.first())
        assertEquals(Frame(red, cyan), leds.frames.last())
        // dark first, then switched on: the drivers still hold the full colour from the device's wake write
        assertEquals(listOf("0", "on"), leds.log.dropWhile { it != "0" }.take(2))
        assertEquals(listOf("switch STICK_LIGHTS true"), root.calls)
        assertFalse(parked.value)
    }

    @Test
    fun atOnceFadesWithoutParkingAndComesBackWithTheScreen() {
        settings.value = UiSettings(stickLightWakeDelayMs = 0)
        fade.onDisplayOff()
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertFalse(parked.value)
        assertTrue("no root needed", root.calls.isEmpty())
        assertEquals(Frame(0, 0), leds.frames.last())
        leds.frames.clear()
        leds.log.clear()

        val woke = now
        fade.onDisplayOn()
        fade.onScreenOn()
        scope.runCurrent()
        assertEquals(Frame(0, 0), leds.frames.first())
        assertEquals(listOf("0", "on"), leds.log.take(2))
        assertEquals(Frame(red, cyan), leds.frames.last())
        // done before the device's own wake write, so it lands on the same colour
        assertTrue(now - woke <= StickLightFade.AT_ONCE_IN_MS + StickLightFade.FRAME_MS)
        assertTrue("the second wake signal adds nothing", leds.log.count { it == "on" } == 1)
        assertTrue(root.calls.isEmpty())
    }

    @Test
    fun atOnceAfterParkedStillWaitsForTheDevicesOwnWakeWrite() {
        fade.onScreenOff()
        scope.advanceUntilIdle()
        leds.frames.clear()
        settings.value = UiSettings(stickLightWakeDelayMs = 0)
        fade.onScreenOn()
        scope.advanceTimeBy(StickLightFade.FIRMWARE_WAKE_WRITE_MS - 50)
        scope.runCurrent()
        assertTrue(leds.frames.isEmpty())
        scope.advanceUntilIdle()
        assertEquals(Frame(red, cyan), leds.frames.last())
        assertFalse(parked.value)
    }

    @Test
    fun withTheFadeOffTheyStillWaitButSnap() {
        settings.value = UiSettings(stickLightFade = false, stickLightWakeDelayMs = 2000)
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertTrue(parked.value)
        assertTrue(leds.frames.isEmpty())
        fade.onScreenOn()
        scope.advanceTimeBy(1900)
        scope.runCurrent()
        assertEquals(listOf("switch STICK_LIGHTS false"), root.calls)
        scope.advanceUntilIdle()
        assertEquals(listOf("switch STICK_LIGHTS false", "switch STICK_LIGHTS true"), root.calls)
        assertTrue(leds.frames.isEmpty())
    }

    @Test
    fun bothOffLeavesTheLightsAlone() {
        settings.value = UiSettings(stickLightFade = false, stickLightWakeDelayMs = 0)
        fade.onScreenOff()
        fade.onScreenOn()
        scope.advanceUntilIdle()
        assertFalse(parked.value)
        assertTrue(root.calls.isEmpty() && leds.frames.isEmpty())
    }

    @Test
    fun lightsThePlayerTurnedOffStayOff() {
        root.lightsOn = false
        fade.onScreenOff()
        fade.onScreenOn()
        scope.advanceUntilIdle()
        assertFalse(parked.value)
        assertTrue(root.calls.isEmpty())
    }

    @Test
    fun theScreenGoingOffDuringTheWaitKeepsThemParkedAndDark() {
        fade.onScreenOff()
        scope.advanceUntilIdle()
        root.calls.clear()
        leds.enables.clear()
        fade.onScreenOn()
        scope.advanceTimeBy(300)
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertTrue(parked.value)
        assertTrue(root.calls.isEmpty())
        assertEquals(listOf(false), leds.enables)
    }

    @Test
    fun driversLumenCantWriteGoThroughRoot() {
        leds.writable = false
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertEquals(listOf("root frames $red..0", "switch STICK_LIGHTS false"), root.calls)
    }

    @Test
    fun settingsAndroidWontShowAreReadThroughRoot() {
        local = null
        fade.onScreenOff()
        scope.advanceUntilIdle()
        assertEquals("root read", root.calls.first())
        // 0xFF2020 at 5 tenths
        assertEquals(Frame(0x7F1010, 0x7F1010), leds.frames.first())
    }

    @Test
    fun aWakeBeforeRootConnectsRestoresOnceItDoes() {
        fade.onScreenOff()
        scope.advanceUntilIdle()
        root.state.value = PrivilegedState.NotRunning
        root.calls.clear()
        fade.onScreenOn()
        scope.advanceUntilIdle()
        assertTrue(parked.value && root.calls.isEmpty())
        root.state.value = PrivilegedState.Connected(ServiceInfo(0, 1, "pserver", 1))
        scope.advanceUntilIdle()
        assertFalse(parked.value)
        assertEquals(listOf("switch STICK_LIGHTS true"), root.calls)
    }

    @Test
    fun lightsAnEarlierRunLeftParkedComeBackOn() {
        parked.value = true
        root.lightsOn = false
        root.state.value = PrivilegedState.NotRunning
        fade.recover(screenOn = true)
        scope.advanceUntilIdle()
        assertTrue("waits for root", parked.value && root.calls.isEmpty())
        assertTrue("and starts it: Lumen's screen may never draw", root.started)
        root.state.value = PrivilegedState.Connected(ServiceInfo(0, 1, "pserver", 1))
        scope.advanceUntilIdle()
        assertFalse(parked.value)
        assertEquals(listOf("switch STICK_LIGHTS true"), root.calls)
    }
}
