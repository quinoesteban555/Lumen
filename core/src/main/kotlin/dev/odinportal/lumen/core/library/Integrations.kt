package dev.odinportal.lumen.core.library

import android.content.pm.PackageManager

/** Package names and exported contracts of the apps Lumen integrates with (docs/INTEGRATIONS.md). */
object Integrations {
    const val GAMENATIVE_PACKAGE = "app.gamenative"
    const val GAMENATIVE_ACTIVITY = "app.gamenative.MainActivity"
    const val GAMENATIVE_ACTION_LAUNCH = "app.gamenative.LAUNCH_GAME"
    const val GAMENATIVE_EXTRA_APP_ID = "app_id"
    const val GAMENATIVE_EXTRA_GAME_SOURCE = "game_source"

    const val MOONLIGHT_PACKAGE = "com.limelight"
    const val MOONLIGHT_TRAMPOLINE = "com.limelight.ShortcutTrampoline"
    const val MOONLIGHT_POSTER_AUTHORITY = "poster.com.limelight"

    /**
     * Moonlight and its Artemis fork (ClassicOldSong/moonlight-android: `com.limelight` + `.noir`, the root build
     * `com.limelight.root.noir`), which keeps Moonlight's shortcuts, trampoline and poster provider (`poster.<package>`)
     * (a player on Reddit, 2026-12-07). The first installed is the one Lumen streams with.
     */
    val MOONLIGHT_CLIENTS: List<String> = listOf("com.limelight", "com.limelight.noir", "com.limelight.root.noir")

    /** The streaming client in use ([refreshMoonlightClient]); Moonlight's package until one is found. */
    @Volatile
    var moonlightClient: String = "com.limelight"
        private set

    /** Looks for the installed client again (a scan, an app installed or removed); Moonlight's package when none is. */
    fun refreshMoonlightClient(packageManager: PackageManager): String {
        moonlightClient = MOONLIGHT_CLIENTS.firstOrNull { isInstalled(packageManager, it) } ?: MOONLIGHT_PACKAGE
        return moonlightClient
    }

    fun isMoonlightClient(packageName: String): Boolean = packageName in MOONLIGHT_CLIENTS
    const val MOONLIGHT_EXTRA_UUID = "UUID"
    const val MOONLIGHT_EXTRA_NAME = "Name"
    const val MOONLIGHT_EXTRA_APP_ID = "AppId"
    const val MOONLIGHT_EXTRA_APP_NAME = "AppName"
    const val MOONLIGHT_EXTRA_HDR = "HDR"

    const val DROIDDECK_PACKAGE = "com.droiddeck.launcher"
    const val DROIDDECK_ACTIVITY = "com.droiddeck.launcher.FrontEndActivity"
    const val DROIDDECK_ACTION_LAUNCH = "com.droiddeck.launcher.LAUNCH_GAME"
    const val DROIDDECK_EXTRA_APP_ID = "app_id"
    const val DROIDDECK_EXTRA_GAME_SOURCE = "game_source"


    const val PULSE_PACKAGE = "com.kei.pulse"
    const val CLUSTERTUNE_PACKAGE = "com.aure.clustertune"

    const val LUMEN_PACKAGE_PREFIX = "dev.odinportal.lumen"

    /**
     * Apps that say they are games but are launchers or frontends for other games (they don't register as a home screen,
     * so the home-app check misses them): Peanuts Native.
     */
    val NOT_GAMES: Set<String> = setOf("dev.nxnative.android.peanuts")

    /** Frontends and streamers that are library sources themselves, never native games. */
    fun isProviderPackage(packageName: String): Boolean =
        packageName == GAMENATIVE_PACKAGE ||
            packageName == MOONLIGHT_PACKAGE ||
            packageName.startsWith("$MOONLIGHT_PACKAGE.") ||
            packageName.startsWith("com.droiddeck.")

    fun isInstalled(packageManager: PackageManager, packageName: String): Boolean =
        try {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    fun versionName(packageManager: PackageManager, packageName: String): String? =
        try {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
}
