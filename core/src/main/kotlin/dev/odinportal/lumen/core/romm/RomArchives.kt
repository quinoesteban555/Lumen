package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.EmuSystem
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.channels.SeekableByteChannel

/**
 * Games RomM keeps packed (`Game (USA).7z`, `Game (USA).zip`) that their system's emulators can't open: Lumen unpacks
 * them after the download, so the ROMs folder holds the game itself (user, 2026-12-11: DS and PS2 games came as .zip
 * and .7z, and the scan never showed them).
 */
object RomArchives {
    private val TYPES = setOf("zip", "7z")

    /** Whether a download named [fileName] is an archive [system] can't play as it is (arcade games stay zipped). */
    fun unpacks(system: EmuSystem, fileName: String): Boolean {
        val type = typeOf(fileName)
        return type in TYPES && type !in system.extensions
    }

    fun typeOf(fileName: String): String = fileName.substringAfterLast('.', "").lowercase()

    /** A packed file's name without the folders it sits in; null for one not worth keeping (a folder, a hidden file). */
    fun entryName(path: String): String? {
        val clean = path.replace('\\', '/')
        if (clean.endsWith('/')) return null
        return clean.substringAfterLast('/').takeIf { it.isNotBlank() && !it.startsWith(".") }
    }

    /**
     * Where the files of [archiveName] go: a single file is named after the archive (keeping its own type), so the game
     * keeps the name RomM gave it; several go in a folder named after the archive (a disc's .cue beside its .bin).
     */
    fun layout(archiveName: String, paths: List<String>): Layout {
        val base = archiveName.substringBeforeLast('.')
        val names = LinkedHashMap<String, String>()
        val taken = HashSet<String>()
        for (path in paths) {
            val name = entryName(path) ?: continue
            if (taken.add(name.lowercase())) names[path] = name
        }
        if (names.size == 1) {
            val (path, name) = names.entries.single()
            val type = name.substringAfterLast('.', "")
            return Layout(null, mapOf(path to if (type.isEmpty()) base else "$base.$type"))
        }
        return Layout(base, names)
    }

    /** [folder] the files go in (null: beside the archive), and the name each packed file ([names]' keys) is saved as. */
    data class Layout(val folder: String?, val names: Map<String, String>)

    /**
     * Whether RomM's [fileName] (saved as [savedName]) is already on the device among [local] (lower-case file names of
     * the system's games, and the folders they sit in): the file itself, or the game unpacked from it.
     */
    fun isOnDevice(system: EmuSystem, savedName: String, local: Set<String>): Boolean {
        val saved = savedName.lowercase()
        if (saved in local) return true
        if (!unpacks(system, saved)) return false
        val base = saved.substringBeforeLast('.')
        return local.any { it == base || it.substringBeforeLast('.') == base }
    }

    /** Opens the [type] archive (`zip` or `7z`) in [channel]. */
    fun open(type: String, channel: SeekableByteChannel): Archive = when (type) {
        "7z" -> SevenZArchive(SevenZFile.builder().setSeekableByteChannel(channel).get())
        "zip" -> ZipArchive(ZipFile.builder().setSeekableByteChannel(channel).get())
        else -> throw IOException("Lumen can't unpack .$type files.")
    }

    /** A game archive's files. */
    interface Archive : Closeable {
        /** Each file's path inside the archive and its size (-1 unknown). */
        val files: List<Pair<String, Long>>

        /** Hands each file to [each], in the archive's order. */
        fun read(each: (path: String, stream: InputStream) -> Unit)
    }

    private class ZipArchive(private val zip: ZipFile) : Archive {
        override val files = zip.entries.toList().filter { !it.isDirectory }.map { it.name to it.size }
        override fun read(each: (String, InputStream) -> Unit) {
            for (entry in zip.entries.toList()) {
                if (entry.isDirectory) continue
                zip.getInputStream(entry).use { each(entry.name, it) }
            }
        }
        override fun close() = zip.close()
    }

    private class SevenZArchive(private val seven: SevenZFile) : Archive {
        override val files = seven.entries.filter { !it.isDirectory && it.hasStream() }.map { it.name to it.size }
        override fun read(each: (String, InputStream) -> Unit) {
            // 7z packs files together: read in order, each through the archive's own stream
            while (true) {
                val entry = seven.nextEntry ?: break
                if (entry.isDirectory || !entry.hasStream()) continue
                each(entry.name, object : InputStream() {
                    override fun read(): Int = seven.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int = seven.read(b, off, len)
                })
            }
        }
        override fun close() = seven.close()
    }
}
