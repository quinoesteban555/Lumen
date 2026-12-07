package dev.odinportal.lumen.core.metadata

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What Lumen uses of an IGDB game: text, a portrait cover, wide backgrounds best first, logo candidates best first,
 * screenshots, and the store entries IGDB links it to (its Steam app, its Google Play packages).
 */
data class IgdbGame(
    val id: Long,
    val name: String,
    val summary: String?,
    val developer: String?,
    val publisher: String?,
    val releaseDate: String?,
    val genres: List<String>,
    val coverUrl: String?,
    val heroUrls: List<String>,
    /** The part of [heroUrls] that is the game's own key art (IGDB artworks), before its screenshots. */
    val keyArtUrls: List<String> = heroUrls,
    /**
     * Logo artworks, the ones IGDB flags see-through first. The flag is often missing on real transparent PNGs (Honkai:
     * Star Rail's), so the ingest's pixel check decides, not the flag.
     */
    val logoUrls: List<String>,
    val screenshotUrls: List<String>,
    /** IGDB's critic rating (`aggregated_rating`) and its players' (`rating`), 0-100, rounded. */
    val criticScore: Int? = null,
    val communityScore: Int? = null,
    /** The Steam app IGDB links the game to, if any. */
    val steamAppId: Int? = null,
    /** The Google Play package names IGDB links the game to. */
    val androidPackages: Set<String> = emptySet(),
)

/**
 * A game-info source in IGDB's shape. The default is [GameInfoRelay] (Lumen's relay: IGDB through Playnite's service, RAWG
 * when that has nothing). Game ids are never 0: positive ids are IGDB's, negative ones are RAWG's (RAWG 401805 is -401805).
 */
interface IgdbProvider {
    /**
     * The IGDB id of the game whose name is exactly [name] under [TitleMatcher.compact], or null; with [platforms] (IGDB
     * platform slugs) only a game on one of them counts (a ROM's console).
     */
    suspend fun findExact(name: String, platforms: Set<String>? = null): Long?

    /** Null when the provider does not know [igdbId]. */
    suspend fun game(igdbId: Long): IgdbGame?

    /**
     * For an Android app whose name isn't exactly IGDB's: the IGDB game, among the Android results for [name], whose
     * Google Play link is [packageName]. The store link is proof, so a launcher label such as "Asphalt 9" still finds
     * "Asphalt 9: Legends" and a different game with a similar name never matches.
     */
    suspend fun findByPackage(name: String, packageName: String): Long? = null
}

/**
 * Game info through Lumen's own relay (`server/game-info`, a Cloudflare Worker that asks Playnite's IGDB service first
 * and RAWG, with a key it holds, as the fallback; see docs/METADATA_PROVIDERS.md §2.1): POST `search` with the name, then
 * GET `game/<id>`. Its answers keep the IGDB shape of Playnite's backend that [Igdb] parses (RAWG's with pictures as
 * full `url`s and negative ids, so they never collide with IGDB's). With no [baseUrl] (no relay configured in the
 * build) nothing is asked and nothing is found. Every request carries `X-Lumen-Client: 1`, which the relay requires.
 * Results, misses included, are cached for an hour: enough for one ingest pass to ask once, short enough that a game
 * added later is seen by the next retry (Lumen's process can live for weeks as the home app).
 *
 * When the relay answers with an error (after [MetadataHttp]'s own retries), nothing more is asked of it for a while
 * ([pauseMillis]: 1 minute, doubling up to 30), so a relay that is down or out of RAWG requests is not asked once per
 * game; meanwhile every request fails at once as [HttpStatusException] and the ingest backs that game off as usual.
 */
