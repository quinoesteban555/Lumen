package dev.odinportal.lumen.core.romm

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import dev.odinportal.lumen.core.db.RomMDao
import dev.odinportal.lumen.core.db.SaveSyncEntity
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.SafLocation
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

/** A game's save on the device: in [folder] (a RetroArch core's save folder; null: the saves folder itself). */
class LocalSave(val folder: String?, val name: String, val modifiedAt: Long, val bytes: ByteArray) {
    val md5: String = md5(bytes)
}

internal fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

/** An emulator's saves folder on the device. */
interface SaveFolder {
    /** The save of the game whose ROM is named [romBase] (without its type), in the folder or a core's folder in it. */
    fun find(romBase: String): LocalSave?

    /** The core folders in it. */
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
 * Save sync with the player's RomM server, off until the player turns it on and picks RetroArch's saves folder. Before
 * a RetroArch game starts, the server's save comes down if it's newer; after it was played, the device's goes up as a
 * new version (the server keeps the earlier ones). When both changed, the player chooses, and the device's copy that
 * loses is kept in a backup folder. A save is never deleted.
 */
class RomMSaveSync(
    private val romm: RomMDao,
    private val prefs: SharedPreferences,
    private val server: suspend () -> Pair<String, RomMSaveServer>?,
    private val romIdFor: (source: String, extras: Map<String, String>) -> Int?,
    private val folderFor: (String) -> SaveFolder?,
    /** This device's id on the server ([RomMPlaySync.deviceId]). */
    private val device: (key: String, api: RomMPlayServer) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow(prefs.getString(FOLDER, null)?.takeIf { prefs.getBoolean(ON, false) })

    /** RetroArch's saves folder while save sync is on; null while it's off. */
    val folder: StateFlow<String?> = mutable.asStateFlow()

    /** The folder picked last time (to start the picker there), on or off. */
    fun lastFolder(): String? = prefs.getString(FOLDER, null)

    fun turnOn(folder: String) {
        prefs.edit().putString(FOLDER, folder).putBoolean(ON, true).apply()
        mutable.value = folder
    }

    fun turnOff() {
        prefs.edit().putBoolean(ON, false).apply()
        mutable.value = null
    }

    /** Whether [game]'s saves are synced: save sync on, a RetroArch game from the ROMs folder. */
    fun covers(game: GameEntry): Boolean =
        folder.value != null && game.source == GameSource.EMULATION && game.packageName.startsWith("com.retroarch") && romBase(game) != null

    /** Before [game] starts: brings the server's save down if it changed and the device's didn't. */
    suspend fun beforeLaunch(game: GameEntry): SaveCheck = withContext(Dispatchers.IO) {
        lock.withLock {
            val ctx = target(game) ?: return@withLock SaveCheck.Ready()
            try {
                val newest = newest(ctx)
                val local = ctx.saves.find(ctx.romBase)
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
                val local = ctx.saves.find(ctx.romBase)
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
                    val local = ctx.saves.find(ctx.romBase) ?: continue
                    if (SaveDecision.uploadAfterPlay(local.md5, romm.saveSync(game.id, ctx.key))) upload(ctx, game, local)
                } catch (e: IOException) {
                    LumenLog.w(TAG, "Save not sent", e.message)
                }
            }
        }
    }

    /** Forgets what was synced with the server [key], when the player forgets it. */
    suspend fun forget(key: String): Unit = withContext(Dispatchers.IO) { lock.withLock { romm.forgetSaveSync(key) } }

    private class Target(val key: String, val api: RomMSaveServer, val romId: Int, val saves: SaveFolder, val romBase: String)

    private suspend fun target(game: GameEntry): Target? {
        if (!covers(game)) return null
        val saves = folder.value?.let(folderFor) ?: return null
        val romId = romIdFor(game.source.name, game.launchExtras) ?: return null
        val (key, api) = server() ?: return null
        return Target(key, api, romId, saves, romBase(game) ?: return null)
    }

    /** The server's newest RetroArch save of the game. */
    private fun newest(ctx: Target): RomMSave? = ctx.api.saves(ctx.romId).filter { it.extension == SAVE_TYPE }.maxByOrNull { it.updatedAt }

    private suspend fun download(ctx: Target, game: GameEntry, save: RomMSave, local: LocalSave?, backUp: Boolean) {
        val bytes = ctx.api.saveContent(save, MAX_SAVE_BYTES)
        if (save.md5 != null && md5(bytes) != save.md5) throw IOException("The save from RomM arrived damaged.")
        // given up on (the game started without it): nothing is written behind the emulator's back
        currentCoroutineContext().ensureActive()
        if (backUp && local != null) ctx.saves.backUp(local, clock())
        // where the device keeps it, else the core's folder the server names, else the saves folder itself
        val folder = local?.folder ?: save.emulator?.let { e -> ctx.saves.folders().firstOrNull { it.equals(e, ignoreCase = true) } }
        ctx.saves.write(folder, local?.name ?: "${ctx.romBase}.$SAVE_TYPE", bytes)
        record(game, ctx.key, md5(bytes), save.id)
    }

