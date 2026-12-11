package dev.odinportal.lumen.core.romm

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.SafLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** What Settings shows of the RomM server, and the download on the way. */
data class RomMState(
    val loaded: Boolean = false,
    val address: String? = null,
    /** False while the player has the server turned off: its login stays, its games leave. */
    val enabled: Boolean = true,
    val games: Int? = null,
    val error: String? = null,
    /** The game being downloaded and how far, 0..1 (null: none). */
    val downloading: String? = null,
    val progress: Float = 0f,
)

/** What the RomM server knows of its games, for the media downloads (instead of Steam, IGDB and SteamGridDB). */
interface RomMMetadataSource {
    /**
     * The RomM game [extras] (a library entry's launch extras, [source] its game source) stand for: a RomM entry of the
     * server connected now, or a file in the ROMs folder the server has too; null for any other game.
     */
    fun romIdFor(source: String, extras: Map<String, String>): Int?

    /** The game's details: from the last look at the server, else asked for; null when the server no longer has it. */
    suspend fun info(romId: Int): RomMInfo?

    /** The game's details from the last look at the server only (no request); null when not seen yet. */
    fun cachedInfo(romId: Int): RomMInfo?

    /** An image on the server ([RomMApi.SERVER_IMAGE]); null when it has none. */
    suspend fun image(address: String, maxBytes: Int): ByteArray?
}

/**
 * A RomM server's games in the Emulators tab (players on Reddit, 2026-12-07): every ROM on a platform Lumen plays shows
 * as not installed; Install downloads its file into the ROMs folder's folder for its system, where the ROMs folder's own
 * scan takes it from then on (and the RomM entry gives way to it).
 */
