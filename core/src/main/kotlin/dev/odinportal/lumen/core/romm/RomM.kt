package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.EmuSystem
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameArtwork
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.SecretCipher
import dev.odinportal.lumen.core.metadata.UrlConnectionHttp
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.security.GeneralSecurityException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A RomM server (rommapp/romm, self-hosted ROM library; players on Reddit, 2026-12-07): its address, a user and their
 * password, or a client API token (`rmm_...`) in place of the password with no user. Turned off ([enabled] false), the
 * login stays but Lumen leaves the server alone.
 */
data class RomMConfig(val address: String, val username: String, val secret: String, val enabled: Boolean = true) {
    override fun toString(): String = "RomMConfig($address, user=${username.isNotBlank()}, enabled=$enabled)"
}

data class RomMPlatform(val id: Int, val slug: String, val fsSlug: String, val name: String, val igdbSlug: String?, val romCount: Int)

data class RomMRom(
    val id: Int,
    val name: String,
    val fileName: String,
    val sizeBytes: Long,
    val platformId: Int,
    val multipleFiles: Boolean,
    val coverPath: String?,
    val info: RomMInfo = RomMInfo(),
)

/**
 * What the server already knows of a game (matched there to IGDB, ScreenScraper and the like), so Lumen doesn't look it
 * up again. Images are [RomMApi.SERVER_IMAGE] paths on the server, or https addresses on a host Lumen may reach.
 */
data class RomMInfo(
    val description: String? = null,
    val developer: String? = null,
    val publisher: String? = null,
    /** "MMM d, yyyy", like IGDB's. */
    val releaseDate: String? = null,
    val genres: List<String> = emptyList(),
    val covers: List<String> = emptyList(),
    val screenshots: List<String> = emptyList(),
    val youtubeId: String? = null,
)

/** Why the server couldn't be used, for the player. */
class RomMException(message: String) : IOException(message)

/** A BIOS or firmware file on the server for [platformId] (`GET /api/firmware`); [md5] null when it has none. */
data class RomMFirmware(val id: Int, val fileName: String, val sizeBytes: Long, val md5: String?, val platformId: Int)

/** A server's answer: status, body length (-1 unknown), headers (lower-case names) and body. */
class Reply(val status: Int, val length: Long, val headers: Map<String, String>, val body: InputStream)

/** Where a download picks up: [offset] bytes already saved, and the [validator] (ETag or Last-Modified) they came with. */
data class Resume(val offset: Long, val validator: String?)

/**
 * What the server sends of a file: bytes from [start] (0: the whole file again), of [total] (-1 unknown), with its
 * [validator]; [complete] when there was nothing left to send.
 */
data class Transfer(val start: Long, val total: Long, val validator: String?, val complete: Boolean = false)

/** A local session to send (`POST /api/play-sessions`): RomM game [romId], from [startedAt] to [endedAt] (epoch ms). */
data class RomMPlayUpload(val romId: Int, val startedAt: Long, val endedAt: Long)

/** A session on the server (`GET /api/play-sessions`); [deviceId] null when no device sent it. */
data class RomMPlaySession(val id: Long, val romId: Int?, val deviceId: String?, val startedAt: Long, val durationMs: Long)

/** What the server said of one session sent: `created`, `duplicate` (it had it) or `error`, and its id there. */
data class RomMUploadResult(val status: String, val id: Long?)

/** The play-time calls of a RomM server ([RomMClient]), for [RomMPlaySync]. */
interface RomMPlayServer {
    /** The server's version (`GET /api/heartbeat`); null when it doesn't say. */
    fun version(): String?

    /** Registers this device (or finds it again by [hostname]) and returns its id on the server. */
    fun registerDevice(name: String, clientVersion: String, hostname: String): String

    /** Sends at most [RomMApi.PLAY_BATCH] sessions; the result for each, by its index in [sessions]. */
    fun uploadPlay(deviceId: String, sessions: List<RomMPlayUpload>): Map<Int, RomMUploadResult>

    /** Every session of the player that started at [startAfter] or later; null when the login may not read them. */
    fun playSessions(startAfter: Long): List<RomMPlaySession>?
}

/**
 * A save on the server (`GET /api/saves`): its [emulator] (for RetroArch, the core's save folder), when it was last
 * written ([updatedAt], epoch ms), and the MD5 of its bytes ([md5], null when the server hasn't worked it out).
 */
