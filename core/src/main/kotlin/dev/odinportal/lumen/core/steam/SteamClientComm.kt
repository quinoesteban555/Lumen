package dev.odinportal.lumen.core.steam

import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder

/** A Steam client the account is signed in to right now (Steam's `GetAllClientLogonInfo`). */
data class SteamClientSession(val instanceId: String, val machineName: String?, val osType: Int?, val osName: String?)

/** One app on a Steam client (Steam's `GetClientAppList`). [installed] is null when Steam's answer doesn't say. */
data class SteamClientApp(val appId: Int, val name: String?, val appType: String?, val installed: Boolean?, val uninstalling: Boolean = false)

/** What is installed on the Steam client of a PC host. */
sealed interface PcSteamApps {
    data object SignedOut : PcSteamApps

    /** No Steam client of the PC was found or it didn't answer; [reason] when it isn't simply that (null: Steam isn't open there). */
    data class Unavailable(val reason: String? = null) : PcSteamApps

    /** [apps]: everything installed on the client, names filled in from the owned games where Steam sent none. */
    data class Found(val machineName: String?, val apps: List<SteamClientApp>) : PcSteamApps
}

/**
 * Steam's client-comm Web API, which the Steam mobile app uses for Remote Downloads: the account's signed-in Steam clients
 * and the apps installed on one of them.
 *
 * Verified (SteamDatabase/Protobufs `webui/service_clientcomm.proto`, steamapi.xpaw.me/IClientCommService, 2026-12-06):
 * the method names, the request fields (`fields` "all|media|tools|games", `filters` "none|changing|installed",
 * `client_instanceid`, `language`) and the response field names and types used below. A Steam forum thread (2024) shows
 * `GetClientAppList` answering with an `access_token`.
 *
 * Assumed, not tested live: that `GetAllClientLogonInfo` accepts the sign-in's access token too, that only clients online
 * now are listed, that both answer GET with plain query parameters as JSON in `{"response":{...}}` (as Steam's other
 * service methods do), that uint64s may come as strings, and that `false` booleans may be left out. Parsing is defensive
 * for all of these.
 */
object SteamClientComm {
    private const val BASE = "https://${SteamWebApi.HOST}/IClientCommService"
    const val LOGON_INFO_URL = "$BASE/GetAllClientLogonInfo/v1/"
    const val APP_LIST_URL = "$BASE/GetClientAppList/v1/"
    private const val MAX_SESSIONS = 64
    private const val MAX_APPS = 50_000
    private const val MAX_TYPE_LENGTH = 32
    private val INSTANCE_ID = Regex("\\d{1,20}")

    fun logonInfoUrl(accessToken: String): String = "$LOGON_INFO_URL?access_token=${encode(accessToken)}"

    /** Every installed app of the client (types filtered by the caller), English names. */
    fun appListUrl(accessToken: String, instanceId: String): String {
        require(INSTANCE_ID.matches(instanceId)) { "Not a client instance id" }
        return "$APP_LIST_URL?access_token=${encode(accessToken)}&client_instanceid=$instanceId&fields=all&filters=installed&language=english"
    }

    fun parseSessions(response: SteamHttpResponse): List<SteamClientSession> {
        val body = requireOk(response, "Steam didn't list your Steam clients")
        val sessions = body.optJSONArray("sessions") ?: return emptyList()
        return (0 until minOf(sessions.length(), MAX_SESSIONS)).mapNotNull { i ->
            val session = sessions.optJSONObject(i) ?: return@mapNotNull null
            val id = session.opt("client_instanceid")?.toString()?.trim()?.takeIf { INSTANCE_ID.matches(it) && it.trimStart('0').isNotEmpty() }
                ?: return@mapNotNull null
            SteamClientSession(
                instanceId = id,
                machineName = text(session, "machine_name", SteamWebApi.MAX_NAME_LENGTH),
                osType = if (session.has("os_type")) session.opt("os_type")?.toString()?.trim()?.toIntOrNull() else null,
                osName = text(session, "os_name", SteamWebApi.MAX_NAME_LENGTH),
            )
        }.distinctBy { it.instanceId }
    }

    /**
     * The installed apps. With `filters=installed` Steam should send only those; when any app carries an explicit
     * `installed`, an app without it counts as not installed (protobuf JSON leaves `false` out), and apps being
     * uninstalled never count.
     */
    fun parseApps(response: SteamHttpResponse): List<SteamClientApp> {
        val body = requireOk(response, "Steam didn't list the PC's games")
        val list = body.optJSONArray("apps") ?: return emptyList()
        val apps = (0 until minOf(list.length(), MAX_APPS)).mapNotNull { i ->
            val app = list.optJSONObject(i) ?: return@mapNotNull null
            val appId = app.opt("appid")?.toString()?.trim()?.toLongOrNull()?.takeIf { it in 1..Int.MAX_VALUE } ?: return@mapNotNull null
            SteamClientApp(
                appId = appId.toInt(),
                name = text(app, "app", SteamWebApi.MAX_NAME_LENGTH),
                appType = text(app, "app_type", MAX_TYPE_LENGTH)?.lowercase(),
                installed = if (app.has("installed")) bool(app.opt("installed")) else null,
                uninstalling = bool(app.opt("uninstalling")) == true,
            )
        }
        val flagged = apps.any { it.installed != null }
        return apps.filter { !it.uninstalling && (if (flagged) it.installed == true else true) }.distinctBy { it.appId }
    }

    /**
     * The Steam client of the PC called [hostName]: the one whose machine name matches it (case and domain ignored), else
     * the only desktop client online, else none (several desktops and none by that name: Lumen won't guess).
     */
    fun pickClient(sessions: List<SteamClientSession>, hostName: String): SteamClientSession? {
        val wanted = machineKey(hostName)
        if (wanted.isNotEmpty()) sessions.firstOrNull { machineKey(it.machineName.orEmpty()) == wanted }?.let { return it }
        return sessions.filter { isDesktop(it.osType) }.singleOrNull()
    }

    /**
     * Steam's EOSType (SteamKit2's enum): 0 and up Windows, about -80 to -102 macOS, about -182 to -203 Linux; mobile, web
     * and consoles are -300 and below; -1 is unknown.
     */
    fun isDesktop(osType: Int?): Boolean = osType != null && (osType >= 0 || osType in -299..-2)

    private fun machineKey(name: String) = name.trim().substringBefore('.').lowercase()

    private fun bool(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> when (value.trim().lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
        else -> null
    }

    private fun text(json: JSONObject, key: String, max: Int): String? =
        if (json.has(key) && !json.isNull(key)) SteamWebApi.cleanText(json.optString(key), max).takeIf { it.isNotEmpty() } else null

    private fun requireOk(response: SteamHttpResponse, failure: String): JSONObject {
        val eresult = response.eresult
        if (response.status !in 200..299 || (eresult != null && eresult != EResult.OK)) {
            throw SteamApiException("$failure: ${SteamWebApi.describe(response)}", response.status, eresult)
        }
        return try {
            JSONObject(response.body).optJSONObject("response")
        } catch (_: JSONException) {
            null
        } ?: throw SteamApiException("$failure: Steam's answer couldn't be read (${SteamWebApi.describe(response)})", response.status, eresult)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
