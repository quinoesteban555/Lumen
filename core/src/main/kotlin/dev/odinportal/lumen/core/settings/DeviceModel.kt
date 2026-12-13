package dev.odinportal.lumen.core.settings

import android.os.Build

/** Which handheld Lumen runs on, for defaults that differ by device. */
object DeviceModel {
    /** The AYN Thor, the one with two built-in screens. */
    val isThor: Boolean = isThor(Build.MODEL, Build.DEVICE, Build.PRODUCT)

    fun isThor(vararg names: String?): Boolean = names.any { it?.contains("thor", ignoreCase = true) == true }
}
