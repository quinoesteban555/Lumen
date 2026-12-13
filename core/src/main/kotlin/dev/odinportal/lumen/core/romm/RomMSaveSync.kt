package dev.odinportal.lumen.core.romm

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import dev.odinportal.lumen.core.db.RomMDao
import dev.odinportal.lumen.core.db.SaveSyncEntity
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.privileged.AppDataPolicy
import dev.odinportal.lumen.privileged.PrivilegedGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest

/** A game's save on the device: in [folder] (a folder in the saves folder, such as a RetroArch core's; null: the saves folder itself). */
class LocalSave(val folder: String?, val name: String, val modifiedAt: Long, val bytes: ByteArray) {
    val md5: String = md5(bytes)
}

internal fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * The emulators whose saves are synced, each with its own saves folder. [extension]: the save's type on the server;
 * [appData]: its saves may be in its own Android/data folder, which Lumen reaches through Shizuku.
 */
enum class SaveEmulator(
    val label: String,
    internal val folderKey: String,
    internal val onKey: String,
    val extension: String,
    internal val serverName: String?,
    val appData: Boolean = false,
    /** Its saves are only ever in its own Android/data folder: no folder to pick. */
    val appDataOnly: Boolean = false,
) {
    RETROARCH("RetroArch", "folder", "on", "srm", null),
    PPSSPP("PPSSPP", "folder.ppsspp", "on.ppsspp", "zip", "ppsspp", appData = true),
    MELONDS("melonDS", "folder.melonds", "on.melonds", "sav", "melonds"),
    EDEN("Eden", "folder.eden", "on.eden", "zip", "eden", appData = true),
    PEANUTS("Peanuts", "folder.peanuts", "on.peanuts", "zip", "peanuts", appData = true, appDataOnly = true),
    ;

    /** Its saves are a Switch game's, named after the title ID. */
    internal val switch: Boolean get() = this == EDEN || this == PEANUTS

    companion object {
        /** The emulator [packageName] is, if its saves can be synced. */
        fun of(packageName: String): SaveEmulator? = when {
            packageName.startsWith("com.retroarch") -> RETROARCH
            packageName.startsWith("org.ppsspp.") -> PPSSPP
            packageName.startsWith("me.magnum.melon") -> MELONDS
            packageName.startsWith("dev.eden.eden_emulator") || packageName.startsWith("dev.legacy.eden_emulator") || packageName == "dev.igawa6.edenduo" -> EDEN
            packageName == "dev.nxnative.android.peanuts" -> PEANUTS
            else -> null
        }
    }
}

/** An emulator's saves folder on the device. */
interface SaveFolder {
    /** The save of the game [name] (its ROM's name without the type, or PPSSPP's disc ID), in the folder or a folder in it. */
    fun find(name: String): LocalSave?

    /** The folders in it (RetroArch's core folders). */
    fun folders(): List<String>

    /** Writes [bytes] as [name] in [folder] (null: the folder itself), replacing what was there. */
    fun write(folder: String?, name: String, bytes: ByteArray)

    /** Keeps a copy of [save] (about to be replaced) in a backup folder beside it, stamped [at]. */
    fun backUp(save: LocalSave, at: Long)
}

/** What to do with a game's save. */
enum class SaveStep { NONE, DOWNLOAD, RECORD, ASK }

/**
 * Which copy of a save wins, from the MD5 of the device's copy ([local], null: none), the server's newest save
 * ([server], null: none) and what they were at the last sync ([last]).
 */
object SaveDecision {
    /** Before a game starts: the server's copy comes down when only it changed (or the device has none). */
    fun beforeLaunch(local: String?, server: RomMSave?, last: SaveSyncEntity?): SaveStep {
        if (server == null) return SaveStep.NONE
        if (local == null) return SaveStep.DOWNLOAD
        if (server.md5 != null && server.md5 == local) return if (last?.localMd5 == local && last.serverSaveId == server.id) SaveStep.NONE else SaveStep.RECORD
        val deviceChanged = local != last?.localMd5
        val serverChanged = server.id != last?.serverSaveId
        return when {
            !serverChanged -> SaveStep.NONE
            !deviceChanged -> SaveStep.DOWNLOAD
            else -> SaveStep.ASK
        }
    }

