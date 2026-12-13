package dev.odinportal.lumen.home.launch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.privileged.DeviceSwitch
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The sticks' lights at screen off and wake (as the old companion did, user 2026-12-09): they fade out when the screen
 * turns off. With a wake delay they are also parked (the device's own Stick lights setting off, so nothing lights them
 * while asleep); on wake they stay dark for the delay, then fade back in to the player's colour and brightness and the
 * setting goes back on. With none ("At once") they fade in with the screen, done before the device's own wake write.
 * Parking needs root (PServer); frames go straight to the LED drivers when Lumen may write them, else through root.
 * Parked is remembered, so lights an earlier run left off come back on.
 */
class StickLightFade(
    private val scope: CoroutineScope,
    private val gateway: PrivilegedGateway,
    private val settings: StateFlow<UiSettings>,
    private val parked: Parked,
    private val leds: LedWriter,
    /** The device's light settings read straight from Android (no root, no wait); null when they can't be read. */
    private val readLights: () -> Lights? = { null },
    private val wakeLock: (Long) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    interface Parked {
        fun get(): Boolean
        fun set(parked: Boolean)
    }

    interface LedWriter {
        /** One frame (0xRRGGBB per stick), the drivers switched on first when [enable]; false when Lumen may not write them. */
        fun frame(left: Int, right: Int, enable: Boolean = false): Boolean
        fun enable(on: Boolean): Boolean
    }

    /** The sticks' lights as the device shows them: on or not, and each stick's colour at the brightness. */
    data class Lights(val on: Boolean, val left: Int, val right: Int)

    /** One frame for both sticks. */
    data class Frame(val left: Int, val right: Int)

    private var job: Job? = null
    /** A fade-out began for this screen-off (at the display going off, or the broadcast). */
    private var offStarted = false
    /** A wake began (at the display coming on, or the broadcast). */
    private var onStarted = false
    /** Faded out without parking ("At once"): fade back in at the wake. */
    private var dark = false
    private var saidRoot = false
    private var saidRead = false

    /**
     * The display has gone off. Android's screen-off broadcast, and the device's own cut of the lights that rides on it,
     * come up to a second later; fading now keeps the lights in step with the screen and finishes before that cut, which
     * then lands on dark lights.
     */
    fun onDisplayOff() {
        onStarted = false
        fadeOut(early = true)
    }

    /** The display has come on: the earliest sign of a wake, so the lights come up with the screen. */
    fun onDisplayOn() = onScreenOn()

    /** Android's screen-off broadcast: parks the lights if the display-off fade didn't run (it does nothing then). */
    fun onScreenOff() {
        onStarted = false
        if (offStarted) return
        if (parked.get()) {
            job?.cancel()
            // a wake fade cut short: dark again
            job = scope.launch { withContext(io) { leds.enable(false) } }
            return
        }
        fadeOut(early = false)
    }

    private fun fadeOut(early: Boolean) {
        if (offStarted || parked.get()) return
        val ui = settings.value
        val park = ui.stickLightWakeDelayMs > 0
        if (!ui.stickLightFade && !park) return
        // read at once, so the fade starts with the screen
        val local = readLights()
        if (local != null && !local.on) return
        job?.cancel()
        offStarted = true
        wakeLock(OFF_WAKE_LOCK_MS)
        if (park) gateway.start()
        job = scope.launch {
            if (local == null && !saidRead) {
                saidRead = true
                log("stick lights: settings not readable here, reading through root")
            }
            val lights = local ?: rootLights() ?: return@launch
            if (!lights.on) return@launch
            if (park) parked.set(true) else dark = true
            if (ui.stickLightFade) {
                play(fadeFrames(Frame(lights.left, lights.right), fadingIn = false, OUT_MS), fadingIn = false, disableAfter = true, overCut = !early)
            }
            // At once: the device keeps them off while asleep and switches them on at its wake write anyway
            if (park && !gateway.setDeviceSwitch(DeviceSwitch.STICK_LIGHTS, false)) {
                log("stick lights: couldn't park")
                parked.set(false)
            }
        }
    }

    fun onScreenOn() {
        if (onStarted) return
        onStarted = true
        offStarted = false
        val ui = settings.value
        if (!parked.get()) {
            if (!dark) return
            dark = false
            job?.cancel()
            // At once: the device rewrites the lights half a second after a wake; the fade is done by then, so its write
            // lands on the same colour
            val lights = readLights()
            if (!ui.stickLightFade || lights == null || !lights.on) return
            job = scope.launch {
                play(fadeFrames(Frame(lights.left, lights.right), fadingIn = true, AT_ONCE_IN_MS), fadingIn = true, disableAfter = false)
            }
            return
        }
        job?.cancel()
        // root starts with Lumen's screen, which a restart behind the lock screen never draws
        gateway.start()
        job = scope.launch {
            // root may still be connecting (Lumen started while the device slept): the lights come back once it is
            val connected = async { gateway.state.first { it is PrivilegedState.Connected } }
            // the device rewrites the lights half a second after a wake: the fade starts after that
            delay(ui.stickLightWakeDelayMs.toLong().coerceIn(FIRMWARE_WAKE_WRITE_MS, MAX_DELAY_MS))
            connected.await()
            val lights = readLights() ?: rootLights()
            if (ui.stickLightFade && lights != null) {
                play(fadeFrames(Frame(lights.left, lights.right), fadingIn = true, IN_MS), fadingIn = true, disableAfter = false)
            }
            if (gateway.setDeviceSwitch(DeviceSwitch.STICK_LIGHTS, true)) parked.set(false) else log("stick lights: couldn't restore")
        }
    }

    /** Lights an earlier run left parked come back on (the screen is on when Lumen starts). */
    fun recover(screenOn: Boolean) {
        if (!parked.get()) return
        gateway.start()
        if (screenOn) scope.launch {
            // at start-up root isn't connected yet
            gateway.state.first { it is PrivilegedState.Connected }
            if (parked.get() && gateway.setDeviceSwitch(DeviceSwitch.STICK_LIGHTS, true)) parked.set(false)
        }
    }

    private suspend fun rootLights(): Lights? {
        val values = gateway.stickLights() ?: return null
        val rgb = values.lightRgb ?: return null
        val target = lightTarget(rgb, (values.lightTenths ?: return null) / 10f)
        return Lights(values.stickLights == true, target, target)
    }

    /** Error level: the device keeps only those (and plain JVM tests have no Log). */
    private fun log(message: String) {
        runCatching { Log.e(TAG, message) }
    }

    /**
     * Plays [frames] (laid out [FRAME_MS] apart) in step with the clock, skipping ahead when a write runs long, so a
     * fade takes the time it says. Switching a driver on takes about 40 ms and shows whatever it last held, so it is
     * done as rarely as possible: [fadingIn] writes the first, dark frame before switching on (the device's wake write
     * leaves the full colour in the drivers); [overCut] (a fade-out started late, with the device's own cut) switches them
     * on at the start and once more [REENABLE_MS] in.
     */
    private suspend fun play(frames: List<Frame>, fadingIn: Boolean, disableAfter: Boolean, overCut: Boolean = false) {
        val direct = withContext(io) {
            if (fadingIn) {
                if (!leds.frame(frames[0].left, frames[0].right)) return@withContext false
                if (!leds.enable(true)) return@withContext false
            }
            val start = clock()
            var i = if (fadingIn) 1 else 0
            var reenabled = false
            while (i <= frames.lastIndex) {
                val f = frames[i]
                val enable = overCut && (i == 0 || (!reenabled && clock() - start >= REENABLE_MS).also { if (it) reenabled = true })
                if (!leds.frame(f.left, f.right, enable = enable)) return@withContext false
                if (i == frames.lastIndex) break
                sleep(FRAME_MS)
                i = maxOf(i + 1, ((clock() - start) / FRAME_MS).toInt()).coerceAtMost(frames.lastIndex)
            }
            if (disableAfter) leds.enable(false)
            true
        }
        if (!direct) {
            if (!saidRoot) log("stick lights: drivers not writable here, fading through root")
            saidRoot = true
            // dark before switching on, as above
            if (fadingIn) gateway.playStickLightFrames(intArrayOf(0), enableFirst = false, disableAfter = false)
            gateway.playStickLightFrames(frames.map { it.left }.toIntArray(), enableFirst = fadingIn || overCut, disableAfter = disableAfter)
        }
    }

    companion object {
        private const val TAG = "LumenLights"
        const val OUT_MS = 300L
        const val IN_MS = 500L
        /** Fading in with the screen: short enough to finish (with the 40 ms switch-on) before the device's wake write. */
        const val AT_ONCE_IN_MS = 330L
        const val FRAME_MS = 10L
        /** The second switch-on while fading out, after the device's own screen-off cut. */
        const val REENABLE_MS = 120L
        const val MAX_DELAY_MS = 10_000L
        /** The device's settings app rewrites the lights 500 ms after a wake (`L1.b`): fading in before that gets cut. */
        const val FIRMWARE_WAKE_WRITE_MS = 600L
        private const val OFF_WAKE_LOCK_MS = 2_000L
        private const val GAMMA = 2.2

        /** [rgb] at [percent] (0 to 1) as the device's settings app writes it: each channel times it, cut to a whole number. */
        fun lightTarget(rgb: Int, percent: Float): Int {
            val p = percent.coerceIn(0f, 1f)
            fun ch(shift: Int) = (((rgb shr shift) and 0xFF) * p).toInt()
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /**
         * The device's three light settings as it reads them: `joystick_light_enabled` ("1,1"), `joystick_led_light_picker_color`
         * ("#AARRGGBB,#AARRGGBB") and `led_light_brightness_percent` (0 to 1). Null for anything it couldn't read either.
         */
        fun lights(enabled: String?, colors: String?, percent: String?): Lights? {
            val on = enabled?.split(",")?.takeIf { it.size == 2 && it.all { f -> f == "0" || f == "1" } } ?: return null
            val pct = percent?.toFloatOrNull() ?: return null
            val parts = colors?.split(",")?.takeIf { it.size == 2 } ?: return null
            val rgb = parts.map { part ->
                val hex = part.trim().removePrefix("#").takeIf { it.length == 6 || it.length == 8 } ?: return null
                hex.takeLast(6).toIntOrNull(16) ?: return null
            }
            return Lights("1" in on, lightTarget(rgb[0], pct), lightTarget(rgb[1], pct))
        }

        /**
         * Frames between dark and [target] over [ms]: eased in time and gamma-corrected, so the light looks like it changes
         * evenly (equal steps of driver value look far bigger near dark). Both ends exact.
         */
        fun fadeFrames(target: Frame, fadingIn: Boolean, ms: Long): List<Frame> {
            val steps = (ms / FRAME_MS).toInt().coerceAtLeast(1)
            return (0..steps).map { i ->
                val x = i.toDouble() / steps
                val eased = x * x * (3 - 2 * x)
                val level = Math.pow(if (fadingIn) eased else 1 - eased, GAMMA)
                fun scale(rgb: Int): Int {
                    fun ch(shift: Int) = (((rgb shr shift) and 0xFF) * level + 0.5).toInt().coerceIn(0, 255)
                    return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
                }
                Frame(scale(target.left), scale(target.right))
            }
        }

        /** Wakes on screen off/on for the app's life. */
        fun register(context: Context, fade: StickLightFade) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        Intent.ACTION_SCREEN_OFF -> fade.onScreenOff()
                        Intent.ACTION_SCREEN_ON -> fade.onScreenOn()
                    }
                }
            }
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            })
            // the display going off comes well before the broadcast: fade with the screen
            val displays = context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            displays.registerDisplayListener(object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId != android.view.Display.DEFAULT_DISPLAY) return
                    val state = displays.getDisplay(displayId)?.state ?: return
                    if (state == android.view.Display.STATE_ON) fade.onDisplayOn()
                    if (state == android.view.Display.STATE_OFF || state == android.view.Display.STATE_DOZE ||
                        state == android.view.Display.STATE_DOZE_SUSPEND
                    ) {
                        fade.onDisplayOff()
                    }
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            fade.recover((context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)
        }

        /** Reads the device's light settings from Android; null when they can't be read (another device, or not allowed). */
        fun androidLights(context: Context): () -> Lights? = {
            runCatching {
                val r = context.contentResolver
                lights(
                    android.provider.Settings.System.getString(r, "joystick_light_enabled"),
                    android.provider.Settings.System.getString(r, "joystick_led_light_picker_color"),
                    android.provider.Settings.System.getString(r, "led_light_brightness_percent"),
                )
            }.getOrNull()
        }
    }
}

