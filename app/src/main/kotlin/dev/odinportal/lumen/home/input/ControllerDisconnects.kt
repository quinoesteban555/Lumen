package dev.odinportal.lumen.home.input

import android.content.Context
import android.hardware.input.InputManager

/**
 * Calls [onDisconnected] when an input device goes away: a Bluetooth pad dropping while a direction is held would
 * otherwise leave it held, and the focus would keep moving until another key came.
 */
class ControllerDisconnects(private val onDisconnected: () -> Unit) : InputManager.InputDeviceListener {
    override fun onInputDeviceAdded(deviceId: Int) = Unit

    override fun onInputDeviceChanged(deviceId: Int) = Unit

    override fun onInputDeviceRemoved(deviceId: Int) = onDisconnected()

    /** Listens on the main thread until [unregister]. */
    fun register(context: Context) {
        context.getSystemService(InputManager::class.java)?.registerInputDeviceListener(this, null)
    }

    fun unregister(context: Context) {
        context.getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(this)
    }
}