class RomMLibrary(
    private val context: Context,
    private val store: RomMStore,
    private val clientFor: (RomMConfig) -> RomMClient = ::RomMClient,
) : RomMMetadataSource {
    private val mutable = MutableStateFlow(RomMState())
    val state: StateFlow<RomMState> = mutable.asStateFlow()
    private val lock = Mutex()
    @Volatile private var config: RomMConfig? = null
    private var loaded = false

    /** Each game's details from the last look at the server, by RomM id. */
    private val infos = ConcurrentHashMap<Int, RomMInfo>()

    /** RomM ids by "system/file name" (lower case), for games already in the ROMs folder. */
    private val files = ConcurrentHashMap<String, Int>()

    private fun forget() {
        infos.clear()
        files.clear()
    }

    private suspend fun current(): RomMConfig? = lock.withLock {
        if (!loaded) {
            config = runCatching { store.load() }.getOrNull()
            loaded = true
            mutable.update { it.copy(loaded = true, address = config?.address, enabled = config?.enabled != false) }
        }
        config
    }

    /** Checks the server with the login and keeps it; null when it worked, else why not. */
    suspend fun connect(address: String, username: String, secret: String): String? = withContext(Dispatchers.IO) {
        val candidate = RomMConfig(address.trim().trimEnd('/'), username.trim(), secret)
        val platforms = try {
            clientFor(candidate).platforms()
        } catch (e: RomMException) {
            return@withContext e.message
        } catch (e: IOException) {
            return@withContext "The server didn't answer at ${candidate.address}."
        }
        lock.withLock {
            store.save(candidate)
            if (config?.address != candidate.address) forget()
            config = candidate
            loaded = true
        }
        val playable = platforms.filter { RomMApi.systemFor(it) != null }.sumOf { it.romCount }
        mutable.update { it.copy(loaded = true, address = candidate.address, enabled = true, games = playable, error = null) }
        null
    }

    /** The server while it's turned on; null without one or while it's off. */
    private suspend fun active(): RomMConfig? = current()?.takeIf { it.enabled }

    /**
     * Turns the server off or back on, keeping its login: off, Lumen doesn't contact it and its games leave the library
     * (games already downloaded stay in the ROMs folder); on, they come back without signing in again. Turned on, the
     * server is asked at once, so its status says whether it answers rather than "Connected" while it's down.
     */
    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        current()
        val changed = lock.withLock {
            val cfg = config ?: return@withContext
            if (cfg.enabled == enabled) return@withContext
            cfg.copy(enabled = enabled).also {
                store.save(it)
                config = it
                if (!enabled) forget()
            }
        }
        if (!changed.enabled) {
            mutable.update { it.copy(enabled = false, error = null, games = null) }
            return@withContext
        }
        val (games, error) = try {
            clientFor(changed).platforms().filter { RomMApi.systemFor(it) != null }.sumOf { it.romCount } to null
        } catch (e: RomMException) {
            null to e.message
        } catch (e: IOException) {
            LumenLog.w(TAG, "RomM unreachable", e.message)
            null to (e.message ?: "The server didn't answer at ${changed.address}.")
        }
        mutable.update { it.copy(enabled = true, error = error, games = games) }
    }

    /** Forgets the server and its login. */
    suspend fun disconnect() {
        lock.withLock {
            store.save(null)
            config = null
            loaded = true
            forget()
        }
        mutable.update { RomMState(loaded = true) }
    }

    /**
     * The server's games on platforms Lumen plays, except those whose file is already in the ROMs folder ([localFiles]:
     * file names, lower case, by system id). None without a server or when it doesn't answer (its games then leave
     * until it does).
     */
    suspend fun discover(localFiles: Map<String, Set<String>>): List<DiscoveredGame> = withContext(Dispatchers.IO) {
        val cfg = active() ?: return@withContext emptyList()
        val key = serverKey(cfg.address)
        try {
            val client = clientFor(cfg)
            val games = client.platforms().flatMap { platform ->
                val system = RomMApi.systemFor(platform) ?: return@flatMap emptyList()
                if (platform.romCount == 0) return@flatMap emptyList()
                client.roms(platform.id)
                    .onEach { rom ->
                        infos[rom.id] = rom.info
                        files[fileKey(system.id, rom.fileName)] = rom.id
                    }
                    .filter { it.fileName.lowercase() !in localFiles[system.id].orEmpty() }
                    // a game of several files comes as RomM's zip, which only some emulators open: those that list zip
                    .filter { !it.multipleFiles || "zip" in system.extensions }
                    .map { RomMApi.entry(key, it, system, cfg.address) }
            }
            mutable.update { it.copy(games = games.size, error = null) }
            games
        } catch (e: IOException) {
            LumenLog.w(TAG, "RomM unreachable", e.message)
            mutable.update { it.copy(error = e.message) }
            emptyList()
        }
    }

    /**
     * Downloads [title] (RomM [romId], file [fileName], [systemId]) into the ROMs folder [romsTree]: into its folder for
     * the system (made when there is none), as a partial file renamed when complete. Null when it's there, else why not.
     */
    suspend fun download(romId: Int, fileName: String, sizeBytes: Long, systemId: String, title: String, romsTree: String?): String? =
        withContext(Dispatchers.IO) {
            val cfg = current() ?: return@withContext "Set up your RomM server in Game sources first."
            val tree = romsTree?.let(Uri::parse) ?: return@withContext "Choose a ROMs folder in Game sources first: games from RomM are saved there."
            val system = Emulation.system(systemId) ?: return@withContext "Lumen doesn't play $systemId games."
            val resolver = context.contentResolver
            val treeUri = SafLocation.grantUri(tree)
            // a folder picked when Lumen only read it (before RomM): Android refuses every write, so say so up front
            if (resolver.persistedUriPermissions.none { it.uri == treeUri && it.isWritePermission }) {
                LumenLog.w(TAG, "The ROMs folder is read-only", treeUri)
                return@withContext ROMS_READ_ONLY
            }
            val rootId = SafLocation.documentId(tree)
            val partialName = "$fileName.part"
            var partial: Uri? = null
            mutable.update { it.copy(downloading = title, progress = 0f) }
            try {
                val folderId = childFolder(treeUri, rootId, system.folders.first())
                    ?: return@withContext "Lumen can't save in your ROMs folder. Choose it again in Game sources."
                val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folderId)
                // a partial file left by a download that stopped goes first
                findChild(treeUri, folderId, partialName)?.let { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, it)) }
                val created = DocumentsContract.createDocument(resolver, folderUri, "application/octet-stream", partialName)
                    ?: return@withContext "Lumen can't save in your ROMs folder. Choose it again in Game sources."
                partial = created
                val rom = RomMRom(romId, title, fileName, sizeBytes, -1, false, null)
                clientFor(cfg).download(rom) { body, length ->
                    val total = if (length > 0) length else sizeBytes
                    resolver.openOutputStream(created, "w")?.use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var done = 0L
                        var shown = -1
                        while (true) {
                            val n = body.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            if (total > 0) {
                                val percent = (done * 100 / total).toInt()
                                if (percent != shown) {
                                    shown = percent
                                    mutable.update { it.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                                }
                            }
                        }
                        if (length > 0 && done < length) throw IOException("The download stopped before the end.")
                    } ?: throw IOException("Lumen can't write in your ROMs folder.")
                }
                findChild(treeUri, folderId, fileName)?.let { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, it)) }
                DocumentsContract.renameDocument(resolver, created, fileName)
                partial = null
                null
            } catch (e: SecurityException) {
                LumenLog.w(TAG, "Download refused by the ROMs folder", e.message)
                "Lumen can't save in your ROMs folder. Choose it again in Game sources."
            } catch (e: IOException) {
                LumenLog.w(TAG, "Download failed", "${e.javaClass.simpleName}: ${e.message}")
                e.message ?: "The download stopped."
            } catch (e: RuntimeException) {
                LumenLog.w(TAG, "Download failed", "${e.javaClass.simpleName}: ${e.message}")
                "The download stopped."
            } finally {
                partial?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
                mutable.update { it.copy(downloading = null, progress = 0f) }
            }
        }

    override fun romIdFor(source: String, extras: Map<String, String>): Int? {
        if (source != GameSource.EMULATION.name) return null
        val cfg = config?.takeIf { it.enabled } ?: return null
        if (RomMApi.isRomM(extras)) {
            return extras[RomMApi.EXTRA_ROM_ID]?.toIntOrNull()?.takeIf { extras[RomMApi.EXTRA_SERVER] == cfg.address }
        }
        val system = extras[Emulation.EXTRA_SYSTEM] ?: return null
        val name = extras[Emulation.EXTRA_DOCUMENT_ID]?.substringAfterLast('/')?.substringAfterLast(':') ?: return null
        return files[fileKey(system, name)]
    }

    override fun cachedInfo(romId: Int): RomMInfo? = infos[romId]

    override suspend fun info(romId: Int): RomMInfo? {
        infos[romId]?.let { return it }
        val cfg = active() ?: return null
        val rom = withContext(Dispatchers.IO) { clientFor(cfg).rom(romId) } ?: return null
        infos[romId] = rom.info
        return rom.info
    }

    override suspend fun image(address: String, maxBytes: Int): ByteArray? {
        val cfg = active() ?: return null
        return withContext(Dispatchers.IO) { clientFor(cfg).image(address, maxBytes) }
    }

    private fun fileKey(system: String, fileName: String) = "$system/${fileName.lowercase()}"

    private fun childFolder(treeUri: Uri, parentId: String, name: String): String? {
        findChild(treeUri, parentId, name, folder = true)?.let { return it }
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
        val made = DocumentsContract.createDocument(context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: return null
        return DocumentsContract.getDocumentId(made)
    }

    private fun findChild(treeUri: Uri, parentId: String, name: String, folder: Boolean = false): String? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val isFolder = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                if (c.getString(1).equals(name, ignoreCase = true) && isFolder == folder) return c.getString(0)
            }
        }
        return null
    }

    private fun serverKey(address: String): String =
        MessageDigest.getInstance("SHA-256").digest(address.lowercase().toByteArray()).take(4).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "LumenRomM"
        const val ROMS_READ_ONLY = "Lumen can only read your ROMs folder. Choose it again in Game sources to save games there."
    }
}
