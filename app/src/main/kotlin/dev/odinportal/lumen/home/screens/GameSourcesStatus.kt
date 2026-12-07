package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState

/** Where an export app (GameNative, DroidDeck) stands: Lumen reads the games it writes to its folder. */
sealed interface ExportState {
    /** No folder yet: folder access comes first. */
    data object NeedsAccess : ExportState

    /** A folder is set but Lumen no longer holds access to it (a reinstall, a revoked grant). */
    data object AccessLost : ExportState

    /** The folder is there and readable, with no games in it: the export isn't on in the app yet. */
    data class NotExporting(val folder: String) : ExportState

    data class Connected(val folder: String, val games: Int) : ExportState

    /**
     * GameNative with no folder: Lumen works out which games it installed by itself ([games] of them so far); a Frontend
     * Sync folder is optional, for exact install info.
     */
    data class Automatic(val games: Int) : ExportState
}

sealed interface RomsState {
    /** No ROMs folder, none found: optional. */
    data object NotSet : RomsState

    /** No ROMs folder set, but an ES-DE `ROMs` folder is on storage ([folder], a document URI to open the picker at). */
    data class Found(val folder: String) : RomsState

    data object AccessLost : RomsState

    data class Empty(val folder: String) : RomsState

    data class Connected(val folder: String, val systems: Int, val games: Int) : RomsState
}

/** The library's folders as stored (null: not chosen). */
data class StoredFolders(val library: String?, val gameNative: String?, val droidDeck: String?, val roms: String?)

/**
 * Everything the Game sources screen and its Settings row show. [gameNative] / [droidDeck] are null when that app isn't
 * installed. Folder access is [accessNeeded] when DroidDeck is installed or a GameNative folder is set (DroidDeck says
 * which games are installed only through its folder; Lumen finds GameNative's itself); ROMs are always optional.
 */
data class GameSourcesStatus(
    val accessAllowed: Boolean,
    val accessNeeded: Boolean,
    val gameNative: ExportState?,
    val droidDeck: ExportState?,
    val roms: RomsState,
) {
    val needsAttention: Boolean
        get() = (accessNeeded && !accessAllowed) ||
            // GameNative's folder is optional: only a lost one needs the player
            gameNative == ExportState.AccessLost || (droidDeck != null && droidDeck !is ExportState.Connected) ||
            roms == RomsState.AccessLost

    /**
     * The Settings row's status: "Set up" until a source is connected (or when access is lost), else the one connected source and its games
     * ("GameNative · 21 games"), or how many sources and games ("3 sources · 40 games").
     */
    val summary: String
        get() {
            // "Set up" only when nothing works yet or access was lost: a connected GameNative with a DroidDeck that isn't
            // exporting reads as working (device check 2026-12-05: the row said "Set up" with 21 games connected)
            if ((accessNeeded && !accessAllowed) || roms == RomsState.AccessLost) return SET_UP
            val connected = listOfNotNull(
                when (gameNative) {
                    is ExportState.Connected -> "GameNative" to gameNative.games
                    is ExportState.Automatic -> "GameNative" to gameNative.games
                    // no sync files: Lumen still finds GameNative's installed games itself
                    is ExportState.NotExporting -> "GameNative" to 0
                    else -> null
                },
                (droidDeck as? ExportState.Connected)?.let { "DroidDeck" to it.games },
                (roms as? RomsState.Connected)?.let { "ROMs" to it.games },
            )
            return when (connected.size) {
                0 -> SET_UP
                // GameNative found automatically before any installed game is known: its name alone
                1 -> if (connected[0].second == 0) connected[0].first else "${connected[0].first} · ${gamesLabel(connected[0].second)}"
                else -> "${connected.size} sources · ${gamesLabel(connected.sumOf { it.second })}"
            }
        }

    /**
     * At least one source is connected and no access is missing or lost: the Setup check's "Set". A DroidDeck that isn't
     * exporting next to a connected GameNative still works (QA 2026-12-05: the card said "Not set" with GameNative and
     * DroidDeck games in the library); the Game sources screen still flags it.
     */
    val working: Boolean
        get() = summary != SET_UP

    companion object {
        const val SET_UP = "Set up"
    }
}

fun gamesLabel(count: Int): String = if (count == 1) "1 game" else "$count games"

fun systemsLabel(count: Int): String = if (count == 1) "1 system" else "$count systems"

/**
 * Works out [GameSourcesStatus] from the stored [folders], whether Lumen still holds access to a folder ([hasAccess]),
 * the library's games (visible and hidden: an export app's installed games are the files it wrote, a ROM is a game in a
 * system folder) and an ES-DE ROMs folder found on storage ([romsFound]).
 */
fun gameSourcesStatus(
    installed: Set<GameSource>,
    folders: StoredFolders,
    hasAccess: (String) -> Boolean,
    games: List<GameEntry>,
    romsFound: String?,
): GameSourcesStatus {
    fun readable(folder: String?) = folder != null && hasAccess(folder)
    fun export(source: GameSource, folder: String?): ExportState? {
        if (source !in installed) return null
        val count = games.count { it.source == source && it.installState == InstallState.INSTALLED }
        if (folder == null) return if (source == GameSource.GAMENATIVE) ExportState.Automatic(count) else ExportState.NeedsAccess
        if (!hasAccess(folder)) return ExportState.AccessLost
        // GameNative's installed games come from Lumen's own reading of it, a sync folder or not
        if (source == GameSource.GAMENATIVE) return ExportState.Automatic(count)
        return if (count == 0) ExportState.NotExporting(folder) else ExportState.Connected(folder, count)
    }
    val gameNative = export(GameSource.GAMENATIVE, folders.gameNative)
    val droidDeck = export(GameSource.DROIDDECK, folders.droidDeck)
    val roms = when {
        folders.roms == null -> romsFound?.let(RomsState::Found) ?: RomsState.NotSet
        !hasAccess(folders.roms) -> RomsState.AccessLost
        else -> {
            val romGames = games.filter { it.source == GameSource.EMULATION }
            if (romGames.isEmpty()) {
                RomsState.Empty(folders.roms)
            } else {
                val systems = romGames.mapNotNull { it.launchExtras[Emulation.EXTRA_SYSTEM] }.toSet().size.coerceAtLeast(1)
                RomsState.Connected(folders.roms, systems, romGames.size)
            }
        }
    }
    val exportApps = listOfNotNull(gameNative, droidDeck).filter { it !is ExportState.Automatic }
    // a library folder, or (folders chosen one by one before it existed) every export app's folder readable
    val accessAllowed = readable(folders.library) ||
        (exportApps.isNotEmpty() && exportApps.all { it is ExportState.NotExporting || it is ExportState.Connected }) ||
        (exportApps.isEmpty() && readable(folders.roms))
    return GameSourcesStatus(
        accessAllowed = accessAllowed,
        accessNeeded = exportApps.isNotEmpty(),
        gameNative = gameNative,
        droidDeck = droidDeck,
        roms = roms,
    )
}
