package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations

/** Lumen working out which GameNative games are installed by itself (no Frontend Sync needed). */
interface GameNativeDetection {
    /** [game] came up on screen through Lumen: GameNative has it installed. */
    fun launched(game: GameEntry) = Unit

    /** Lumen sent the player to GameNative to install [game]. */
    fun installRequested(game: GameEntry) = Unit

    /** Lumen will type [game]'s title into GameNative's search itself (its service runs), so no clipboard is needed. */
    fun searchesFor(game: GameEntry): Boolean = false

    /** GameNative's library was never read and could be now (GameNative and Lumen's service are there). */
    fun autoScanDue(): Boolean = false

    /** GameNative's library can be read now (GameNative is installed and Lumen's accessibility service runs). */
    fun canScan(): Boolean = false

    /**
     * Reads GameNative's library behind a cover; [onDone] (main thread) gets how many owned games it found
     * installed, or null when it gave up. False when it couldn't start.
     */
    fun scan(onDone: (Int?) -> Unit): Boolean = false
}

object NoGameNativeDetection : GameNativeDetection

/** The Steam appid of a GameNative Steam game, or null for any other game. */
fun gameNativeSteamAppId(game: GameEntry): Int? {
    if (game.source != GameSource.GAMENATIVE) return null
    if (game.launchExtras[Integrations.GAMENATIVE_EXTRA_GAME_SOURCE] != "STEAM") return null
    return game.launchExtras[Integrations.GAMENATIVE_EXTRA_APP_ID]?.toIntOrNull()
}