class GameInfoRelay(
    private val http: MetadataHttp,
    /** The relay's base address ([ArtServer.normalize]d), or null for none. */
    private val baseUrl: String?,
    private val clock: () -> Long = System::currentTimeMillis,
) : IgdbProvider {
    private val searches = TimedCache<String, Long>(CACHE_SIZE, CACHE_TTL_MS, clock)
    private val games = TimedCache<Long, IgdbGame>(CACHE_SIZE, CACHE_TTL_MS, clock)

    @Volatile private var pausedUntil = 0L

    @Volatile private var failures = 0

    override suspend fun findExact(name: String, platforms: Set<String>?): Long? {
        val compact = TitleMatcher.compact(name)
        if (compact.isEmpty()) return null
        val key = if (platforms == null) compact else compact + "@" + platforms.sorted().joinToString(",")
        searches[key]?.let { return it.takeIf { id -> id != MISS } }
        val json = search(name)
        val id = json?.let { Igdb.parseSearchExact(it, name, platforms) }
        searches[key] = id ?: MISS
        return id
    }

    override suspend fun findByPackage(name: String, packageName: String): Long? {
        if (TitleMatcher.compact(name).isEmpty() || packageName.isBlank()) return null
        val key = TitleMatcher.compact(name) + "#" + packageName
        searches[key]?.let { return it.takeIf { id -> id != MISS } }
        val json = search(name)
        val found = json?.let { Igdb.androidCandidates(it) }.orEmpty()
            .take(Igdb.MAX_PACKAGE_CHECKS)
            .firstOrNull { id -> game(id)?.androidPackages?.any { it.equals(packageName, ignoreCase = true) } == true }
        searches[key] = found ?: MISS
        return found
    }

    private suspend fun search(name: String): String? {
        val base = baseUrl ?: return null
        val body = JSONObject().put("SearchTerm", name).toString().toByteArray(Charsets.UTF_8)
        return try {
            val url = searchUrl(base)
            String(guarded(url) { http.post(url, body, "application/json", HEADERS) }, Charsets.UTF_8)
        } catch (_: HttpNotFoundException) {
            null
        }
    }

    override suspend fun game(igdbId: Long): IgdbGame? {
        games[igdbId]?.let { return it }
        val base = baseUrl ?: return null
        val json = try {
            val url = gameUrl(base, igdbId)
            String(guarded(url) { http.get(url, HEADERS) }, Charsets.UTF_8)
        } catch (_: HttpNotFoundException) {
            return null
        }
        val game = Igdb.parseGame(json) ?: return null
        games[igdbId] = game
        return game
    }

    /** [request], unless the relay failed recently; an error answer pauses the relay ([pauseMillis]). */
    private suspend fun guarded(url: String, request: suspend () -> ByteArray): ByteArray {
        if (clock() < pausedUntil) throw HttpStatusException(url, PAUSED_CODE)
        return try {
            request().also { failures = 0 }
        } catch (e: HttpStatusException) {
            failures += 1
            pausedUntil = clock() + pauseMillis(failures)
            throw e
        }
    }

    companion object {
        val HEADERS = mapOf("X-Lumen-Client" to "1", "Accept" to "application/json")
        private const val PAUSED_CODE = 503
        private const val PAUSE_BASE_MS = 60L * 1000
        const val PAUSE_MAX_MS = 30L * 60 * 1000

        /** How long the relay is left alone after its [failures]th error in a row. */
        fun pauseMillis(failures: Int): Long = minOf(PAUSE_MAX_MS, PAUSE_BASE_MS shl (failures - 1).coerceIn(0, 10))
        private const val CACHE_SIZE = 64
        const val CACHE_TTL_MS = 60L * 60 * 1000
        private const val MISS = 0L

        fun searchUrl(baseUrl: String) = "$baseUrl/api/igdb/search"

        fun gameUrl(baseUrl: String, igdbId: Long) = "$baseUrl/api/igdb/game/$igdbId"
    }
}

/** A small least-recently-used cache whose entries expire [ttlMs] after they were stored. Thread-safe. */
internal class TimedCache<K, V : Any>(private val capacity: Int, private val ttlMs: Long, private val clock: () -> Long) {
    private val entries = object : LinkedHashMap<K, Pair<V, Long>>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Pair<V, Long>>?): Boolean = size > capacity
    }

    @Synchronized
    operator fun get(key: K): V? {
        val (value, at) = entries[key] ?: return null
        if (clock() - at < ttlMs) return value
        entries.remove(key)
        return null
    }

    @Synchronized
    operator fun set(key: K, value: V) {
        entries[key] = value to clock()
    }
}

/**
 * Parsers for IGDB-shaped responses (`{data: ...}` with `*_expanded` objects, as Playnite's backend and Lumen's relay send
 * them), after Selene's `IgdbArtFor`. A picture is an IGDB `image_id`, or a full https `url` (the relay's RAWG pictures).
 */
object Igdb {
    const val IMAGE_HOST = "images.igdb.com"

    /** RAWG's picture CDN, where the relay's `url`s point. */
    const val RAWG_IMAGE_HOST = "media.rawg.io"
    private const val IMAGES = "https://$IMAGE_HOST/igdb/image/upload/"