/** The sticks' LED drivers, world-writable on the device; any failure (another device, a locked-down firmware) is false. */
object SysfsLedWriter : StickLightFade.LedWriter {
    private val brightness = listOf(File("/sys/class/sn3112l/led/brightness"), File("/sys/class/sn3112r/led/brightness"))
    private val enable = listOf(File("/sys/class/sn3112l/led/enable"), File("/sys/class/sn3112r/led/enable"))

    override fun frame(left: Int, right: Int, enable: Boolean): Boolean = try {
        if (enable) this.enable.forEach { it.writeText("1") }
        brightness[0].writeText(text(left))
        brightness[1].writeText(text(right))
        true
    } catch (e: Exception) {
        false
    }

    private fun text(rgb: Int) = "1-${(rgb shr 16) and 0xFF}:${(rgb shr 8) and 0xFF}:${rgb and 0xFF}"

    override fun enable(on: Boolean): Boolean = write(enable, if (on) "1" else "0")

    private fun write(files: List<File>, text: String): Boolean = try {
        files.forEach { it.writeText(text) }
        true
    } catch (e: Exception) {
        false
    }
}

class PrefsLightsParked(context: Context) : StickLightFade.Parked {
    private val prefs = context.getSharedPreferences("stick_lights", Context.MODE_PRIVATE)
    override fun get(): Boolean = prefs.getBoolean("parked", false)
    override fun set(parked: Boolean) {
        prefs.edit().putBoolean("parked", parked).commit()
    }
}