    /** After a game was played: the device's copy goes up when it changed since the last sync. */
    fun uploadAfterPlay(local: String?, last: SaveSyncEntity?): Boolean = local != null && local != last?.localMd5
}

/** What the check before a game starts found. */
sealed interface SaveCheck {
    /** Play: [restored] when the server's save was just put on the device. */
    data class Ready(val restored: Boolean = false) : SaveCheck

    /** Both copies changed since the last sync: the player picks ([RomMSaveSync.resolve]). Times are epoch ms. */
    data class Ask(val deviceAt: Long, val serverAt: Long) : SaveCheck
}

/** What happened to the saves of the games just played ([RomMSaveSync.afterPlay]). */
data class SavesSent(
    /** Their changed save went to the server. */
    val sent: List<GameEntry> = emptyList(),
    /** Their changed save couldn't go (the server didn't take it): it's tried again when Lumen is back in front. */
    val failed: List<GameEntry> = emptyList(),
    /** Their save is in an Android/data folder Lumen can't reach now (Shizuku not running). */
    val needShizuku: List<GameEntry> = emptyList(),
)

/**
 * A game's save against the server's, as its page shows it. A game keeps one save file it overwrites, so how far the
 * device is ahead is counted in plays whose changed save hasn't reached the server (at least one when it differs);
 * the server keeps each save sent, so how far behind is the number of its saves newer than the device's.
 */
data class SaveState(
    val ahead: Int,
    /** Null when the server wasn't asked (it didn't answer). */
    val behind: Int?,
    /** When the two last matched (epoch ms); null when never. */
    val syncedAt: Long?,
)

/** How a game's save on the device compares with the server's saves ([SaveState]). */
object SaveCompare {
    /**
     * [local]: the device's save's MD5 (null: none, or unknown when not [localKnown], Shizuku off); [unsent]: plays
     * whose changed save didn't go; [server]: the server's saves of the game from this emulator, null when it didn't
     * answer. Null when there is nothing to say (never synced and nothing known).
     */
    fun of(local: String?, localKnown: Boolean, unsent: Int, last: SaveSyncEntity?, server: List<RomMSave>?): SaveState? {
        // the server's save the device's is: the same file, else the one it last matched
        val base = server?.let { saves -> saves.firstOrNull { local != null && it.md5 == local } ?: saves.firstOrNull { it.id == last?.serverSaveId } }
        val same = local != null && (local == last?.localMd5 || (base != null && base.md5 == local))
        val ahead = when {
            !localKnown -> unsent
            local == null || same -> 0
            else -> maxOf(unsent, 1)
        }
        val behind = server?.let { saves -> if (base == null) saves.size else saves.count { it.updatedAt > base.updatedAt } }
        if (last == null && local == null && ahead == 0 && (behind ?: 0) == 0) return null
        return SaveState(ahead, behind, last?.syncedAt)
    }
}

/**
 * Save sync with the player's RomM server, off for each emulator until the player turns it on and picks its saves
 * folder. Before a game starts, the server's save comes down if it's newer; after it was played, the device's goes up as
 * a new version (the server keeps the earlier ones). When both changed, the player chooses, and the device's copy that
 * loses is kept in a backup folder. A save is never deleted.
 */
