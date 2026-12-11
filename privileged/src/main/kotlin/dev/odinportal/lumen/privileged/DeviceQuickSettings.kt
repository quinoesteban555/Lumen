package dev.odinportal.lumen.privileged

/** A radio Quick settings switches through root. */
enum class QuickRadio { WIFI, BLUETOOTH }

/** An on / off setting of the device's that Quick settings switches through root (each watched by the device's system service). */
enum class DeviceSwitch { STICK_LIGHTS, BYPASS_CHARGING, CHARGE_LIMIT, NIGHT_LIGHT, GAMEPAD_MOUSE, KEEP_SCREEN_ON, MONO_AUDIO }

/** A setting of the device's with a few values that Quick settings picks through root. */
enum class DeviceChoice {
    /** `system flip_button_layout`: 1 Xbox, 0 Retro (A / B and X / Y swapped). */
    CONTROLLER_LAYOUT,

    /** `system trigger_input_mode`: 0 Analog, 1 Digital, 2 Both. */
    TRIGGER_MODE,

    /** `system joystick_led_light_picker_color`: one of [DeviceQuickSettings.LIGHT_COLORS], by its place. */
    LIGHT_COLOR,

    /** `system display_pwm_value`: 1 for 1 kHz, 0 for 3.3 kHz. */
    SCREEN_PWM,

    /** `system charging_limit_power_limit`: 0 Fast (9 V), 1 Slow (5 V). */
    CHARGING_SPEED,
}

/** The device's temperatures and power draw as read through root; a null field that didn't read. */
data class DeviceVitals(
    /** The hottest CPU zone, whole degrees C. */
    val cpuTempC: Int?,
    /** The GPU, whole degrees C. */
    val gpuTempC: Int?,
    /** What the battery gives (positive) or takes (negative), in milliwatts. */
    val drawMilliwatts: Int?,
    /** The battery, tenths of a degree C. */
    val batteryTempTenths: Int?,
)

/** One reading of the device's counters through root, for working out rates between two; a null field that didn't read. */
data class PerfSample(
    /** SurfaceFlinger's composed-frame counter (a 32-bit count that wraps). */
    val frames: Long?,
    /** All CPU time in `/proc/stat`'s first line, in clock ticks. */
    val cpuTotal: Long?,
    /** Idle and iowait CPU time, in clock ticks. */
    val cpuIdle: Long?,
    /** The GPU's busy share, 0 to 100. */
    val gpuBusyPercent: Int?,
    /** The GPU's clock now, in Hz. */
    val gpuHz: Long?,
    val memTotalKb: Long?,
    val memAvailableKb: Long?,
)

/** Rates between two [PerfSample]s; null when a counter was missing or went backwards. */
data class PerfRates(val fps: Float?, val cpuPercent: Int?)

/** The frame rate and CPU load between two samples taken [elapsedMs] apart. */
fun perfRates(prev: PerfSample, next: PerfSample, elapsedMs: Long): PerfRates = DeviceQuickSettings.perfRates(prev, next, elapsedMs)

/** The device's own tuning as read through root; a null field the device didn't report. */
data class DeviceTuningValues(
    /** `system performance_mode`: 0 Normal, 1 Performance, 2 High. */
    val performanceMode: Int?,
    /** `system fan_mode`: 0 Off, 1 Quiet, 4 Smart, 5 Sport, 6 Custom (the panel sets only Quiet, Smart and Sport). */
    val fanMode: Int?,
    /** `system vibrate_strength_value` (0.0 to 1.0) in tenths. */
    val vibrationTenths: Int?,
    /** `system peak_refresh_rate` in whole Hz (the device's screen runs at 60 or 120). */
    val refreshRate: Int? = null,
    /** `system joystick_light_enabled` ("1,1": both sticks' lights on). */
    val stickLights: Boolean? = null,
    /** `system led_light_brightness_percent` (0.0 to 1.0) in tenths. */
    val lightTenths: Int? = null,
    /** `system is_charging_separation`: plugged in, the device runs from the charger and leaves the battery alone. */
    val bypassCharging: Boolean? = null,
    /** `system percent_80_charge_limit`: charging stops at 80 %. */
    val chargeLimit: Boolean? = null,
    /** `secure night_display_activated`. */
    val nightLight: Boolean? = null,
    /** 1 Xbox, 0 Retro. */
    val controllerLayout: Int? = null,
    /** 0 Analog, 1 Digital, 2 Both. */
    val triggerMode: Int? = null,
    /** `system global_gamepad_to_mouse_mode`: the controller drives a mouse pointer. */
    val gamepadMouse: Boolean? = null,
    /** The sticks' light colour's place in [DeviceQuickSettings.LIGHT_COLORS]; null for a colour not among them. */
    val lightColor: Int? = null,
    /** The first stick's light colour as 0xRRGGBB, any colour (for fading the lights to it). */
    val lightRgb: Int? = null,
    /** `system keep_screen_on`. */
    val keepScreenOn: Boolean? = null,
    /** `system master_mono`. */
    val monoAudio: Boolean? = null,
    /** `system display_pwm_value`: 1 (1 kHz) or 0 (3.3 kHz). */
    val screenPwm: Int? = null,
    /** `system charging_limit_power_limit`: 0 Fast, 1 Slow. */
    val chargingSpeed: Int? = null,
)

