package dev.odinportal.lumen.core.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/**
 * One YouTube search result: its id, title, length in seconds (null for a live stream or when not given) and the
 * channel that uploaded it.
 */
data class SongCandidate(val videoId: String, val title: String, val seconds: Int?, val channel: String? = null)

/**
 * Finds a game's song the way UniPlaySong falls back to YouTube (its first choice, KHInsider, sits behind a bot
 * challenge): YouTube's own search page for "<game> main theme OST", read for its results, and the results that are
 * really that game's music ranked first. Lumen plays the chosen video through YouTube's embed player; nothing is
 * downloaded.
 */
object GameSongSearch {
    private const val SEARCH_URL = "https://www.youtube.com/results?search_query="
    private const val RESULT_MARK = "{\"videoRenderer\":{\"videoId\":\""
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private const val MAX_PAGE_BYTES = 3 * 1024 * 1024
    private const val MAX_CANDIDATES = 5

    /** Raised when [pick] changes, so songs chosen by an older rule are searched again. */
    const val PICK_VERSION = 3

    fun query(gameTitle: String): String = "${cleanTitle(gameTitle)} main theme OST"

    /** The page's results, in order. Results without a readable id or title are skipped. */
    fun parseResults(html: String): List<SongCandidate> {
        val found = mutableListOf<SongCandidate>()
        var at = html.indexOf(RESULT_MARK)
        while (at >= 0) {
            val next = html.indexOf(RESULT_MARK, at + RESULT_MARK.length)
            val block = html.substring(at, if (next < 0) minOf(html.length, at + 20_000) else next)
            val id = block.substring(RESULT_MARK.length).take(11)
            val title = jsonString(block, "\"title\":{\"runs\":[{\"text\":\"")
            val length = lengthSimpleText(block)
            val channel = jsonString(block, "\"ownerText\":{\"runs\":[{\"text\":\"")
            if (VIDEO_ID.matches(id) && !title.isNullOrBlank() && found.none { it.videoId == id }) {
                found += SongCandidate(id, title, length?.let(::parseLength), channel)
            }
            at = next
        }
        return found
    }

    /**
     * The candidates that are this game's music, best first, aiming at what a console plays on the game's page: its main
     * menu or title theme, as the game's makers released it. The title must name the game; an upload by the game's
     * [makers] (its developer or publisher channel) or a YouTube "Topic" channel (official releases) counts as music even
     * without saying so, any other must say it is music (theme, OST, soundtrack, menu music). Videos about the game
     * (review, gameplay, trailer...), whole albums, hour-long loops, covers and live versions are left out, and so is
     * anything outside 45 s to 20 min (user, 2026-12-07: the songs weren't the games' own).
     */
    fun pick(gameTitle: String, candidates: List<SongCandidate>, makers: List<String> = emptyList()): List<String> {
        val words = significantWords(gameTitle)
        if (words.isEmpty()) return emptyList()
        val makerWords = makers.map { maker -> significantWords(maker).filter { it !in MAKER_FILLER } }.filter { it.isNotEmpty() }
        return candidates
            .mapNotNull { candidate -> score(words, makerWords, candidate)?.let { candidate to it } }
            .sortedByDescending { it.second }
            .take(MAX_CANDIDATES)
            .map { it.first.videoId }
    }

    private fun score(words: List<String>, makerWords: List<List<String>>, candidate: SongCandidate): Int? {
        val title = normalize(candidate.title)
        val tokens = title.split(' ').toSet()
        val named = words.count { it in tokens }
        if (named * 10 < words.size * 7) return null
        if (NOT_MUSIC.any { title.contains(it) }) return null
        val seconds = candidate.seconds ?: return null
        if (seconds < MIN_SECONDS || seconds > MAX_SECONDS) return null
        val channel = candidate.channel?.let(::normalize).orEmpty()
        val channelTokens = channel.split(' ').toSet()
        val official = channel.endsWith(" topic") || makerWords.any { maker -> maker.all { it in channelTokens } }
        if (!official && MUSIC.none { title.contains(it) }) return null
        var score = named * 10
        if (MENU_THEME.any { title.contains(it) }) score += 25
        if (official) score += 20
        if (seconds in 90..600) score += 10
        return score
    }

