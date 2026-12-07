package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.DiscoveredGame
import dev.odinportal.lumen.core.library.EmuSystem
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameArtwork
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.SecretCipher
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
import java.util.Base64

/**
 * A RomM server (rommapp/romm, self-hosted ROM library; players on Reddit, 2026-12-07): its address, a user and their
 * password, or a client API token (`rmm_...`) in place of the password with no user.
 */
data class RomMConfig(val address: String, val username: String, val secret: String) {
    override fun toString(): String = "RomMConfig($address, user=${username.isNotBlank()})"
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
)

/** Why the server couldn't be used, for the player. */
class RomMException(message: String) : IOException(message)

/** RomM's API (backend/endpoints: `GET /api/platforms`, `GET /api/roms`, `GET /api/roms/{id}/content/{file}`). */
object RomMApi {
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
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val fileName = o.optString("fs_name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RomMRom(
                id = o.optInt("id", -1).takeIf { it >= 0 } ?: return@mapNotNull null,
                name = o.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: Emulation.titleOf(fileName),
                fileName = fileName,
                sizeBytes = o.optLong("fs_size_bytes", 0),
                platformId = o.optInt("platform_id", -1),
                multipleFiles = o.optBoolean("has_multiple_files", o.optBoolean("multi", false)),
                coverPath = o.optString("path_cover_large").takeIf { it.isNotBlank() && it != "null" },
            )
        } to total
    } catch (e: JSONException) {
        throw RomMException("The server's game list couldn't be read.")
    }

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
        launchExtras = mapOf(
            Emulation.EXTRA_SYSTEM to system.id,
            EXTRA_ROM_ID to rom.id.toString(),
            EXTRA_FILE to rom.fileName,
            EXTRA_SIZE to rom.sizeBytes.toString(),
            EXTRA_SERVER to address,
        ),
        installState = InstallState.NOT_INSTALLED,
    )

    const val EXTRA_ROM_ID = "romm.rom"
    const val EXTRA_FILE = "romm.file"
    const val EXTRA_SIZE = "romm.size"
    const val EXTRA_SERVER = "romm.server"

    fun isRomM(extras: Map<String, String>): Boolean = extras[EXTRA_ROM_ID] != null
}

/**
 * Talks to the server. A RomM server usually runs at home over plain HTTP (`http://192.168.1.50:8080`), which Lumen's
 * own network settings refuse; plain HTTP is used here only for an address on the local network ([isLocal]), everything
 * else needs HTTPS.
 */
class RomMClient(private val config: RomMConfig) {
    private val base: URI = parseAddress(config.address) ?: throw RomMException("Enter the server's address, such as http://192.168.1.50:8080.")

    private val authorization: String =
        if (config.username.isBlank()) "Bearer ${config.secret.trim()}"
        else "Basic " + Base64.getEncoder().encodeToString("${config.username}:${config.secret}".toByteArray(Charsets.UTF_8))

    fun platforms(): List<RomMPlatform> = RomMApi.parsePlatforms(getText("/api/platforms"))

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

    /** Streams [rom]'s file to [sink], reporting bytes done of the total; RomM zips a game of several files. */
    fun download(rom: RomMRom, sink: (InputStream, Long) -> Unit) {
        val path = "/api/roms/${rom.id}/content/" + URLEncoder.encode(rom.fileName, "UTF-8").replace("+", "%20")
        request(path) { status, length, body ->
            check(status, path)
            sink(body, length)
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

    private fun <T> request(path: String, read: (Int, Long, InputStream) -> T): T {
        val url = base.resolve(base.path.trimEnd('/') + path)
        return if (base.scheme == "https") httpsRequest(url, read) else plainRequest(url, read)
    }

    private fun <T> httpsRequest(url: URI, read: (Int, Long, InputStream) -> T): T {
        val connection = url.toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("Authorization", authorization)
        connection.setRequestProperty("Accept", "application/json, */*")
        try {
            val status = connection.responseCode
            val body = if (status in 200..299) connection.inputStream else (connection.errorStream ?: InputStream.nullInputStream())
            return body.use { read(status, connection.contentLengthLong, it) }
        } catch (e: IOException) {
            if (e is RomMException) throw e
            throw RomMException("The server didn't answer at ${config.address}.")
        } finally {
            connection.disconnect()
        }
    }

    /** HTTP/1.1 over a socket for a local server ([isLocal]), with redirects to the same kind of address followed. */
    private fun <T> plainRequest(url: URI, read: (Int, Long, InputStream) -> T, redirects: Int = 0): T {
        val host = url.host ?: throw RomMException("Enter the server's address, such as http://192.168.1.50:8080.")
        if (!isLocal(host)) throw RomMException("Use https:// for a server outside your home network.")
        val port = if (url.port > 0) url.port else 80
        val target = (url.rawPath.ifEmpty { "/" }) + (url.rawQuery?.let { "?$it" } ?: "")
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                val head = "GET $target HTTP/1.1\r\nHost: $host:$port\r\nAuthorization: $authorization\r\n" +
                    "Accept: application/json, */*\r\nUser-Agent: Lumen\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); flush() }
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
                    return plainRequest(url.resolve(location), read, redirects + 1)
                }
                val length = headers["content-length"]?.toLongOrNull() ?: -1L
                val body: InputStream = when {
                    headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedInput(input)
                    length >= 0 -> LimitedInput(input, length)
                    else -> input
                }
                return read(status, length, body)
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
        private const val TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 60_000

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

        private fun readAll(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16_384)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > 64 * 1024 * 1024) throw RomMException("The server's answer is too big.")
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
            RomMConfig(json.optString("address"), json.optString("user"), json.optString("secret")).takeIf { it.address.isNotBlank() }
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
        storage.write(NAME, cipher.encrypt(json.toString().toByteArray(Charsets.UTF_8)))
    }

    companion object {
        const val NAME = "romm"
    }
}
