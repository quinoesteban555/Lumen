package dev.odinportal.lumen.core.romm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import dev.odinportal.lumen.core.library.SafLocation
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A folder the player picked, as save sync reads and writes it. */
interface FileTree {
    class Entry(val id: String, val name: String, val folder: Boolean, val modified: Long)

    val rootId: String
    fun children(id: String): List<Entry>
    fun read(id: String): ByteArray

    /** Writes [bytes] as [name] in the folder [parentId], replacing a file of that name. */
    fun write(parentId: String, name: String, bytes: ByteArray)

    /** The folder [name] in [parentId], made if it isn't there. */
    fun folder(parentId: String, name: String): String
}

/** The backup folder in a saves folder, for the device's copies the player chose not to keep. */
const val SAVE_BACKUPS = "Lumen backups"

private fun backupName(name: String, at: Long, extension: String): String {
    val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date(at))
    return "${name.substringBeforeLast('.')} ($stamp).${name.substringAfterLast('.', extension)}"
}

/**
 * Saves kept one file per game, named after the ROM ([extension]: srm for RetroArch, sav for melonDS), in the folder
 * or one folder down (RetroArch's core folders, or melonDS saves beside ROMs in system folders).
 */
class FileSaveFolder(private val tree: FileTree, private val extension: String) : SaveFolder {
    override fun find(name: String): LocalSave? {
        val file = "$name.$extension"
        val top = tree.children(tree.rootId)
        // RetroArch keeps a save in its core's folder when it sorts saves, else in the folder itself; the newest wins
        val found = top.filter { !it.folder && it.name.equals(file, ignoreCase = true) }.map { null as String? to it } +
            top.filter { it.folder && it.name != SAVE_BACKUPS }.flatMap { dir ->
                tree.children(dir.id).filter { !it.folder && it.name.equals(file, ignoreCase = true) }.map { dir.name to it }
            }
        val (folder, entry) = found.maxByOrNull { it.second.modified } ?: return null
        return LocalSave(folder, entry.name, entry.modified, tree.read(entry.id))
    }

    override fun folders(): List<String> = tree.children(tree.rootId).filter { it.folder && it.name != SAVE_BACKUPS }.map { it.name }

    override fun write(folder: String?, name: String, bytes: ByteArray) {
        val parent = folder?.let { f -> tree.children(tree.rootId).firstOrNull { it.folder && it.name == f }?.id } ?: tree.rootId
        tree.write(parent, name, bytes)
    }

    override fun backUp(save: LocalSave, at: Long) {
        tree.write(tree.folder(tree.rootId, SAVE_BACKUPS), backupName(save.name, at, extension), save.bytes)
    }
}

/**
 * PPSSPP's saves: a game's are the folders in PSP/SAVEDATA whose names start with its disc ID, sent to the server as one
 * zip. The picked folder may be the memory stick (holding PSP), PSP, or SAVEDATA. Writing a zip adds and replaces files
 * and never removes one.
 */
class PspSaveFolder(private val tree: FileTree) : SaveFolder {
    /** SAVEDATA's id; null when it isn't there and [make] is false. */
    private fun savedata(make: Boolean): String? {
        val top = tree.children(tree.rootId)
        top.firstOrNull { it.folder && it.name.equals("PSP", ignoreCase = true) }?.let { psp ->
            return tree.children(psp.id).firstOrNull { it.folder && it.name.equals("SAVEDATA", ignoreCase = true) }?.id
                ?: if (make) tree.folder(psp.id, "SAVEDATA") else null
        }
        top.firstOrNull { it.folder && it.name.equals("SAVEDATA", ignoreCase = true) }?.let { return it.id }
        return tree.rootId
    }

    override fun find(name: String): LocalSave? {
        val dirs = tree.children(savedata(make = false) ?: return null).filter { it.folder && it.name.startsWith(name) }.sortedBy { it.name }
        val files = dirs.flatMap { dir -> tree.children(dir.id).filter { !it.folder }.sortedBy { it.name }.map { dir.name to it } }
        if (files.isEmpty()) return null
        val zip = zipSave(files.map { (dir, file) -> "$dir/${file.name}" to tree.read(file.id) })
        if (zip.size > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
        return LocalSave(null, "$name.zip", files.maxOf { it.second.modified }, zip)
    }

    override fun folders(): List<String> = emptyList()

    override fun write(folder: String?, name: String, bytes: ByteArray) {
        val id = name.substringBeforeLast('.')
        // only this game's folders: a zip from the server never writes anywhere else
        val entries = unzipSave(bytes).filter { (path, _) -> path.substringBefore('/').startsWith(id) }
        if (entries.isEmpty()) throw IOException("The save from RomM isn't a PPSSPP save.")
        val root = savedata(make = true)!!
        for ((path, data) in entries) tree.write(tree.folder(root, path.substringBefore('/')), path.substringAfter('/'), data)
    }

    override fun backUp(save: LocalSave, at: Long) {
        tree.write(tree.folder(tree.rootId, SAVE_BACKUPS), backupName(save.name, at, "zip"), save.bytes)
    }
}

/** A zip of [files] (path to bytes) that's the same bytes for the same files: stored, in order, with one fixed time. */
internal fun zipSave(files: List<Pair<String, ByteArray>>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((path, data) in files) {
            val entry = ZipEntry(path)
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.compressedSize = data.size.toLong()
            entry.crc = CRC32().apply { update(data) }.value
            entry.time = ZIP_TIME
            zip.putNextEntry(entry)
            zip.write(data)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

private const val ZIP_TIME = 315_532_800_000L // 1980-01-01, the earliest a zip holds

/** The files in a save zip, as folder/.../file at most [depth] parts deep: anything else (deeper, `..`) is left out. */
internal fun unzipSave(bytes: ByteArray, depth: Int = 2): List<Pair<String, ByteArray>> = try {
    val out = mutableListOf<Pair<String, ByteArray>>()
    var total = 0L
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            val parts = entry.name.replace('\\', '/').split('/')
            if (parts.size !in 2..depth || parts.any { it.isBlank() || it == "." || it == ".." }) continue
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                total += n
                if (total > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
                data.write(buffer, 0, n)
            }
            out += parts.joinToString("/") to data.toByteArray()
        }
    }
    out
} catch (e: ZipException) {
    throw IOException("The save from RomM isn't a zip.")
}

/** A folder picked with the folder picker, read and written through Android's documents. */
class SafFileTree private constructor(context: Context, private val treeUri: Uri, override val rootId: String) : FileTree {
    private val resolver = context.contentResolver

