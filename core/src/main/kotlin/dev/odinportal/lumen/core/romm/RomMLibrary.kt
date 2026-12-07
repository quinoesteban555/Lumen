package dev.odinportal.lumen.core.romm

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.Emulation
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

/** What Settings shows of the RomM server, and the download on the way. */
data class RomMState(
    val loaded: Boolean = false,
    val address: String? = null,
    val games: Int? = null,
    val error: String? = null,
    /** The game being downloaded and how far, 0..1 (null: none). */
    val downloading: String? = null,
    val progress: Float = 0f,
)

/**
 * A RomM server's games in the Emulators tab (players on Reddit, 2026-12-07): every ROM on a platform Lumen plays shows
 * as not installed; Install downloads its file into the ROMs folder's folder for its system, where the ROMs folder's own
 * scan takes it from then on (and the RomM entry gives way to it).
 */
class RomMLibrary(
    private val context: Context,
    private val store: RomMStore,
    private val clientFor: (RomMConfig) -> RomMClient = ::RomMClient,
) {
    private val mutable = MutableStateFlow(RomMState())
    val state: StateFlow<RomMState> = mutable.asStateFlow()
    private val lock = Mutex()
    private var config: RomMConfig? = null
    private var loaded = false

    private suspend fun current(): RomMConfig? = lock.withLock {
        if (!loaded) {
            config = runCatching { store.load() }.getOrNull()
            loaded = true
            mutable.update { it.copy(loaded = true, address = config?.address) }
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
            config = candidate
            loaded = true
        }
        val playable = platforms.filter { RomMApi.systemFor(it) != null }.sumOf { it.romCount }
        mutable.update { it.copy(loaded = true, address = candidate.address, games = playable, error = null) }
        null
    }

    suspend fun disconnect() {
        lock.withLock {
            store.save(null)
            config = null
            loaded = true
        }
        mutable.update { RomMState(loaded = true) }
    }

    /**
     * The server's games on platforms Lumen plays, except those whose file is already in the ROMs folder ([localFiles]:
     * file names, lower case, by system id). None without a server or when it doesn't answer (its games then leave
     * until it does).
     */
    suspend fun discover(localFiles: Map<String, Set<String>>): List<DiscoveredGame> = withContext(Dispatchers.IO) {
        val cfg = current() ?: return@withContext emptyList()
        val key = serverKey(cfg.address)
        try {
            val client = clientFor(cfg)
            val games = client.platforms().flatMap { platform ->
                val system = RomMApi.systemFor(platform) ?: return@flatMap emptyList()
                if (platform.romCount == 0) return@flatMap emptyList()
                client.roms(platform.id)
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
                "Lumen can't save in your ROMs folder. Choose it again in Game sources."
            } catch (e: IOException) {
                e.message ?: "The download stopped."
            } finally {
                partial?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
                mutable.update { it.copy(downloading = null, progress = 0f) }
            }
        }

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

    private companion object {
        const val TAG = "LumenRomM"
    }
}