data class RomMSave(
    val id: Long,
    val romId: Int,
    val fileName: String,
    val extension: String,
    val emulator: String?,
    val updatedAt: Long,
    val md5: String?,
    val sizeBytes: Long,
)

/** The save calls of a RomM server ([RomMClient]), for [RomMSaveSync]. */
interface RomMSaveServer : RomMPlayServer {
    /** The player's saves of RomM game [romId], those whose file is gone from the server left out. */
    fun saves(romId: Int): List<RomMSave>

    /** [save]'s bytes, at most [maxBytes]. */
    fun saveContent(save: RomMSave, maxBytes: Int): ByteArray

    /** Sends [bytes] as a new version of [romId]'s save named [fileName], written by [emulator], from [deviceId]. */
    fun uploadSave(romId: Int, emulator: String, deviceId: String, fileName: String, bytes: ByteArray): RomMSave
}

/** RomM's API (backend/endpoints: `GET /api/platforms`, `GET /api/roms`, `GET /api/roms/{id}/content/{file}`). */
object RomMApi {
    fun parseSaves(json: String): List<RomMSave> = try {
        val list = JSONArray(json)
        (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::save) }
    } catch (e: JSONException) {
        throw RomMException("The server's saves couldn't be read.")
    }

    fun parseSave(json: String): RomMSave = try {
        save(JSONObject(json))
    } catch (e: JSONException) {
        null
    } ?: throw RomMException("The server's answer couldn't be read.")

    private fun save(o: JSONObject): RomMSave? {
        if (o.optBoolean("missing_from_fs", false)) return null
        val name = o.text("file_name") ?: return null
        return RomMSave(
            id = o.optLong("id", -1L).takeIf { it >= 0 } ?: return null,
            romId = o.optInt("rom_id", -1),
            fileName = name,
            extension = (o.text("file_extension") ?: name.substringAfterLast('.', "")).lowercase().removePrefix("."),
            emulator = o.text("emulator"),
            updatedAt = parseTime(o.text("updated_at")) ?: 0L,
            md5 = o.text("content_hash")?.lowercase(),
            sizeBytes = o.optLong("file_size_bytes", -1L),
        )
    }

    /**
     * A name RomM takes as the save's emulator (it is a folder there): a RetroArch core's save folder as it is, other
     * characters made plain; [fallback] when nothing is left.
     */
    fun emulatorName(folder: String?, fallback: String = "retroarch"): String {
        val clean = folder.orEmpty().map { if (it.isLetterOrDigit() || it in " -_+()") it else '_' }.joinToString("").trim().trim('_')
        return clean.take(64).ifEmpty { fallback }
    }

    /** A form with one file, as `POST /api/saves` takes it (`saveFile`); [boundary] separates the parts. */
    fun multipart(boundary: String, field: String, fileName: String, bytes: ByteArray): ByteArray {
        val safeName = fileName.replace("\"", "_").replace("\r", "").replace("\n", "")
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"$safeName\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n"
        return head.toByteArray(Charsets.UTF_8) + bytes + "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
    }

    /** RomM keeps play sessions from 4.9 on. */
    fun keepsPlaySessions(version: String?): Boolean {
        val v = version?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() } ?: return false
        // a build from source says so instead of a number
        if (!v.first().isDigit()) return v.equals("development", ignoreCase = true)
        val parts = v.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        return major > 4 || (major == 4 && minor >= 9)
    }

    fun parseVersion(json: String): String? = try {
        JSONObject(json).optJSONObject("SYSTEM")?.optString("VERSION")?.takeIf { it.isNotBlank() && it != "null" }
    } catch (e: JSONException) {
        null
    }

    fun deviceJson(name: String, clientVersion: String, hostname: String): String = JSONObject()
        .put("name", name)
        .put("platform", "android")
        .put("client", "Lumen")
        .put("client_version", clientVersion)
        .put("hostname", hostname)
        .put("allow_existing", true)
        .toString()

    fun parseDeviceId(json: String): String = try {
        JSONObject(json).optString("device_id").takeIf { it.isNotBlank() && it != "null" }
    } catch (e: JSONException) {
        null
    } ?: throw RomMException("The server didn't register this device.")

    /** Times to the second, as RomM keeps them (it would refuse a session that ends in the second it starts). */
    fun isoTime(epochMillis: Long): String = java.time.Instant.ofEpochSecond(Math.floorDiv(epochMillis, 1000L)).toString()

    /** A time RomM sends: with an offset, or without one (UTC); null when unreadable. */
    fun parseTime(text: String?): Long? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        return runCatching { java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    fun playUploadJson(deviceId: String, sessions: List<RomMPlayUpload>): String {
        val list = JSONArray()
        for (s in sessions) {
            list.put(
                JSONObject()
                    .put("rom_id", s.romId)
                    .put("start_time", isoTime(s.startedAt))
                    .put("end_time", isoTime(s.endedAt))
                    .put("duration_ms", (s.endedAt - s.startedAt).coerceAtLeast(0L)),
            )
        }
        return JSONObject().put("device_id", deviceId).put("sessions", list).toString()
    }

    fun parseUploadResults(json: String): Map<Int, RomMUploadResult> = try {
        val results = JSONObject(json).optJSONArray("results") ?: JSONArray()
        (0 until results.length()).mapNotNull { i ->
            val o = results.optJSONObject(i) ?: return@mapNotNull null
            val index = o.optInt("index", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            index to RomMUploadResult(o.optString("status"), if (o.isNull("id")) null else o.optLong("id"))
        }.toMap()
    } catch (e: JSONException) {
        throw RomMException("The server's answer couldn't be read.")
    }

    fun parsePlaySessions(json: String): List<RomMPlaySession> = try {
        val list = JSONArray(json)
        (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            RomMPlaySession(
                id = o.optLong("id", -1L).takeIf { it >= 0 } ?: return@mapNotNull null,
                romId = if (o.isNull("rom_id")) null else o.optInt("rom_id"),
                deviceId = if (o.isNull("device_id")) null else o.optString("device_id").takeIf { it.isNotBlank() },
                startedAt = parseTime(o.optString("start_time")) ?: return@mapNotNull null,
                durationMs = o.optLong("duration_ms", 0L).coerceAtLeast(0L),
            )
        }
    } catch (e: JSONException) {
        throw RomMException("The server's play sessions couldn't be read.")
    }

    /** RomM takes at most this many sessions at once. */
    const val PLAY_BATCH = 100

    fun parsePlatforms(json: String): List<RomMPlatform> = try {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            RomMPlatform(
                id = o.optInt("id", -1).takeIf { it >= 0 } ?: return@mapNotNull null,
                slug = o.optString("slug"),
                fsSlug = o.optString("fs_slug"),
                name = o.optString("custom_name").takeIf { it.isNotBlank() && it != "null" } ?: o.optString("name"),
                igdbSlug = o.optString("igdb_slug").takeIf { it.isNotBlank() && it != "null" },
                romCount = o.optInt("rom_count", 0),
            )
        }
    } catch (e: JSONException) {
        throw RomMException("The server's platform list couldn't be read.")
    }

    /** A page of ROMs: `{items, total}` (RomM 4) or a plain list (older servers); the total is null for a list. */
    fun parseRoms(json: String): Pair<List<RomMRom>, Int?> = try {
        val trimmed = json.trimStart()
        val (array, total) = if (trimmed.startsWith("[")) {
            JSONArray(trimmed) to null
        } else {
            val o = JSONObject(trimmed)
            (o.optJSONArray("items") ?: JSONArray()) to o.optInt("total", -1).takeIf { it >= 0 }
        }
        (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::rom) } to total
    } catch (e: JSONException) {
        throw RomMException("The server's game list couldn't be read.")
    }

    /** One game from the list or from `GET /api/roms/{id}`; null without an id or a file. */
    fun rom(o: JSONObject): RomMRom? {
        val fileName = o.text("fs_name") ?: return null
        return RomMRom(
            id = o.optInt("id", -1).takeIf { it >= 0 } ?: return null,
            name = o.text("name") ?: Emulation.titleOf(fileName),
            fileName = fileName,
            sizeBytes = o.optLong("fs_size_bytes", 0),
            platformId = o.optInt("platform_id", -1),
            multipleFiles = o.optBoolean("has_multiple_files", o.optBoolean("multi", false)),
            coverPath = o.text("path_cover_large"),
            info = info(o),
        )
    }

    /**
     * The game's details as RomM keeps them for every game it matched (`metadatum`, the cover it saved and the provider's,
     * its screenshots and trailer), in the list even without provider metadata.
     */
    fun info(o: JSONObject): RomMInfo {
        val meta = o.optJSONObject("metadatum")
        fun names(key: String): List<String> = strings(meta?.optJSONArray(key))
        val companies = names("companies")
        val released = meta?.optLong("first_release_date", 0L)?.takeIf { it > 0 }
        return RomMInfo(
            description = o.text("summary"),
            developer = names("developers").ifEmpty { companies }.takeIf { it.isNotEmpty() }?.joinToString(", "),
            publisher = names("publishers").takeIf { it.isNotEmpty() }?.joinToString(", "),
            releaseDate = released?.let(::formatDate),
            genres = names("genres"),
            // RomM's own copy first: it's on the server, and stays when the provider's link goes
            covers = listOf(o.text("path_cover_large"), o.text("url_cover"), o.text("path_cover_small")).mapNotNull(::image).distinct(),
            screenshots = strings(o.optJSONArray("merged_screenshots")).ifEmpty { strings(o.optJSONArray("url_screenshots")) }
                .mapNotNull(::image).distinct().take(MAX_SCREENSHOTS),
            youtubeId = o.text("youtube_video_id")?.takeIf { YOUTUBE_ID.matches(it) },
        )
    }

    /**
     * An image RomM names: a path on the server (absolute, or under its resources folder) as a [SERVER_IMAGE] address, an
     * https address on a host Lumen's own downloads may reach (IGDB's), or null.
     */
    fun image(value: String?): String? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        val absolute = if (v.startsWith("//")) "https:$v" else v
        return when {
            absolute.startsWith("https://") -> absolute.takeIf {
                runCatching { URI(it).host?.lowercase() }.getOrNull()?.let(UrlConnectionHttp::isAllowedHost) == true
            }
            absolute.contains("://") -> null
            absolute.startsWith("/") -> SERVER_IMAGE + absolute
            else -> SERVER_IMAGE + RESOURCES + absolute
        }
    }

    fun isServerImage(url: String): Boolean = url.startsWith(SERVER_IMAGE)

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun strings(array: JSONArray?): List<String> = array?.let { a ->
        (0 until a.length()).mapNotNull { a.opt(it) as? String }.map { it.trim() }.filter { it.isNotEmpty() && it != "null" }.distinct()
    }.orEmpty()

    private fun formatDate(epochMillis: Long): String =
        SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(epochMillis))

    /** Marks an image on the RomM server itself, fetched with its login ([RomMClient.image]). */
    const val SERVER_IMAGE = "romm:"
    private const val RESOURCES = "/assets/romm/resources/"
    private const val MAX_SCREENSHOTS = 6
    private val YOUTUBE_ID = Regex("^[A-Za-z0-9_-]{11}$")

    /** Lumen's system for a RomM platform: by its slug, its folder name, or its IGDB slug; null for one Lumen can't play. */
    fun systemFor(platform: RomMPlatform): EmuSystem? = (
        Emulation.systemForFolder(platform.fsSlug)
            ?: Emulation.systemForFolder(platform.slug)
            ?: Emulation.systems.firstOrNull { s -> platform.slug in s.igdbPlatforms || platform.igdbSlug in s.igdbPlatforms }
        // Windows games are Winlator's shortcuts made on the device: a PC game's files from a server don't play from there
        )?.takeIf { it.id != "windows" }

    /**
     * The library entry for [rom] on [platform] ([system]): not installed until its file is in the ROMs folder, then the
     * ROMs folder's own entry stands for it ([RomMLibrary.discover]).
     */
    fun entry(serverKey: String, rom: RomMRom, system: EmuSystem, address: String): DiscoveredGame = DiscoveredGame(
        id = "romm:$serverKey:${rom.id}",
        title = rom.name,
        packageName = "",
        componentClass = null,
        source = GameSource.EMULATION,
        artwork = GameArtwork(),
        launchExtras = buildMap {
            put(Emulation.EXTRA_SYSTEM, system.id)
            put(EXTRA_ROM_ID, rom.id.toString())
            put(EXTRA_FILE, rom.fileName)
            put(EXTRA_SIZE, rom.sizeBytes.toString())
            put(EXTRA_SERVER, address)
            if (rom.multipleFiles) put(EXTRA_MULTI, "1")
        },
        installState = InstallState.NOT_INSTALLED,
    )

    /** The server's BIOS files (`GET /api/firmware`), those it lists as missing left out. */
    fun parseFirmware(json: String): List<RomMFirmware> {
        val list = try {
            JSONArray(json)
        } catch (e: JSONException) {
            throw RomMException("The server's BIOS list couldn't be read.")
        }
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("file_name").takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') } ?: return@mapNotNull null
            if (o.optBoolean("missing_from_fs", false)) return@mapNotNull null
            RomMFirmware(o.optInt("id"), name, o.optLong("file_size_bytes", -1L), o.optString("md5_hash").takeIf { it.isNotBlank() && it != "null" }?.lowercase(), o.optInt("platform_id", -1))
        }
    }

    /**
     * The folder inside RetroArch's system folder a [systemId]'s BIOS goes in: Flycast reads `dc/`, the PS2 core
     * `pcsx2/bios/`; the rest the folder itself.
     */
    fun biosFolder(systemId: String): String? = when (systemId) {
        "dreamcast" -> "dc"
        "ps2" -> "pcsx2/bios"
        else -> null
    }

    /**
     * The name a game from RomM is saved under: its file's, or for a game of several files (RomM's [fileName] is then its
     * folder) the zip RomM sends, so the ROMs folder's scan sees a `.zip`.
     */
    fun savedName(fileName: String, multipleFiles: Boolean): String =
        if (multipleFiles && !fileName.endsWith(".zip", ignoreCase = true)) "$fileName.zip" else fileName

    const val EXTRA_ROM_ID = "romm.rom"
    const val EXTRA_FILE = "romm.file"
    const val EXTRA_SIZE = "romm.size"
    const val EXTRA_SERVER = "romm.server"

    /** Set on a game of several files, which RomM sends as one zip. */
    const val EXTRA_MULTI = "romm.multi"

    fun isRomM(extras: Map<String, String>): Boolean = extras[EXTRA_ROM_ID] != null
}

