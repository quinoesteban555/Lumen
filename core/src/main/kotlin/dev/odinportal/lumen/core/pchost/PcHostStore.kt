package dev.odinportal.lumen.core.pchost

import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.SecretCipher
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException

/**
 * The PC streaming host Lumen imports from, with the login of its web page. Kept encrypted with the other sign-ins
 * (Android Keystore, `credentials` DataStore, left out of device transfers), never in settings backups or problem reports.
 */
data class PcHostConfig(
    val address: HostAddress,
    val hostUuid: String,
    val hostName: String,
    val username: String,
    val password: String,
    /** SHA-256 of the host's certificate, trusted when the PC was set up ([CertPin]). */
    val certFingerprint: String,
    val autoAddSteam: Boolean = false,
    /** Steam games Lumen added to the host: never added again, even after they were deleted there. */
    val addedSteamIds: Set<Int> = emptySet(),
    val lastSteamAddAtMillis: Long = 0L,
    /** Games from the PC's folders Lumen added (their paths): never added again, even after they were deleted there. */
    val addedFolderPaths: Set<String> = emptySet(),
    /** Vibepollo's Playnite link was set up once; later changes on the PC are the player's. */
    val playniteLinked: Boolean = false,
    /** The [HostAppRules.VERSION] whose newly named utilities were hidden among apps already imported. */
    val utilityRules: Int = 0,
) {
    override fun toString(): String = "PcHostConfig(host=${address.text}, autoAddSteam=$autoAddSteam, added=${addedSteamIds.size})"
}

class PcHostStore(private val cipher: SecretCipher, private val storage: SealedStorage) : PcHostConfigStore {
    /** Null when none is stored or it can no longer be decrypted. */
    override suspend fun load(): PcHostConfig? {
        val sealed = storage.read(NAME) ?: return null
        val json = try {
            JSONObject(String(cipher.decrypt(sealed), Charsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: JSONException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val address = HostAddress.parse(json.optString("address")) ?: return null
        val uuid = json.optString("uuid").takeIf { it.isNotBlank() } ?: return null
        val added = json.optJSONArray("added") ?: JSONArray()
        return PcHostConfig(
            address = address,
            hostUuid = uuid,
            hostName = json.optString("name").ifBlank { "PC" },
            username = json.optString("user"),
            password = json.optString("pass"),
            certFingerprint = json.optString("cert"),
            autoAddSteam = json.optBoolean("steam", false),
            addedSteamIds = (0 until added.length()).map { added.optInt(it) }.filter { it > 0 }.toSet(),
            lastSteamAddAtMillis = json.optLong("steamAt", 0L),
            addedFolderPaths = json.optJSONArray("folders")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet() }.orEmpty(),
            playniteLinked = json.optBoolean("playnite", false),
            utilityRules = json.optInt("rules", 0),
        )
    }

    override suspend fun save(config: PcHostConfig) {
        val json = JSONObject()
            .put("address", config.address.text)
            .put("uuid", config.hostUuid)
            .put("name", config.hostName)
            .put("user", config.username)
            .put("pass", config.password)
            .put("cert", config.certFingerprint)
            .put("steam", config.autoAddSteam)
            .put("added", JSONArray(config.addedSteamIds.sorted()))
            .put("steamAt", config.lastSteamAddAtMillis)
            .put("folders", JSONArray(config.addedFolderPaths.sorted()))
            .put("playnite", config.playniteLinked)
            .put("rules", config.utilityRules)
        storage.write(NAME, cipher.encrypt(json.toString().toByteArray(Charsets.UTF_8)))
    }

    override suspend fun clear() = storage.write(NAME, null)

    companion object {
        const val NAME = "pchost"
    }
}
