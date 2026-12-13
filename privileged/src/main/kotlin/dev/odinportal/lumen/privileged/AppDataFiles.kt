package dev.odinportal.lumen.privileged

/** A file or folder in an emulator's Android/data folder, as the privileged service lists it. */
data class AppDataEntry(val name: String, val folder: Boolean, val modified: Long)

/**
 * Which files the privileged service may read and write for save sync: only in the `files` folder of a known emulator's
 * Android/data folder, which apps can't reach themselves. Every other path is refused, and so is any path with an empty,
 * `.` or `..` part, so a caller can't step out of it.
 */
object AppDataPolicy {
    const val ROOT = "/storage/emulated/0/Android/data/"

    /** Emulators whose saves live in their own Android/data folder (PPSSPP's default memory stick, Eden's NAND, Peanuts' saves). */
    val PACKAGES: Set<String> = setOf(
        "org.ppsspp.ppsspp",
        "org.ppsspp.ppssppgold",
        "dev.eden.eden_emulator",
        "dev.eden.eden_emulator.nightly",
        "dev.legacy.eden_emulator",
        "dev.legacy.eden_emulator.nightly",
        "dev.igawa6.edenduo",
        "dev.nxnative.android.peanuts",
    )

    const val MAX_ENTRIES = 4_096
    const val MAX_PATH = 1_024

    /** [packageName]'s files folder. */
    fun filesOf(packageName: String): String = "$ROOT$packageName/files"

    /** Whether [path] is in (or is) the files folder of one of [PACKAGES]. */
    fun allowed(path: String): Boolean {
        if (path.length > MAX_PATH || !path.startsWith(ROOT) || path.any { it == '\u0000' || it == '\\' }) return false
        val parts = path.removePrefix(ROOT).split('/')
        if (parts.size < 2 || parts[0] !in PACKAGES || parts[1] != "files") return false
        return parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    /** One listed entry as the service sends it: `d` or `f`, the time, then the name. */
    fun encode(entry: AppDataEntry): String = "${if (entry.folder) 'd' else 'f'}/${entry.modified}/${entry.name}"

    fun decode(line: String): AppDataEntry? {
        val kind = line.substringBefore('/')
        val rest = line.substringAfter('/', "")
        val modified = rest.substringBefore('/').toLongOrNull() ?: return null
        val name = rest.substringAfter('/', "")
        if (kind !in setOf("d", "f") || name.isEmpty() || '/' in name) return null
        return AppDataEntry(name, kind == "d", modified)
    }
}