/**
 * Talks to the server. A RomM server usually runs at home over plain HTTP (`http://192.168.1.50:8080`), which Lumen's
 * own network settings refuse; plain HTTP is used here only for an address on the local network ([isLocal]), everything
 * else needs HTTPS.
 */
class RomMClient(private val config: RomMConfig) : RomMSaveServer {
    private val base: URI = parseAddress(config.address) ?: throw RomMException("Enter the server's address, such as http://192.168.1.50:8080.")

    private val authorization: String =
        if (config.username.isBlank()) "Bearer ${config.secret.trim()}"
        else "Basic " + Base64.getEncoder().encodeToString("${config.username}:${config.secret}".toByteArray(Charsets.UTF_8))

    fun platforms(): List<RomMPlatform> = RomMApi.parsePlatforms(getText("/api/platforms"))

    /** One game with its details (`GET /api/roms/{id}`); null when the server no longer has it. */
    fun rom(id: Int): RomMRom? = request("/api/roms/$id") { status, _, body ->
        if (status == 404) return@request null
        check(status, "/api/roms/$id")
        try {
            RomMApi.rom(JSONObject(String(readAll(body), Charsets.UTF_8)))
        } catch (e: JSONException) {
            throw RomMException("The server's game list couldn't be read.")
        }
    }