/**
 * The commands behind the in-game Quick settings' root controls (Wi-Fi, Bluetooth, the device's performance mode, fan and
 * vibration strength, and allowing Lumen's own brightness and Do Not Disturb). Fixed text with only checked integers or a
 * validated package name in it, so no caller text reaches PServer. Each ends by echoing one line back (PServer keeps the
 * first line). The device's keys and how they apply come from its Game Assistant and Settings apps: the performance mode
 * takes effect through `persist.vendor.debug.mode`, the fan and vibration through the device's settings app watching them.
 */
internal object DeviceQuickSettings {
    val PERFORMANCE_MODES = setOf(0, 1, 2)
    val FAN_MODES = setOf(1, 4, 5)
    const val VIBRATION_MAX = 10
    val REFRESH_RATES = setOf(60, 120)
    const val LIGHT_MAX = 10
    private val FLAGS = Regex("[01](,[01])*")
    private val COLORS = Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?(,#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?)*")

    /** The sticks' light colours Quick settings offers (RGB): the device's own cyan first. */
    val LIGHT_COLORS = listOf("2BE0D8", "00FFFF", "FF2020", "20FF40", "2060FF", "A040FF", "FFFFFF")
    private val WHITESPACE = Regex("[ \t]+")

    fun radioCommand(radio: QuickRadio, on: Boolean): String {
        val verb = if (on) "enable" else "disable"
        return when (radio) {
            QuickRadio.WIFI -> "svc wifi $verb; echo 1"
            QuickRadio.BLUETOOTH -> "svc bluetooth $verb; echo 1"
        }
    }

    /**
     * The read, in two (PServer cuts a command past [MAX_COMMAND_BYTES]): the tuning's first four values, then the
     * lights, charging and Night Light. Each answers one line of values, joined with a space before [parse].
     */
    fun readCommand(): String =
        "for k in performance_mode fan_mode vibrate_strength_value peak_refresh_rate;do printf '%s ' \$(settings get system \$k);done;echo"

    fun readMoreCommand(): String =
        "for k in joystick_light_enabled led_light_brightness_percent is_charging_separation percent_80_charge_limit;" +
            "do printf '%s ' \$(settings get system \$k);done;settings get secure night_display_activated"

    fun readLastCommand(): String =
        "for k in flip_button_layout trigger_input_mode global_gamepad_to_mouse_mode joystick_led_light_picker_color;" +
            "do printf '%s ' \$(settings get system \$k);done;echo"

    /** Just the sticks' lights (on, brightness, colour) in one read, for fading them at screen off. */
    fun readLightsCommand(): String =
        "for k in joystick_light_enabled led_light_brightness_percent joystick_led_light_picker_color;" +
            "do printf '%s ' \$(settings get system \$k);done;echo"

    fun parseLights(reply: String?): DeviceTuningValues? {
        val parts = reply?.trim()?.split(WHITESPACE)?.takeIf { it.size == 3 } ?: return null
        return DeviceTuningValues(
            performanceMode = null, fanMode = null, vibrationTenths = null,
            stickLights = parts[0].takeIf { FLAGS.matches(it) }?.let { '1' in it },
            lightTenths = parts[1].toFloatOrNull()?.let { kotlin.math.round(it * 10f).toInt().coerceIn(1, LIGHT_MAX) },
            lightRgb = firstRgb(parts[2]),
        )
    }

    fun readFourthCommand(): String =
        "for k in keep_screen_on master_mono display_pwm_value charging_limit_power_limit;" +
            "do printf '%s ' \$(settings get system \$k);done;echo"

    /**
     * The temperatures and power draw on one line: the hottest CPU zone and the GPU (millidegrees), then the battery's
     * current (uA), voltage (uV) and temperature (tenths of a degree). A zone that isn't there reads 0.
     */
    fun vitalsCommand(): String =
        "cd /sys/class/thermal;for z in thermal_zone*;do echo \$(cat \$z/type \$z/temp);done|" +
            "awk '/^cpu/&&\$2>c{c=\$2}/^gpuss/&&\$2>g{g=\$2}END{printf c+0\" \"g+0\" \"}';" +
            "cd ../power_supply/battery;echo \$(cat current_now voltage_now temp)"

    fun parseVitals(reply: String?): DeviceVitals? {
        val parts = reply?.trim()?.split(WHITESPACE)?.map { it.toLongOrNull() }?.takeIf { it.size == 5 } ?: return null
        val (cpu, gpu, micro, microVolts, battery) = parts
        // millidegrees; 0 a zone that isn't there
        fun degrees(milli: Long?) = milli?.takeIf { it > 0 }?.let { ((it + 500) / 1000).toInt() }?.takeIf { it in 1..150 }
        val draw = if (micro != null && microVolts != null && microVolts > 0) kotlin.math.round(-micro.toDouble() * microVolts / 1e9).toInt() else null
        return DeviceVitals(
            cpuTempC = degrees(cpu),
            gpuTempC = degrees(gpu),
            drawMilliwatts = draw?.takeIf { it in -200_000..200_000 },
            batteryTempTenths = battery?.toInt()?.takeIf { it in -400..1000 },
        )
    }

    /**
     * The performance counters on one line, each tagged: `f` and SurfaceFlinger's frame counter (hex), `/proc/stat`'s cpu
     * line, `g` and the GPU's busy share ("34 %"), `h` and the GPU clock (Hz), then MemTotal and MemAvailable.
     */
    fun perfCommand(): String =
        "cd /sys/class/kgsl/kgsl-3d0;echo f\$(service call SurfaceFlinger 1013|grep -o '[0-9a-f]\\{8\\}') \$(head -1 /proc/stat) " +
            "g\$(cat gpu_busy_percentage) h\$(cat devfreq/cur_freq) \$(grep -E '^Mem(T|A)' /proc/meminfo)"

    private val PERF_FRAMES = Regex("""(?:^|\s)f([0-9a-fA-F]{8})(?=\s|$)""")
    private val PERF_CPU = Regex("""(?:^|\s)cpu((?:[ \t]+\d+){5,})""")
    private val PERF_GPU_BUSY = Regex("""(?:^|\s)g(\d{1,3})\s*%""")
    private val PERF_GPU_HZ = Regex("""(?:^|\s)h(\d{1,12})(?=\s|$)""")
    private val PERF_MEM_TOTAL = Regex("""MemTotal:\s*(\d{1,12})\s*kB""")
    private val PERF_MEM_AVAILABLE = Regex("""MemAvailable:\s*(\d{1,12})\s*kB""")

    /** Null when nothing at all read. */
    fun parsePerf(reply: String?): PerfSample? {
        val text = reply?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        fun group(regex: Regex) = regex.find(text)?.groupValues?.get(1)
        // user nice system idle iowait irq softirq steal (guest time is already in user and nice)
        val cpu = group(PERF_CPU)?.trim()?.split(WHITESPACE)?.mapNotNull { it.toLongOrNull() }?.take(8)?.takeIf { it.size >= 5 }
        val memTotal = group(PERF_MEM_TOTAL)?.toLongOrNull()?.takeIf { it > 0 }
        val sample = PerfSample(
            frames = group(PERF_FRAMES)?.toLongOrNull(16),
            cpuTotal = cpu?.sum(),
            cpuIdle = cpu?.let { it[3] + it[4] },
            gpuBusyPercent = group(PERF_GPU_BUSY)?.toIntOrNull()?.takeIf { it in 0..100 },
            gpuHz = group(PERF_GPU_HZ)?.toLongOrNull()?.takeIf { it > 0 },
            memTotalKb = memTotal,
            memAvailableKb = group(PERF_MEM_AVAILABLE)?.toLongOrNull()?.takeIf { memTotal == null || it <= memTotal },
        )
        return sample.takeIf { it != PerfSample(null, null, null, null, null, null, null) }
    }

    /** Frames a second and CPU busy share between [prev] and [next], taken [elapsedMs] apart. */
    fun perfRates(prev: PerfSample, next: PerfSample, elapsedMs: Long): PerfRates {
        val frames = if (prev.frames != null && next.frames != null) next.frames - prev.frames else null
        val fps = frames?.takeIf { it >= 0 && elapsedMs > 0 }?.let { it * 1000f / elapsedMs }
        val total = if (prev.cpuTotal != null && next.cpuTotal != null) next.cpuTotal - prev.cpuTotal else null
        val idle = if (prev.cpuIdle != null && next.cpuIdle != null) next.cpuIdle - prev.cpuIdle else null
        val cpu = if (total != null && idle != null && total > 0 && idle in 0..total) {
            kotlin.math.round((total - idle) * 100f / total).toInt()
        } else {
            null
        }
        return PerfRates(fps, cpu)
    }

    /** Switches airplane mode, then reads it back on the same line. */
    fun airplaneModeCommand(on: Boolean): String =
        "cmd connectivity airplane-mode ${if (on) "enable" else "disable"};settings get global airplane_mode_on"

    const val AIRPLANE_MODE_READ = "settings get global airplane_mode_on"

    /** Switches Android's battery saver, then reads it back on the same line. */
    fun batterySaverCommand(on: Boolean): String = "cmd power set-mode ${if (on) 1 else 0};settings get global low_power"

    const val BATTERY_SAVER_READ = "settings get global low_power"

    /** The primary connection's line (Wifi is connected to "Name"); nothing when not connected. */
    const val WIFI_NAME_READ = "cmd wifi status|grep -m1 'Wifi is connected to \"'"

    private val WIFI_CONNECTED = Regex("^Wifi is connected to \"(.+)\"$")

    fun parseWifiName(reply: String?): String? = reply?.trim()?.let { WIFI_CONNECTED.find(it) }?.groupValues?.get(1)

    /**
     * `svc power` waits for the device to go down, so it runs detached and the command answers at once: "1" means it was
     * asked, not that it happened.
     */
    const val REBOOT_COMMAND = "(svc power reboot)>/dev/null 2>&1 & echo 1"
    const val SHUTDOWN_COMMAND = "(svc power shutdown)>/dev/null 2>&1 & echo 1"

    /** A `settings get` of a 0 / 1 setting; null for anything else. */
    fun parseFlag(reply: String?): Boolean? = flag(reply?.trim())

    /** PServer silently cuts a longer command (`cd <dir> && sh` around it counts too, so stay well under 255). */
    const val MAX_COMMAND_BYTES = 230

    fun performanceModeCommand(mode: Int): String? = mode.takeIf { it in PERFORMANCE_MODES }?.let {
        "settings put system performance_mode $it; setprop persist.vendor.debug.mode $it; echo 1"
    }

    fun fanModeCommand(mode: Int): String? = mode.takeIf { it in FAN_MODES }?.let { "settings put system fan_mode $it; echo 1" }

    fun vibrationCommand(tenths: Int): String? = tenths.takeIf { it in 0..VIBRATION_MAX }?.let {
        "settings put system vibrate_strength_value ${it / 10}.${it % 10}; echo 1"
    }

    /** Holds the screen at [hz] (both the peak and the floor), which caps every game at that frame rate. */
    fun refreshRateCommand(hz: Int): String? = hz.takeIf { it in REFRESH_RATES }?.let {
        "settings put system peak_refresh_rate $it.0; settings put system min_refresh_rate $it.0; echo 1"
    }

    fun switchCommand(switch: DeviceSwitch, on: Boolean): String {
        val bit = if (on) 1 else 0
        return when (switch) {
            DeviceSwitch.STICK_LIGHTS -> "settings put system joystick_light_enabled $bit,$bit; echo 1"
            DeviceSwitch.BYPASS_CHARGING -> "settings put system is_charging_separation $bit; echo 1"
            DeviceSwitch.CHARGE_LIMIT -> "settings put system percent_80_charge_limit $bit; echo 1"
            DeviceSwitch.NIGHT_LIGHT -> "settings put secure night_display_activated $bit; echo 1"
            DeviceSwitch.GAMEPAD_MOUSE -> "settings put system global_gamepad_to_mouse_mode $bit; echo 1"
            DeviceSwitch.KEEP_SCREEN_ON -> "settings put system keep_screen_on $bit; echo 1"
            DeviceSwitch.MONO_AUDIO -> "settings put system master_mono $bit; echo 1"
        }
    }

    /** Null for a value [choice] doesn't have. */
    fun choiceCommand(choice: DeviceChoice, value: Int): String? = when (choice) {
        DeviceChoice.CONTROLLER_LAYOUT -> value.takeIf { it in 0..1 }?.let { "settings put system flip_button_layout $it; echo 1" }
        DeviceChoice.TRIGGER_MODE -> value.takeIf { it in 0..2 }?.let { "settings put system trigger_input_mode $it; echo 1" }
        // quoted: a word starting with # is a shell comment
        DeviceChoice.LIGHT_COLOR -> LIGHT_COLORS.getOrNull(value)?.let { "settings put system joystick_led_light_picker_color '#$it,#$it'; echo 1" }
        DeviceChoice.SCREEN_PWM -> value.takeIf { it in 0..1 }?.let { "settings put system display_pwm_value $it; echo 1" }
        DeviceChoice.CHARGING_SPEED -> value.takeIf { it in 0..1 }?.let { "settings put system charging_limit_power_limit $it; echo 1" }
    }

    fun lightBrightnessCommand(tenths: Int): String? = tenths.takeIf { it in 1..LIGHT_MAX }?.let {
        "settings put system led_light_brightness_percent ${it / 10}.${it % 10}; echo 1"
    }

    /** Lets Lumen change system settings and Do Not Disturb itself, so its rows never send the player to Android's pages. */
    fun grantCommand(packageName: String): String? = packageName.takeIf { AppFreezePolicy.isValidPackageName(it) }?.let {
        "appops set $it WRITE_SETTINGS allow; cmd notification allow_dnd $it; echo 1"
    }

    fun parse(reply: String?): DeviceTuningValues? {
        val parts = reply?.trim()?.split(WHITESPACE)
            ?.takeIf { it.size in READ_SIZES && it.all { part -> part == "null" || part.toFloatOrNull() != null || FLAGS.matches(part) || COLORS.matches(part) } }
            ?: return null
        val vibration = parts[2].toFloatOrNull()?.let { kotlin.math.round(it * 10f).toInt().coerceIn(0, VIBRATION_MAX) }
        return DeviceTuningValues(
            performanceMode = parts[0].toIntOrNull()?.takeIf { it in PERFORMANCE_MODES },
            fanMode = parts[1].toIntOrNull()?.takeIf { it in 0..6 },
            vibrationTenths = vibration,
            refreshRate = parts.getOrNull(3)?.toFloatOrNull()?.let { kotlin.math.round(it).toInt() }?.takeIf { it in REFRESH_RATES },
            stickLights = parts.getOrNull(4)?.takeIf { FLAGS.matches(it) }?.let { '1' in it },
            lightTenths = parts.getOrNull(5)?.toFloatOrNull()?.let { kotlin.math.round(it * 10f).toInt().coerceIn(1, LIGHT_MAX) },
            bypassCharging = flag(parts.getOrNull(6)),
            chargeLimit = flag(parts.getOrNull(7)),
            nightLight = flag(parts.getOrNull(8)),
            controllerLayout = parts.getOrNull(9)?.toIntOrNull()?.takeIf { it in 0..1 },
            // unset until first changed: the device's own defaults then (Both, off)
            triggerMode = parts.getOrNull(10)?.let { if (it == "null") 2 else it.toIntOrNull()?.takeIf { mode -> mode in 0..2 } },
            gamepadMouse = parts.getOrNull(11)?.let { if (it == "null") false else flag(it) },
            lightColor = parts.getOrNull(12)?.let(::colorPlace),
            lightRgb = parts.getOrNull(12)?.let(::firstRgb),
            // unset until first changed: the device's defaults then (off, off, 1 kHz, Fast)
            keepScreenOn = parts.getOrNull(13)?.let { if (it == "null") false else flag(it) },
            monoAudio = parts.getOrNull(14)?.let { if (it == "null") false else flag(it) },
            screenPwm = parts.getOrNull(15)?.let { if (it == "null") 1 else it.toIntOrNull()?.takeIf { v -> v in 0..1 } },
            chargingSpeed = parts.getOrNull(16)?.let { if (it == "null") 0 else it.toIntOrNull()?.takeIf { v -> v in 0..1 } },
        )
    }

    /** The first stick's colour ("#AARRGGBB" or "#RRGGBB") as a place in [LIGHT_COLORS]. */
    private fun colorPlace(part: String): Int? {
        val rgb = firstRgbHex(part) ?: return null
        return LIGHT_COLORS.indexOf(rgb).takeIf { it >= 0 }
    }

    private fun firstRgbHex(part: String): String? {
        val first = part.takeIf { COLORS.matches(it) }?.substringBefore(',')?.removePrefix("#")?.uppercase() ?: return null
        return if (first.length == 8) first.substring(2) else first
    }

    private fun firstRgb(part: String): Int? = firstRgbHex(part)?.toIntOrNull(16)

    /** The sticks' LED drivers (world-writable on the device): "1-R:G:B" to `brightness`, 1 or 0 to `enable`. */
    const val LED_LEFT = "/sys/class/sn3112l/led"
    const val LED_RIGHT = "/sys/class/sn3112r/led"

    /** The sysfs text for one light frame (0xRRGGBB). */
    fun ledFrame(rgb: Int): String = "1-${(rgb shr 16) and 0xFF}:${(rgb shr 8) and 0xFF}:${rgb and 0xFF}"

    /**
     * One root command that plays [frames] (0xRRGGBB, both sticks) on the LED drivers, switching them on first or off
     * after. Integers only; frames are dropped from the middle until it fits PServer's [MAX_COMMAND_BYTES]. Each shell
     * `sleep` costs about 50 ms on the device, so [frameSeconds] adds to that. Null for no frames.
     */
    fun lightFramesCommand(frames: List<Int>, enableFirst: Boolean, disableAfter: Boolean, frameSeconds: String = "0"): String? {
        if (frames.isEmpty() || frames.any { it !in 0..0xFFFFFF } || frameSeconds !in FRAME_SLEEPS) return null
        var kept = frames
        while (true) {
            val text = buildString {
                append("cd /sys/class;")
                if (enableFirst) append("echo 1>sn3112l/led/enable;echo 1>sn3112r/led/enable;")
                append("for c in ").append(kept.joinToString(" ") { ledFrame(it) })
                append(";do echo \$c>sn3112l/led/brightness;echo \$c>sn3112r/led/brightness;sleep $frameSeconds;done;")
                if (disableAfter) append("echo 0>sn3112l/led/enable;echo 0>sn3112r/led/enable;")
                append("echo 1")
            }
            if (text.length <= MAX_COMMAND_BYTES) return text
            if (kept.size <= 2) return null
            // keep the first and the last frame
            kept = kept.filterIndexed { i, _ -> i == 0 || i == kept.lastIndex || i % 2 == 1 }
        }
    }

    private val FRAME_SLEEPS = setOf("0", ".01", ".02", ".03")

    private fun flag(part: String?): Boolean? = when (part) {
        "0" -> false
        "1" -> true
        else -> null
    }

    /** The read's replies: older three and four value forms, and the whole one. */
    private val READ_SIZES = setOf(3, 4, 9, 13, 17)

    /** The screenshot key, as the device's own screenshot shortcut presses it. */
    const val SCREENSHOT_COMMAND = "input keyevent 120; echo 1"

    fun ok(reply: String?): Boolean = reply?.trim() == "1"
}
