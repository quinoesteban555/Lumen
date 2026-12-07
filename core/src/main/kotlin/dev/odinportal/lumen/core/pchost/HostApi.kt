package dev.odinportal.lumen.core.pchost

import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.GameIds
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.core.library.MoonlightSource
import dev.odinportal.lumen.core.steam.SteamClientApp
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

/**
 * What Sunshine, Apollo and their forks (Vibepollo) answer on `/serverinfo` (plain HTTP, no login) and the web UI's
 * `/api/apps` (HTTPS with the web page's login). NVIDIA GameStream is discontinued and not a target (docs/INTEGRATIONS.md).
 */
data class ServerInfo(val hostName: String, val uniqueId: String, val state: String?)

/**
 * One app on the host. [id] is the number Moonlight launches it by: Apollo-based hosts (Vibepollo) send it; Sunshine and
 * upstream Apollo don't (it hashes the app's image file), and the app is then launched by its name. [lumenSteamAppId] is
 * the marker Lumen writes on the apps it adds ([PcHostApi.MARKER]).
 */
data class HostApp(
    val name: String,
    val id: String?,
    val uuid: String?,
    val cmd: String?,
    val detached: List<String>,
    val remoteSession: Boolean,
    val lumenSteamAppId: Int?,
    /** The game file or executable of an app Lumen added from the PC's folders ([PcHostApi.FOLDER_MARKER]). */
    val lumenFolderPath: String? = null,
)

data class HostApps(val hostUuid: String?, val hostName: String?, val apps: List<HostApp>)

object PcHostApi {
    /** Sunshine's default HTTP port; the web UI is one above it (47990), whatever the base port. */
    const val DEFAULT_HTTP_PORT = 47989

    /** A key Lumen adds to the apps it creates: Sunshine and Apollo keep unknown keys as they are. */
    const val MARKER = "lumen-steam-appid"

    /** The key on apps Lumen added from the PC's folders: the game's path ([FolderToHost]). */
    const val FOLDER_MARKER = "lumen-folder-game"

    /** How far `/serverinfo` and `/api/apps` answers are read. */
    const val MAX_SERVERINFO_BYTES = 64 * 1024
    const val MAX_APPS_BYTES = 4 * 1024 * 1024

    private val TAG = Regex("<(hostname|uniqueid|state)>([^<]{0,256})</\\1>")

    /** Null when the answer isn't a Sunshine-style serverinfo (no uniqueid). */
    fun parseServerInfo(xml: String): ServerInfo? {
        val values = TAG.findAll(xml).associate { it.groupValues[1] to unescape(it.groupValues[2].trim()) }
        val uniqueId = values["uniqueid"]?.takeIf { it.isNotBlank() } ?: return null
        return ServerInfo(values["hostname"]?.takeIf { it.isNotBlank() } ?: "PC", uniqueId, values["state"])
    }

    /** Throws [IllegalArgumentException] when [json] isn't an app list. */
    fun parseApps(json: String): HostApps {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("The host's app list isn't JSON")
        }
        val list = root.optJSONArray("apps") ?: throw IllegalArgumentException("The host's answer has no app list")
        val apps = (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::parseApp) }
        return HostApps(root.optNonBlank("host_uuid"), root.optNonBlank("host_name"), apps)
    }

    private fun parseApp(app: JSONObject): HostApp? {
        val name = app.optString("name").trim().takeIf { it.isNotEmpty() } ?: return null
        // ids come as strings from Apollo-based hosts; a number is accepted too
        val id = app.opt("id")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.toIntOrNull() != null }
        val detached = when (val value = app.opt("detached")) {
            is JSONArray -> (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }
            is String -> listOf(value).filter(String::isNotBlank)
            else -> emptyList()
        }
        return HostApp(
            name = name,
            id = id,
            uuid = app.optNonBlank("uuid"),
            cmd = app.optNonBlank("cmd"),
            detached = detached,
            remoteSession = app.has("remote-session"),
            lumenSteamAppId = app.opt(MARKER)?.toString()?.trim()?.toIntOrNull()?.takeIf { it > 0 },
            lumenFolderPath = app.optNonBlank(FOLDER_MARKER),
        )
    }

    /**
     * The library entry of a host app, launched through Moonlight like a pinned app: by its id when the host says it, else
     * by its name (Moonlight looks it up in its own app list of the host).
     */
    fun game(hostUuid: String, hostName: String, app: HostApp): DiscoveredGame {
        val base = MoonlightSource.entry(hostUuid, hostName, app.id ?: "0", app.name, hdr = false)
        val extras = base.launchExtras.toMutableMap()
        if (app.id == null) extras.remove(Integrations.MOONLIGHT_EXTRA_APP_ID)
        extras[EXTRA_HOST] = hostUuid
        return base.copy(
            id = GameIds.moonlight(hostUuid, appKey(app)),
            artwork = if (app.id == null) base.artwork.copy(coverUri = null) else base.artwork,
            launchExtras = extras,
        )
    }

    /** Marks a library entry Lumen imported from a host (the host's uniqueid); pins and hand-added apps don't have it. */
    const val EXTRA_HOST = "lumen.pcHost"

    /** The id when known (so it is the same game as a Moonlight pin of the app), else one from its uuid or name. */
    fun appKey(app: HostApp): String = app.id ?: app.uuid?.let { "app-" + it.lowercase() } ?: ("name-" + shortHash(app.name))

    private fun shortHash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.lowercase().toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private fun JSONObject.optNonBlank(key: String): String? = if (has(key) && !isNull(key)) optString(key).trim().takeIf { it.isNotEmpty() } else null

    private fun unescape(text: String) = text
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}