    /** An image on the server (a [RomMApi.SERVER_IMAGE] address), at most [maxBytes]; null when it has none. */
    fun image(address: String, maxBytes: Int): ByteArray? {
        // RomM's cache stamp has a space in it (`?ts=2026-12-05 06:33:16`), which a request line can't carry
        val path = encodePath(address.removePrefix(RomMApi.SERVER_IMAGE))
        require(path.startsWith("/") && !path.contains("://")) { "Not an image on the server" }
        return request(path) { status, _, body ->
            if (status == 404 || status == 403) {
                dev.odinportal.lumen.core.diagnostics.LumenLog.w("LumenRomM", "Picture answered $status")
                return@request null
            }
            check(status, path)
            readAll(body, maxBytes)
        }
    }

    /** Every ROM of [platformId], a page of [PAGE] at a time. */
    fun roms(platformId: Int): List<RomMRom> {
        val all = mutableListOf<RomMRom>()
        var offset = 0
        while (true) {
            val (page, total) = RomMApi.parseRoms(getText("/api/roms?platform_ids=$platformId&limit=$PAGE&offset=$offset&with_provider_metadata=false"))
            all += page.filter { it.platformId == platformId || it.platformId < 0 }
            offset += page.size
            if (page.isEmpty() || total == null || offset >= total || offset >= MAX_ROMS) break
        }
        return all
    }

