package dev.odinportal.lumen.home.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/*
 * Tilt parallax (user, 2026-12-07: "when i move my odin around physically it reacts to it"): the background art shifts as
 * the device is tilted, like a view through a window. The motion sensor is listened to only while Lumen is in front and
 * Settings > Theme and Display > Parallax is on (off with Reduce motion and Battery saver too).
 */

/** How far the device is tilted from how it is usually held, -1 to 1 each way; read while drawing. */
@Stable
class TiltState {
    /** Left (-1) to right (1). */
    var x by mutableFloatStateOf(0f)
        internal set

    /** Away from you (-1) to toward you (1). */
    var y by mutableFloatStateOf(0f)
        internal set
}

/** No tilt (Parallax off, or no motion sensor). */
val LocalTilt = staticCompositionLocalOf { TiltState() }

/**
 * Follows the tilt from [baseline], the way the device is held lately (it follows slowly, so a new way of holding it
 * settles back to centre). Angles in radians; the result is -1 to 1, full at [TILT_FULL_RADIANS].
 */
internal class TiltFilter {
    private var basePitch = Float.NaN
    private var baseRoll = Float.NaN
    private var smoothX = 0f
    private var smoothY = 0f

    fun reset() {
        basePitch = Float.NaN
        baseRoll = Float.NaN
    }

    fun next(pitch: Float, roll: Float): Pair<Float, Float> {
        if (basePitch.isNaN()) {
            basePitch = pitch
            baseRoll = roll
        }
        basePitch += (pitch - basePitch) * TILT_RECENTRE
        baseRoll += (roll - baseRoll) * TILT_RECENTRE
        val x = ((roll - baseRoll) / TILT_FULL_RADIANS).coerceIn(-1f, 1f)
        val y = ((pitch - basePitch) / TILT_FULL_RADIANS).coerceIn(-1f, 1f)
        // a little smoothing: the sensor's small jitter doesn't shake the art
        smoothX += (x - smoothX) * TILT_SMOOTHING
        smoothY += (y - smoothY) * TILT_SMOOTHING
        return smoothX to smoothY
    }
}

/** The tilt while [enabled] and Lumen is resumed; the sensor is let go otherwise. */
@Composable
fun rememberTilt(enabled: Boolean): TiltState {
    val tilt = remember { TiltState() }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(enabled, lifecycle) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (!enabled || manager == null || sensor == null) {
            tilt.x = 0f
            tilt.y = 0f
            return@DisposableEffect onDispose { }
        }
        val filter = TiltFilter()
        val matrix = FloatArray(9)
        val remapped = FloatArray(9)
        val angles = FloatArray(3)
        val reference = FloatArray(9)
        var haveReference = false
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                // the screen's own axes, whichever way the device is turned
                @Suppress("DEPRECATION")
                val rotation = (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
                val (ax, ay) = when (rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(matrix, ax, ay, remapped)
                // measured as a turn from a reference way of holding it (small angles: no gimbal trouble held upright),
                // the reference taken again after a big change of grip
                if (!haveReference) {
                    remapped.copyInto(reference)
                    haveReference = true
                }
                SensorManager.getAngleChange(angles, remapped, reference)
                if (kotlin.math.abs(angles[1]) > TILT_REGRIP_RADIANS || kotlin.math.abs(angles[2]) > TILT_REGRIP_RADIANS) {
                    remapped.copyInto(reference)
                    filter.reset()
                    return
                }
                val (x, y) = filter.next(pitch = angles[1], roll = angles[2])
                tilt.x = x
                tilt.y = y
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        var listening = false
        fun listen(on: Boolean) {
            if (on == listening) return
            listening = on
            if (on) {
                manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            } else {
                manager.unregisterListener(listener)
                tilt.x = 0f
                tilt.y = 0f
            }
        }
        val observer = LifecycleEventObserver { _, _ -> listen(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            listen(false)
        }
    }
    return tilt
}

/** The tilt that moves the art all the way to its edge room (about 20 degrees). */
internal const val TILT_FULL_RADIANS = 0.35f

/** A turn this big from the reference is a new grip: measured from there on. */
internal const val TILT_REGRIP_RADIANS = 0.9f

/** How fast the centre follows a new way of holding the device, per reading (about 3 s at the game rate). */
internal const val TILT_RECENTRE = 0.006f

/** How much of each reading is taken (the rest is the last value). */
internal const val TILT_SMOOTHING = 0.08f