class RomMSaveSync(
    private val romm: RomMDao,
    private val prefs: SharedPreferences,
    private val server: suspend () -> Pair<String, RomMSaveServer>?,
    private val romIdFor: (source: String, extras: Map<String, String>) -> Int?,
    /** [emulator]'s saves folder: the picked one, or with [APP_DATA] the files folder of the game's emulator (its package). */
    private val folderFor: (emulator: SaveEmulator, folder: String, packageName: String) -> SaveFolder?,
    /** What PPSSPP and Eden name a game's saves after (a disc ID, a title ID), read from its file. */
    private val idOf: (SaveEmulator, GameEntry) -> String? = { _, _ -> null },
    /** Whether Shizuku reaches an installed [SaveEmulator]'s Android/data folder now. */
    private val appDataReach: suspend (SaveEmulator) -> Boolean = { false },
    /** The games Eden started and when (title ID to epoch ms), from its own record; null when it can't be read. */
    private val edenLaunches: suspend (packageName: String) -> Map<String, Long>? = { null },
    /** A Switch dump's title ID from Peanuts' build of it ([dev.odinportal.lumen.core.library.PeanutsBuilds]); null when unknown. */
    private val peanutsTitle: (GameEntry) -> String? = { null },
    /** This device's id on the server ([RomMPlaySync.deviceId]). */
    private val device: (key: String, api: RomMPlayServer) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** When Lumen started each game whose Eden title ID isn't known yet (by game id): Eden's record says which it then started. */
    private val startedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val mutable = MutableStateFlow(stored())

    private fun stored(): Map<SaveEmulator, String> =
        SaveEmulator.entries.mapNotNull { e -> prefs.getString(e.folderKey, null)?.takeIf { prefs.getBoolean(e.onKey, false) }?.let { e to it } }.toMap()

    /** Each emulator's saves folder while its save sync is on. */
    val folders: StateFlow<Map<SaveEmulator, String>> = mutable.asStateFlow()

    private val changes = MutableStateFlow(0)

    /** Counts each change to a game's [SaveState], so a page showing one reads it again. */
    val changed: StateFlow<Int> = changes.asStateFlow()

    /**
     * [game]'s save against the server's, as its page shows it (the server is asked, and the device's save read); null
     * when its saves aren't synced or there's nothing to say.
     */
    suspend fun state(game: GameEntry): SaveState? = withContext(Dispatchers.IO) {
        if (!covers(game)) return@withContext null
        lock.withLock {
            val unsent = prefs.getInt(UNSENT_PREFIX + game.id, 0)
            val ctx = target(game)
            val last = ctx?.let { romm.saveSync(game.id, it.key) } ?: romm.lastSaveSync(game.id)
            if (ctx == null) return@withLock SaveCompare.of(null, localKnown = false, unsent, last, server = null)
            val reachable = !(ctx.emulator.appData && folders.value[ctx.emulator] == APP_DATA && !appDataReach(ctx.emulator))
            val local = if (reachable) runCatching { ctx.saves.find(ctx.name)?.md5 } else null
            val server = try {
                serverSaves(ctx)
            } catch (e: IOException) {
                null
            }
            SaveCompare.of(local?.getOrNull(), localKnown = local?.isSuccess == true, unsent, last, server)
        }
    }

    /** A play whose changed save didn't reach the server: the device is one more ahead. */
    private fun unsent(game: GameEntry) {
        prefs.edit().putInt(UNSENT_PREFIX + game.id, prefs.getInt(UNSENT_PREFIX + game.id, 0) + 1).apply()
        changes.value++
    }

    /** [game]'s save is on the server after all: nothing waits to go. */
    private fun settled(game: GameEntry) {
        if (!prefs.contains(UNSENT_PREFIX + game.id)) return
        prefs.edit().remove(UNSENT_PREFIX + game.id).apply()
        changes.value++
    }

    /** The folder picked last time for [emulator] (to start the picker there), on or off. */
    fun lastFolder(emulator: SaveEmulator): String? = prefs.getString(emulator.folderKey, null)

    @Synchronized
    fun turnOn(emulator: SaveEmulator, folder: String) {
        prefs.edit().putString(emulator.folderKey, folder).putBoolean(emulator.onKey, true).apply()
        mutable.value = mutable.value + (emulator to folder)
    }

    @Synchronized
    fun turnOff(emulator: SaveEmulator) {
        prefs.edit().putBoolean(emulator.onKey, false).apply()
        mutable.value = mutable.value - emulator
    }

    /** Whether Lumen reaches [emulator]'s own Android/data folder now (Shizuku running and allowed, the emulator installed). */
    suspend fun reachesAppData(emulator: SaveEmulator): Boolean = emulator.appData && withContext(Dispatchers.IO) { appDataReach(emulator) }

    /** The Switch title ID learnt from Eden for the game [gameId] (an XCI without it in its name), or null. */
    fun learntTitle(gameId: String): String? = prefs.getString(TITLE_PREFIX + gameId, null)

    /** Whether [game]'s saves are synced: a game from the ROMs folder, in an emulator whose save sync is on. */
    fun covers(game: GameEntry): Boolean {
        val emulator = SaveEmulator.of(game.packageName) ?: return false
        return emulator in folders.value && game.source == GameSource.EMULATION && romBase(game) != null
    }

    /** Before [game] starts: brings the server's save down if it changed and the device's didn't. */
    suspend fun beforeLaunch(game: GameEntry): SaveCheck = withContext(Dispatchers.IO) {
        lock.withLock {
            if (SaveEmulator.of(game.packageName) == SaveEmulator.EDEN && covers(game) && nameOf(SaveEmulator.EDEN, game) == null) startedAt[game.id] = clock()
            val ctx = target(game) ?: return@withLock SaveCheck.Ready()
            try {
                val newest = newest(ctx)
                val local = ctx.saves.find(ctx.name)
                val last = romm.saveSync(game.id, ctx.key)
                when (SaveDecision.beforeLaunch(local?.md5, newest, last)) {
                    SaveStep.NONE -> SaveCheck.Ready()
                    SaveStep.RECORD -> {
                        record(game, ctx.key, local?.md5, newest?.id)
                        SaveCheck.Ready()
                    }
                    SaveStep.DOWNLOAD -> {
                        download(ctx, game, newest!!, local, backUp = false)
                        SaveCheck.Ready(restored = true)
                    }
                    SaveStep.ASK -> SaveCheck.Ask(local!!.modifiedAt, newest!!.updatedAt)
                }
            } catch (e: IOException) {
                LumenLog.w(TAG, "Save not checked", e.message)
                SaveCheck.Ready()
            }
        }
    }

    /**
     * The player's choice when both copies changed: [keepDevice] sends the device's save up, else the server's comes
     * down and the device's is kept in the backup folder. Null when done, else why not.
     */
    suspend fun resolve(game: GameEntry, keepDevice: Boolean): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            val ctx = target(game) ?: return@withLock null
            try {
                val local = ctx.saves.find(ctx.name)
                if (keepDevice) {
                    if (local != null) upload(ctx, game, local)
                } else {
                    val newest = newest(ctx) ?: return@withLock null
                    download(ctx, game, newest, local, backUp = true)
                }
                null
            } catch (e: IOException) {
                LumenLog.w(TAG, "Save not synced", e.message)
                e.message ?: "The save couldn't be synced."
            }
        }
    }

    /** The ids of the games whose last save didn't reach the server yet. */
    fun unsent(): Set<String> =
        prefs.all.entries.filter { it.key.startsWith(UNSENT_PREFIX) && (it.value as? Int ?: 0) > 0 }.mapTo(HashSet()) { it.key.removePrefix(UNSENT_PREFIX) }

    /**
     * After [games] were played: each one's save goes up if it changed. A save that can't go now is [unsent], and goes
     * when it's tried again ([retry]: no new play, so the device isn't one more ahead) or after the next play.
     */
    suspend fun afterPlay(games: List<GameEntry>, retry: Boolean = false): SavesSent = withContext(Dispatchers.IO) {
        lock.withLock {
            val sent = ArrayList<GameEntry>()
            val failed = ArrayList<GameEntry>()
            val unreached = ArrayList<GameEntry>()
            for (game in games) {
                val emulator = SaveEmulator.of(game.packageName)
                if (emulator != null && emulator.appData && folders.value[emulator] == APP_DATA && covers(game) &&
                    romIdFor(game.source.name, game.launchExtras) != null && !appDataReach(emulator)
                ) {
                    unreached += game
                    if (!retry) unsent(game)
                    continue
                }
                startedAt.remove(game.id)?.let { learnEdenTitle(game, it) }
                val ctx = target(game) ?: continue
                try {
                    val local = ctx.saves.find(ctx.name) ?: continue
                    if (SaveDecision.uploadAfterPlay(local.md5, romm.saveSync(game.id, ctx.key))) {
                        upload(ctx, game, local)
                        sent += game
                    } else if (retry) {
                        // the server already has it (sent from elsewhere, or synced before launch): nothing waits
                        settled(game)
                    }
                } catch (e: IOException) {
                    LumenLog.w(TAG, "Save not sent", e.message)
                    failed += game
                    if (!retry) unsent(game)
                }
            }
            SavesSent(sent, failed, unreached)
        }
    }

    /** Forgets what was synced with the server [key], when the player forgets it. */
    suspend fun forget(key: String): Unit = withContext(Dispatchers.IO) { lock.withLock { romm.forgetSaveSync(key) } }

    /** [name]: what the game's save is named after (its ROM's name, or PPSSPP's disc ID). */
    private class Target(val key: String, val api: RomMSaveServer, val romId: Int, val saves: SaveFolder, val name: String, val emulator: SaveEmulator)

    private suspend fun target(game: GameEntry): Target? {
        if (!covers(game)) return null
        val emulator = SaveEmulator.of(game.packageName) ?: return null
        val saves = folders.value[emulator]?.let { folderFor(emulator, it, game.packageName) } ?: return null
        val romId = romIdFor(game.source.name, game.launchExtras) ?: return null
        val name = nameOf(emulator, game) ?: return null
        val (key, api) = server() ?: return null
        return Target(key, api, romId, saves, name, emulator)
    }

    /**
     * What [game]'s saves are named after: its ROM's name, PPSSPP's disc ID, or Eden's title ID (read from the file, else
     * learnt from Eden's record of what it started, for an XCI without the ID in its name).
     */
    private fun nameOf(emulator: SaveEmulator, game: GameEntry): String? = when (emulator) {
        SaveEmulator.PPSSPP -> idOf(emulator, game)
        SaveEmulator.PEANUTS -> idOf(emulator, game) ?: learntTitle(game.id) ?: peanutsTitle(game)
        SaveEmulator.EDEN -> idOf(emulator, game) ?: prefs.getString(TITLE_PREFIX + game.id, null)
        else -> romBase(game)
    }

    /** The title Eden started within moments of Lumen starting [game] at [at]; kept as the game's from then on. */
    private suspend fun learnEdenTitle(game: GameEntry, at: Long) {
        val launches = edenLaunches(game.packageName) ?: return
        val title = EdenLaunches.startedWith(launches, at) ?: return
        prefs.edit().putString(TITLE_PREFIX + game.id, title).apply()
    }

    /** The server's newest save of the game from this emulator. */
    private fun newest(ctx: Target): RomMSave? = serverSaves(ctx).maxByOrNull { it.updatedAt }

    /** The server's saves of the game from this emulator. */
    private fun serverSaves(ctx: Target): List<RomMSave> = ctx.api.saves(ctx.romId)
        .filter { it.extension.equals(ctx.emulator.extension, ignoreCase = true) && (ctx.emulator.serverName == null || it.emulator.equals(ctx.emulator.serverName, ignoreCase = true)) }

    private suspend fun download(ctx: Target, game: GameEntry, save: RomMSave, local: LocalSave?, backUp: Boolean) {
        val bytes = ctx.api.saveContent(save, MAX_SAVE_BYTES)
        if (save.md5 != null && md5(bytes) != save.md5) throw IOException("The save from RomM arrived damaged.")
        // given up on (the game started without it): nothing is written behind the emulator's back
        currentCoroutineContext().ensureActive()
        if (backUp && local != null) ctx.saves.backUp(local, clock())
        // where the device keeps it, else the core's folder the server names, else the saves folder itself
        val folder = local?.folder ?: save.emulator?.let { e -> ctx.saves.folders().firstOrNull { it.equals(e, ignoreCase = true) } }
        ctx.saves.write(folder, local?.name ?: "${ctx.name}.${ctx.emulator.extension}", bytes)
        // as the device now reads it (a PPSSPP zip is rebuilt from the files it wrote), so it doesn't look changed
        record(game, ctx.key, ctx.saves.find(ctx.name)?.md5 ?: md5(bytes), save.id)
    }

    private suspend fun upload(ctx: Target, game: GameEntry, local: LocalSave) {
        val id = device(ctx.key, ctx.api)
        val sent = ctx.api.uploadSave(ctx.romId, ctx.emulator.serverName ?: RomMApi.emulatorName(local.folder), id, local.name, local.bytes)
        record(game, ctx.key, local.md5, sent.id)
    }

    private suspend fun record(game: GameEntry, key: String, localMd5: String?, serverSaveId: Long?) {
        romm.upsertSaveSync(SaveSyncEntity(game.id, key, localMd5, serverSaveId, clock()))
        prefs.edit().remove(UNSENT_PREFIX + game.id).apply()
        changes.value++
    }

    companion object {
        private const val TAG = "LumenRomM"
        const val PREFS = "romm_saves"

        /** The folder value for saves in the emulator's own Android/data folder ([SaveEmulator.appData]). */
        const val APP_DATA = "appdata"
        private const val TITLE_PREFIX = "eden.title."
        private const val UNSENT_PREFIX = "unsent."
        const val MAX_SAVE_BYTES = 64 * 1024 * 1024

        /** The ROM's name without its type, which RetroArch and melonDS name saves after; null for a game without a file. */
        fun romBase(game: GameEntry): String? =
            game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]?.substringAfterLast(':')?.substringAfterLast('/')
                ?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }

        fun create(
            context: Context,
            database: dev.odinportal.lumen.core.db.LumenDatabase,
            library: RomMLibrary,
            gateway: PrivilegedGateway,
            deviceName: String,
            clientVersion: String,
            peanutsTitle: (GameEntry) -> String? = { null },
        ): RomMSaveSync {
            val playPrefs = context.getSharedPreferences(RomMPlaySync.PREFS, Context.MODE_PRIVATE)
            val ids = java.util.concurrent.ConcurrentHashMap<String, String>()
            val appData = GatewayAppDataFiles(gateway)
            return RomMSaveSync(
                romm = database.rommDao(),
                prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                server = { library.playServer() },
                romIdFor = library::romIdFor,
                folderFor = { emulator, folder, packageName ->
                    val tree = if (folder == APP_DATA) {
                        AppDataTree(appData, AppDataPolicy.filesOf(packageName)).takeIf { packageName in AppDataPolicy.PACKAGES }
                    } else {
                        SafFileTree.open(context, folder)
                    }
                    tree?.let {
                        when (emulator) {
                            SaveEmulator.PPSSPP -> PspSaveFolder(it)
                            SaveEmulator.EDEN -> SwitchSaveFolder(it)
                            SaveEmulator.PEANUTS -> PeanutsSaveFolder(it)
                            else -> FileSaveFolder(it, emulator.extension)
                        }
                    }
                },
                idOf = { emulator, game -> idOf(context, emulator, game, ids) },
                appDataReach = { emulator ->
                    AppDataPolicy.PACKAGES.filter { SaveEmulator.of(it) == emulator && installed(context, it) }
                        .any { gateway.listAppData(AppDataPolicy.filesOf(it)) != null }
                },
                edenLaunches = { packageName ->
                    if (packageName !in AppDataPolicy.PACKAGES) {
                        null
                    } else {
                        gateway.readAppData("${AppDataPolicy.filesOf(packageName)}/cache/launched.json", 1024 * 1024)
                            ?.let { EdenLaunches.parse(it.toString(Charsets.UTF_8)) }
                    }
                },
                device = { key, api -> RomMPlaySync.deviceId(playPrefs, key, api, deviceName, clientVersion) },
                peanutsTitle = peanutsTitle,
            )
        }

        private fun installed(context: Context, packageName: String) = try {
            context.packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            false
        }

        /** A PSP disc ID or a Switch title ID, read from the game's file (a Switch title ID often from its name alone). */
        private fun idOf(context: Context, emulator: SaveEmulator, game: GameEntry, cache: MutableMap<String, String>): String? {
            val uri = game.launchExtras[Emulation.EXTRA_DOCUMENT_URI] ?: return null
            val key = "${emulator.name}|$uri"
            cache[key]?.let { return it }
            val fileName = Emulation.fileNameOf(game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]) ?: return null
            if (emulator.switch) SwitchTitleId.fromName(fileName)?.let { return it.also { cache[key] = it } }
            val id = try {
                context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { fd ->
                    java.io.FileInputStream(fd.fileDescriptor).channel.use {
                        val source = PspDiscId.ChannelSource(it)
                        if (emulator.switch) SwitchTitleId.of(fileName, source) else PspDiscId.of(fileName, source)
                    }
                }
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            }
            return id?.also { cache[key] = it }
        }
    }
}

/** [AppDataFiles] through the privileged gateway (Shizuku); each call waits for it, on save sync's IO thread. */
private class GatewayAppDataFiles(private val gateway: PrivilegedGateway) : AppDataFiles {
    override fun list(path: String): List<FileTree.Entry>? = runBlocking {
        gateway.listAppData(path)?.map { FileTree.Entry("$path/${it.name}", it.name, it.folder, it.modified) }
    }

    override fun read(path: String): ByteArray? = runBlocking { gateway.readAppData(path, RomMSaveSync.MAX_SAVE_BYTES) }

    override fun write(path: String, bytes: ByteArray): Boolean = runBlocking { gateway.writeAppData(path, bytes) }

    override fun makeFolder(path: String): Boolean = runBlocking { gateway.makeAppDataFolder(path) }
}