    /**
     * Streams [rom]'s file to [sink]; RomM zips a game of several files. With [resume] (bytes already saved and the
     * validator they came with) only the rest is asked for, and only if the file hasn't changed since ([Transfer.start]
     * says where the bytes sent begin: 0 when the server sends it all again).
     */
    fun download(rom: RomMRom, resume: Resume? = null, sink: (InputStream, Transfer) -> Unit) {
        val path = "/api/roms/${rom.id}/content/" + URLEncoder.encode(rom.fileName, "UTF-8").replace("+", "%20")
        val from = resume?.takeIf { it.offset > 0 && it.validator != null }
        val headers = mutableMapOf("Accept-Encoding" to "identity")
        when {
            from != null -> {
                headers["Range"] = "bytes=${from.offset}-"
                headers["If-Range"] = from.validator!!
            }
            // RomM 5.1 and later answer a ranged request with a stored zip, which can be resumed (its streamed one can't)
            rom.multipleFiles -> headers["Range"] = "bytes=0-"
        }
        send(path, headers = headers) { reply ->
            // asked for the rest of a file that is already whole
            if (reply.status == 416 && from != null) {
                sink(InputStream.nullInputStream(), Transfer(from.offset, from.offset, from.validator, complete = true))
                return@send
            }
            check(reply.status, path)
            val encoding = reply.headers["content-encoding"]
            if (encoding != null && !encoding.equals("identity", ignoreCase = true)) throw RomMException("The server sent the game compressed, so it can't be saved.")
            val validator = reply.headers["etag"]?.takeUnless { it.startsWith("W/") } ?: reply.headers["last-modified"]
            val range = if (reply.status == 206) reply.headers["content-range"]?.let(::parseContentRange) else null
            val transfer = if (range != null) Transfer(range.first, range.second, validator) else Transfer(0, reply.length, validator)
            sink(reply.body, transfer)
        }
    }

