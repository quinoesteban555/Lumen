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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/** The emulators whose saves are synced, each with its own saves folder. [extension]: the save's type on the server. */
enum class SaveEmulator(val label: String, internal val folderKey: String, internal val onKey: String, val extension: String, internal val serverName: String?) {
    RETROARCH("RetroArch", "folder", "on", "srm", null),
    PPSSPP("PPSSPP", "folder.ppsspp", "on.ppsspp", "zip", "ppsspp"),
    MELONDS("melonDS", "folder.melonds", "on.melonds", "sav", "melonds"),
    ;

    companion object {
        /** The emulator [packageName] is, if its saves can be synced. */
        fun of(packageName: String): SaveEmulator? = when {
            packageName.startsWith("com.retroarch") -> RETROARCH
            packageName.startsWith("org.ppsspp.") -> PPSSPP
            packageName.startsWith("me.magnum.melon") -> MELONDS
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
    private val folderFor: (SaveEmulator, String) -> SaveFolder?,
    /** A PSP game's disc ID, read from its file ([PspDiscId]). */
    private val discId: (GameEntry) -> String? = { null },
    /** This device's id on the server ([RomMPlaySync.deviceId]). */
    private val device: (key: String, api: RomMPlayServer) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(stored())

    private fun stored(): Map<SaveEmulator, String> =
        SaveEmulator.entries.mapNotNull { e -> prefs.getString(e.folderKey, null)?.takeIf { prefs.getBoolean(e.onKey, false) }?.let { e to it } }.toMap()

    /** Each emulator's saves folder while its save sync is on. */
    val folders: StateFlow<Map<SaveEmulator, String>> = mutable.asStateFlow()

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

    /** Whether [game]'s saves are synced: a game from the ROMs folder, in an emulator whose save sync is on. */
    fun covers(game: GameEntry): Boolean {
        val emulator = SaveEmulator.of(game.packageName) ?: return false
        return emulator in folders.value && game.source == GameSource.EMULATION && romBase(game) != null
    }

    /** Before [game] starts: brings the server's save down if it changed and the device's didn't. */
    suspend fun beforeLaunch(game: GameEntry): SaveCheck = withContext(Dispatchers.IO) {
        lock.withLock {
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

    /** After [games] were played: each one's save goes up if it changed. A save that can't go now goes after the next play. */
    suspend fun afterPlay(games: List<GameEntry>): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            for (game in games) {
                val ctx = target(game) ?: continue
                try {
                    val local = ctx.saves.find(ctx.name) ?: continue
                    if (SaveDecision.uploadAfterPlay(local.md5, romm.saveSync(game.id, ctx.key))) upload(ctx, game, local)
                } catch (e: IOException) {
                    LumenLog.w(TAG, "Save not sent", e.message)
                }
            }
        }
    }

    /** Forgets what was synced with the server [key], when the player forgets it. */
    suspend fun forget(key: String): Unit = withContext(Dispatchers.IO) { lock.withLock { romm.forgetSaveSync(key) } }

    /** [name]: what the game's save is named after (its ROM's name, or PPSSPP's disc ID). */
    private class Target(val key: String, val api: RomMSaveServer, val romId: Int, val saves: SaveFolder, val name: String, val emulator: SaveEmulator)

    private suspend fun target(game: GameEntry): Target? {
        if (!covers(game)) return null
        val emulator = SaveEmulator.of(game.packageName) ?: return null
        val saves = folders.value[emulator]?.let { folderFor(emulator, it) } ?: return null
        val romId = romIdFor(game.source.name, game.launchExtras) ?: return null
        val name = (if (emulator == SaveEmulator.PPSSPP) discId(game) else romBase(game)) ?: return null
        val (key, api) = server() ?: return null
        return Target(key, api, romId, saves, name, emulator)
    }

    /** The server's newest save of the game from this emulator. */
    private fun newest(ctx: Target): RomMSave? = ctx.api.saves(ctx.romId)
        .filter { it.extension.equals(ctx.emulator.extension, ignoreCase = true) && (ctx.emulator.serverName == null || it.emulator.equals(ctx.emulator.serverName, ignoreCase = true)) }
        .maxByOrNull { it.updatedAt }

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

    private suspend fun record(game: GameEntry, key: String, localMd5: String?, serverSaveId: Long?) =
        romm.upsertSaveSync(SaveSyncEntity(game.id, key, localMd5, serverSaveId, clock()))

    companion object {
        private const val TAG = "LumenRomM"
        const val PREFS = "romm_saves"
        const val MAX_SAVE_BYTES = 64 * 1024 * 1024

        /** The ROM's name without its type, which RetroArch and melonDS name saves after; null for a game without a file. */
        fun romBase(game: GameEntry): String? =
            game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]?.substringAfterLast(':')?.substringAfterLast('/')
                ?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }

        fun create(
            context: Context,
            database: dev.odinportal.lumen.core.db.LumenDatabase,
            library: RomMLibrary,
            deviceName: String,
            clientVersion: String,
        ): RomMSaveSync {
            val playPrefs = context.getSharedPreferences(RomMPlaySync.PREFS, Context.MODE_PRIVATE)
            val discIds = java.util.concurrent.ConcurrentHashMap<String, String>()
            return RomMSaveSync(
                romm = database.rommDao(),
                prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                server = { library.playServer() },
                romIdFor = library::romIdFor,
                folderFor = { emulator, folder ->
                    SafFileTree.open(context, folder)?.let { if (emulator == SaveEmulator.PPSSPP) PspSaveFolder(it) else FileSaveFolder(it, emulator.extension) }
                },
                discId = { game -> discIdOf(context, game, discIds) },
                device = { key, api -> RomMPlaySync.deviceId(playPrefs, key, api, deviceName, clientVersion) },
            )
        }

        private fun discIdOf(context: Context, game: GameEntry, cache: MutableMap<String, String>): String? {
            val uri = game.launchExtras[Emulation.EXTRA_DOCUMENT_URI] ?: return null
            cache[uri]?.let { return it }
            val fileName = Emulation.fileNameOf(game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]) ?: return null
            val id = try {
                context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { fd ->
                    java.io.FileInputStream(fd.fileDescriptor).channel.use { PspDiscId.of(fileName, PspDiscId.ChannelSource(it)) }
                }
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            }
            return id?.also { cache[uri] = it }
        }
    }
}
