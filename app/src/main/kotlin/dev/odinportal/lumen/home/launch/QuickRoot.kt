package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.privileged.DeviceChoice
import dev.odinportal.lumen.privileged.DeviceSwitch
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.QuickRadio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Quick settings' root side (the device's PServer): reads the device's tuning as the panel opens, allows Lumen's own
 * brightness and Do Not Disturb so no row asks for Allow, and writes in the background (the panel shows a change at once).
 * What it last read is kept for the next opening, so the rows are there straight away. Main thread.
 */
class QuickRoot(
    private val scope: CoroutineScope,
    private val gateway: PrivilegedGateway,
) {
    /** Root answered the last time it was asked. */
    var available: Boolean = false
        private set
    var tuning: DeviceTuning? = null
        private set
    var vitals: DeviceVitals? = null
        private set

    /** Root has been asked at least once ([prepare]). */
    var lastPrepared: Boolean = false
        private set
    var airplane: Boolean? = null
        private set
    var batterySaver: Boolean? = null
        private set
    var wifiName: String? = null
        private set

    /** The last frame rate, loads and memory read ([readPerf]). */
    var perf: PerfStats? = null
        private set
    private var lastSample: dev.odinportal.lumen.privileged.PerfSample? = null
    private var lastSampleAt = 0L

    /** Reads again; [onChanged] once root has answered (and allowed what [needsGrant] says is missing). */
    fun prepare(needsGrant: Boolean, onChanged: () -> Unit) {
        scope.launch {
            val values = gateway.deviceTuning()
            available = values != null
            tuning = values?.let { DeviceTuning(
                    performanceMode = it.performanceMode,
                    fanMode = it.fanMode,
                    vibration = it.vibrationTenths,
                    refreshRate = it.refreshRate,
                    stickLights = it.stickLights,
                    lightBrightness = it.lightTenths,
                    bypassCharging = it.bypassCharging,
                    chargeLimit = it.chargeLimit,
                    nightLight = it.nightLight,
                    controllerLayout = it.controllerLayout,
                    triggerMode = it.triggerMode,
                    gamepadMouse = it.gamepadMouse,
                    lightColor = it.lightColor,
                    keepScreenOn = it.keepScreenOn,
                    monoAudio = it.monoAudio,
                    screenPwm = it.screenPwm,
                    chargingSpeed = it.chargingSpeed,
                ) }
            lastPrepared = true
            if (available && needsGrant) gateway.grantQuickSettings()
            if (available) {
                airplane = gateway.airplaneMode()
                batterySaver = gateway.batterySaver()
                wifiName = gateway.wifiNetworkName()
            }
            onChanged()
        }
    }

    fun setRadio(radio: QuickRadio, on: Boolean) {
        scope.launch { gateway.setRadio(radio, on) }
    }

    fun setPerformanceMode(mode: Int) {
        tuning = tuning?.copy(performanceMode = mode)
        scope.launch { gateway.setPerformanceMode(mode) }
    }

    fun setRefreshRate(hz: Int) {
        tuning = tuning?.copy(refreshRate = hz)
        scope.launch { gateway.setRefreshRate(hz) }
    }

    fun setFanMode(mode: Int) {
        tuning = tuning?.copy(fanMode = mode)
        scope.launch { gateway.setFanMode(mode) }
    }

    /** [applied] once the device has the new strength (its motor's voltage), so a buzz then feels as games will. */
    fun setVibration(tenths: Int, applied: () -> Unit = {}) {
        tuning = tuning?.copy(vibration = tenths)
        scope.launch { if (gateway.setVibration(tenths)) applied() }
    }

    fun setDeviceSwitch(switch: DeviceSwitch, on: Boolean) {
        tuning = tuning?.let {
            when (switch) {
                DeviceSwitch.STICK_LIGHTS -> it.copy(stickLights = on)
                DeviceSwitch.BYPASS_CHARGING -> it.copy(bypassCharging = on)
                DeviceSwitch.CHARGE_LIMIT -> it.copy(chargeLimit = on)
                DeviceSwitch.NIGHT_LIGHT -> it.copy(nightLight = on)
                DeviceSwitch.GAMEPAD_MOUSE -> it.copy(gamepadMouse = on)
                DeviceSwitch.KEEP_SCREEN_ON -> it.copy(keepScreenOn = on)
                DeviceSwitch.MONO_AUDIO -> it.copy(monoAudio = on)
            }
        }
        scope.launch { gateway.setDeviceSwitch(switch, on) }
    }

    fun setDeviceChoice(choice: DeviceChoice, value: Int) {
        tuning = tuning?.let {
            when (choice) {
                DeviceChoice.CONTROLLER_LAYOUT -> it.copy(controllerLayout = value)
                DeviceChoice.TRIGGER_MODE -> it.copy(triggerMode = value)
                DeviceChoice.LIGHT_COLOR -> it.copy(lightColor = value)
                DeviceChoice.SCREEN_PWM -> it.copy(screenPwm = value)
                DeviceChoice.CHARGING_SPEED -> it.copy(chargingSpeed = value)
            }
        }
        scope.launch { gateway.setDeviceChoice(choice, value) }
    }

    /** Reads the temperatures and draw; [onRead] once root has answered. */
    /** Airplane mode as the device reads it back after the change; [onDone] then. */
    fun setAirplaneMode(on: Boolean, onDone: () -> Unit) {
        scope.launch {
            gateway.setAirplaneMode(on)
            airplane = gateway.airplaneMode()
            onDone()
        }
    }

    /** Android's battery saver as the device reads it back after the change; [onDone] then. */
    fun setBatterySaver(on: Boolean, onDone: () -> Unit) {
        scope.launch {
            gateway.setBatterySaver(on)
            batterySaver = gateway.batterySaver()
            onDone()
        }
    }

    /** One performance sample; the rates are against the previous one (none on the first). */
    fun readPerf(onRead: () -> Unit) {
        scope.launch {
            val sample = gateway.perfSample() ?: return@launch
            val now = android.os.SystemClock.uptimeMillis()
            val rates = lastSample?.let { dev.odinportal.lumen.privileged.perfRates(it, sample, now - lastSampleAt) }
            lastSample = sample
            lastSampleAt = now
            perf = PerfStats(
                fps = rates?.fps,
                cpuPercent = rates?.cpuPercent,
                gpuPercent = sample.gpuBusyPercent,
                gpuMhz = sample.gpuHz?.let { (it / 1_000_000L).toInt() },
                ramUsedMb = sample.memTotalKb?.let { total -> sample.memAvailableKb?.let { ((total - it) / 1024L).toInt() } },
                ramTotalMb = sample.memTotalKb?.let { (it / 1024L).toInt() },
            )
            onRead()
        }
    }

    /** Restart / shut down through root; true when asked (the device then goes down). */
    fun reboot() {
        scope.launch { gateway.reboot() }
    }

    fun shutdown() {
        scope.launch { gateway.shutdown() }
    }

    fun readVitals(onRead: () -> Unit) {
        scope.launch {
            vitals = gateway.deviceVitals()?.let { DeviceVitals(it.cpuTempC, it.gpuTempC, it.drawMilliwatts, it.batteryTempTenths) }
            onRead()
        }
    }

    /** A screenshot once the panel has faded ([SCREENSHOT_DELAY_MS]). */
    fun takeScreenshot() {
        scope.launch {
            kotlinx.coroutines.delay(SCREENSHOT_DELAY_MS)
            gateway.takeScreenshot()
        }
    }

    fun setLightBrightness(tenths: Int) {
        tuning = tuning?.copy(lightBrightness = tenths)
        scope.launch { gateway.setLightBrightness(tenths) }
    }

    companion object {
        /** Long enough for the panel to have faded out of the picture. */
        const val SCREENSHOT_DELAY_MS = 600L
    }
}