    /** The BIOS files the server holds for [platformId]. */
    fun firmware(platformId: Int): List<RomMFirmware> = RomMApi.parseFirmware(getText("/api/firmware?platform_id=$platformId"))

    /** [firmware]'s file, at most [maxBytes]. */
    fun firmwareFile(firmware: RomMFirmware, maxBytes: Int = MAX_BIOS_BYTES): ByteArray {
        val path = "/api/firmware/${firmware.id}/content/" + URLEncoder.encode(firmware.fileName, "UTF-8").replace("+", "%20")
        return request(path) { status, _, body ->
            check(status, path)
            readAll(body, maxBytes)
        }
    }

    override fun version(): String? = request("/api/heartbeat") { status, _, body ->
        if (status !in 200..299) return@request null
        RomMApi.parseVersion(String(readAll(body, 1024 * 1024), Charsets.UTF_8))
    }

    override fun registerDevice(name: String, clientVersion: String, hostname: String): String =
        RomMApi.parseDeviceId(sendJson("/api/devices", "POST", RomMApi.deviceJson(name, clientVersion, hostname)))

    override fun uploadPlay(deviceId: String, sessions: List<RomMPlayUpload>): Map<Int, RomMUploadResult> {
        require(sessions.size in 1..RomMApi.PLAY_BATCH)
        return RomMApi.parseUploadResults(sendJson("/api/play-sessions", "POST", RomMApi.playUploadJson(deviceId, sessions)))
    }

    override fun playSessions(startAfter: Long): List<RomMPlaySession>? {
        val path = "/api/play-sessions?start_after=" + URLEncoder.encode(RomMApi.isoTime(startAfter), "UTF-8")
        return request(path) { status, _, body ->
            // a token without devices.read may not read other devices' sessions
            if (status == 403) return@request null
            check(status, path)
            RomMApi.parsePlaySessions(String(readAll(body), Charsets.UTF_8))
        }
    }

    override fun saves(romId: Int): List<RomMSave> = RomMApi.parseSaves(getText("/api/saves?rom_id=$romId"))

    override fun saveContent(save: RomMSave, maxBytes: Int): ByteArray {
        val path = "/api/saves/${save.id}/content"
        return request(path) { status, _, body ->
            check(status, path)
            readAll(body, maxBytes)
        }
    }

    override fun uploadSave(romId: Int, emulator: String, deviceId: String, fileName: String, bytes: ByteArray): RomMSave {
        fun q(value: String) = URLEncoder.encode(value, "UTF-8")
        // a version in the slot each time (the server keeps the earlier ones); Lumen has already decided which copy wins
        val path = "/api/saves?rom_id=$romId&emulator=${q(emulator)}&slot=autosave&device_id=${q(deviceId)}&overwrite=true"
        val boundary = "lumen-" + java.util.UUID.randomUUID().toString().replace("-", "")
        val body = RomMApi.multipart(boundary, "saveFile", fileName, bytes)
        return send(path, "POST", mapOf("Content-Type" to "multipart/form-data; boundary=$boundary"), body) { reply ->
            if (reply.status == 413) throw RomMException("The save is bigger than the server takes.")
            check(reply.status, path)
            RomMApi.parseSave(String(readAll(reply.body), Charsets.UTF_8))
        }
    }