    override fun children(id: String): List<FileTree.Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, id)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        return resolver.query(uri, columns, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(FileTree.Entry(c.getString(0), c.getString(1), c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) 0L else c.getLong(3)))
                }
            }
        }.orEmpty()
    }

    override fun read(id: String): ByteArray {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
        return resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
            }
            out.toByteArray()
        } ?: throw IOException(LOST)
    }

    override fun write(parentId: String, name: String, bytes: ByteArray) {
        val existing = children(parentId).firstOrNull { !it.folder && it.name.equals(name, ignoreCase = true) }
        val uri = existing?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id) }
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId), "application/octet-stream", name)
            ?: throw IOException(LOST)
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException(LOST)
    }

    override fun folder(parentId: String, name: String): String =
        children(parentId).firstOrNull { it.folder && it.name == name }?.id
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId), DocumentsContract.Document.MIME_TYPE_DIR, name)
                ?.let(DocumentsContract::getDocumentId)
            ?: throw IOException(LOST)

    companion object {
        private const val LOST = "Lumen can't use the saves folder. Choose it again in Game sources."

        /** The folder [folder] names, with a persisted read and write grant kept; null when Lumen has lost it. */
        fun open(context: Context, folder: String): SafFileTree? {
            val location = Uri.parse(folder)
            val treeUri = SafLocation.grantUri(location)
            if (context.contentResolver.persistedUriPermissions.none { it.uri == treeUri && it.isWritePermission }) return null
            return SafFileTree(context, treeUri, SafLocation.documentId(location))
        }

        /** Keeps a read and write grant on [folder], picked with the folder picker. */
        fun keep(context: Context, folder: String) {
            context.contentResolver.takePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }
}

/**
 * Eden's (yuzu's) Switch saves: a game's is the folder named after its title ID in `save/0000000000000000/<profile>/`,
 * sent to the server as one zip of the folder (profile left out, since each device's profile ID differs). The picked
 * folder may be Eden's own (holding nand), nand, user, or save.
 */
class SwitchSaveFolder(private val tree: FileTree) : SaveFolder {
    private fun child(id: String, name: String) = tree.children(id).firstOrNull { it.folder && it.name.equals(name, ignoreCase = true) }

    /** The folder holding the profiles' folders (Eden makes it); null when it isn't there. */
    private fun profiles(): String? {
        var at = tree.rootId
        for (step in listOf("nand", "user", "save")) child(at, step)?.let { at = it.id }
        return child(at, SYSTEM_SAVES)?.id
    }

    private fun profileDirs(root: String) = tree.children(root).filter { it.folder && PROFILE.matches(it.name) }