    /** IGDB artwork types in background preference: 2 key art without logo, 1 artwork, 3 key art with logo. */
    val HERO_TYPES = listOf(2, 1, 3)
    const val LOGO_TYPE = 7
    private const val MAX_LOGOS = 3

    /** How many Android results [IgdbProvider.findByPackage] opens to compare their Google Play links. */
    const val MAX_PACKAGE_CHECKS = 3
    private const val WEBSITE_STEAM = 13
    private const val WEBSITE_GOOGLE_PLAY = 12
    private val STEAM_APP = Regex("""store\.steampowered\.com/app/(\d+)""")
    private val PLAY_PACKAGE = Regex("""play\.google\.com/store/apps/details\?(?:.*&)?id=([A-Za-z0-9_.]+)""")
    private const val ANDROID_PLATFORM = "android"
    const val MIN_HERO_WIDTH = 1280
    const val MIN_HERO_ASPECT = 1.6

    /** Key art fills the background cropped, so it may be narrower and squarer than a screenshot must be. */
    const val MIN_ART_WIDTH = 1000.0
    const val MIN_ART_ASPECT = 1.3
    private const val MAX_HEROES_PER_FIELD = 4
    private const val SCREENSHOT_RANK = 10

    /**
     * The first result whose name is exactly [wanted] (and, with [platforms], that is on one of them); another game's
     * pictures are worse than none.
     */
    fun parseSearchExact(json: String, wanted: String, platforms: Set<String>? = null): Long? {
        val want = TitleMatcher.compact(wanted)
        if (want.isEmpty()) return null
        return JSONObject(json).optJSONArray("data")?.objects()
            ?.firstOrNull { it.has("name") && TitleMatcher.compact(it.optString("name")) == want && (platforms == null || onPlatform(it, platforms)) }
            ?.optLong("id", 0)
            ?.takeIf { it != 0L }
    }

    /**
     * The ids of search results that are Android games in their own right (no edition, DLC or bundle of another game),
     * in IGDB's order.
     */
    fun androidCandidates(json: String): List<Long> =
        JSONObject(json).optJSONArray("data")?.objects().orEmpty()
            .filter { onPlatform(it, setOf(ANDROID_PLATFORM)) && !it.has("version_parent") && !it.has("parent_game") }
            .mapNotNull { it.optLong("id", 0).takeIf { id -> id != 0L } }

    private fun onPlatform(result: JSONObject, platforms: Set<String>): Boolean =
        result.optJSONArray("platforms_expanded")?.objects().orEmpty()
            .any { platform -> (platform.optStringOrNull("slug") ?: platform.optString("url").substringAfterLast("/platforms/", "")) in platforms }

    fun parseGame(json: String): IgdbGame? {
        val data = JSONObject(json).optJSONObject("data") ?: return null
        val id = data.optLong("id", 0).takeIf { it != 0L } ?: return null
        val companies = data.optJSONArray("involved_companies_expanded")?.objects().orEmpty()
        fun companyNames(role: String): String? = companies
            .filter { it.optBoolean(role, false) }
            .mapNotNull { it.optJSONObject("company_expanded")?.optStringOrNull("name") }
            .distinct()
            .joinToString(", ")
            .ifBlank { null }
        val artworks = data.optJSONArray("artworks_expanded")?.objects().orEmpty()
        val screenshots = data.optJSONArray("screenshots_expanded")?.objects().orEmpty()
        return IgdbGame(
            id = id,
            name = data.optString("name"),
            summary = data.optStringOrNull("summary")?.trim()?.ifBlank { null },
            developer = companyNames("developer"),
            publisher = companyNames("publisher"),
            releaseDate = data.optLong("first_release_date", 0).takeIf { it > 0 }?.let(::formatDate),
            genres = data.optJSONArray("genres_expanded")?.objects()?.mapNotNull { it.optStringOrNull("name") }.orEmpty(),
            coverUrl = data.optJSONObject("cover_expanded")?.let { picture(it, "t_cover_big_2x", "jpg") },
            heroUrls = heroes(artworks, isArtwork = true) + heroes(screenshots, isArtwork = false),
            keyArtUrls = heroes(artworks, isArtwork = true),
            logoUrls = logos(artworks),
            screenshotUrls = screenshots.mapNotNull { picture(it, "t_1080p", "jpg") },
            criticScore = score(data, "aggregated_rating"),
            communityScore = score(data, "rating"),
            steamAppId = websites(data, WEBSITE_STEAM, STEAM_APP).firstNotNullOfOrNull { it.toIntOrNull()?.takeIf { id -> id > 0 } },
            androidPackages = websites(data, WEBSITE_GOOGLE_PLAY, PLAY_PACKAGE).toSet(),
        )
    }