/**
 * Which host apps aren't games: the desktop, power and remote-session apps hosts ship, launchers such as Steam Big
 * Picture and Playnite. They come in hidden (Settings > Hidden games shows them again); apps Lumen added never are.
 */
object HostAppRules {
    private val UTILITY_NAMES by lazy { BASE_NAMES + ADDED_IN_1 }
    private val BASE_NAMES = setOf(
        "desktop", "steam big picture", "big picture", "steam", "playnite", "playnite (fullscreen)", "playnite fullscreen",
        "sleep pc", "sleep", "shutdown pc", "shut down pc", "shutdown", "restart pc", "reboot pc", "restart", "hibernate",
        "hibernate pc", "lock pc", "log off", "sign out", "remote input", "remote monitor", "virtual desktop",
        "terminate", "input only", "launchbox", "launchbox big box", "big box", "gog galaxy", "epic games launcher",
    )

    /** Tools and store launchers a Playnite library brings along (user, 2026-12-07): rules version 1. */
    private val ADDED_IN_1 = setOf(
        "lossless scaling", "wallpaper engine", "riot games", "riot client", "battle.net", "ea app", "ubisoft connect",
        "xbox", "xbox app", "msi afterburner", "rivatuner statistics server", "discord",
    )

    /** Bumped with every name added, so apps already imported before a name was known are hidden once ([addedSince]). */
    const val VERSION = 1

    /** Whether [app] is a utility only by a name added after rules [version]: such apps hide once, even if seen before. */
    fun addedSince(version: Int, app: HostApp): Boolean =
        version < 1 && app.lumenSteamAppId == null && app.name.trim().lowercase() in ADDED_IN_1
    private val POWER_COMMAND = Regex("""(^|[\s\\/"])(shutdown(\.exe)?\s+/[srhl]|rundll32(\.exe)?\s+powrprof|psshutdown|systemctl\s+(suspend|poweroff|reboot)|pmset\s+sleepnow)""", RegexOption.IGNORE_CASE)

    fun isUtility(app: HostApp): Boolean {
        if (app.lumenSteamAppId != null) return false
        val name = app.name.trim().lowercase()
        if (name in UTILITY_NAMES) return true
        if (app.remoteSession) return true
        if (app.cmd != null && POWER_COMMAND.containsMatchIn(app.cmd)) return true
        if (app.detached.any { it.contains("steam://open/bigpicture", ignoreCase = true) }) return true
        return false
    }
}

/** Adding the games found in the PC's folders ([PcFolderScan]) to the host. */
object FolderToHost {
    /**
     * A detached app (the game keeps running if the stream ends, so nothing unsaved is lost), started from its folder,
     * with Lumen's marker; `index` -1 and no uuid: always a new app.
     */
    fun body(game: FolderGame): String = JSONObject()
        .put("name", game.name.replace(Regex("[\\u0000-\\u001f]"), "").trim().take(120))
        .put("detached", JSONArray().put(game.command))
        .put("working-dir", game.workingDir)
        .put("index", -1)
        .put(PcHostApi.FOLDER_MARKER, game.path)
        .toString()

    /** The found games to add: not on the host yet, and never added by Lumen before (one deleted there stays deleted). */
    fun plan(found: List<FolderGame>, apps: List<HostApp>, addedBefore: Set<String>): List<FolderGame> {
        val onHost = apps.mapNotNull { it.lumenFolderPath?.lowercase() }.toSet()
        val before = addedBefore.map { it.lowercase() }.toSet()
        return found.filter { it.path.lowercase() !in onHost && it.path.lowercase() !in before }
    }
}