    private fun sendJson(path: String, method: String, json: String): String {
        val headers = mapOf("Content-Type" to "application/json")
        return send(path, method, headers, json.toByteArray(Charsets.UTF_8)) { reply ->
            check(reply.status, path)
            String(readAll(reply.body), Charsets.UTF_8)
        }
    }

    private fun getText(path: String): String = request(path) { status, _, body ->
        check(status, path)
        String(readAll(body), Charsets.UTF_8)
    }

    private fun check(status: Int, path: String) {
        when (status) {
            in 200..299 -> Unit
            401, 403 -> throw RomMException("The server didn't accept the username and password (or the token).")
            404 -> throw RomMException(if (path.startsWith("/api/platforms")) "That address isn't a RomM server." else "The server doesn't have that game any more.")
            else -> throw RomMException("The server answered $status.")
        }
    }

    private fun <T> request(path: String, read: (Int, Long, InputStream) -> T): T = send(path) { read(it.status, it.length, it.body) }

    /** [method] on [path] with extra [headers] and a [body] ([headers] then name its Content-Type). */
    private fun <T> send(path: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null, read: (Reply) -> T): T {
        val url = base.resolve(base.path.trimEnd('/') + path)
        val request = Request(method, headers, body)
        return if (base.scheme == "https") httpsRequest(url, request, read) else plainRequest(url, request, read)
    }

    private class Request(val method: String, val headers: Map<String, String>, val body: ByteArray?)

    private fun <T> httpsRequest(url: URI, request: Request, read: (Reply) -> T): T {
        val connection = url.toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.requestMethod = request.method
        connection.setRequestProperty("Authorization", authorization)
        connection.setRequestProperty("Accept", "application/json, */*")
        request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        try {
            request.body?.let { bytes ->
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val body = if (status in 200..299) connection.inputStream else (connection.errorStream ?: InputStream.nullInputStream())
            val headers = connection.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() }
            return body.use { read(Reply(status, connection.contentLengthLong, headers, it)) }
        } catch (e: IOException) {
            if (e is RomMException) throw e
            throw RomMException("The server didn't answer at ${config.address}.")
        } finally {
            connection.disconnect()
        }
    }