    override fun find(name: String): LocalSave? {
        val root = profiles() ?: return null
        val found = profileDirs(root).mapNotNull { profile ->
            val game = child(profile.id, name) ?: return@mapNotNull null
            val files = collect(tree, game.id, game.name)
            if (files.isEmpty()) null else profile to files
        }
        // more than one profile with the game: the one played last
        val (profile, files) = found.maxByOrNull { (_, files) -> files.maxOf { it.second.modified } } ?: return null
        val zip = zipSave(files.map { (path, entry) -> path to tree.read(entry.id) })
        if (zip.size > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
        return LocalSave(profile.name, "$name.zip", files.maxOf { it.second.modified }, zip)
    }

    override fun folders(): List<String> = emptyList()

    override fun write(folder: String?, name: String, bytes: ByteArray) {
        val id = name.substringBeforeLast('.')
        val entries = unzipSave(bytes, depth = MAX_DEPTH).filter { (path, _) -> path.substringBefore('/').equals(id, ignoreCase = true) }
        if (entries.isEmpty()) throw IOException("The save from RomM isn't an Eden save.")
        val profiles = profiles()?.let(::profileDirs).orEmpty()
        // the profile that had it, else the only (or newest) one: Eden makes one the first time it starts
        val profile = profiles.firstOrNull { it.name == folder } ?: profiles.maxByOrNull { it.modified }
            ?: throw IOException("Start Eden once, then try again.")
        for ((path, data) in entries) {
            var at = profile.id
            val parts = path.split('/')
            for (dir in parts.dropLast(1)) at = tree.folder(at, dir)
            tree.write(at, parts.last(), data)
        }
    }

    override fun backUp(save: LocalSave, at: Long) {
        tree.write(tree.folder(tree.rootId, SAVE_BACKUPS), backupName(save.name, at, "zip"), save.bytes)
    }

    private companion object {
        const val SYSTEM_SAVES = "0000000000000000"
        val PROFILE = Regex("[0-9A-Fa-f]{32}")
        const val MAX_DEPTH = 8
    }
}

/**
 * Peanuts' Switch saves: a game's is the folder named after its title ID in `saves/`, beside the `.work` copy Peanuts
 * plays from. Sent as the same zip as an Eden save (the title ID's folder). One from the server goes into the folder and,
 * when there is one, its `.work` copy, so Peanuts starts from it whichever it reads.
 */
class PeanutsSaveFolder(private val tree: FileTree) : SaveFolder {
    private fun child(id: String, name: String) = tree.children(id).firstOrNull { it.folder && it.name.equals(name, ignoreCase = true) }

    override fun find(name: String): LocalSave? {
        val saves = child(tree.rootId, SAVES) ?: return null
        val game = child(saves.id, name) ?: return null
        val files = collect(tree, game.id, game.name)
        if (files.isEmpty()) return null
        val zip = zipSave(files.map { (path, entry) -> path to tree.read(entry.id) })
        if (zip.size > RomMSaveSync.MAX_SAVE_BYTES) throw IOException("The save is too big to sync.")
        return LocalSave(null, "$name.zip", files.maxOf { it.second.modified }, zip)
    }

    override fun folders(): List<String> = emptyList()

    override fun write(folder: String?, name: String, bytes: ByteArray) {
        val id = name.substringBeforeLast('.')
        val entries = unzipSave(bytes, depth = MAX_DEPTH).filter { (path, _) -> path.substringBefore('/').equals(id, ignoreCase = true) }
        if (entries.isEmpty()) throw IOException("The save from RomM isn't a Switch save.")
        val saves = tree.folder(tree.rootId, SAVES)
        val copies = listOf(id) + listOfNotNull(child(saves, "$id.work")?.name)
        for (copy in copies) {
            for ((path, data) in entries) {
                var at = tree.folder(saves, copy)
                val parts = path.split('/').drop(1)
                for (dir in parts.dropLast(1)) at = tree.folder(at, dir)
                tree.write(at, parts.last(), data)
            }
        }
    }

    override fun backUp(save: LocalSave, at: Long) {
        tree.write(tree.folder(tree.rootId, SAVE_BACKUPS), backupName(save.name, at, "zip"), save.bytes)
    }

    private companion object {
        const val SAVES = "saves"
        const val MAX_DEPTH = 8
    }
}

/** Every file under [id], as [prefix]/path, in name order, at most a few folders deep. */
private fun collect(tree: FileTree, id: String, prefix: String, depth: Int = 0): List<Pair<String, FileTree.Entry>> =
    tree.children(id).sortedBy { it.name }.flatMap { entry ->
        when {
            !entry.folder -> listOf("$prefix/${entry.name}" to entry)
            depth < 6 -> collect(tree, entry.id, "$prefix/${entry.name}", depth + 1)
            else -> emptyList()
        }
    }

/** File access to an emulator's own Android/data folder, which only Shizuku reaches ([privileged.AppDataPolicy]). */
interface AppDataFiles {
    fun list(path: String): List<FileTree.Entry>?
    fun read(path: String): ByteArray?
    fun write(path: String, bytes: ByteArray): Boolean
    fun makeFolder(path: String): Boolean
}

/** A folder in an emulator's Android/data folder ([root]), read and written through [files]. Ids are paths. */
class AppDataTree(private val files: AppDataFiles, override val rootId: String) : FileTree {
    // unreachable (Shizuku stopped) is an error, never "no save": nothing then comes down over a save Lumen can't see
    override fun children(id: String): List<FileTree.Entry> = files.list(id) ?: throw IOException(LOST)

    override fun read(id: String): ByteArray = files.read(id) ?: throw IOException(LOST)

    override fun write(parentId: String, name: String, bytes: ByteArray) {
        if (!files.write("$parentId/$name", bytes)) throw IOException(LOST)
    }

    override fun folder(parentId: String, name: String): String {
        children(parentId).firstOrNull { it.folder && it.name == name }?.let { return it.id }
        return "$parentId/$name".also { if (!files.makeFolder(it)) throw IOException(LOST) }
    }

    private companion object {
        const val LOST = "Lumen can't reach the emulator's saves. Check that Shizuku is running."
    }
}