/** One Steam game to add to the host. */
data class SteamAppToAdd(val appId: Int, val name: String)

/**
 * Adding the Steam games installed on the PC to the host (user, 2026-12-06: not every owned game is installed): installed
 * games ([SteamClientApp], from the PC's own Steam client) the host doesn't have yet. A game counts as there when an app
 * starts it (`steam://rungameid/<id>`), carries Lumen's marker for it, or has its name. Games Lumen added before are never
 * added again, even after the player deleted them on the host, unless Lumen itself removed them as uninstalled.
 */
object SteamToHost {
    const val MAX_PER_RUN = 200
    private val RUN_GAME_ID = Regex("""steam://rungameid/(\d+)""", RegexOption.IGNORE_CASE)

    /** Steamworks Common Redistributables, Steam Linux Runtimes, Proton versions, SteamVR and the Steamworks SDK redist. */
    private val NOT_GAMES = setOf(
        228980, 1070560, 1391110, 1628350, 250820, 1007, 1826330, 1161040,
        858280, 930400, 961940, 996510, 1054830, 1113280, 1245040, 1420170, 1493710, 1580130, 1887720, 2180100, 2348590, 2805730,
    )
    private val NOT_GAME_NAME = Regex("""^(proton\b|steam linux runtime|steamworks\b|steamvr\b)|redistributable""", RegexOption.IGNORE_CASE)

    fun plan(installed: List<SteamClientApp>, apps: List<HostApp>, addedBefore: Set<Int>): List<SteamAppToAdd> {
        val onHost = buildSet {
            apps.forEach { app ->
                app.lumenSteamAppId?.let(::add)
                (listOfNotNull(app.cmd) + app.detached).forEach { command ->
                    RUN_GAME_ID.findAll(command).forEach { match -> match.groupValues[1].toIntOrNull()?.let(::add) }
                }
            }
        }
        val names = apps.map { normalize(it.name) }.toSet()
        return installed
            .asSequence()
            .filter(::isGame)
            .filter { it.appId !in onHost && it.appId !in addedBefore && normalize(it.name.orEmpty()) !in names }
            .distinctBy { it.appId }
            .map { SteamAppToAdd(it.appId, cleanName(it.name.orEmpty())) }
            .sortedBy { it.name.lowercase() }
            .take(MAX_PER_RUN)
            .toList()
    }

    /**
     * A game, not a tool: Steam's type when it sends one ("game"), never a known runtime or redistributable, never a name
     * the host rules treat as a utility (Steam, Playnite…), and it must have a name to show.
     */
    fun isGame(app: SteamClientApp): Boolean {
        val name = app.name?.let(::cleanName).orEmpty()
        if (name.isEmpty() || normalize(name).isEmpty()) return false
        if (app.appType != null && app.appType != "game") return false
        if (app.appId in NOT_GAMES || NOT_GAME_NAME.containsMatchIn(name)) return false
        return !HostAppRules.isUtility(HostApp(name, null, null, null, emptyList(), remoteSession = false, lumenSteamAppId = null))
    }

    /**
     * Lumen's apps on the host whose game is no longer installed on the PC: only apps with Lumen's marker, only with a
     * uuid no other app shares (Apollo deletes by uuid), and nothing when the PC's list is empty (more likely a bad
     * answer than a PC with no games).
     */
    fun stale(installed: List<SteamClientApp>, apps: List<HostApp>): List<HostApp> {
        if (installed.isEmpty()) return emptyList()
        val installedIds = installed.map { it.appId }.toSet()
        val uuids = apps.mapNotNull { it.uuid }.groupingBy { it }.eachCount()
        return apps.filter { app ->
            val id = app.lumenSteamAppId
            id != null && id !in installedIds && app.uuid != null && uuids[app.uuid] == 1
        }
    }

    /**
     * The new app: a detached `steam://rungameid/<id>` (Sunshine's own Steam example for Windows; Steam starts the game
     * and the stream stays until the player quits). `index` -1 and no uuid: always a new app, never one that exists.
     */
    fun body(game: SteamAppToAdd): String = JSONObject()
        .put("name", game.name)
        .put("detached", JSONArray().put("steam://rungameid/${game.appId}"))
        .put("index", -1)
        .put(PcHostApi.MARKER, game.appId.toString())
        .toString()

    private fun cleanName(name: String) = name.replace(Regex("[\\u0000-\\u001f]"), "").replace(Regex("[™®©]"), "").trim().take(120)

    private fun normalize(name: String) = cleanName(name).lowercase().replace(Regex("[^a-z0-9]+"), "")
}
