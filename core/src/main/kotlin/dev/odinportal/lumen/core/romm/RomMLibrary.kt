package dev.odinportal.lumen.core.romm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.EmuSystem
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameIds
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
import java.io.FileInputStream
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
    /** The game being downloaded ([downloadingRom] its id on the server) and how far, 0..1 (null: none). */
    val downloading: String? = null,
    val downloadingRom: Int? = null,
    val progress: Float = 0f,
    /** The download is done and being unpacked ([RomArchives]); [progress] is the unpacking's. */
    val unpacking: Boolean = false,
)

/** What copying the server's BIOS files did: files saved, files already there, files that couldn't be saved. */
data class BiosCopy(val copied: Int, val kept: Int, val failed: Int)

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
    /** The links kept from earlier looks at the server (its key): game id to RomM id ([RomMPlaySync] writes them). */
    private val storedLinks: suspend (serverKey: String) -> Map<String, Int> = { emptyMap() },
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

    /**
     * RomM ids by game id, kept from earlier looks: until this start's look at the server ([discover]), a game stays
     * linked (its page says so, and its play time and saves sync).
     */
    private val linked = ConcurrentHashMap<String, Int>()

    /** The server's list of games at [at], reused for a while ([LIST_KEPT_MILLIS]) rather than asked for on every refresh. */
    private class Fetched(val address: String, val at: Long, val roms: List<Pair<EmuSystem, RomMRom>>)

    @Volatile private var fetched: Fetched? = null

    /** Now, in epoch ms (a test sets its own). */
    internal var clock: () -> Long = System::currentTimeMillis

    private fun forget() {
        infos.clear()
        files.clear()
        linked.clear()
        fetched = null
    }

    private suspend fun restoreLinks(cfg: RomMConfig?) {
        if (cfg == null || !cfg.enabled) return
        try {
            linked.putAll(storedLinks(serverKey(cfg.address)))
        } catch (e: Exception) {
            LumenLog.w(TAG, "RomM links not read", e.message)
        }
    }

    private suspend fun current(): RomMConfig? = lock.withLock {
        if (!loaded) {
            config = runCatching { store.load() }.getOrNull()
            restoreLinks(config)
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
            if (config?.address != candidate.address) {
                forget()
                restoreLinks(candidate)
            }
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
                if (enabled) restoreLinks(it) else forget()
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

    /** Forgets the server and its login; the key of the server forgotten (null: there was none). */
    suspend fun disconnect(): String? {
        current()
        val gone = lock.withLock {
            val old = config?.address
            store.save(null)
            config = null
            loaded = true
            forget()
            old
        }
        mutable.update { RomMState(loaded = true) }
        return gone?.let(::serverKey)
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
            val roms = fetched?.takeIf { it.address == cfg.address && clock() - it.at < LIST_KEPT_MILLIS }?.roms ?: fetch(cfg)
            val games = roms
                // a packed game (several files come as one zip) is unpacked after its download ([RomArchives])
                .filter { (system, rom) -> !RomArchives.isOnDevice(system, RomMApi.savedName(rom.fileName, rom.multipleFiles), localFiles[system.id].orEmpty()) }
                .map { (system, rom) -> RomMApi.entry(key, rom, system, cfg.address) }
            mutable.update { it.copy(games = games.size, error = null) }
            games
        } catch (e: IOException) {
            LumenLog.w(TAG, "RomM unreachable", e.message)
            mutable.update { it.copy(error = e.message) }
            emptyList()
        }
    }

    /** The server's games on platforms Lumen plays, asked for now; kept a while ([fetched]). */
    private fun fetch(cfg: RomMConfig): List<Pair<EmuSystem, RomMRom>> {
        val client = clientFor(cfg)
        val roms = client.platforms().flatMap { platform ->
            val system = RomMApi.systemFor(platform) ?: return@flatMap emptyList()
            if (platform.romCount == 0) return@flatMap emptyList()
            client.roms(platform.id).map { rom ->
                infos[rom.id] = rom.info
                val saved = RomMApi.savedName(rom.fileName, rom.multipleFiles)
                files[fileKey(system.id, saved)] = rom.id
                // unpacked, the game keeps the archive's name (or sits in a folder of that name)
                if (RomArchives.unpacks(system, saved)) files[fileKey(system.id, saved.substringBeforeLast('.'))] = rom.id
                system to rom
            }
        }
        fetched = Fetched(cfg.address, clock(), roms)
        return roms
    }

    /**
     * Downloads [title] (RomM [romId], file [fileName], [systemId]; [multipleFiles] when RomM sends it as a zip) into the
     * ROMs folder [romsTree]: into its folder for the system (made when there is none), as a partial file renamed when
     * complete. A download that stops keeps its partial file and goes on from there next time, if the server's file
     * hasn't changed. Null when it's there, else why not.
     */
    suspend fun download(
        romId: Int,
        fileName: String,
        sizeBytes: Long,
        systemId: String,
        title: String,
        romsTree: String?,
        multipleFiles: Boolean = false,
    ): String? =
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
            val savedName = RomMApi.savedName(fileName, multipleFiles)
            val partialName = "$savedName.part"
            val marks = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
            val markKey = "${serverKey(cfg.address)}:$romId"
            var partial: Uri? = null
            // the partial file can be resumed: it is kept when the download stops
            var keep = false
            mutable.update { it.copy(downloading = title, downloadingRom = romId, progress = 0f) }
            try {
                val folderId = childFolder(treeUri, rootId, system.folders.first())
                    ?: return@withContext "Lumen can't save in your ROMs folder. Choose it again in Game sources."
                val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folderId)
                // a partial file left by a download that stopped: picked up where it stopped, if Lumen knows what it holds
                val left = findChild(treeUri, folderId, partialName)?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
                val validator = marks.getString(markKey, null)
                val leftSize = left?.let(::sizeOf) ?: 0L
                val resume = if (left != null && validator != null && leftSize > 0) Resume(leftSize, validator) else null
                if (left != null && resume == null) DocumentsContract.deleteDocument(resolver, left)
                val target = (if (resume != null) left else null)
                    ?: DocumentsContract.createDocument(resolver, folderUri, "application/octet-stream", partialName)
                    ?: return@withContext "Lumen can't save in your ROMs folder. Choose it again in Game sources."
                partial = target
                // not enough room for the rest: said now, not as a stall near the end (an SD card filled at 31 of 32 GB)
                val free = freeBytes(target)
                val room = if (free != null && sizeBytes > 0) noRoom(sizeBytes - (resume?.offset ?: 0L), free) else null
                if (room != null) {
                    keep = resume != null
                    return@withContext room
                }
                val rom = RomMRom(romId, title, fileName, sizeBytes, -1, multipleFiles, null)
                clientFor(cfg).download(rom, resume) { body, transfer ->
                    val append = transfer.start > 0
                    // the server sent a part Lumen didn't ask for: start again next time
                    if (append && transfer.start != resume?.offset) {
                        marks.edit().remove(markKey).apply()
                        throw IOException("The download stopped. Try again.")
                    }
                    if (transfer.validator != null) marks.edit().putString(markKey, transfer.validator).apply() else marks.edit().remove(markKey).apply()
                    keep = transfer.validator != null
                    if (transfer.complete) return@download
                    val total = if (transfer.total > 0) transfer.total else sizeBytes
                    resolver.openOutputStream(target, if (append) "wa" else "wt")?.use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var done = transfer.start
                        var shown = -1
                        while (true) {
                            val n = body.read(buffer)
                            if (n < 0) break
                            // a failed write is the storage's, not the server's (the client takes other errors for no answer)
                            try {
                                out.write(buffer, 0, n)
                            } catch (e: IOException) {
                                throw RomMException(if (isNoSpace(e)) NO_SPACE else "Lumen couldn't write it in your ROMs folder.")
                            }
                            done += n
                            if (total > 0) {
                                val percent = (done * 100 / total).toInt()
                                if (percent != shown) {
                                    shown = percent
                                    mutable.update { it.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                                }
                            }
                        }
                        if (transfer.total > 0 && done < transfer.total) throw IOException("The download stopped before the end.")
                    } ?: throw IOException("Lumen can't write in your ROMs folder.")
                }
                marks.edit().remove(markKey).apply()
                keep = false
                // a packed game its emulators can't open: unpacked beside it, and the archive goes
                if (RomArchives.unpacks(system, savedName)) {
                    mutable.update { it.copy(progress = 0f, unpacking = true) }
                    val failure = unpack(treeUri, folderId, target, savedName, system)
                    if (failure != null) return@withContext failure
                    DocumentsContract.deleteDocument(resolver, target)
                    partial = null
                    return@withContext null
                }
                findChild(treeUri, folderId, savedName)?.let { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, it)) }
                DocumentsContract.renameDocument(resolver, target, savedName)
                partial = null
                null
            } catch (e: SecurityException) {
                LumenLog.w(TAG, "Download refused by the ROMs folder", e.message)
                keep = false
                "Lumen can't save in your ROMs folder. Choose it again in Game sources."
            } catch (e: IOException) {
                LumenLog.w(TAG, "Download failed", "${e.javaClass.simpleName}: ${e.message}")
                val reason = e.message ?: "The download stopped."
                if (keep) "$reason $RESUMES" else reason
            } catch (e: RuntimeException) {
                LumenLog.w(TAG, "Download failed", "${e.javaClass.simpleName}: ${e.message}")
                if (keep) "The download stopped. $RESUMES" else "The download stopped."
            } finally {
                partial?.takeUnless { keep }?.let {
                    runCatching { DocumentsContract.deleteDocument(resolver, it) }
                    marks.edit().remove(markKey).apply()
                }
                mutable.update { it.copy(downloading = null, downloadingRom = null, progress = 0f, unpacking = false) }
            }
        }

    /**
     * Unpacks the downloaded [archive] (named [archiveName]) into the system's folder [folderId] ([RomArchives.layout]);
     * null when done, else why not (the files written so far are taken away again).
     */
    private fun unpack(treeUri: Uri, folderId: String, archive: Uri, archiveName: String, system: EmuSystem): String? {
        val resolver = context.contentResolver
        val made = mutableListOf<Uri>()
        try {
            val pfd = resolver.openFileDescriptor(archive, "r") ?: return "Lumen can't read the download."
            pfd.use {
                FileInputStream(it.fileDescriptor).channel.use { channel ->
                    RomArchives.open(RomArchives.typeOf(archiveName), channel).use { packed ->
                        val layout = RomArchives.layout(archiveName, packed.files.map { f -> f.first })
                        if (layout.names.values.none { name -> Emulation.isGameFile(system, name) }) {
                            return "There's no ${system.name} game in that download."
                        }
                        val parentId = layout.folder?.let { name -> childFolder(treeUri, folderId, name) } ?: folderId
                        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
                        val total = packed.files.sumOf { f -> f.second.coerceAtLeast(0L) }
                        var done = 0L
                        var shown = -1
                        val buffer = ByteArray(256 * 1024)
                        packed.read { path, stream ->
                            val name = layout.names[path] ?: return@read
                            findChild(treeUri, parentId, name)?.let { old -> DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, old)) }
                            val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
                                ?: throw IOException("Lumen can't write in your ROMs folder.")
                            made += doc
                            resolver.openOutputStream(doc, "wt")?.use { out ->
                                while (true) {
                                    val n = stream.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    done += n
                                    if (total > 0) {
                                        val percent = (done * 100 / total).toInt()
                                        if (percent != shown) {
                                            shown = percent
                                            mutable.update { s -> s.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                                        }
                                    }
                                }
                            } ?: throw IOException("Lumen can't write in your ROMs folder.")
                        }
                    }
                }
            }
            return null
        } catch (e: Exception) {
            // a broken or unusual archive throws more than IOException: whatever it is, nothing half-unpacked stays
            LumenLog.w(TAG, "Unpacking failed", "${e.javaClass.simpleName}: ${e.message}")
            made.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            return "Lumen couldn't unpack the game. Check there's room on your storage."
        }
    }

    /** The folder BIOS files from the server were last copied to (RetroArch's system folder); null before. */
    fun biosFolder(): String? = context.getSharedPreferences(BIOS_PREFS, Context.MODE_PRIVATE).getString(BIOS_FOLDER, null)

    /** Keeps [folder] (picked with the folder picker) for BIOS files, with write access. */
    suspend fun setBiosFolder(folder: String) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(folder)
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        context.getSharedPreferences(BIOS_PREFS, Context.MODE_PRIVATE).edit().putString(BIOS_FOLDER, folder).apply()
    }

    /**
     * Copies the server's BIOS files for the consoles Lumen plays into [folder] (RetroArch's system folder; some cores
     * read a folder inside it, [RomMApi.biosFolder]). A file already there with the same contents is left alone, and one
     * that doesn't match the server's checksum isn't saved.
     */
    suspend fun copyBios(folder: String): BiosCopy = withContext(Dispatchers.IO) {
        val cfg = current() ?: throw RomMException("Set up your RomM server in Game sources first.")
        val resolver = context.contentResolver
        val location = Uri.parse(folder)
        val treeUri = SafLocation.grantUri(location)
        if (resolver.persistedUriPermissions.none { it.uri == treeUri && it.isWritePermission }) {
            throw RomMException("Lumen can't save in that folder. Choose it again.")
        }
        val rootId = SafLocation.documentId(location)
        val client = clientFor(cfg)
        var copied = 0
        var kept = 0
        var failed = 0
        for (platform in client.platforms()) {
            val system = RomMApi.systemFor(platform) ?: continue
            val files = client.firmware(platform.id)
            if (files.isEmpty()) continue
            var folderId: String? = rootId
            RomMApi.biosFolder(system.id)?.split('/')?.forEach { name -> folderId = folderId?.let { childFolder(treeUri, it, name) } }
            val parent = folderId
            if (parent == null) {
                failed += files.size
                continue
            }
            for (file in files) {
                try {
                    val existing = findChild(treeUri, parent, file.fileName)?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
                    if (existing != null && sameBios(existing, file)) {
                        kept++
                        continue
                    }
                    val bytes = client.firmwareFile(file)
                    if (file.md5 != null && md5(bytes) != file.md5) {
                        LumenLog.w(TAG, "BIOS checksum differs", file.fileName)
                        failed++
                        continue
                    }
                    val target = existing
                        ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, parent), "application/octet-stream", file.fileName)
                    val written = target?.let { uri -> resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } } != null
                    if (written) copied++ else failed++
                } catch (e: IOException) {
                    LumenLog.w(TAG, "BIOS copy failed", "${file.fileName}: ${e.message}")
                    failed++
                }
            }
        }
        BiosCopy(copied, kept, failed)
    }

    /** Whether the file at [uri] is [file]: the same checksum, or the same size when the server has none. */
    private fun sameBios(uri: Uri, file: RomMFirmware): Boolean {
        val size = sizeOf(uri)
        if (file.sizeBytes > 0 && size != file.sizeBytes) return false
        val md5 = file.md5 ?: return size > 0
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
        return md5(bytes) == md5
    }

    private fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A document's size in bytes; 0 when unknown. */
    /** Free bytes on the storage holding [uri], a file Lumen can open (the storage itself it may not read); null: unknown. */
    private fun freeBytes(uri: Uri): Long? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            val stat = android.system.Os.fstatvfs(fd.fileDescriptor)
            stat.f_bavail * stat.f_frsize
        }
    } catch (e: Exception) {
        null
    }

    private fun sizeOf(uri: Uri): Long =
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        } ?: 0L

    override fun romIdFor(source: String, extras: Map<String, String>): Int? {
        if (source != GameSource.EMULATION.name) return null
        val cfg = config?.takeIf { it.enabled } ?: return null
        if (RomMApi.isRomM(extras)) {
            return extras[RomMApi.EXTRA_ROM_ID]?.toIntOrNull()?.takeIf { extras[RomMApi.EXTRA_SERVER] == cfg.address }
        }
        val system = extras[Emulation.EXTRA_SYSTEM] ?: return null
        val path = extras[Emulation.EXTRA_DOCUMENT_ID]?.substringAfterLast(':') ?: return null
        val name = path.substringAfterLast('/')
        // the file as RomM has it, else the game unpacked from it: named after the archive, or in a folder of its name
        return files[fileKey(system, name)]
            ?: files[fileKey(system, name.substringBeforeLast('.'))]
            ?: path.substringBeforeLast('/', "").substringAfterLast('/').takeIf { it.isNotEmpty() }?.let { files[fileKey(system, it)] }
            ?: extras[Emulation.EXTRA_DOCUMENT_ID]?.let { linked[GameIds.rom(system, it)] }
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

    /** The server while it's turned on: its key (what Lumen keeps of it is filed under it), its play-time and save calls. */
    suspend fun playServer(): Pair<String, RomMSaveServer>? = active()?.let { serverKey(it.address) to clientFor(it) }

    companion object {
        /** The links kept in [database] ([storedLinks]). */
        fun storedLinksIn(database: dev.odinportal.lumen.core.db.LumenDatabase): suspend (String) -> Map<String, Int> =
            { key -> database.rommDao().links(key).associate { it.gameId to it.romId } }

        /** A short name for the server at [address], for what Lumen keeps of it (game ids, downloads, play time). */
        fun serverKey(address: String): String =
            MessageDigest.getInstance("SHA-256").digest(address.lowercase().toByteArray()).take(4).joinToString("") { "%02x".format(it) }

        private const val TAG = "LumenRomM"

        /** How long the server's list of games is reused: a return to Lumen doesn't ask for thousands of games again. */
        private const val LIST_KEPT_MILLIS = 10 * 60 * 1000L

        /** The validator each partial download came with, by server and game, so it can go on where it stopped. */
        private const val RESUME_PREFS = "romm_downloads"
        const val RESUMES = "Install it again to go on from there."
        const val NO_SPACE = "The storage is full. Free up space."

        /** Why [needed] bytes don't fit in [free] ("Free up 0.5 GB more, then try again."), or null when they do. */
        fun noRoom(needed: Long, free: Long): String? {
            if (needed <= free) return null
            val short = needed - free
            val amount = if (short >= 1_000_000_000L) String.format(java.util.Locale.ROOT, "%.1f GB", short / 1e9) else "${(short + 999_999) / 1_000_000} MB"
            return "There isn't room for it. Free up $amount more, then try again."
        }

        /** Whether [e] is the storage running out of space (ENOSPC). */
        fun isNoSpace(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { cause ->
            (cause is android.system.ErrnoException && cause.errno == android.system.OsConstants.ENOSPC) ||
                cause.message?.contains("ENOSPC") == true || cause.message?.contains("No space left", ignoreCase = true) == true
        }
        private const val BIOS_PREFS = "romm_bios"
        private const val BIOS_FOLDER = "folder"
        const val ROMS_READ_ONLY = "Lumen can only read your ROMs folder. Choose it again in Game sources to save games there."
    }
}
