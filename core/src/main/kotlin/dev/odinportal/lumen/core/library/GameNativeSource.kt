package dev.odinportal.lumen.core.library

import android.content.Context
import android.net.Uri
import dev.odinportal.lumen.core.steam.OwnedSteamGame

/**
 * GameNative titles from its Frontend Sync export, read through the SAF tree the user granted
 * (`ACTION_OPEN_DOCUMENT_TREE` + persisted read permission), merged with the owned games of the optional Steam account
 * ([ownedSteamGames], null when signed out). GameNative uses one folder per store, so the picked folder and its direct
 * subfolders are scanned. GameNative's private storage is never read. Without sync files, Lumen's own evidence of what
 * GameNative installed ([installEvidence], see [GameNativeInstallStore]) says which owned games are installed.
 */
class GameNativeSource(
    private val context: Context,
    private val treeUriProvider: suspend () -> String?,
    private val ownedSteamGames: suspend () -> List<OwnedSteamGame>? = { null },
    /** The games the player's Steam Family shares with them (not their own): listed once GameNative has one installed. */
    private val familySteamGames: () -> List<OwnedSteamGame> = { emptyList() },
    private val installEvidence: () -> Map<Int, InstallEvidence> = { emptyMap() },
) : LibrarySource {
    override val source = GameSource.GAMENATIVE
    override val providerPackage: String = Integrations.GAMENATIVE_PACKAGE

    override suspend fun discover(): List<DiscoveredGame> {
        val location = treeUriProvider()
        val owned = ownedSteamGames()
        if (location == null && owned == null) return emptyList()
        if (!Integrations.isInstalled(context.packageManager, providerPackage)) return emptyList()
        if (location == null) return merge(null, emptyMap(), owned, installEvidence(), familySteamGames())

        val tree = SafTree(context, Uri.parse(location))
        check(tree.hasReadGrant()) {
            "Lumen lost access to the GameNative folder. Choose it again."
        }
        val entries = mutableListOf<GameNativeSyncParser.Entry>()
        val covers = mutableMapOf<String, String>()
        scan(tree, tree.rootId, depth = 0, entries, covers)
        return merge(entries, covers, owned, installEvidence(), familySteamGames())
    }

    private fun scan(
        tree: SafTree,
        parentId: String,
        depth: Int,
        entries: MutableList<GameNativeSyncParser.Entry>,
        covers: MutableMap<String, String>,
    ) {
        for (doc in tree.children(parentId, LABEL)) {
            when {
                doc.isDirectory -> if (depth < MAX_DEPTH) scan(tree, doc.id, depth + 1, entries, covers)
                GameNativeSyncParser.isImage(doc.name) -> covers.putIfAbsent(
                    GameNativeSyncParser.baseName(doc.name).trim(),
                    tree.documentUri(doc.id).toString(),
                )
                GameNativeSyncParser.gameSourceFor(doc.name) != null -> {
                    val content = tree.readSmallText(doc.id, GameNativeSyncParser.MAX_FILE_BYTES)
                    GameNativeSyncParser.parse(doc.name, content)?.let(entries::add)
                }
            }
        }
    }

    companion object {
        private const val MAX_DEPTH = 1
        private const val LABEL = "GameNative"
        private const val STEAM = "STEAM"

        /**
         * Every sync file is an installed game, and when there are sync files they are the exact list: each owned Steam
         * game without a `.steam` file of its appid is [InstallState.NOT_INSTALLED]. Without sync files (no folder, or
         * Frontend Sync not on) an owned game's state comes from Lumen's own [evidence] ([GameNativeInstallStore]); with
         * none it is [InstallState.UNKNOWN] (an empty folder is most likely Frontend Sync not turned on: Lumen makes the
         * folder itself with the library folder).
         * An installed Steam game keeps Steam's exact name; GameNative's file names replace some characters.
         */
        fun merge(
            syncEntries: List<GameNativeSyncParser.Entry>?,
            covers: Map<String, String>,
            owned: List<OwnedSteamGame>?,
            evidence: Map<Int, InstallEvidence> = emptyMap(),
            family: List<OwnedSteamGame> = emptyList(),
        ): List<DiscoveredGame> {
            val ownedById = owned.orEmpty().associateBy { it.appId }
            val synced = GameNativeSyncParser.dedupe(syncEntries.orEmpty())
            val installedSteamIds = synced.filter { it.gameSource == STEAM }.map { it.appId }.toSet()
            val installed = synced.map { entry ->
                val steamName = if (entry.gameSource == STEAM) ownedById[entry.appId]?.name else null
                discovered(entry.gameSource, entry.appId, steamName ?: GameNativeSyncParser.displayTitle(entry.title), covers[entry.title], InstallState.INSTALLED)
            }
            val exact = synced.isNotEmpty()
            val notInstalled = owned.orEmpty()
                .filter { it.appId !in installedSteamIds }
                .map { game ->
                    val seen = evidence[game.appId]?.takeUnless { exact }
                    val state = when (seen?.installed) {
                        true -> InstallState.INSTALLED
                        false -> InstallState.NOT_INSTALLED
                        null -> if (exact) InstallState.NOT_INSTALLED else InstallState.UNKNOWN
                    }
                    discovered(STEAM, game.appId, game.name, null, state)
                }
            // a family game is the family's library, not the player's: listed only while GameNative has it installed
            val ownedIds = ownedById.keys
            val familyInstalled = if (exact) {
                emptyList()
            } else {
                family.filter { it.appId !in ownedIds && it.appId !in installedSteamIds && evidence[it.appId]?.installed == true }
                    .distinctBy { it.appId }
                    .map { discovered(STEAM, it.appId, it.name, null, InstallState.INSTALLED) }
            }
            return installed + notInstalled + familyInstalled
        }

        private fun discovered(gameSource: String, appId: Int, title: String, coverUri: String?, state: InstallState) =
            DiscoveredGame(
                id = GameIds.gameNative(gameSource, appId),
                title = title,
                packageName = Integrations.GAMENATIVE_PACKAGE,
                componentClass = Integrations.GAMENATIVE_ACTIVITY,
                source = GameSource.GAMENATIVE,
                artwork = GameArtwork(coverUri = coverUri),
                launchExtras = mapOf(
                    Integrations.GAMENATIVE_EXTRA_APP_ID to appId.toString(),
                    Integrations.GAMENATIVE_EXTRA_GAME_SOURCE to gameSource,
                ),
                installState = state,
            )
    }
}