    /** The [pattern]'s first group from each linked website of [type] (or whose address matches it). */
    private fun websites(data: JSONObject, type: Int, pattern: Regex): List<String> =
        data.optJSONArray("websites_expanded")?.objects().orEmpty()
            .filter { it.optInt("type", 0) == type || pattern.containsMatchIn(it.optString("url")) }
            .mapNotNull { pattern.find(it.optString("url"))?.groupValues?.get(1) }
            .distinct()

    /**
     * Artworks of the logo type as original PNGs, the ones flagged see-through first. IGDB's `alpha_channel` is set by
     * whoever uploaded the picture and is often missing on a transparent PNG (Honkai: Star Rail's palette PNG is 63 %
     * clear with no flag), so unflagged ones are candidates too: the ingest decodes each and keeps the first that is
     * really see-through ([ArtProcessor.isSeeThrough]).
     */
    fun logos(artworks: List<JSONObject>): List<String> = artworks
        .filter { hasPicture(it) && it.optInt("artwork_type", 1) == LOGO_TYPE }
        .sortedBy { if (it.optBoolean("alpha_channel", false)) 0 else 1 }
        .take(MAX_LOGOS)
        .mapNotNull { picture(it, "t_original", "png") }

    /**
     * Wide opaque pictures, best first: artworks by [HERO_TYPES] then width, or screenshots by width. Anything
     * see-through (logos, cut-out characters), narrower than 1280 px or squarer than 1.6:1 is never a background. A
     * `url` picture with no size given (RAWG's backgrounds, which are wide by design) is taken as it is.
     */
    fun heroes(items: List<JSONObject>, isArtwork: Boolean): List<String> {
        val usable = items.filter { hasPicture(it) && !it.optBoolean("alpha_channel", false) }
        fun fits(item: JSONObject, minWidth: Double, minAspect: Double): Boolean {
            if (fullUrl(item) != null && !item.has("width") && !item.has("height")) return true
            val width = item.optDouble("width", 0.0)
            val height = item.optDouble("height", 0.0)
            return width >= minWidth && height > 0 && width / height >= minAspect
        }
        fun ranked(list: List<JSONObject>) = list
            .map { it to if (isArtwork) HERO_TYPES.indexOf(it.optInt("artwork_type", 1)) else SCREENSHOT_RANK }
            .filter { it.second >= 0 }
            .sortedWith(compareBy<Pair<JSONObject, Int>> { it.second }.thenByDescending { it.first.optDouble("width", 0.0) })
            .map { it.first }
        val full = usable.filter { fits(it, MIN_HERO_WIDTH.toDouble(), MIN_HERO_ASPECT) }
        // a game's own key art is often less wide than a screen (BotW's, without its logo, is 1260 x 900, user
        // 2026-12-07): it fills the background cropped, after any full-size one; a screenshot that narrow would be cut too much
        val narrower = if (isArtwork) usable.filter { it !in full && fits(it, MIN_ART_WIDTH, MIN_ART_ASPECT) } else emptyList()
        return (ranked(full) + ranked(narrower))
            .take(MAX_HEROES_PER_FIELD)
            .mapNotNull { picture(it, "t_1080p", "jpg") }
    }

    private fun image(imageId: String, size: String, extension: String) = "$IMAGES$size/$imageId.$extension"

    private fun hasPicture(item: JSONObject): Boolean = item.has("image_id") || fullUrl(item) != null

    /** The item's full https `url`, else its IGDB image at [size]; null when it has neither. */
    private fun picture(item: JSONObject, size: String, extension: String): String? =
        fullUrl(item) ?: item.optStringOrNull("image_id")?.let { image(it, size, extension) }

    private fun fullUrl(item: JSONObject): String? = item.optStringOrNull("url")?.takeIf { it.startsWith("https://") }

    /** A 0-100 rating rounded to a whole score; null when absent or out of range. */
    internal fun score(data: JSONObject, field: String): Int? {
        if (!data.has(field) || data.isNull(field)) return null
        val value = data.optDouble(field, Double.NaN)
        if (value.isNaN() || value <= 0.0 || value > 100.0) return null
        return Math.round(value).toInt().coerceIn(1, 100)
    }

    private fun formatDate(epochSeconds: Long): String =
        SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(epochSeconds * 1000))
}
