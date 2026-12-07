package dev.odinportal.lumen.core.library

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Handler
import android.os.Looper
import android.os.UserHandle

/**
 * Event-driven package and shortcut changes through a runtime-registered [LauncherApps.Callback].
 * No manifest receiver, no polling. Call [start] when the UI starts and [stop] when it is destroyed.
 */
class PackageChangeMonitor(
    private val context: Context,
    private val onChange: (packageName: String) -> Unit,
) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private var registered = false

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageAdded(packageName: String, user: UserHandle) = onChange(packageName)
        override fun onPackageRemoved(packageName: String, user: UserHandle) = onChange(packageName)
        override fun onPackageChanged(packageName: String, user: UserHandle) = onChange(packageName)

        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            packageNames.forEach(onChange)

        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            packageNames.forEach(onChange)

        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) {
            if (Integrations.isMoonlightClient(packageName)) onChange(packageName)
        }
    }

    fun start() {
        if (registered) return
        launcherApps.registerCallback(callback, Handler(Looper.getMainLooper()))
        registered = true
    }

    fun stop() {
        if (!registered) return
        launcherApps.unregisterCallback(callback)
        registered = false
    }
}
