package dev.odinportal.lumen.home.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The top bar's battery colour (user, 2026-12-05): green charging, yellow on battery saver, red at 20 % or less. */
class BatteryToneTest {
    @Test
    fun chargingBeatsSaverBeatsLow() {
        assertEquals(BatteryTone.CHARGING, batteryTone(level = 5, charging = true, saver = true))
        assertEquals(BatteryTone.SAVER, batteryTone(level = 5, charging = false, saver = true))
        assertEquals(BatteryTone.LOW, batteryTone(level = 20, charging = false, saver = false))
        assertEquals(BatteryTone.NORMAL, batteryTone(level = 21, charging = false, saver = false))
        assertEquals(BatteryTone.NORMAL, batteryTone(level = 100, charging = false, saver = false))
    }
}

class OnChargerTest {
    @Test
    fun pluggedInIsNotChargingUntilEnergyGoesIn() {
        val discharging = android.os.BatteryManager.BATTERY_STATUS_DISCHARGING
        org.junit.Assert.assertTrue(dev.odinportal.lumen.home.shell.isOnCharger(discharging, android.os.BatteryManager.BATTERY_PLUGGED_AC))
        org.junit.Assert.assertFalse(dev.odinportal.lumen.home.shell.isCharging(discharging))
        org.junit.Assert.assertFalse(dev.odinportal.lumen.home.shell.isOnCharger(discharging, 0))
        org.junit.Assert.assertTrue(dev.odinportal.lumen.home.shell.isCharging(android.os.BatteryManager.BATTERY_STATUS_CHARGING))
    }
}

/** Passthrough charging shows (user, 2026-12-05: "a different indication in the battery ... so we know it's working"). */
class PassthroughTest {
    private val discharging = android.os.BatteryManager.BATTERY_STATUS_DISCHARGING
    private val notCharging = android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING
    private val charging = android.os.BatteryManager.BATTERY_STATUS_CHARGING
    private val ac = android.os.BatteryManager.BATTERY_PLUGGED_AC

    @Test
    fun onlyPluggedInWithSeparationOnAndTheBatteryResting() {
        org.junit.Assert.assertTrue(dev.odinportal.lumen.home.shell.isPassthrough(discharging, ac, separationOn = true))
        org.junit.Assert.assertTrue(dev.odinportal.lumen.home.shell.isPassthrough(notCharging, ac, separationOn = true))
        // separation off: plugged in at the charge limit is not passthrough
        org.junit.Assert.assertFalse(dev.odinportal.lumen.home.shell.isPassthrough(discharging, ac, separationOn = false))
        // unplugged, or the battery actually filling
        org.junit.Assert.assertFalse(dev.odinportal.lumen.home.shell.isPassthrough(discharging, 0, separationOn = true))
        org.junit.Assert.assertFalse(dev.odinportal.lumen.home.shell.isPassthrough(charging, ac, separationOn = true))
    }

    /** User, 2026-12-05: "as long as the device is charging, it should stay green": filling, at the limit or passthrough. */
    @Test
    fun onTheChargerItStaysGreen() {
        assertEquals(BatteryTone.CHARGING, batteryTone(level = 80, charging = false, saver = true, plugged = true))
        assertEquals(BatteryTone.CHARGING, batteryTone(level = 10, charging = false, saver = false, plugged = true))
        assertEquals(BatteryTone.NORMAL, batteryTone(level = 80, charging = false, saver = false, plugged = false))
    }

    /** User, 2026-12-05: "do color blue if passthrough is enabled". */
    @Test
    fun passthroughIsBlue() {
        assertEquals(BatteryTone.PASSTHROUGH, batteryTone(level = 80, charging = false, saver = true, plugged = true, passthrough = true))
        assertEquals(BatteryTone.CHARGING, batteryTone(level = 80, charging = true, saver = false, plugged = true, passthrough = false))
    }
}
