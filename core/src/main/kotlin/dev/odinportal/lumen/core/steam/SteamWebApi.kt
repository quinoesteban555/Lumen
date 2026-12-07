package dev.odinportal.lumen.core.steam

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Base64

/** A Steam call failed. The message is meant for the user and names the HTTP status and eresult; it never holds a token. */
class SteamApiException(message: String, val status: Int? = null, val eresult: Int? = null) : IOException(message) {
    val isUnauthorized: Boolean get() = status == 401 || status == 403 || eresult == EResult.ACCESS_DENIED
}

object EResult {
    const val OK = 1
    const val FILE_NOT_FOUND = 9
    const val ACCESS_DENIED = 15
    const val LIMIT_EXCEEDED = 25
    const val EXPIRED = 27
    const val RATE_LIMIT_EXCEEDED = 84
}

class QrChallenge(val clientId: String, val requestId: String, val challengeUrl: String, val intervalMillis: Long)

/** What Steam handed over after the user approved the QR sign-in. [toString] never prints the tokens. */
class SteamLogin(val refreshToken: String, val accessToken: String?, val accountName: String?, val steamId: String) {
    override fun toString(): String = "SteamLogin(steamId=$steamId, accountName=$accountName)"
}

sealed interface PollResult {
    /**
     * Still waiting for the phone. [newChallengeUrl] is set when Steam rotated the QR code; [scanned] once the phone has
     * scanned it (Steam's `had_remote_interaction`) and the player is being asked to approve.
     */
    class Waiting(val newChallengeUrl: String?, val scanned: Boolean = false) : PollResult
    class Approved(val login: SteamLogin) : PollResult
    data object Expired : PollResult
}

data class OwnedSteamGame(val appId: Int, val name: String, val playtimeForeverMinutes: Int, val lastPlayedEpochSeconds: Long)

/**
 * One achievement of a game as Steam describes it for everyone; [percent] is the share of players who have it. [points]
 * is RetroAchievements' value for it (null for Steam, which has none).
 */
data class SteamAchievementInfo(
    val apiName: String,
    val name: String,
    val description: String,
    val iconUrl: String?,
    val iconGrayUrl: String?,
    val hidden: Boolean,
    val percent: Double?,
    val points: Int? = null,
)

/**
 * The player's unlocked achievements of one game, by icon file and by name, or by API name with when each was unlocked
 * ([unlockTimes], epoch seconds; only from the Web API key's call).
 */
class UnlockedAchievements(
    private val icons: Set<String>,
    private val names: Set<String>,
    private val unlockTimes: Map<String, Long> = emptyMap(),
) {
    fun matches(info: SteamAchievementInfo): Boolean =
        info.apiName in unlockTimes || info.iconUrl?.substringAfterLast('/')?.let { it in icons } == true || info.name in names

    /** When [info] was unlocked, or 0 when Steam didn't say. */
    fun unlockedAt(info: SteamAchievementInfo): Long = unlockTimes[info.apiName] ?: 0L

    val count: Int get() = maxOf(icons.size, names.size, unlockTimes.size)
}

/** What the player is told when Steam won't give their own data; each is a whole sentence the screens show as it is. */
object SteamPlayerErrors {
    const val PRIVATE_PROFILE = "Your Steam game details are private. Make them public in Steam's privacy settings."
    const val SIGN_IN_AGAIN = "Sign in to Steam again to keep achievements up to date."
    const val KEY_REJECTED = "Steam didn't accept your Web API key. Check it in Settings."
    const val RENEWAL_PAUSED = "Steam is limiting sign-in renewals. Lumen tries again later."

    private val WHOLE = setOf(PRIVATE_PROFILE, SIGN_IN_AGAIN, KEY_REJECTED, RENEWAL_PAUSED)

    /** The line a screen shows for [error]: one of the sentences above as it is, anything else after a short lead-in. */
    fun line(error: String): String = if (error in WHOLE) error else "Your unlocks couldn't be read: $error"

