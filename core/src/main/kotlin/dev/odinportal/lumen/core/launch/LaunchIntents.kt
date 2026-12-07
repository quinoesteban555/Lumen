package dev.odinportal.lumen.core.launch

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations

/** Builds the documented launch intent per source (docs/INTEGRATIONS.md). Throws [IllegalArgumentException] for unlaunchable entries. */
object LaunchIntents {
    fun build(game: GameEntry, packageManager: PackageManager? = null): Intent {
        val intent = when (game.source) {
            GameSource.ANDROID_NATIVE -> nativeIntent(game, packageManager)
            GameSource.GAMENATIVE -> gameNativeIntent(game)
            GameSource.MOONLIGHT -> moonlightIntent(game, packageManager)
            GameSource.DROIDDECK -> droidDeckIntent(game)
            GameSource.EMULATION -> emulationIntent(game, packageManager)
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * The launch intent without the flags that clear the game's task. The same intent (Android compares action, data,
     * component and categories, not extras) with NEW_TASK only brings the task it started to the front as it was left;
     * with CLEAR_TASK an emulator would reload the ROM.
     */
    fun resume(game: GameEntry, packageManager: PackageManager? = null): Intent {
        val intent = build(game, packageManager)
        intent.flags = intent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).inv()
        return intent
    }

    /** The `gamenative://run` deep link, equivalent to GameNative's "Copy launch link". */
    fun gameNativeDeepLink(appId: Int, gameSource: String): Uri =
        Uri.Builder()
            .scheme("gamenative")
            .authority("run")
            .appendQueryParameter("appid", appId.toString())
            .appendQueryParameter("gamesource", gameSource)
            .build()

    private fun nativeIntent(game: GameEntry, packageManager: PackageManager?): Intent {
        game.component?.let {
            return Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(it)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val launch = packageManager?.getLaunchIntentForPackage(game.packageName)
        requireNotNull(launch) { "${game.title} has no launcher activity" }
        return launch
    }

    private fun gameNativeIntent(game: GameEntry): Intent {
        val appId = game.launchExtras[Integrations.GAMENATIVE_EXTRA_APP_ID]?.toIntOrNull()
        requireNotNull(appId) { "${game.title} has no valid GameNative app id" }
        val gameSource = requireExtra(game, Integrations.GAMENATIVE_EXTRA_GAME_SOURCE)
        return Intent(Integrations.GAMENATIVE_ACTION_LAUNCH)
            .setComponent(ComponentName(Integrations.GAMENATIVE_PACKAGE, Integrations.GAMENATIVE_ACTIVITY))
            .putExtra(Integrations.GAMENATIVE_EXTRA_APP_ID, appId)
            .putExtra(Integrations.GAMENATIVE_EXTRA_GAME_SOURCE, gameSource)
    }

    /**
     * The streaming client for [game]: the one it was found with while it is installed, else the one installed now
     * (Moonlight swapped for Artemis, [Integrations.MOONLIGHT_CLIENTS]).
     */
    private fun moonlightClientFor(game: GameEntry, packageManager: PackageManager?): String {
        if (packageManager == null || Integrations.isInstalled(packageManager, game.packageName)) return game.packageName
        return Integrations.refreshMoonlightClient(packageManager)
    }

    private fun moonlightIntent(game: GameEntry, packageManager: PackageManager?): Intent {
        val extras = game.launchExtras
        val uuid = extras[Integrations.MOONLIGHT_EXTRA_UUID]
        val name = extras[Integrations.MOONLIGHT_EXTRA_NAME]
        require(!uuid.isNullOrBlank() || !name.isNullOrBlank()) { "${game.title} has no Moonlight host" }
        val appId = extras[Integrations.MOONLIGHT_EXTRA_APP_ID]
        val appName = extras[Integrations.MOONLIGHT_EXTRA_APP_NAME]
        require(!appId.isNullOrBlank() || !appName.isNullOrBlank()) { "${game.title} has no Moonlight app" }

        val intent = Intent(Intent.ACTION_VIEW)
            .setComponent(ComponentName(moonlightClientFor(game, packageManager), Integrations.MOONLIGHT_TRAMPOLINE))
            .putExtra(Integrations.MOONLIGHT_EXTRA_HDR, extras[Integrations.MOONLIGHT_EXTRA_HDR].toBoolean())
        if (!uuid.isNullOrBlank()) intent.putExtra(Integrations.MOONLIGHT_EXTRA_UUID, uuid)
        if (!name.isNullOrBlank()) intent.putExtra(Integrations.MOONLIGHT_EXTRA_NAME, name)
        if (!appId.isNullOrBlank()) intent.putExtra(Integrations.MOONLIGHT_EXTRA_APP_ID, appId)
        if (!appName.isNullOrBlank()) intent.putExtra(Integrations.MOONLIGHT_EXTRA_APP_NAME, appName)
        return intent
    }

    private fun droidDeckIntent(game: GameEntry): Intent {
        val appId = requireExtra(game, Integrations.DROIDDECK_EXTRA_APP_ID)
        val gameSource = game.launchExtras[Integrations.DROIDDECK_EXTRA_GAME_SOURCE] ?: "STEAM"
        return Intent(Integrations.DROIDDECK_ACTION_LAUNCH)
            .setComponent(ComponentName(Integrations.DROIDDECK_PACKAGE, Integrations.DROIDDECK_ACTIVITY))
            .putExtra(Integrations.DROIDDECK_EXTRA_APP_ID, appId)
            .putExtra(Integrations.DROIDDECK_EXTRA_GAME_SOURCE, gameSource)
    }


    private fun emulationIntent(game: GameEntry, packageManager: PackageManager?): Intent {
        val system = requireNotNull(Emulation.system(requireExtra(game, Emulation.EXTRA_SYSTEM))) { "${game.title} is for a system Lumen doesn't know" }
        // the one discovery chose (the player's pick or the first installed), while it's still installed
        val emulator = packageManager?.let { pm ->
            Emulation.resolveEmulator(
                system,
                { Integrations.isInstalled(pm, it) },
                game.launchExtras[Emulation.EXTRA_EMULATOR],
                fileName = Emulation.fileNameOf(game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]),
            )
        }
        requireNotNull(emulator) {
            "No emulator for ${system.name} is installed. Install " + system.emulators.map { Emulation.emulatorName(it.packageName) }.distinct().joinToString(" or ") + "."
        }
        val uri = Uri.parse(requireExtra(game, Emulation.EXTRA_DOCUMENT_URI))
        return Emulation.intent(emulator, uri, requireExtra(game, Emulation.EXTRA_DOCUMENT_ID), game.title)
    }

    private fun requireExtra(game: GameEntry, key: String): String {
        val value = game.launchExtras[key]
        require(!value.isNullOrBlank()) { "${game.title} is missing launch data ($key)" }
        return value
    }
}