    /** HTTP/1.1 over a socket for a local server ([isLocal]), with redirects to the same kind of address followed. */
    private fun <T> plainRequest(url: URI, request: Request, read: (Reply) -> T, redirects: Int = 0): T {
        val host = url.host ?: throw RomMException("Enter the server's address, such as http://192.168.1.50:8080.")
        if (!isLocal(host)) throw RomMException("Use https:// for a server outside your home network.")
        val port = if (url.port > 0) url.port else 80
        val target = (url.rawPath.ifEmpty { "/" }) + (url.rawQuery?.let { "?$it" } ?: "")
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                socket.getOutputStream().apply {
                    write(requestHead(request, target, "$host:$port", authorization).toByteArray(Charsets.ISO_8859_1))
                    request.body?.let(::write)
                    flush()
                }
                val input = BufferedInputStream(socket.getInputStream())
                val statusLine = readLine(input) ?: throw RomMException("The server didn't answer at ${config.address}.")
                val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: throw RomMException("That address isn't a RomM server.")
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                if (status in 300..399 && redirects < 3) {
                    val location = headers["location"] ?: throw RomMException("The server answered $status.")
                    return plainRequest(url.resolve(location), request, read, redirects + 1)
                }
                val length = headers["content-length"]?.toLongOrNull() ?: -1L
                val body: InputStream = when {
                    headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedInput(input)
                    length >= 0 -> LimitedInput(input, length)
                    else -> input
                }
                return read(Reply(status, length, headers, body))
            }
        } catch (e: IOException) {
            if (e is RomMException) throw e
            throw RomMException("The server didn't answer at ${config.address}.")
        }
    }

    private class LimitedInput(private val source: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else source.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = source.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    private class ChunkedInput(private val source: InputStream) : InputStream() {
        private var left = 0L
        private var done = false
        private fun next(): Boolean {
            if (done) return false
            if (left > 0) return true
            var line = readLine(source) ?: return false.also { done = true }
            if (line.isEmpty()) line = readLine(source) ?: return false.also { done = true }
            left = line.substringBefore(';').trim().toLongOrNull(16) ?: 0L
            if (left == 0L) done = true
            return !done
        }
        override fun read(): Int {
            if (!next()) return -1
            return source.read().also { if (it >= 0) left-- }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!next()) return -1
            val n = source.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    companion object {
        private const val PAGE = 500
        private const val MAX_ROMS = 20_000

        /** BIOS files are small (the PS2's are the biggest, a few MB); a bigger one isn't a BIOS. */
        const val MAX_BIOS_BYTES = 64 * 1024 * 1024
        private const val TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 60_000

        /** A request's line and headers for the socket client; the body, if any, follows them. */
        private fun requestHead(request: Request, target: String, hostPort: String, authorization: String): String = buildString {
            append("${request.method} $target HTTP/1.1\r\nHost: $hostPort\r\nAuthorization: $authorization\r\n")
            append("Accept: application/json, */*\r\nUser-Agent: Lumen\r\nConnection: close\r\n")
            request.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            request.body?.let { append("Content-Length: ${it.size}\r\n") }
            append("\r\n")
        }

        /** `Content-Range: bytes 100-199/1000` as (100, 1000); the total is -1 when the server says `*`. */
        internal fun parseContentRange(value: String): Pair<Long, Long>? {
            val match = Regex("""bytes\s+(\d+)-\d+/(\d+|\*)""", RegexOption.IGNORE_CASE).find(value) ?: return null
            return match.groupValues[1].toLong() to (match.groupValues[2].toLongOrNull() ?: -1L)
        }

        /** `192.168.1.50:8080` or `http://...`; a scheme is added when it has none (http, as servers at home are). */
        fun parseAddress(text: String): URI? {
            val trimmed = text.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
            return try {
                URI(withScheme).takeIf { (it.scheme == "http" || it.scheme == "https") && !it.host.isNullOrBlank() }
            } catch (_: Exception) {
                null
            }
        }

        /** A host on the home network: private IPv4 ranges, `localhost`, `.local`/`.lan`/`.home` names, a name without dots. */
        fun isLocal(host: String): Boolean {
            val h = host.lowercase().trim('[', ']')
            if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") || h.endsWith(".internal")) return true
            val parts = h.split('.').map { it.toIntOrNull() }
            if (parts.size == 4 && parts.all { it != null && it in 0..255 }) {
                val (a, b) = parts[0]!! to parts[1]!!
                return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 100 && b in 64..127) || (a == 169 && b == 254)
            }
            return !h.contains('.') && !h.contains(':')
        }

        /** [path] with every character a URL can't hold as it is (a space, say) percent-encoded; `%` escapes stay. */
        fun encodePath(path: String): String = buildString {
            for (byte in path.toByteArray(Charsets.UTF_8)) {
                val c = byte.toInt() and 0xFF
                if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-._~!$&'()*+,;=:@/?%")) append(c.toChar())
                else append('%').append("%02X".format(c))
            }
        }

        internal fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
                if (c == '\n'.code) break
                if (c != '\r'.code) out.write(c)
                if (out.size() > 16_384) throw IOException("header too long")
            }
            return out.toString(Charsets.ISO_8859_1.name())
        }

        private fun readAll(input: InputStream, maxBytes: Int = 64 * 1024 * 1024): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16_384)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > maxBytes) throw RomMException("The server's answer is too big.")
            }
            return out.toByteArray()
        }
    }
}

/** The server's settings, sealed like the PC host's ([dev.odinportal.lumen.core.pchost.PcHostStore]). */
class RomMStore(private val cipher: SecretCipher, private val storage: SealedStorage) {
    suspend fun load(): RomMConfig? {
        val sealed = storage.read(NAME) ?: return null
        return try {
            val json = JSONObject(String(cipher.decrypt(sealed), Charsets.UTF_8))
            RomMConfig(json.optString("address"), json.optString("user"), json.optString("secret"), json.optBoolean("enabled", true))
                .takeIf { it.address.isNotBlank() }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun save(config: RomMConfig?) {
        if (config == null) return storage.write(NAME, null)
        val json = JSONObject().put("address", config.address).put("user", config.username).put("secret", config.secret)
            .put("enabled", config.enabled)
        storage.write(NAME, cipher.encrypt(json.toString().toByteArray(Charsets.UTF_8)))
    }

    companion object {
        const val NAME = "romm"
    }
}
