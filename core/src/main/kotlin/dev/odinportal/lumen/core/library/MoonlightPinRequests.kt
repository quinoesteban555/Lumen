package dev.odinportal.lumen.core.library

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps

sealed interface MoonlightPinResult {
    data class Added(val gameId: String) : MoonlightPinResult
    data class Rejected(val reason: String) : MoonlightPinResult
}

internal interface PinShortcutRequest {
    val isValid: Boolean

    /** Null when the request pins something other than a shortcut (e.g. a widget). */
    val shortcut: MoonlightSource.ShortcutFields?

    fun accept(): Boolean

    /** The shortcut's icon saved for the library ([PinnedShortcuts.saveIcon]); null when it has none. */
    fun savedIcon(): String? = null
}

/**
 * Handles `LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT`, which Android sends to the default HOME when an
 * app asks to pin a shortcut. A Moonlight game shortcut is a Moonlight game; any other app's shortcut (a Switch port's
 * from Peanuts Native, a recomp's) is a game of its own ([PinnedShortcuts]).
 */
object MoonlightPinRequests {
    suspend fun accept(context: Context, intent: Intent, library: AndroidLibraryRepository): MoonlightPinResult {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val request = launcherApps.getPinItemRequest(intent)
            ?: return MoonlightPinResult.Rejected("The intent carries no pin request")
        return accept(AndroidPinShortcutRequest(request, context), library)
    }

    internal suspend fun accept(request: PinShortcutRequest, library: AndroidLibraryRepository): MoonlightPinResult {
        if (!request.isValid) return MoonlightPinResult.Rejected("The pin request is no longer valid")
        val shortcut = request.shortcut ?: return MoonlightPinResult.Rejected("Only shortcuts can be pinned")
        if (!Integrations.isMoonlightClient(shortcut.packageName)) {
            if (!PinnedShortcuts.accepts(shortcut.packageName, ownPackage = "")) {
                return MoonlightPinResult.Rejected("Lumen's own shortcuts aren't games")
            }
            if (!request.accept()) return MoonlightPinResult.Rejected("Android refused the pin request")
            val game = PinnedShortcuts.entry(shortcut.packageName, shortcut.id, shortcut.label, request.savedIcon())
            library.upsertDiscoveredGame(game)
            return MoonlightPinResult.Added(game.id)
        }
        val app = MoonlightSource.parseShortcut(shortcut)
            ?: return MoonlightPinResult.Rejected("The Moonlight shortcut is not a game shortcut")
        if (!request.accept()) return MoonlightPinResult.Rejected("Android refused the pin request")
        val game = MoonlightSource.entry(app)
        library.upsertDiscoveredGame(game)
        return MoonlightPinResult.Added(game.id)
    }

    private class AndroidPinShortcutRequest(
        private val request: LauncherApps.PinItemRequest,
        private val context: Context,
    ) : PinShortcutRequest {
        override val isValid: Boolean get() = request.isValid

        override val shortcut: MoonlightSource.ShortcutFields?
            get() = request.shortcutInfo
                ?.takeIf { request.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }
                ?.let(MoonlightSource::fieldsOf)

        override fun accept(): Boolean = request.accept()

        override fun savedIcon(): String? {
            val info = request.shortcutInfo ?: return null
            val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return null
            return PinnedShortcuts.saveIcon(context, launcherApps, info)
        }
    }
}
