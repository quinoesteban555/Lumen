package dev.odinportal.lumen.core.launch

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dev.odinportal.lumen.core.library.Emulation
import java.io.FileNotFoundException
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.PeanutsTitle
import dev.odinportal.lumen.core.session.SessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AndroidGameLauncher(
    private val context: Context,
    private val sessionTracker: SessionTracker,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** The display the game opens on ([GameDisplay.launchDisplay]); null is Android's choice, Lumen's own display. */
    private val launchDisplayId: () -> Int? = { null },
    /** Whether a ROM's document can still be read (checked before an emulator is started on it). */
    private val romAccess: (Uri) -> RomAccess = { uri -> RomAccess.of(context, uri) },
    /** The title ID Peanuts needs for a Switch dump without one in its name ([Emulation.peanutsDumpNeedingTitle]). */
    private val peanutsTitle: (GameEntry, path: String) -> PeanutsTitle? = { _, _ -> null },
    private val clock: () -> Long = System::currentTimeMillis,
) : GameLauncher {
    override fun launch(game: GameEntry): LaunchResult = start(game, resume = false)

    override fun resume(game: GameEntry): LaunchResult = start(game, resume = true)

    override fun resume(game: GameEntry, taskId: Int?, quiet: Boolean): LaunchResult = when {
        taskId != null -> moveTask(game, taskId, quiet)
        else -> start(game, resume = true, quiet = quiet)
    }

    /** REORDER_TASKS, as the app in front: the task comes back as it was left, nothing is delivered to it. */
    override fun resumeTask(game: GameEntry, taskId: Int): LaunchResult = moveTask(game, taskId, quiet = false)

    private fun moveTask(game: GameEntry, taskId: Int, quiet: Boolean): LaunchResult {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return start(game, resume = true, quiet = quiet)
        try {
            val options = if (quiet) ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle() else null
            manager.moveTaskToFront(taskId, 0, options)
        } catch (_: SecurityException) {
            return start(game, resume = true, quiet = quiet)
        } catch (_: IllegalArgumentException) {
            return start(game, resume = true, quiet = quiet)
        }
        val resumedAt = clock()
        scope.launch { sessionTracker.onGameResumed(game, resumedAt) }
        return LaunchResult.Started
    }

    private fun start(game: GameEntry, resume: Boolean, quiet: Boolean = false): LaunchResult {
        // another app's shortcut pinned to Lumen ([PinnedShortcuts]): Android starts it for the home app
        dev.odinportal.lumen.core.library.PinnedShortcuts.shortcutId(game.launchExtras)?.let { shortcutId ->
            val options = launchDisplayId()?.let { ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() }
            if (!dev.odinportal.lumen.core.library.PinnedShortcuts.start(context, game.packageName, shortcutId, options)) {
                return LaunchResult.Failed("${game.title}'s shortcut is gone. Add it again from its app.")
            }
            val launchedAt = clock()
            scope.launch { if (resume) sessionTracker.onGameResumed(game, launchedAt) else sessionTracker.onGameLaunched(game, launchedAt) }
            return LaunchResult.Started
        }
        val intent = try {
            if (resume) LaunchIntents.resume(game, context.packageManager) else LaunchIntents.build(game, context.packageManager)
        } catch (e: IllegalArgumentException) {
            return LaunchResult.Failed(e.message ?: "${game.title} cannot be launched")
        }
        if (game.source == GameSource.EMULATION && !resume) romProblem(game)?.let { return LaunchResult.Failed(it, romUnreadable = true) }
        Emulation.peanutsDumpNeedingTitle(intent)?.let { path ->
            when (val title = peanutsTitle(game, path)) {
                is PeanutsTitle.Found -> intent.putExtra(Emulation.PEANUTS_TITLE_ID, title.id)
                PeanutsTitle.NotAdded -> return LaunchResult.Failed("Add it in Peanuts first, then play it here.", peanuts = PeanutsFix.ADD_GAME)
                PeanutsTitle.NoFolder -> return LaunchResult.Failed("Choose Peanuts' folder so Lumen can find this game in it.", peanuts = PeanutsFix.CHOOSE_FOLDER)
                null -> Unit
            }
        }
        if (quiet) intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try {
            val options = launchDisplayId()?.let { ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() }
            context.startActivity(intent, options)
        } catch (_: ActivityNotFoundException) {
            return LaunchResult.Failed("${providerLabel(game)} is not installed or cannot open ${game.title}")
        } catch (_: SecurityException) {
            return LaunchResult.Failed("Android blocked Lumen from opening ${game.title}")
        }
        val launchedAt = clock()
        scope.launch { if (resume) sessionTracker.onGameResumed(game, launchedAt) else sessionTracker.onGameLaunched(game, launchedAt) }
        return LaunchResult.Started
    }

    /** Why the emulator would open on nothing: the ROM is gone or Lumen lost access to its folder; null when it's readable. */
    private fun romProblem(game: GameEntry): String? {
        val uri = game.launchExtras[Emulation.EXTRA_DOCUMENT_URI]?.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return null
        return when (romAccess(uri)) {
            RomAccess.READABLE -> null
            RomAccess.MISSING -> "The file for ${game.title} isn't there any more. It may have been moved or deleted, or its SD card is out."
            RomAccess.NO_PERMISSION -> "Lumen can no longer read your ROMs folder. Choose it again in Settings > Game sources."
        }
    }

    private fun providerLabel(game: GameEntry): String = when (game.source) {
        GameSource.ANDROID_NATIVE -> game.title
        GameSource.GAMENATIVE -> "GameNative"
        GameSource.MOONLIGHT -> "Moonlight"
        GameSource.DROIDDECK -> "DroidDeck"
        GameSource.EMULATION -> "The emulator"
    }
}

/** Whether a ROM's document can be read before an emulator is started on it. */
enum class RomAccess {
    READABLE,
    MISSING,
    NO_PERMISSION;

    companion object {
        /** Asks the document's provider for its name: no row or no file is [MISSING], a refused grant [NO_PERMISSION]. */
        fun of(context: Context, uri: Uri): RomAccess = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null).use { cursor ->
                if (cursor != null && cursor.moveToFirst()) READABLE else MISSING
            }
        } catch (_: SecurityException) {
            NO_PERMISSION
        } catch (_: FileNotFoundException) {
            MISSING
        } catch (_: IllegalArgumentException) {
            MISSING
        } catch (_: UnsupportedOperationException) {
            // a provider that can't answer the question: let the emulator try
            READABLE
        }
    }
}
