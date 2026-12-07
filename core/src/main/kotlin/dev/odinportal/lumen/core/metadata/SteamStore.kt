package dev.odinportal.lumen.core.metadata

import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class SteamAppDetails(
    val appId: Int,
    val name: String?,
    val type: String?,
    val description: String?,
    val developer: String?,
    val publisher: String?,
    val releaseDate: String?,
    val genres: List<String>,
    val screenshots: List<String>,
    val trailers: List<Trailer>,
    val headerUrl: String?,
    /** Metacritic's score, when Steam lists one. */
    val metacritic: Int? = null,
)

/** Store item asset file names from `IStoreBrowseService/GetItems`; newer games keep them in hashed folders. */
data class SteamAssets(val urlFormat: String?, val files: Map<String, String>)

/** Keyless Steam storefront endpoints and their parsers (docs/METADATA_PROVIDERS.md §2). */
object SteamStore {
    const val STORE_HOST = "store.steampowered.com"
    const val API_HOST = "api.steampowered.com"
    const val CDN_HOST = "shared.akamai.steamstatic.com"
    private const val CDN_ASSETS = "https://$CDN_HOST/store_item_assets/"
    private const val MAX_TRAILERS = 5

    fun appDetailsUrl(appId: Int) = "https://$STORE_HOST/api/appdetails?appids=$appId&l=english"

    fun searchUrl(term: String) = "https://$STORE_HOST/api/storesearch/?term=${encode(term)}&l=english&cc=US"

    fun getItemsUrl(appId: Int): String {
        val query = """{"ids":[{"appid":$appId}],"context":{"language":"english","country_code":"US"},"data_request":{"include_assets":true}}"""
        return "https://$API_HOST/IStoreBrowseService/GetItems/v1/?input_json=${encode(query)}"
    }

    fun assetUrl(appId: Int, assets: SteamAssets?, fileName: String): String {
        val format = assets?.urlFormat ?: "steam/apps/$appId/\${FILENAME}"
        return CDN_ASSETS + format.replace("\${FILENAME}", fileName)
    }

    /** Whether [url] is one of [appId]'s files at the app's top folder (`.../apps/<id>/logo.png`), not a hashed upload. */
    fun isUnhashedAsset(url: String, appId: Int): Boolean {
        val rest = url.substringBefore('?').substringAfter("/apps/$appId/", "")
        return rest.isNotEmpty() && '/' !in rest
    }

    /** Asset URLs to try in order: the store service's named files for [keys], then the plain [fallbackNames]. */
    fun assetCandidates(appId: Int, assets: SteamAssets?, keys: List<String>, fallbackNames: List<String>): List<String> {
        val named = keys.mapNotNull { key -> assets?.files?.get(key)?.let { assetUrl(appId, assets, it) } }
        val plain = fallbackNames.map { assetUrl(appId, null, it) }
        return (named + plain).distinct()
    }

    /** Null when Steam answers `success: false` (unknown, removed or region-locked app). */
    fun parseAppDetails(appId: Int, json: String): SteamAppDetails? {
        val root = JSONObject(json)
        val app = root.optJSONObject(appId.toString()) ?: return null
        if (!app.optBoolean("success", false)) return null
        val data = app.optJSONObject("data") ?: return null
        return SteamAppDetails(
            appId = appId,
            name = data.optStringOrNull("name"),
            type = data.optStringOrNull("type"),
            description = data.optStringOrNull("short_description")?.let(::stripHtml)?.ifBlank { null },
            developer = data.optJSONArray("developers")?.strings()?.joinToString(", ")?.ifBlank { null },
            publisher = data.optJSONArray("publishers")?.strings()?.joinToString(", ")?.ifBlank { null },
            releaseDate = data.optJSONObject("release_date")?.optStringOrNull("date"),
            genres = data.optJSONArray("genres")?.objects()?.mapNotNull { it.optStringOrNull("description") }.orEmpty(),
            screenshots = data.optJSONArray("screenshots")?.objects()
                ?.mapNotNull { it.optStringOrNull("path_full")?.let(::https) }
                .orEmpty(),
            trailers = parseMovies(data.optJSONArray("movies")),
            headerUrl = data.optStringOrNull("header_image")?.let(::https),
            metacritic = data.optJSONObject("metacritic")?.optInt("score", 0)?.takeIf { it in 1..100 },
        )
    }

    /**
     * Steam's movies come in two shapes: the current one has `dash_h264`/`dash_av1`/`hls_h264` manifests, the older one
     * `mp4`/`webm` objects keyed by `480` and `max`. Highlighted trailers come first; trailers in another language
     * ([EnglishMedia]) are left out.
     */
    fun parseMovies(movies: JSONArray?): List<Trailer> {
        if (movies == null) return emptyList()
        return movies.objects()
            .filterNot { EnglishMedia.looksForeign(it.optString("name")) }
            .sortedByDescending { it.optBoolean("highlight", false) }
            .mapNotNull { movie ->
                val mp4 = movie.optJSONObject("mp4")
                val trailer = Trailer(
                    title = movie.optStringOrNull("name") ?: "Trailer",
                    posterUri = movie.optStringOrNull("thumbnail")?.let(::https),
                    dashUrl = movie.optStringOrNull("dash_h264")?.let(::https),
                    hlsUrl = movie.optStringOrNull("hls_h264")?.let(::https),
                    mp4Url = (mp4?.optStringOrNull("max") ?: mp4?.optStringOrNull("480"))?.let(::https),
                )
                trailer.takeIf { it.dashUrl != null || it.hlsUrl != null || it.mp4Url != null }
            }
            .take(MAX_TRAILERS)
    }

    /** Apps only (no bundles or packages), as id and name. */
    fun parseSearch(json: String): List<TitleMatcher.Candidate> =
        JSONObject(json).optJSONArray("items")?.objects()
            ?.filter { it.optString("type", "app") == "app" }
            ?.mapNotNull { item ->
                val id = item.optLong("id", 0)
                val name = item.optStringOrNull("name")
                if (id > 0 && name != null) TitleMatcher.Candidate(id.toString(), name) else null
            }
            .orEmpty()

    fun parseAssets(json: String): SteamAssets? {
        val item = JSONObject(json).optJSONObject("response")?.optJSONArray("store_items")?.objects()?.firstOrNull()
            ?: return null
        val assets = item.optJSONObject("assets") ?: return null
        val files = assets.keys().asSequence()
            .filter { it != "asset_url_format" }
            .mapNotNull { key -> (assets.opt(key) as? String)?.let { key to it } }
            .toMap()
        return SteamAssets(assets.optStringOrNull("asset_url_format"), files)
    }

    fun stripHtml(html: String): String =
        Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
            .replace('\u00A0', ' ')
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\s*\n\s*"""), "\n")
            .trim()

    private fun https(url: String): String = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key, "").takeIf { it.isNotEmpty() }

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONArray.strings(): List<String> = (0 until length()).mapNotNull { i ->
    if (isNull(i)) null else optString(i, "").takeIf { it.isNotBlank() }
}
