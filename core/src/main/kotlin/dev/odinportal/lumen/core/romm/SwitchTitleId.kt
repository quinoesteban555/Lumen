package dev.odinportal.lumen.core.romm

import java.io.IOException

/**
 * A Switch game's title ID (such as 01007EF00011E000), which Eden names the game's save folder after. Taken from the
 * file's name when it has one (dumps are usually named with it), else from the ticket inside an NSP or NSZ. An update's
 * ID gives the game's, which owns the save. Null when neither has it (an XCI without it in its name).
 */
object SwitchTitleId {
    private val ID = Regex("(?<![0-9A-Fa-f])01[0-9A-Fa-f]{14}(?![0-9A-Fa-f])")

    fun of(fileName: String, source: PspDiscId.Source?): String? {
        fromName(fileName)?.let { return it }
        val type = fileName.substringAfterLast('.', "").lowercase()
        if (source == null || type !in setOf("nsp", "nsz")) return null
        return try {
            // a ticket is named by its rights ID: the title ID, then 16 more hex digits
            pfs0Names(source).firstNotNullOfOrNull { name -> name.takeIf { it.endsWith(".tik", ignoreCase = true) }?.take(16)?.let(::fromName) }
                ?: pfs0Names(source).firstNotNullOfOrNull(::fromName)
        } catch (e: IOException) {
            null
        } catch (e: IndexOutOfBoundsException) {
            null
        }
    }

    internal fun fromName(name: String): String? = ID.find(name)?.value?.uppercase()?.let { it.dropLast(3) + "000" }

    /** The file names in an NSP's PFS0 header. */
    private fun pfs0Names(source: PspDiscId.Source): List<String> {
        val header = source.read(0, 16)
        if (header.size < 16 || String(header, 0, 4, Charsets.US_ASCII) != "PFS0") return emptyList()
        val count = le32(header, 4)
        val tableSize = le32(header, 8)
        if (count !in 1..4096 || tableSize !in 1..(1 shl 20)) return emptyList()
        val entries = source.read(16, count * 24)
        val table = source.read(16L + count * 24, tableSize)
        if (entries.size < count * 24 || table.size < tableSize) return emptyList()
        return (0 until count).mapNotNull { i ->
            val at = le32(entries, i * 24 + 16)
            if (at !in 0 until tableSize) return@mapNotNull null
            val end = (at until tableSize).firstOrNull { table[it] == 0.toByte() } ?: tableSize
            String(table, at, end - at, Charsets.US_ASCII)
        }
    }

    private fun le32(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
}

/**
 * Eden's record of the games it started (`cache/launched.json`: each title ID with the time, in seconds, it last
 * started). It tells which title an XCI is, when its name doesn't: the one Eden started just after Lumen started it.
 */
object EdenLaunches {
    /** Eden starts the game within moments of Lumen asking; a minute leaves room for a slow first start. */
    private const val BEFORE_MILLIS = 5_000L
    private const val AFTER_MILLIS = 60_000L

    /** Title ID to start time (epoch ms); null when [json] isn't Eden's record. */
    fun parse(json: String): Map<String, Long>? = try {
        val root = org.json.JSONObject(json)
        root.keys().asSequence().mapNotNull { id ->
            val at = root.optJSONObject(id)?.optLong("timestamp", 0L) ?: 0L
            SwitchTitleId.fromName(id)?.takeIf { at > 0 }?.let { it to at * 1000 }
        }.toMap()
    } catch (e: org.json.JSONException) {
        null
    }

    /** The one title started from just before [at] to a minute after; null when none, or more than one, was. */
    fun startedWith(launches: Map<String, Long>, at: Long): String? =
        launches.filterValues { it in (at - BEFORE_MILLIS)..(at + AFTER_MILLIS) }.keys.singleOrNull()
}