    /** The notice before the sign-in runs out at [atMillis], e.g. "Sign in to Steam again by 3 June 2027 to keep achievements up to date." */
    fun signInBy(atMillis: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val date = java.time.Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate()
        val text = java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH).format(date)
        return "Sign in to Steam again by $text to keep achievements up to date."
    }
}

/** Decodes the claims Lumen needs from Steam's JWT tokens. The signature is not checked; the token is only ever sent back to Steam. */
object SteamJwt {
    class Claims(val subject: String?, val expiresAtSeconds: Long?)

    private val STEAM_ID = Regex("\\d{17}")

    fun claims(token: String): Claims? {
        val parts = token.split('.')
        if (parts.size != 3 || parts[1].isEmpty()) return null
        return try {
            val payload = JSONObject(String(Base64.getUrlDecoder().decode(parts[1].trimEnd('=')), Charsets.UTF_8))
            Claims(
                subject = payload.optString("sub").takeIf { it.isNotEmpty() },
                expiresAtSeconds = payload.optLong("exp", 0L).takeIf { it > 0L },
            )
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    /** The SteamID64 in the `sub` claim, or null when it is missing or not 17 digits. */
    fun steamId(token: String): String? = claims(token)?.subject?.takeIf { STEAM_ID.matches(it) }

    fun expiresAtMillis(token: String): Long? = claims(token)?.expiresAtSeconds?.let { it * 1000 }
}

/** Steam's account endpoints (keyless, or with the player's own Web API key) and their parsers. Every answer is untrusted: ids, URLs and names are validated. */
object SteamWebApi {
    const val HOST = "api.steampowered.com"
    private const val BASE = "https://$HOST"
    const val BEGIN_QR_URL = "$BASE/IAuthenticationService/BeginAuthSessionViaQR/v1/"
    const val POLL_URL = "$BASE/IAuthenticationService/PollAuthSessionStatus/v1/"
    private const val OWNED_GAMES_URL = "$BASE/IPlayerService/GetOwnedGames/v1/"
    private const val FAMILY_GROUP_URL = "$BASE/IFamilyGroupsService/GetFamilyGroupForUser/v1/"
    private const val SHARED_LIBRARY_URL = "$BASE/IFamilyGroupsService/GetSharedLibraryApps/v1/"
    private val FAMILY_GROUP_ID = Regex("\\d{1,20}")
    private const val GAME_ACHIEVEMENTS_URL = "$BASE/IPlayerService/GetGameAchievements/v1/"
    private const val TOP_ACHIEVEMENTS_URL = "$BASE/IPlayerService/GetTopAchievementsForGames/v1/"
    private const val PLAYER_ACHIEVEMENTS_URL = "$BASE/ISteamUserStats/GetPlayerAchievements/v1/"
    private const val ACHIEVEMENT_ICON_BASE = "https://cdn.akamai.steamstatic.com/steamcommunity/public/images/apps/"
    private const val MAX_ACHIEVEMENTS = 5_000
    private const val MAX_DESCRIPTION_LENGTH = 400
    private val ICON_FILE = Regex("^[0-9a-f]{40}\\.(jpg|png)$")

    const val PLATFORM_WEB_BROWSER = "2"
    private const val CHALLENGE_HOST = "s.team"
    private const val DEFAULT_INTERVAL_S = 5.0
    private const val MIN_INTERVAL_S = 1.0
    private const val MAX_INTERVAL_S = 30.0
    private const val MAX_ID_LENGTH = 512
    private const val MAX_TOKEN_LENGTH = 8192
    private const val MAX_URL_LENGTH = 256
    const val MAX_NAME_LENGTH = 200
    private const val MAX_ACCOUNT_NAME_LENGTH = 64
    const val MAX_GAMES = 50_000
    private val CLIENT_ID = Regex("\\d{1,20}")

    fun beginQrFields(deviceName: String) = mapOf(
        "device_friendly_name" to deviceName,
        "platform_type" to PLATFORM_WEB_BROWSER,
    )

    fun pollFields(challenge: QrChallenge) = mapOf("client_id" to challenge.clientId, "request_id" to challenge.requestId)

    fun ownedGamesUrl(accessToken: String, steamId: String): String =
        "$OWNED_GAMES_URL?access_token=${encode(accessToken)}&steamid=${encode(steamId)}" +
            "&include_appinfo=1&include_played_free_games=1"

    /**
     * The player's Steam Family (SteamDatabase/Protobufs `webui/service_familygroups.proto`, 2026-12-06): its id, or null
     * when the player is in none.
     */
    fun familyGroupUrl(accessToken: String, steamId: String): String =
        "$FAMILY_GROUP_URL?access_token=${encode(accessToken)}&steamid=${encode(steamId)}"

    fun parseFamilyGroup(response: SteamHttpResponse): String? {
        val body = requireOk(response, "Steam didn't send your family")
        if (body.optBoolean("is_not_member_of_any_group", false)) return null
        return body.optString("family_groupid").takeIf { FAMILY_GROUP_ID.matches(it) && it != "0" }
    }

    /** The games the family shares with the player (its own left out), shareable ones only. */
    fun sharedLibraryUrl(accessToken: String, familyGroupId: String, steamId: String): String =
        "$SHARED_LIBRARY_URL?access_token=${encode(accessToken)}&family_groupid=${encode(familyGroupId)}" +
            "&include_own=false&include_excluded=false&include_non_games=false&language=english&steamid=${encode(steamId)}"

    /** The family's shared games as [OwnedSteamGame]s (no playtime: it is the owner's library). */
    fun parseSharedLibrary(response: SteamHttpResponse): List<OwnedSteamGame> {
        val body = requireOk(response, "Steam didn't send your family's games")
        val apps = body.optJSONArray("apps") ?: return emptyList()
        val byAppId = LinkedHashMap<Int, OwnedSteamGame>()
        for (i in 0 until minOf(apps.length(), MAX_GAMES)) {
            val app = apps.optJSONObject(i) ?: continue
            val appId = app.optLong("appid", 0L)
            if (appId !in 1..Int.MAX_VALUE) continue
            // 0: shareable; anything else Steam won't let the player play from the family
            if (app.optInt("exclude_reason", 0) != 0) continue
            val name = cleanText(app.optString("name"), MAX_NAME_LENGTH).ifEmpty { continue }
            byAppId.putIfAbsent(appId.toInt(), OwnedSteamGame(appId.toInt(), name, 0, 0L))
        }
        return byAppId.values.toList()
    }

    /** The owned games with the player's own Web API [key] instead of the sign-in's token. */
    fun ownedGamesKeyUrl(key: String, steamId: String): String =
        "$OWNED_GAMES_URL?key=${encode(key)}&steamid=${encode(steamId)}" +
            "&include_appinfo=1&include_played_free_games=1"

    /** Every achievement of [appId] with its icons and how rare it is; works without signing in. */
    fun gameAchievementsUrl(appId: Int): String = "$GAME_ACHIEVEMENTS_URL?appid=$appId&language=english"

    fun parseGameAchievements(appId: Int, response: SteamHttpResponse): List<SteamAchievementInfo> {
        val body = requireOk(response, "Steam didn't send the achievements")
        val list = body.optJSONArray("achievements") ?: return emptyList()
        return (0 until minOf(list.length(), MAX_ACHIEVEMENTS)).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            val apiName = item.optString("internal_name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            fun icon(key: String) = item.optString(key).takeIf { it.matches(ICON_FILE) }?.let { "$ACHIEVEMENT_ICON_BASE$appId/$it" }
            SteamAchievementInfo(
                apiName = apiName,
                name = cleanText(item.optString("localized_name"), MAX_NAME_LENGTH).ifEmpty { apiName },
                description = cleanText(item.optString("localized_desc"), MAX_DESCRIPTION_LENGTH),
                iconUrl = icon("icon"),
                iconGrayUrl = icon("icon_gray"),
                hidden = item.optBoolean("hidden", false),
                percent = item.optString("player_percent_unlocked").toDoubleOrNull()?.takeIf { it in 0.0..100.0 },
            )
        }
    }

    /**
     * The achievements the player has unlocked in [appId]: IPlayerService's "top achievements" with the cap raised past
     * any game's count. It takes the signed-in access token (ISteamUserStats/GetPlayerAchievements wants a developer key).
     */
    fun unlockedAchievementsUrl(accessToken: String, steamId: String, appId: Int): String =
        "$TOP_ACHIEVEMENTS_URL?access_token=${encode(accessToken)}&steamid=${encode(steamId)}&language=english" +
            "&max_achievements=$MAX_ACHIEVEMENTS&appids%5B0%5D=$appId"

    /** The player's achievements in [appId] with when each was unlocked; takes the player's own Web API [key]. */
    fun playerAchievementsUrl(key: String, steamId: String, appId: Int): String =
        "$PLAYER_ACHIEVEMENTS_URL?key=${encode(key)}&steamid=${encode(steamId)}&appid=$appId&l=english"

    /**
     * GetPlayerAchievements' answer: `playerstats` with `success`, and `achievements` of `apiname` / `achieved` /
     * `unlocktime`. A private profile comes back as `success: false` with "Profile is not public" (HTTP 403); a refused
     * key as a bare 401/403.
     */
    fun parsePlayerAchievements(response: SteamHttpResponse): UnlockedAchievements {
        val stats = try {
            JSONObject(response.body).optJSONObject("playerstats")
        } catch (_: JSONException) {
            null
        }
        if (stats == null || !stats.optBoolean("success", false)) {
            val error = stats?.optString("error").orEmpty()
            throw when {
                error.contains("not public", ignoreCase = true) ->
                    SteamApiException(SteamPlayerErrors.PRIVATE_PROFILE, response.status, response.eresult)
                stats == null && (response.status == 401 || response.status == 403) ->
                    SteamApiException(SteamPlayerErrors.KEY_REJECTED, response.status, response.eresult)
                else -> SteamApiException("Steam didn't send your achievements: ${describe(response)}", response.status, response.eresult)
            }
        }
        val times = HashMap<String, Long>()
        val list = stats.optJSONArray("achievements")
        if (list != null) {
            for (i in 0 until minOf(list.length(), MAX_ACHIEVEMENTS)) {
                val item = list.optJSONObject(i) ?: continue
                if (item.optInt("achieved", 0) != 1) continue
                val apiName = item.optString("apiname")
                    .takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH && it.none(Char::isISOControl) } ?: continue
                times[apiName] = item.optLong("unlocktime", 0L).coerceAtLeast(0L)
            }
        }
        return UnlockedAchievements(emptySet(), emptySet(), times)
    }

    /** The unlocked ones, known by their icon (unique per achievement) and their name. */
    fun parseUnlockedAchievements(appId: Int, response: SteamHttpResponse): UnlockedAchievements {
        val body = requireOk(response, "Steam didn't send your achievements")
        val games = body.optJSONArray("games") ?: return UnlockedAchievements(emptySet(), emptySet())
        val icons = HashSet<String>()
        val names = HashSet<String>()
        for (g in 0 until games.length()) {
            val game = games.optJSONObject(g) ?: continue
            if (game.optInt("appid") != appId) continue
            val list = game.optJSONArray("achievements") ?: continue
            for (i in 0 until minOf(list.length(), MAX_ACHIEVEMENTS)) {
                val item = list.optJSONObject(i) ?: continue
                item.optString("icon").takeIf { it.matches(ICON_FILE) }?.let(icons::add)
                cleanText(item.optString("name"), MAX_NAME_LENGTH).takeIf { it.isNotEmpty() }?.let(names::add)
            }
        }
        return UnlockedAchievements(icons, names)
    }

    fun describe(response: SteamHttpResponse): String =
        "HTTP ${response.status}" + (response.eresult?.let { " (eresult $it)" } ?: "")

    fun parseBeginQr(response: SteamHttpResponse): QrChallenge {
        val body = requireOk(response, "Steam didn't start a sign-in")
        val clientId = body.optString("client_id")
        val requestId = body.optString("request_id")
        val challengeUrl = body.optString("challenge_url")
        if (!CLIENT_ID.matches(clientId) || requestId.isEmpty() || requestId.length > MAX_ID_LENGTH || !isChallengeUrl(challengeUrl)) {
            throw SteamApiException("Steam's sign-in answer was incomplete (${describe(response)})", response.status, response.eresult)
        }
        val interval = body.optDouble("interval", DEFAULT_INTERVAL_S).takeUnless { it.isNaN() } ?: DEFAULT_INTERVAL_S
        return QrChallenge(clientId, requestId, challengeUrl, (interval.coerceIn(MIN_INTERVAL_S, MAX_INTERVAL_S) * 1000).toLong())
    }

    fun parsePoll(response: SteamHttpResponse): PollResult {
        if (response.eresult == EResult.FILE_NOT_FOUND || response.eresult == EResult.EXPIRED) return PollResult.Expired
        val body = requireOk(response, "Steam stopped the sign-in")
        val refreshToken = body.optString("refresh_token")
        if (refreshToken.isEmpty()) {
            val rotated = body.optString("new_challenge_url").takeIf { it.isNotEmpty() }
            if (rotated != null && !isChallengeUrl(rotated)) {
                throw SteamApiException("Steam sent a QR code Lumen won't show (${describe(response)})", response.status, response.eresult)
            }
            return PollResult.Waiting(rotated, scanned = body.optBoolean("had_remote_interaction", false))
        }
        val accessToken = body.optString("access_token").takeIf { it.isNotEmpty() }
        if (!isToken(refreshToken) || (accessToken != null && !isToken(accessToken))) {
            throw SteamApiException("Steam approved the sign-in, but its tokens look wrong (${describe(response)})", response.status, response.eresult)
        }
        val steamId = accessToken?.let(SteamJwt::steamId) ?: SteamJwt.steamId(refreshToken)
            ?: throw SteamApiException("Steam approved the sign-in, but its answer had no SteamID (${describe(response)})", response.status, response.eresult)
        val accountName = cleanText(body.optString("account_name"), MAX_ACCOUNT_NAME_LENGTH).takeIf { it.isNotEmpty() }
        return PollResult.Approved(SteamLogin(refreshToken, accessToken, accountName, steamId))
    }

    /**
     * The owned games. With a Web API key ([keyed]) a refused key is a bare 401/403 and a private profile an empty
     * `response`, each told apart from other failures.
     */
    fun parseOwnedGames(response: SteamHttpResponse, keyed: Boolean = false): List<OwnedSteamGame> {
        if (keyed && (response.status == 401 || response.status == 403)) {
            throw SteamApiException(SteamPlayerErrors.KEY_REJECTED, response.status, response.eresult)
        }
        val body = requireOk(response, "Steam didn't send your games")
        val games = body.optJSONArray("games")
        if (games == null) {
            if (body.has("game_count") && body.optInt("game_count", -1) == 0) return emptyList()
            if (keyed && body.length() == 0) throw SteamApiException(SteamPlayerErrors.PRIVATE_PROFILE, response.status, response.eresult)
            throw SteamApiException("Steam sent no games list (${describe(response)})", response.status, response.eresult)
        }
        val byAppId = LinkedHashMap<Int, OwnedSteamGame>()
        for (i in 0 until minOf(games.length(), MAX_GAMES)) {
            val game = games.optJSONObject(i) ?: continue
            val appId = game.optLong("appid", 0L)
            if (appId !in 1..Int.MAX_VALUE) continue
            val name = cleanText(game.optString("name"), MAX_NAME_LENGTH).ifEmpty { "Steam app $appId" }
            byAppId.putIfAbsent(
                appId.toInt(),
                OwnedSteamGame(
                    appId = appId.toInt(),
                    name = name,
                    playtimeForeverMinutes = game.optLong("playtime_forever", 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                    lastPlayedEpochSeconds = game.optLong("rtime_last_played", 0L).coerceAtLeast(0L),
                ),
            )
        }
        return byAppId.values.toList()
    }

    /** Trims, drops control characters and caps the length of a name Steam sent. */
    fun cleanText(text: String, maxLength: Int): String =
        text.filterNot { it.isISOControl() }.trim().take(maxLength).trim()

    private fun requireOk(response: SteamHttpResponse, failure: String): JSONObject {
        val eresult = response.eresult
        if (response.status !in 200..299 || (eresult != null && eresult != EResult.OK)) {
            throw SteamApiException("$failure: ${describe(response)}", response.status, eresult)
        }
        return try {
            JSONObject(response.body).optJSONObject("response")
        } catch (_: JSONException) {
            null
        } ?: throw SteamApiException("$failure: Steam's answer couldn't be read (${describe(response)})", response.status, eresult)
    }

    private fun isChallengeUrl(url: String): Boolean {
        if (url.isEmpty() || url.length > MAX_URL_LENGTH) return false
        val uri = try {
            URI(url)
        } catch (_: java.net.URISyntaxException) {
            return false
        }
        return uri.scheme == "https" && uri.host == CHALLENGE_HOST && uri.userInfo == null
    }

    internal fun isToken(token: String): Boolean =
        token.length in 1..MAX_TOKEN_LENGTH && token.count { it == '.' } == 2 && token.all { it.isLetterOrDigit() || it in "-_.=" }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

/** Steam's account calls over [http]; each returns the parsed answer or throws [SteamApiException] / [IOException]. */
class SteamClient(private val http: SteamHttp) {
    suspend fun beginQr(deviceName: String): QrChallenge =
        SteamWebApi.parseBeginQr(http.postForm(SteamWebApi.BEGIN_QR_URL, SteamWebApi.beginQrFields(deviceName)))

    suspend fun poll(challenge: QrChallenge): PollResult =
        SteamWebApi.parsePoll(http.postForm(SteamWebApi.POLL_URL, SteamWebApi.pollFields(challenge)))

    suspend fun gameAchievements(appId: Int): List<SteamAchievementInfo> =
        SteamWebApi.parseGameAchievements(appId, http.get(SteamWebApi.gameAchievementsUrl(appId)))

    suspend fun unlockedAchievements(accessToken: String, steamId: String, appId: Int): UnlockedAchievements =
        SteamWebApi.parseUnlockedAchievements(appId, http.get(SteamWebApi.unlockedAchievementsUrl(accessToken, steamId, appId)))

    /**
     * A fresh Web API access token for [steamId] out of the [refreshToken], through Steam's browser sign-in (see
     * [SteamWebLogin]): finalizelogin, the store's transfer, then ajaxgetasyncconfig's `webapi_token`, or the JWT of the
     * store's `steamLoginSecure` cookie when that page doesn't answer one. Steam's refusal or rate limit is thrown as
     * [SteamApiException] with its status and eresult; a transfer that fails is tried [SteamWebLogin.TRANSFER_ATTEMPTS] times.
     */
    suspend fun webAccessToken(refreshToken: String, steamId: String, pause: suspend (Long) -> Unit): String {
        val sessionId = SteamWebLogin.newSessionId()
        val finalized = http.browser(SteamWebLogin.FINALIZE_URL, SteamWebLogin.finalizeFields(refreshToken, sessionId), emptyMap())
        val transfer = SteamWebLogin.pickTransfer(SteamWebLogin.parseFinalize(finalized, steamId))
            ?: throw SteamApiException("Steam's sign-in answer had no store transfer (${SteamWebApi.describe(finalized)})", finalized.status, finalized.eresult)
        var secure: SteamWebLogin.LoginSecure? = null
        var failure: java.io.IOException? = null
        for (attempt in 1..SteamWebLogin.TRANSFER_ATTEMPTS) {
            if (attempt > 1) pause(SteamWebLogin.TRANSFER_RETRY_MS)
            val answer = try {
                http.browser(transfer.url, SteamWebLogin.transferFields(transfer, steamId), emptyMap())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                failure = e
                continue
            }
            if (SteamWebLogin.isRateLimited(answer.status, answer.eresult)) {
                throw SteamApiException("Steam is limiting sign-ins: ${SteamWebApi.describe(answer)}", answer.status, answer.eresult)
            }
            secure = SteamWebLogin.loginSecure(answer, steamId)
            if (secure != null) break
            failure = SteamApiException("Steam didn't finish the browser sign-in: ${SteamWebApi.describe(answer)}", answer.status, answer.eresult)
        }
        val cookie = secure ?: throw (failure ?: SteamApiException("Steam didn't finish the browser sign-in"))
        if (java.net.URI(transfer.url).host != SteamWebLogin.STORE_HOST) return cookie.jwt
        val webToken = try {
            val config = http.browser(
                SteamWebLogin.ASYNC_CONFIG_URL,
                null,
                mapOf(SteamWebLogin.LOGIN_SECURE_COOKIE to cookie.cookie, SteamWebLogin.SESSION_ID_COOKIE to sessionId),
            )
            SteamWebLogin.parseAsyncConfig(config, steamId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            null
        }
        return webToken ?: cookie.jwt
    }

    suspend fun ownedGames(accessToken: String, steamId: String): List<OwnedSteamGame> =
        SteamWebApi.parseOwnedGames(http.get(SteamWebApi.ownedGamesUrl(accessToken, steamId)))

    /** The games the player's Steam Family shares with them; empty when they are in no family. */
    suspend fun familyGames(accessToken: String, steamId: String): List<OwnedSteamGame> {
        val group = SteamWebApi.parseFamilyGroup(http.get(SteamWebApi.familyGroupUrl(accessToken, steamId))) ?: return emptyList()
        return SteamWebApi.parseSharedLibrary(http.get(SteamWebApi.sharedLibraryUrl(accessToken, group, steamId)))
    }

    /** The account's Steam clients signed in now ([SteamClientComm]). */
    suspend fun clientSessions(accessToken: String): List<SteamClientSession> =
        SteamClientComm.parseSessions(http.get(SteamClientComm.logonInfoUrl(accessToken)))

    /** The apps installed on the Steam client [instanceId] ([SteamClientComm]). */
    suspend fun clientApps(accessToken: String, instanceId: String): List<SteamClientApp> =
        SteamClientComm.parseApps(http.get(SteamClientComm.appListUrl(accessToken, instanceId)))

    /** The owned games with the player's own Web API [key]. */
    suspend fun ownedGamesWithKey(key: String, steamId: String): List<OwnedSteamGame> =
        SteamWebApi.parseOwnedGames(http.get(SteamWebApi.ownedGamesKeyUrl(key, steamId)), keyed = true)

    /** The player's unlocks in [appId] with the player's own Web API [key], with when each was unlocked. */
    suspend fun playerAchievements(key: String, steamId: String, appId: Int): UnlockedAchievements =
        SteamWebApi.parsePlayerAchievements(http.get(SteamWebApi.playerAchievementsUrl(key, steamId, appId)))
}
