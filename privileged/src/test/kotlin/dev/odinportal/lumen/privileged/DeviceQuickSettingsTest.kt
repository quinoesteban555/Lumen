package dev.odinportal.lumen.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceQuickSettingsTest {
    @Test
    fun radioCommandsAreFixedText() {
        assertEquals("svc wifi enable; echo 1", DeviceQuickSettings.radioCommand(QuickRadio.WIFI, on = true))
        assertEquals("svc wifi disable; echo 1", DeviceQuickSettings.radioCommand(QuickRadio.WIFI, on = false))
        assertEquals("svc bluetooth enable; echo 1", DeviceQuickSettings.radioCommand(QuickRadio.BLUETOOTH, on = true))
        assertEquals("svc bluetooth disable; echo 1", DeviceQuickSettings.radioCommand(QuickRadio.BLUETOOTH, on = false))
    }

    @Test
    fun theReadIsThreeCommandsEachEchoingOneLine() {
        assertEquals(
            "for k in flip_button_layout trigger_input_mode global_gamepad_to_mouse_mode joystick_led_light_picker_color;" +
                "do printf '%s ' \$(settings get system \$k);done;echo",
            DeviceQuickSettings.readLastCommand(),
        )
        assertEquals(
            "for k in performance_mode fan_mode vibrate_strength_value peak_refresh_rate;do printf '%s ' \$(settings get system \$k);done;echo",
            DeviceQuickSettings.readCommand(),
        )
        assertEquals(
            "for k in joystick_light_enabled led_light_brightness_percent is_charging_separation percent_80_charge_limit;" +
                "do printf '%s ' \$(settings get system \$k);done;settings get secure night_display_activated",
            DeviceQuickSettings.readMoreCommand(),
        )
    }

    /** PServer silently cut the one-command read (265 bytes), so root never answered and its rows all went. */
    @Test
    fun everyCommandFitsPServersWindow() {
        val commands = listOf(
            DeviceQuickSettings.readCommand(),
            DeviceQuickSettings.readMoreCommand(),
            DeviceQuickSettings.readLastCommand(),
            DeviceQuickSettings.readFourthCommand(),
            DeviceQuickSettings.vitalsCommand(),
            DeviceQuickSettings.perfCommand(),
            DeviceQuickSettings.airplaneModeCommand(false),
            DeviceQuickSettings.batterySaverCommand(false),
            DeviceQuickSettings.WIFI_NAME_READ,
            DeviceQuickSettings.REBOOT_COMMAND,
            DeviceQuickSettings.SHUTDOWN_COMMAND,
            DeviceQuickSettings.SCREENSHOT_COMMAND,
            DeviceQuickSettings.grantCommand("dev.odinportal.lumen.home.with.a.long.package.name")!!,
            DeviceQuickSettings.performanceModeCommand(2)!!,
            DeviceQuickSettings.refreshRateCommand(120)!!,
            DeviceQuickSettings.fanModeCommand(5)!!,
            DeviceQuickSettings.vibrationCommand(10)!!,
            DeviceQuickSettings.lightBrightnessCommand(10)!!,
        ) + QuickRadio.entries.map { DeviceQuickSettings.radioCommand(it, true) } +
            DeviceSwitch.entries.map { DeviceQuickSettings.switchCommand(it, true) } +
            choiceCommands()
        assertTrue(DeviceQuickSettings.switchCommand(DeviceSwitch.GAMEPAD_MOUSE, true) in commands)
        for (command in commands) {
            assertTrue(command, command.toByteArray().size <= DeviceQuickSettings.MAX_COMMAND_BYTES)
        }
    }

    @Test
    fun performanceModeSetsTheSettingAndTheVendorProperty() {
        assertEquals(
            "settings put system performance_mode 2; setprop persist.vendor.debug.mode 2; echo 1",
            DeviceQuickSettings.performanceModeCommand(2),
        )
        assertEquals(
            "settings put system performance_mode 0; setprop persist.vendor.debug.mode 0; echo 1",
            DeviceQuickSettings.performanceModeCommand(0),
        )
        assertNull(DeviceQuickSettings.performanceModeCommand(3))
        assertNull(DeviceQuickSettings.performanceModeCommand(-1))
    }

    @Test
    fun onlyTheOfferedFanModesAreWritten() {
        assertEquals("settings put system fan_mode 1; echo 1", DeviceQuickSettings.fanModeCommand(1))
        assertEquals("settings put system fan_mode 4; echo 1", DeviceQuickSettings.fanModeCommand(4))
        assertEquals("settings put system fan_mode 5; echo 1", DeviceQuickSettings.fanModeCommand(5))
        // Off and Custom stay in the device's own settings
        for (refused in listOf(0, 2, 3, 6, 7, -1, Int.MAX_VALUE)) assertNull("$refused", DeviceQuickSettings.fanModeCommand(refused))
    }

    @Test
    fun vibrationIsWrittenAsAFractionWithinItsRange() {
        assertEquals("settings put system vibrate_strength_value 0.0; echo 1", DeviceQuickSettings.vibrationCommand(0))
        assertEquals("settings put system vibrate_strength_value 0.6; echo 1", DeviceQuickSettings.vibrationCommand(6))
        assertEquals("settings put system vibrate_strength_value 1.0; echo 1", DeviceQuickSettings.vibrationCommand(10))
        assertNull(DeviceQuickSettings.vibrationCommand(11))
        assertNull(DeviceQuickSettings.vibrationCommand(-1))
    }

    @Test
    fun onlyTheOfferedRefreshRatesAreWrittenToPeakAndMin() {
        assertEquals(
            "settings put system peak_refresh_rate 60.0; settings put system min_refresh_rate 60.0; echo 1",
            DeviceQuickSettings.refreshRateCommand(60),
        )
        assertEquals(
            "settings put system peak_refresh_rate 120.0; settings put system min_refresh_rate 120.0; echo 1",
            DeviceQuickSettings.refreshRateCommand(120),
        )
        for (refused in listOf(0, 30, 90, 144, -60, Int.MAX_VALUE)) assertNull("$refused", DeviceQuickSettings.refreshRateCommand(refused))
    }

    @Test
    fun switchCommandsAreFixedText() {
        assertEquals("settings put system joystick_light_enabled 1,1; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.STICK_LIGHTS, true))
        assertEquals("settings put system joystick_light_enabled 0,0; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.STICK_LIGHTS, false))
        assertEquals("settings put system is_charging_separation 1; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.BYPASS_CHARGING, true))
        assertEquals("settings put system is_charging_separation 0; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.BYPASS_CHARGING, false))
        assertEquals("settings put system percent_80_charge_limit 1; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.CHARGE_LIMIT, true))
        assertEquals("settings put system percent_80_charge_limit 0; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.CHARGE_LIMIT, false))
        assertEquals("settings put secure night_display_activated 1; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.NIGHT_LIGHT, true))
        assertEquals("settings put secure night_display_activated 0; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.NIGHT_LIGHT, false))
        assertEquals("settings put system global_gamepad_to_mouse_mode 1; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.GAMEPAD_MOUSE, true))
        assertEquals("settings put system global_gamepad_to_mouse_mode 0; echo 1", DeviceQuickSettings.switchCommand(DeviceSwitch.GAMEPAD_MOUSE, false))
    }

    /** Every value of every choice, so a new value or choice is checked too. */
    @Test
    fun theFourthReadsUnsetValuesAreTheDevicesDefaults() {
        val head = "0 4 0.2 120.0 1,1 0.5 0 0 0 1 2 0 #2BE0D8,#2BE0D8"
        val unset = DeviceQuickSettings.parse("$head null null null null")!!
        assertEquals(false, unset.keepScreenOn)
        assertEquals(false, unset.monoAudio)
        assertEquals(1, unset.screenPwm)
        assertEquals(0, unset.chargingSpeed)
        val set = DeviceQuickSettings.parse("$head 1 1 0 1")!!
        assertEquals(true, set.keepScreenOn)
        assertEquals(true, set.monoAudio)
        assertEquals(0, set.screenPwm)
        assertEquals(1, set.chargingSpeed)
        assertEquals(
            listOf("settings put system keep_screen_on 1; echo 1", "settings put system master_mono 0; echo 1"),
            listOf(DeviceQuickSettings.switchCommand(DeviceSwitch.KEEP_SCREEN_ON, true), DeviceQuickSettings.switchCommand(DeviceSwitch.MONO_AUDIO, false)),
        )
    }

    /** The device's real reply, discharging. */
    @Test
    fun vitalsReadTheTemperaturesAndTheDraw() {
        assertEquals(DeviceVitals(cpuTempC = 40, gpuTempC = 38, drawMilliwatts = 1435, batteryTempTenths = 280), DeviceQuickSettings.parseVitals("39700 38200 -366222 3918875 280\n"))
        // charging: the draw goes negative; a zone not there reads 0 and is left out
        assertEquals(DeviceVitals(cpuTempC = 50, gpuTempC = null, drawMilliwatts = -3919, batteryTempTenths = 301), DeviceQuickSettings.parseVitals("50100 0 1000000 3918875 301"))
        assertNull(DeviceQuickSettings.parseVitals("sh: awk: not found"))
        assertNull(DeviceQuickSettings.parseVitals(null))
    }

    @Test
    fun perfIsOneTaggedLine() {
        assertEquals(
            "cd /sys/class/kgsl/kgsl-3d0;echo f\$(service call SurfaceFlinger 1013|grep -o '[0-9a-f]\\{8\\}') \$(head -1 /proc/stat) " +
                "g\$(cat gpu_busy_percentage) h\$(cat devfreq/cur_freq) \$(grep -E '^Mem(T|A)' /proc/meminfo)",
            DeviceQuickSettings.perfCommand(),
        )
    }

    @Test
    fun perfReadsTheDevicesReply() {
        // as the device answered
        val reply = "f000d7fd4 cpu  1630760 28984 956486 25877858 6684 226366 41087 3266 0 0 g0 % h967000000 MemTotal: 15504108 kB MemAvailable: 10415452 kB\n"
        assertEquals(
            PerfSample(
                frames = 0xd7fd4,
                cpuTotal = 1630760L + 28984 + 956486 + 25877858 + 6684 + 226366 + 41087 + 3266,
                cpuIdle = 25877858L + 6684,
                gpuBusyPercent = 0,
                gpuHz = 967_000_000,
                memTotalKb = 15_504_108,
                memAvailableKb = 10_415_452,
            ),
            DeviceQuickSettings.parsePerf(reply),
        )
    }

    @Test
    fun perfKeepsWhatReadAndDropsTheRest() {
        // SurfaceFlinger refused, the GPU nodes missing, meminfo cut short
        assertEquals(
            PerfSample(null, 1000, 850, null, null, 16, null),
            DeviceQuickSettings.parsePerf("f cpu 100 0 50 800 50 0 0 0 g h MemTotal: 16 kB MemAv"),
        )
        // the frame counter and the GPU share alone
        assertEquals(PerfSample(0xd634d, null, null, 34, null, null, null), DeviceQuickSettings.parsePerf("f000d634d cpu 1 2 g34 %"))
        // an out-of-range busy share and a too-short cpu line are dropped
        assertEquals(PerfSample(null, null, null, null, 5, null, null), DeviceQuickSettings.parsePerf("g140 % h5 cpu 1 2 3 4"))
        assertNull(DeviceQuickSettings.parsePerf("sh: service: not found"))
        assertNull(DeviceQuickSettings.parsePerf(""))
        assertNull(DeviceQuickSettings.parsePerf(null))
    }

    @Test
    fun perfRatesComeFromTheDeltas() {
        val prev = PerfSample(1000, 10_000, 8_000, 10, 1, 16, 10)
        val next = PerfSample(1060, 11_000, 8_250, 20, 1, 16, 10)
        assertEquals(PerfRates(fps = 60f, cpuPercent = 75), DeviceQuickSettings.perfRates(prev, next, 1000))
        assertEquals(PerfRates(fps = 120f, cpuPercent = 75), DeviceQuickSettings.perfRates(prev, next, 500))
        // counters that wrapped or reset, or a missing one
        assertEquals(PerfRates(null, null), DeviceQuickSettings.perfRates(next, prev, 1000))
        assertEquals(PerfRates(null, 75), DeviceQuickSettings.perfRates(prev.copy(frames = null), next, 1000))
        assertEquals(PerfRates(60f, null), DeviceQuickSettings.perfRates(prev, next.copy(cpuIdle = null), 1000))
        // no time passed; no CPU time passed
        assertEquals(PerfRates(null, null), DeviceQuickSettings.perfRates(prev, next.copy(cpuTotal = 10_000), 0))
        // idle grew more than the total
        assertEquals(PerfRates(60f, null), DeviceQuickSettings.perfRates(prev, next.copy(cpuIdle = 9_500), 1000))
    }

    @Test
    fun airplaneAndBatterySaverReadBackOnTheSameLine() {
        assertEquals("cmd connectivity airplane-mode enable;settings get global airplane_mode_on", DeviceQuickSettings.airplaneModeCommand(true))
        assertEquals("cmd connectivity airplane-mode disable;settings get global airplane_mode_on", DeviceQuickSettings.airplaneModeCommand(false))
        assertEquals("settings get global airplane_mode_on", DeviceQuickSettings.AIRPLANE_MODE_READ)
        assertEquals("cmd power set-mode 1;settings get global low_power", DeviceQuickSettings.batterySaverCommand(true))
        assertEquals("cmd power set-mode 0;settings get global low_power", DeviceQuickSettings.batterySaverCommand(false))
        assertEquals("settings get global low_power", DeviceQuickSettings.BATTERY_SAVER_READ)
        assertEquals(true, DeviceQuickSettings.parseFlag("1\n"))
        assertEquals(false, DeviceQuickSettings.parseFlag(" 0 "))
        assertNull(DeviceQuickSettings.parseFlag("null"))
        assertNull(DeviceQuickSettings.parseFlag("Error: unknown command"))
        assertNull(DeviceQuickSettings.parseFlag(null))
    }

    @Test
    fun wifiNameIsThePrimaryConnectionsQuotedName() {
        assertEquals("cmd wifi status|grep -m1 'Wifi is connected to \"'", DeviceQuickSettings.WIFI_NAME_READ)
        assertEquals("SamsungSmartToilet5G", DeviceQuickSettings.parseWifiName("Wifi is connected to \"SamsungSmartToilet5G\"\n"))
        assertEquals("Cafe \"2\" net", DeviceQuickSettings.parseWifiName("Wifi is connected to \"Cafe \"2\" net\""))
        // not connected: grep prints nothing
        assertNull(DeviceQuickSettings.parseWifiName(""))
        assertNull(DeviceQuickSettings.parseWifiName("Wifi is not connected"))
        assertNull(DeviceQuickSettings.parseWifiName("Wifi is connected to \"\""))
        assertNull(DeviceQuickSettings.parseWifiName(null))
    }

    @Test
    fun rebootAndShutdownRunDetached() {
        assertEquals("(svc power reboot)>/dev/null 2>&1 & echo 1", DeviceQuickSettings.REBOOT_COMMAND)
        assertEquals("(svc power shutdown)>/dev/null 2>&1 & echo 1", DeviceQuickSettings.SHUTDOWN_COMMAND)
    }

    private fun choiceCommands(): List<String> = DeviceChoice.entries.flatMap { choice ->
        (-1..DeviceQuickSettings.LIGHT_COLORS.size).mapNotNull { DeviceQuickSettings.choiceCommand(choice, it) }
    }

    @Test
    fun choiceCommandsTakeOnlyTheChoicesValues() {
        assertEquals("settings put system flip_button_layout 0; echo 1", DeviceQuickSettings.choiceCommand(DeviceChoice.CONTROLLER_LAYOUT, 0))
        assertEquals("settings put system flip_button_layout 1; echo 1", DeviceQuickSettings.choiceCommand(DeviceChoice.CONTROLLER_LAYOUT, 1))
        for (refused in listOf(-1, 2, Int.MAX_VALUE)) assertNull("$refused", DeviceQuickSettings.choiceCommand(DeviceChoice.CONTROLLER_LAYOUT, refused))
        for (mode in 0..2) {
            assertEquals("settings put system trigger_input_mode $mode; echo 1", DeviceQuickSettings.choiceCommand(DeviceChoice.TRIGGER_MODE, mode))
        }
        for (refused in listOf(-1, 3, Int.MIN_VALUE)) assertNull("$refused", DeviceQuickSettings.choiceCommand(DeviceChoice.TRIGGER_MODE, refused))
        assertEquals(2 + 3 + DeviceQuickSettings.LIGHT_COLORS.size + 2 + 2, choiceCommands().size)
        assertEquals("settings put system display_pwm_value 0; echo 1", DeviceQuickSettings.choiceCommand(DeviceChoice.SCREEN_PWM, 0))
        assertEquals("settings put system charging_limit_power_limit 1; echo 1", DeviceQuickSettings.choiceCommand(DeviceChoice.CHARGING_SPEED, 1))
        assertNull(DeviceQuickSettings.choiceCommand(DeviceChoice.SCREEN_PWM, 2))
        assertNull(DeviceQuickSettings.choiceCommand(DeviceChoice.CHARGING_SPEED, -1))
    }

    /** Unquoted, the shell read `#2BE0D8,#2BE0D8` as a comment and `settings put` got no value. */
    @Test
    fun theLightColourIsQuotedAndWrittenForBothSticks() {
        assertEquals(
            "settings put system joystick_led_light_picker_color '#2BE0D8,#2BE0D8'; echo 1",
            DeviceQuickSettings.choiceCommand(DeviceChoice.LIGHT_COLOR, 0),
        )
        DeviceQuickSettings.LIGHT_COLORS.forEachIndexed { place, rgb ->
            assertEquals(
                "settings put system joystick_led_light_picker_color '#$rgb,#$rgb'; echo 1",
                DeviceQuickSettings.choiceCommand(DeviceChoice.LIGHT_COLOR, place),
            )
        }
        assertNull(DeviceQuickSettings.choiceCommand(DeviceChoice.LIGHT_COLOR, -1))
        assertNull(DeviceQuickSettings.choiceCommand(DeviceChoice.LIGHT_COLOR, DeviceQuickSettings.LIGHT_COLORS.size))
    }

    @Test
    fun lightBrightnessIsWrittenAsAFractionFromOneToTen() {
        assertEquals("settings put system led_light_brightness_percent 0.1; echo 1", DeviceQuickSettings.lightBrightnessCommand(1))
        assertEquals("settings put system led_light_brightness_percent 0.5; echo 1", DeviceQuickSettings.lightBrightnessCommand(5))
        assertEquals("settings put system led_light_brightness_percent 1.0; echo 1", DeviceQuickSettings.lightBrightnessCommand(10))
        // off is the stick lights switch, not a brightness
        for (refused in listOf(0, 11, -1, Int.MAX_VALUE)) assertNull("$refused", DeviceQuickSettings.lightBrightnessCommand(refused))
    }

    @Test
    fun theGrantTakesOnlyAValidPackageName() {
        assertEquals(
            "appops set dev.odinportal.lumen.home WRITE_SETTINGS allow; cmd notification allow_dnd dev.odinportal.lumen.home; echo 1",
            DeviceQuickSettings.grantCommand("dev.odinportal.lumen.home"),
        )
        for (bad in listOf("", "dev.lumen; reboot", "dev.lumen && id", "dev lumen", "\$(id)", "dev.lumen\nreboot", "x".repeat(300))) {
            assertNull(bad, DeviceQuickSettings.grantCommand(bad))
        }
    }

    @Test
    fun noCommandCarriesAnythingButItsOwnText() {
        val commands = listOfNotNull(
            DeviceQuickSettings.radioCommand(QuickRadio.WIFI, true),
            DeviceQuickSettings.performanceModeCommand(1),
            DeviceQuickSettings.fanModeCommand(4),
            DeviceQuickSettings.vibrationCommand(5),
            DeviceQuickSettings.refreshRateCommand(120),
            DeviceQuickSettings.grantCommand("dev.odinportal.lumen.home"),
            DeviceQuickSettings.lightBrightnessCommand(4),
        ) + DeviceSwitch.entries.flatMap { listOf(DeviceQuickSettings.switchCommand(it, true), DeviceQuickSettings.switchCommand(it, false)) } +
            choiceCommands()
        assertEquals(7 + DeviceSwitch.entries.size * 2 + choiceCommands().size, commands.size)
        // every command answers one line PServer keeps
        assertTrue(commands.all { it.endsWith("; echo 1") })
    }

    @Test
    fun parseReadsTheDevicesReply() {
        assertEquals(DeviceTuningValues(2, 4, 6), DeviceQuickSettings.parse("2 4 0.6"))
        assertEquals(DeviceTuningValues(0, 1, 10), DeviceQuickSettings.parse("  0\t1  1.0\n"))
        assertEquals(DeviceTuningValues(1, 5, 0), DeviceQuickSettings.parse("1 5 0"))
        // a float's tenths rounded, not truncated
        assertEquals(3, DeviceQuickSettings.parse("1 5 0.29999")?.vibrationTenths)
    }

    @Test
    fun parseReadsTheRefreshRateWhenTheDeviceReportsIt() {
        assertEquals(DeviceTuningValues(0, 4, 2, 120), DeviceQuickSettings.parse("0 4 0.2 120.00001"))
        assertEquals(60, DeviceQuickSettings.parse("0 4 0.2 60.0")?.refreshRate)
        assertEquals(120, DeviceQuickSettings.parse("0 4 0.2 120")?.refreshRate)
        // the three-value reply of an older read still parses, with no refresh rate
        assertEquals(DeviceTuningValues(0, 4, 2, null), DeviceQuickSettings.parse("0 4 0.2"))
        // a rate the panel doesn't offer, or none set, is left out; the rest is kept
        assertEquals(DeviceTuningValues(0, 4, 2, null), DeviceQuickSettings.parse("0 4 0.2 90.0"))
        assertEquals(DeviceTuningValues(0, 4, 2, null), DeviceQuickSettings.parse("0 4 0.2 null"))
    }

    @Test
    fun parseReadsTheWholeNineValueReply() {
        assertEquals(
            DeviceTuningValues(0, 4, 2, 120, stickLights = true, lightTenths = 2, bypassCharging = false, chargeLimit = true, nightLight = false),
            DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0"),
        )
        val flipped = DeviceQuickSettings.parse("1 5 0.5 60.0 0,0 1.0 1 0 1")!!
        assertEquals(false, flipped.stickLights)
        assertEquals(10, flipped.lightTenths)
        assertEquals(true, flipped.bypassCharging)
        assertEquals(false, flipped.chargeLimit)
        assertEquals(true, flipped.nightLight)
        // a single flag reads too
        assertEquals(true, DeviceQuickSettings.parse("0 4 0.2 120.0 1 0.5 0 0 0")?.stickLights)
        assertEquals(false, DeviceQuickSettings.parse("0 4 0.2 120.0 0 0.5 0 0 0")?.stickLights)
    }

    /** The device's real reply to the three reads, joined. */
    @Test
    fun parseReadsTheWholeThirteenValueReply() {
        assertEquals(
            DeviceTuningValues(
                0, 4, 2, 120, stickLights = true, lightTenths = 2, bypassCharging = false, chargeLimit = true, nightLight = null,
                controllerLayout = 1, triggerMode = 2, gamepadMouse = false, lightColor = 1, lightRgb = 0x00FFFF,
            ),
            DeviceQuickSettings.parse("0 4 0.2 120.0  1,1 0.17 0 1 null 1 null null #FF00FFFF,#FF00FFFF "),
        )
        val set = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 0 1 1 #FF2020,#FF2020")!!
        assertEquals(0, set.controllerLayout)
        assertEquals(1, set.triggerMode)
        assertEquals(true, set.gamepadMouse)
        assertEquals(2, set.lightColor)
        assertEquals(false, DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 0 0 0 null")?.gamepadMouse)
        assertEquals(0, DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 0 0 0 null")?.triggerMode)
    }

    @Test
    fun parseReadsTheLightColourByItsRgb() {
        fun color(part: String) = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 1 2 0 $part")?.lightColor
        DeviceQuickSettings.LIGHT_COLORS.forEachIndexed { place, rgb ->
            assertEquals(rgb, place, color("#$rgb,#$rgb"))
            // the device's own ARGB form, its alpha dropped, in any case
            assertEquals(rgb, place, color("#FF$rgb,#FF$rgb"))
            assertEquals(rgb, place, color("#80${rgb.lowercase()}"))
        }
        // the first stick's colour counts
        assertEquals(2, color("#FF2020,#00FFFF"))
        // a colour Quick settings doesn't offer, or none set
        assertNull(color("#123456,#123456"))
        assertNull(color("null"))
        // a number where the colour belongs
        assertNull(color("1"))
    }

    /** Any light colour reads as its RGB (for fading the lights to it), not only the ones Quick settings offers. */
    @Test
    fun parseReadsAnyLightColourAsRgb() {
        fun rgb(part: String) = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 1 2 0 $part")?.lightRgb
        assertEquals(0x123456, rgb("#123456,#123456"))
        assertEquals(0xFF3586, rgb("#FFFF3586,#FFFF3586"))
        assertNull(rgb("null"))
    }

    /** The one light read: on, brightness and colour, as the device answers it. */
    @Test
    fun lightsReadParsesOnBrightnessAndColour() {
        val lights = DeviceQuickSettings.parseLights("1,1 0.1 #FF2020,#FF2020 ")!!
        assertEquals(true, lights.stickLights)
        assertEquals(1, lights.lightTenths)
        assertEquals(0xFF2020, lights.lightRgb)
        assertEquals(false, DeviceQuickSettings.parseLights("0,0 0.5 #FF2BE0D8,#FF2BE0D8")?.stickLights)
        assertNull(DeviceQuickSettings.parseLights("1,1 0.1"))
        assertNull(DeviceQuickSettings.parseLights(null))
        assertTrue(DeviceQuickSettings.readLightsCommand().length <= DeviceQuickSettings.MAX_COMMAND_BYTES)
    }

    /** The light frames command: integers only, on and off when asked, and always within PServer's limit. */
    @Test
    fun lightFramesCommandFitsAndHoldsOnlyFrames() {
        val cmd = DeviceQuickSettings.lightFramesCommand(listOf(0x190303, 0x0C0101, 0), enableFirst = false, disableAfter = true)!!
        assertTrue(cmd, cmd.contains("for c in 1-25:3:3 1-12:1:1 1-0:0:0;"))
        assertTrue(cmd.contains("echo 0>sn3112l/led/enable"))
        assertFalse(cmd.contains("echo 1>sn3112l/led/enable"))
        assertTrue(cmd.endsWith("echo 1"))
        // a long fade is thinned to fit, its first and last frames kept
        val long = (0..40).map { (it * 6) shl 16 }
        val thin = DeviceQuickSettings.lightFramesCommand(long, enableFirst = true, disableAfter = false)!!
        assertTrue(thin.length <= DeviceQuickSettings.MAX_COMMAND_BYTES)
        assertTrue(thin.contains("for c in 1-0:0:0 "))
        assertTrue(thin.contains(" 1-240:0:0;"))
        assertTrue(thin.contains("echo 1>sn3112l/led/enable"))
        // nothing out of range gets through
        assertNull(DeviceQuickSettings.lightFramesCommand(listOf(0x1000000), enableFirst = false, disableAfter = false))
        assertNull(DeviceQuickSettings.lightFramesCommand(emptyList(), enableFirst = false, disableAfter = false))
        assertNull(DeviceQuickSettings.lightFramesCommand(listOf(0), enableFirst = false, disableAfter = false, frameSeconds = "1;reboot"))
    }

    @Test
    fun parseLeavesOutChoicesOutOfRangeAndDefaultsTheUnsetOnes() {
        val wild = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 2 3 2 null")!!
        assertNull(wild.controllerLayout)
        assertNull(wild.triggerMode)
        assertNull(wild.gamepadMouse)
        assertNull(wild.lightColor)
        // never changed on the device: its own defaults (Both triggers, no mouse); an unset layout stays unknown
        val unset = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 null null null null")!!
        assertNull(unset.controllerLayout)
        assertEquals(2, unset.triggerMode)
        assertEquals(false, unset.gamepadMouse)
        assertNull(unset.lightColor)
        // the shorter forms report none of them
        val nine = DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0")!!
        assertNull(nine.controllerLayout)
        assertNull(nine.triggerMode)
        assertNull(nine.gamepadMouse)
        assertNull(nine.lightColor)
    }

    @Test
    fun parseLeavesOutSwitchesTheDeviceDidntReport() {
        assertEquals(DeviceTuningValues(0, 4, 2, 120), DeviceQuickSettings.parse("0 4 0.2 120.0 null null null null null"))
        // a flag list is not a single switch value
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.5 1,1 0 0")?.bypassCharging)
        // a number where a flag list belongs is left out
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 0.5 0.5 0 0 0")?.stickLights)
        // the light's brightness held to its range
        assertEquals(10, DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 3.0 0 0 0")?.lightTenths)
        assertEquals(1, DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.0 0 0 0")?.lightTenths)
        // the shorter forms report no switches
        val four = DeviceQuickSettings.parse("0 4 0.2 120.0")!!
        assertNull(four.stickLights)
        assertNull(four.lightTenths)
        assertNull(four.nightLight)
    }

    @Test
    fun parseLeavesOutWhatTheDeviceDidntReport() {
        assertEquals(DeviceTuningValues(null, null, null), DeviceQuickSettings.parse("null null null"))
        assertEquals(DeviceTuningValues(1, null, 6), DeviceQuickSettings.parse("1 null 0.6"))
        // fan modes the panel doesn't offer are still read (Off, Custom); unknown ones and other modes aren't
        assertEquals(0, DeviceQuickSettings.parse("0 0 0.5")?.fanMode)
        assertEquals(6, DeviceQuickSettings.parse("0 6 0.5")?.fanMode)
        assertNull(DeviceQuickSettings.parse("0 7 0.5")?.fanMode)
        assertNull(DeviceQuickSettings.parse("3 4 0.5")?.performanceMode)
        // vibration held to its range
        assertEquals(10, DeviceQuickSettings.parse("0 4 2.5")?.vibrationTenths)
        assertEquals(0, DeviceQuickSettings.parse("0 4 -1")?.vibrationTenths)
    }

    @Test
    fun parseRefusesAReplyThatIsntThreeFourOrNineValues() {
        assertNull(DeviceQuickSettings.parse(null))
        assertNull(DeviceQuickSettings.parse(""))
        assertNull(DeviceQuickSettings.parse("garbage"))
        assertNull(DeviceQuickSettings.parse("1 4"))
        assertNull(DeviceQuickSettings.parse("1 4 0.6 120 extra"))
        assertNull(DeviceQuickSettings.parse("sh: settings: not found"))
        // an error of three or four words is not a reply
        assertNull(DeviceQuickSettings.parse("1 4 0.6 extra"))
        assertNull(DeviceQuickSettings.parse("Error: permission denied"))
        // five to eight values, or ten, are no form of the read
        val whole = "0 4 0.2 120.0 1,1 0.17 0 1 0".split(" ")
        for (size in listOf(5, 6, 7, 8)) assertNull("$size", DeviceQuickSettings.parse(whole.take(size).joinToString(" ")))
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 0 1"))
        val thirteen = "0 4 0.2 120.0 1,1 0.17 0 1 null 1 null null #FF00FFFF,#FF00FFFF".split(" ")
        for (size in listOf(10, 11, 12)) assertNull("$size", DeviceQuickSettings.parse(thirteen.take(size).joinToString(" ")))
        assertNull(DeviceQuickSettings.parse((thirteen + "1").joinToString(" ")))
        // nor a word or a broken colour among thirteen
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 null 1 null null cyan"))
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 null 1 null null #FF00F"))
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1 0.17 0 1 null 1 null null #FF00FFFF,"))
        // nor is a word among nine
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 on 0.17 0 1 0"))
        assertNull(DeviceQuickSettings.parse("0 4 0.2 120.0 1,1, 0.17 0 1 0"))
    }

    @Test
    fun okIsTheEchoedOne() {
        assertTrue(DeviceQuickSettings.ok("1"))
        assertTrue(DeviceQuickSettings.ok("1\n"))
        assertFalse(DeviceQuickSettings.ok(null))
        assertFalse(DeviceQuickSettings.ok(""))
        assertFalse(DeviceQuickSettings.ok("0"))
        assertFalse(DeviceQuickSettings.ok("Error: permission denied"))
    }
}