    suspend fun search(gameTitle: String, makers: List<String> = emptyList()): List<String> = withContext(Dispatchers.IO) {
        val url = URL(SEARCH_URL + URLEncoder.encode(query(gameTitle), "UTF-8"))
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            val status = connection.responseCode
            if (status != 200) throw IOException("YouTube search answered HTTP $status")
            val bytes = connection.inputStream.use { it.readNBytes(MAX_PAGE_BYTES) }
            pick(gameTitle, parseResults(String(bytes, Charsets.UTF_8)), makers)
        } finally {
            connection.disconnect()
        }
    }

    private fun lengthSimpleText(block: String): String? {
        val start = block.indexOf("\"lengthText\":")
        if (start < 0) return null
        return jsonString(block.substring(start), "\"simpleText\":\"")
    }

    /** "4:05" or "1:02:03" in seconds. */
    fun parseLength(text: String): Int? {
        val parts = text.split(':').map { it.toIntOrNull() ?: return null }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    /** The JSON string value that starts right after [key], unescaped; null when it doesn't end. */
    private fun jsonString(text: String, key: String): String? {
        val start = text.indexOf(key)
        if (start < 0) return null
        val out = StringBuilder()
        var i = start + key.length
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> return out.toString()
                c == '\\' && i + 1 < text.length -> {
                    when (val e = text[i + 1]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r', 'b', 'f' -> Unit
                        'u' -> {
                            val hex = text.substring(i + 2, minOf(text.length, i + 6))
                            out.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                            i += 4
                        }
                        else -> out.append(e)
                    }
                    i += 2
                    continue
                }
                else -> out.append(c)
            }
            i++
        }
        return null
    }

    private fun cleanTitle(title: String): String = title.replace(Regex("[™®©]"), "").trim()

    private fun normalize(text: String): String =
        cleanTitle(text).lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun significantWords(title: String): List<String> =
        normalize(title).split(' ').filter { it.isNotEmpty() && it !in STOP_WORDS }.distinct()

    private val STOP_WORDS = setOf("the", "a", "an", "of", "and", "edition", "remastered", "definitive", "deluxe", "goty")
    private val MUSIC = listOf("theme", "ost", "soundtrack", "music", "menu", "score", "song")
    private val NOT_MUSIC = listOf(
        "review", "gameplay", "trailer", "walkthrough", "let s play", "reaction", "full game", "playthrough",
        "tutorial", "guide", "speedrun", "how to", "cover", "remix", "emulator", "benchmark", "snapdragon",
        // whole albums and loops, not one song
        "full album", "full soundtrack", "full ost", "complete soundtrack", "complete ost", "all songs", "hour", "extended",
        // other people's versions
        "live", "concert", "metal", "lofi", "lo fi", "8 bit", "but it s", "shorts",
    )
    private val MENU_THEME = listOf(
        "main theme", "main menu", "title theme", "title screen", "menu theme", "menu music", "opening title", "title music",
    )
    /** Words in a maker's name that don't identify it ("Supergiant Games" is "supergiant"). */
    private val MAKER_FILLER = setOf(
        "games", "game", "studio", "studios", "entertainment", "interactive", "software", "inc", "ltd", "llc", "co",
        "corporation", "corp", "publishing", "digital", "media", "productions", "sa", "gmbh", "ab",
    )
    private const val MIN_SECONDS = 45
    private const val MAX_SECONDS = 20 * 60
    private const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
}

/**
 * Which YouTube video plays as each game's song (or that none was found), kept in app storage so a game is searched
 * once. Videos that turned out not to play in the embed are remembered as skipped.
 */
class GameSongStore(private val file: File) {
    /** [version] is the [GameSongSearch.PICK_VERSION] that chose [videoIds]; older picks are searched again. */
    class Entry(val videoIds: List<String>, val skipped: Set<String>, val searchedAtMillis: Long, val version: Int = GameSongSearch.PICK_VERSION) {
        val playable: String? get() = videoIds.firstOrNull { it !in skipped }
    }

    private var cache: MutableMap<String, Entry>? = null

    @Synchronized
    fun get(gameId: String): Entry? = load()[gameId]

    @Synchronized
    fun put(gameId: String, entry: Entry) {
        load()[gameId] = entry
        save()
    }

    @Synchronized
    fun skip(gameId: String, videoId: String) {
        val entry = load()[gameId] ?: return
        load()[gameId] = Entry(entry.videoIds, entry.skipped + videoId, entry.searchedAtMillis, entry.version)
        save()
    }

    @Synchronized
    fun clear() {
        cache = mutableMapOf()
        if (file.exists() && !file.delete()) throw IOException("Couldn't delete ${file.name}")
    }

    private fun load(): MutableMap<String, Entry> {
        cache?.let { return it }
        val loaded = mutableMapOf<String, Entry>()
        if (file.exists()) {
            val json = runCatching { JSONObject(file.readText()) }.getOrNull()
            json?.keys()?.forEach { id ->
                val item = json.getJSONObject(id)
                val ids = item.optJSONArray("ids")
                val skipped = item.optJSONArray("skipped")
                loaded[id] = Entry(
                    videoIds = (0 until (ids?.length() ?: 0)).map { ids!!.getString(it) },
                    skipped = (0 until (skipped?.length() ?: 0)).map { skipped!!.getString(it) }.toSet(),
                    searchedAtMillis = item.optLong("at"),
                    version = item.optInt("v", 1),
                )
            }
        }
        cache = loaded
        return loaded
    }

    private fun save() {
        val json = JSONObject()
        load().forEach { (id, entry) ->
            json.put(
                id,
                JSONObject()
                    .put("ids", org.json.JSONArray(entry.videoIds))
                    .put("skipped", org.json.JSONArray(entry.skipped.toList()))
                    .put("at", entry.searchedAtMillis)
                    .put("v", entry.version),
            )
        }
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.toString())
        if (!temp.renameTo(file)) throw IOException("Couldn't save ${file.name}")
    }
}
