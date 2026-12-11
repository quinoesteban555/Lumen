package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.privileged.DeviceSnapshot
import dev.odinportal.lumen.privileged.DeviceChoice
import dev.odinportal.lumen.privileged.DeviceSwitch
import dev.odinportal.lumen.privileged.DeviceTuningValues
import dev.odinportal.lumen.privileged.DeviceVitals
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickRootTest {
    private class Root(var accepts: Boolean = true, var values: DeviceTuningValues? = null) : PrivilegedGateway {
        val calls = mutableListOf<String>()
        override val state: StateFlow<PrivilegedState> = MutableStateFlow(PrivilegedState.NotRunning)
        override fun start() = Unit
        override fun stop() = Unit
        override fun requestPermission() = Unit
        override suspend fun readSnapshot(): DeviceSnapshot? = null
        override suspend fun deviceTuning(): DeviceTuningValues? = values
        override suspend fun setVibration(tenths: Int): Boolean {
            calls += "vibration $tenths"
            return accepts
        }
        override suspend fun setDeviceSwitch(switch: DeviceSwitch, on: Boolean): Boolean {
            calls += "switch $switch $on"
            return accepts
        }
        override suspend fun setLightBrightness(tenths: Int): Boolean {
            calls += "light $tenths"
            return accepts
        }
        override suspend fun setDeviceChoice(choice: DeviceChoice, value: Int): Boolean {
            calls += "choice $choice $value"
            return accepts
        }
        var vitals: DeviceVitals? = null
        override suspend fun deviceVitals(): DeviceVitals? = vitals
        override suspend fun takeScreenshot(): Boolean {
            calls += "screenshot"
            return accepts
        }
    }

    @Test
    fun theNewSettingsAreReadAndShownAtOnceWhenSet() {
        val gateway = Root(values = DeviceTuningValues(0, 4, 6, keepScreenOn = false, monoAudio = true, screenPwm = 1, chargingSpeed = 0))
        val root = QuickRoot(scope, gateway)
        root.prepare(needsGrant = false) {}
        scope.advanceUntilIdle()
        assertEquals(DeviceTuning(0, 4, 6, keepScreenOn = false, monoAudio = true, screenPwm = 1, chargingSpeed = 0), root.tuning)
        root.setDeviceSwitch(DeviceSwitch.KEEP_SCREEN_ON, true)
        root.setDeviceChoice(DeviceChoice.SCREEN_PWM, 0)
        root.setDeviceChoice(DeviceChoice.CHARGING_SPEED, 1)
        assertEquals(true, root.tuning?.keepScreenOn)
        assertEquals(0, root.tuning?.screenPwm)
        assertEquals(1, root.tuning?.chargingSpeed)
    }

    @Test
    fun theReadoutIsReadThenReportedAndTheScreenshotWaitsForThePanelToGo() {
        val gateway = Root()
        gateway.vitals = DeviceVitals(cpuTempC = 44, gpuTempC = 40, drawMilliwatts = 3200, batteryTempTenths = 290)
        val root = QuickRoot(scope, gateway)
        var read = 0
        root.readVitals { read++ }
        scope.advanceUntilIdle()
        assertEquals(1, read)
        // as the panel's own type, not the privileged side's
        assertEquals(dev.odinportal.lumen.home.launch.DeviceVitals(44, 40, 3200, 290), root.vitals)
        root.takeScreenshot()
        scope.testScheduler.advanceTimeBy(QuickRoot.SCREENSHOT_DELAY_MS - 1)
        scope.testScheduler.runCurrent()
        assertEquals(emptyList<String>(), gateway.calls)
        scope.advanceUntilIdle()
        assertEquals(listOf("screenshot"), gateway.calls)
    }

    private val scope = TestScope()

    @Test
    fun theVibrationPreviewRunsOnlyOnceTheDeviceHasTheNewStrength() {
        val gateway = Root(accepts = true)
        val root = QuickRoot(scope, gateway)
        var applied = 0
        root.setVibration(7) { applied++ }
        // not before the write has returned
        assertEquals(0, applied)
        scope.advanceUntilIdle()
        assertEquals(1, applied)
        assertEquals(listOf("vibration 7"), gateway.calls)
    }

    @Test
    fun aFailedVibrationWriteGivesNoPreview() {
        val gateway = Root(accepts = false)
        val root = QuickRoot(scope, gateway)
        var applied = false
        root.setVibration(4) { applied = true }
        scope.advanceUntilIdle()
        assertFalse(applied)
        assertEquals(listOf("vibration 4"), gateway.calls)
    }

    @Test
    fun theDevicesSwitchesAndLightAreReadAndShownAtOnceWhenSet() {
        val gateway = Root(
            values = DeviceTuningValues(0, 4, 6, 120, stickLights = true, lightTenths = 3, bypassCharging = false, chargeLimit = true, nightLight = false),
        )
        val root = QuickRoot(scope, gateway)
        var changed = 0
        root.prepare(needsGrant = false) { changed++ }
        scope.advanceUntilIdle()
        assertEquals(1, changed)
        assertTrue(root.available)
        assertEquals(
            DeviceTuning(0, 4, 6, 120, stickLights = true, lightBrightness = 3, bypassCharging = false, chargeLimit = true, nightLight = false),
            root.tuning,
        )

        root.setDeviceSwitch(DeviceSwitch.STICK_LIGHTS, false)
        root.setDeviceSwitch(DeviceSwitch.BYPASS_CHARGING, true)
        root.setDeviceSwitch(DeviceSwitch.CHARGE_LIMIT, false)
        root.setDeviceSwitch(DeviceSwitch.NIGHT_LIGHT, true)
        root.setLightBrightness(8)
        // the panel shows the change before root answers
        assertEquals(
            DeviceTuning(0, 4, 6, 120, stickLights = false, lightBrightness = 8, bypassCharging = true, chargeLimit = false, nightLight = true),
            root.tuning,
        )
        scope.advanceUntilIdle()
        assertEquals(
            listOf(
                "switch STICK_LIGHTS false", "switch BYPASS_CHARGING true", "switch CHARGE_LIMIT false", "switch NIGHT_LIGHT true",
                "light 8",
            ),
            gateway.calls,
        )
    }

    @Test
    fun theControllerSettingsAndLightColourAreReadAndShownAtOnceWhenSet() {
        val gateway = Root(
            values = DeviceTuningValues(
                0, 4, 6, 120, stickLights = true, lightTenths = 3,
                controllerLayout = 1, triggerMode = 2, gamepadMouse = false, lightColor = 1,
            ),
        )
        val root = QuickRoot(scope, gateway)
        root.prepare(needsGrant = false) {}
        scope.advanceUntilIdle()
        assertEquals(
            DeviceTuning(0, 4, 6, 120, stickLights = true, lightBrightness = 3, controllerLayout = 1, triggerMode = 2, gamepadMouse = false, lightColor = 1),
            root.tuning,
        )

        root.setDeviceChoice(DeviceChoice.CONTROLLER_LAYOUT, 0)
        root.setDeviceChoice(DeviceChoice.TRIGGER_MODE, 1)
        root.setDeviceChoice(DeviceChoice.LIGHT_COLOR, 4)
        root.setDeviceSwitch(DeviceSwitch.GAMEPAD_MOUSE, true)
        // the panel shows the change before root answers
        assertEquals(
            DeviceTuning(0, 4, 6, 120, stickLights = true, lightBrightness = 3, controllerLayout = 0, triggerMode = 1, gamepadMouse = true, lightColor = 4),
            root.tuning,
        )
        scope.advanceUntilIdle()
        assertEquals(
            listOf("choice CONTROLLER_LAYOUT 0", "choice TRIGGER_MODE 1", "choice LIGHT_COLOR 4", "switch GAMEPAD_MOUSE true"),
            gateway.calls,
        )
    }

    @Test
    fun withoutAnAnswerThereIsNoTuningToChange() {
        val gateway = Root(values = null)
        val root = QuickRoot(scope, gateway)
        root.prepare(needsGrant = true) {}
        scope.advanceUntilIdle()
        assertFalse(root.available)
        root.setDeviceSwitch(DeviceSwitch.NIGHT_LIGHT, true)
        root.setDeviceChoice(DeviceChoice.TRIGGER_MODE, 0)
        assertNull(root.tuning)
    }
}