    private suspend fun upload(ctx: Target, game: GameEntry, local: LocalSave) {
        val id = device(ctx.key, ctx.api)
        val sent = ctx.api.uploadSave(ctx.romId, RomMApi.emulatorName(local.folder), id, local.name, local.bytes)
        record(game, ctx.key, local.md5, sent.id)
    }

    private suspend fun record(game: GameEntry, key: String, localMd5: String?, serverSaveId: Long?) =
        romm.upsertSaveSync(SaveSyncEntity(game.id, key, localMd5, serverSaveId, clock()))

    companion object {
        private const val TAG = "LumenRomM"
        const val PREFS = "romm_saves"
        private const val FOLDER = "folder"
        private const val ON = "on"
        private const val SAVE_TYPE = "srm"
        const val MAX_SAVE_BYTES = 64 * 1024 * 1024

        /** The ROM's name without its type, which RetroArch names its save after; null for a game without a file. */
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
            return RomMSaveSync(
                romm = database.rommDao(),
                prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                server = { library.playServer() },
                romIdFor = library::romIdFor,
                folderFor = { SafSaveFolder.open(context, it) },
                device = { key, api -> RomMPlaySync.deviceId(playPrefs, key, api, deviceName, clientVersion) },
            )
        }
    }
}

/** A saves folder picked with the folder picker (RetroArch's `saves`), read and written through Android's documents. */
class SafSaveFolder private constructor(private val context: Context, private val treeUri: Uri, private val rootId: String) : SaveFolder {
    private val resolver = context.contentResolver

    private class Child(val id: String, val name: String, val folder: Boolean, val modified: Long)

    private fun children(parentId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        return resolver.query(uri, columns, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(Child(c.getString(0), c.getString(1), c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) 0L else c.getLong(3)))
                }
            }
        }.orEmpty()
    }

    private fun read(id: String): ByteArray {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
            }
            out.toByteArray()
        } ?: throw IOException("Lumen can't read the saves folder. Choose it again in Game sources.")
    }

    override fun find(romBase: String): LocalSave? {
        val name = "$romBase.srm"
        val top = children(rootId)
        // RetroArch keeps a save in its core's folder when it sorts saves, else in the folder itself; the newest wins
        val found = top.filter { !it.folder && it.name.equals(name, ignoreCase = true) }.map { null as String? to it } +
            top.filter { it.folder && it.name != BACKUP }.flatMap { dir ->
                children(dir.id).filter { !it.folder && it.name.equals(name, ignoreCase = true) }.map { dir.name to it }
            }
        val (folder, file) = found.maxByOrNull { it.second.modified } ?: return null
        return LocalSave(folder, file.name, file.modified, read(file.id))
    }

    override fun folders(): List<String> = children(rootId).filter { it.folder && it.name != BACKUP }.map { it.name }

    override fun write(folder: String?, name: String, bytes: ByteArray) {
        val parentId = folder?.let { f -> children(rootId).firstOrNull { it.folder && it.name == f }?.id } ?: rootId
        val existing = children(parentId).firstOrNull { !it.folder && it.name.equals(name, ignoreCase = true) }
        val uri = existing?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id) }
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId), "application/octet-stream", name)
            ?: throw IOException("Lumen can't save in the saves folder. Choose it again in Game sources.")
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException("Lumen can't save in the saves folder. Choose it again in Game sources.")
    }

    override fun backUp(save: LocalSave, at: Long) {
        val dir = children(rootId).firstOrNull { it.folder && it.name == BACKUP }?.id
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId), DocumentsContract.Document.MIME_TYPE_DIR, BACKUP)
                ?.let(DocumentsContract::getDocumentId)
            ?: throw IOException("Lumen can't save in the saves folder. Choose it again in Game sources.")
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date(at))
        val name = "${save.name.substringBeforeLast('.')} ($stamp).${save.name.substringAfterLast('.', "srm")}"
        val uri = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, dir), "application/octet-stream", name)
            ?: throw IOException("Lumen can't save in the saves folder. Choose it again in Game sources.")
        resolver.openOutputStream(uri, "wt")?.use { it.write(save.bytes) } ?: throw IOException("Lumen can't keep a copy of the save.")
    }

    companion object {
        /** The backup folder in the saves folder, for the device's copies the player chose not to keep. */
        const val BACKUP = "Lumen backups"

        /** The folder [folder] names, with a persisted read and write grant kept; null when Lumen has lost it. */
        fun open(context: Context, folder: String): SafSaveFolder? {
            val location = Uri.parse(folder)
            val treeUri = SafLocation.grantUri(location)
            if (context.contentResolver.persistedUriPermissions.none { it.uri == treeUri && it.isWritePermission }) return null
            return SafSaveFolder(context, treeUri, SafLocation.documentId(location))
        }

        /** Keeps a read and write grant on [folder], picked with the folder picker. */
        fun keep(context: Context, folder: String) {
            context.contentResolver.takePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }
}
