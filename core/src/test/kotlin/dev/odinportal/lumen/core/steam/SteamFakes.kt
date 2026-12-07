package dev.odinportal.lumen.core.steam

import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.Sealed
import dev.odinportal.lumen.core.metadata.SecretCipher
import java.io.IOException
import java.util.Base64

const val STEAM_ID = "76561198000000001"

fun jwt(sub: String? = STEAM_ID, exp: Long? = null): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    val claims = listOfNotNull(sub?.let { "\"sub\":\"$it\"" }, exp?.let { "\"exp\":$it" }).joinToString(",")
    val header = encoder.encodeToString("""{"alg":"EdDSA","typ":"JWT"}""".toByteArray())
    val payload = encoder.encodeToString("{$claims}".toByteArray())
    return "$header.$payload.c2lnbmF0dXJl"
}

fun ok(json: String, eresult: Int? = 1) = SteamHttpResponse(200, eresult, json)

/** Answers each endpoint from its own queue and records every call. Throwing an [IOException] stands for a network failure. */
class FakeSteamHttp : SteamHttp {
    class Call(val url: String, val fields: Map<String, String>?, val cookies: Map<String, String>? = null)

    val calls = mutableListOf<Call>()
    private val queues = mutableMapOf<String, ArrayDeque<() -> SteamHttpResponse>>()

    init {
        // every owned-games sync also asks for the Steam Family's games: by default the player is in no family
        on(FAMILY_GROUP_URL, { ok("""{"response":{"is_not_member_of_any_group":true}}""") })
    }

    companion object {
        const val FAMILY_GROUP_URL = "https://api.steampowered.com/IFamilyGroupsService/GetFamilyGroupForUser/v1/"
        const val SHARED_LIBRARY_URL = "https://api.steampowered.com/IFamilyGroupsService/GetSharedLibraryApps/v1/"
    }

    fun on(endpoint: String, vararg answers: () -> SteamHttpResponse) {
        if (endpoint == FAMILY_GROUP_URL) queues.remove(endpoint)
        queues.getOrPut(endpoint) { ArrayDeque() }.addAll(answers)
    }

    fun callsTo(endpoint: String) = calls.filter { it.url.startsWith(endpoint) }

    override suspend fun get(url: String): SteamHttpResponse {
        calls += Call(url, null)
        return answer(url)
    }

    override suspend fun postForm(url: String, fields: Map<String, String>): SteamHttpResponse {
        calls += Call(url, fields)
        return answer(url)
    }

    override suspend fun browser(url: String, fields: Map<String, String>?, cookies: Map<String, String>): SteamHttpResponse {
        val parsed = java.net.URL(url)
        UrlConnectionSteamHttp.requireAllowed(parsed.protocol, parsed.host, web = true)
        calls += Call(url, fields, cookies)
        return answer(url)
    }

    private fun answer(url: String): SteamHttpResponse {
        val endpoint = queues.keys.firstOrNull { url.startsWith(it) } ?: throw AssertionError("Unexpected call to ${url.substringBefore('?')}")
        val queue = queues.getValue(endpoint)
        val next = if (queue.size > 1) queue.removeFirst() else queue.firstOrNull() ?: throw AssertionError("No answer left for $endpoint")
        return next()
    }
}

class XorCipher : SecretCipher {
    var broken = false
    override fun encrypt(plaintext: ByteArray) = Sealed(byteArrayOf(1), plaintext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray())
    override fun decrypt(sealed: Sealed): ByteArray {
        if (broken) throw java.security.GeneralSecurityException("key invalidated")
        return sealed.ciphertext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }
}

class MemoryStorage : SealedStorage {
    val values = mutableMapOf<String, Sealed>()
    override suspend fun read(name: String) = values[name]
    override suspend fun write(name: String, sealed: Sealed?) {
        if (sealed == null) values.remove(name) else values[name] = sealed
    }
}

class MemoryOwnedGamesCache(var snapshot: OwnedGamesSnapshot? = null) : OwnedGamesCache {
    override suspend fun read() = snapshot
    override suspend fun write(snapshot: OwnedGamesSnapshot?) {
        this.snapshot = snapshot
    }
}

fun networkDown(): SteamHttpResponse = throw IOException("Network is unreachable")

const val TRANSFER_URL = "https://store.steampowered.com/login/settoken"

/** finalizelogin's answer: the store's transfer, and one to a host Lumen never calls. */
fun finalizeAnswer(steamId: String = STEAM_ID) = SteamHttpResponse(
    200,
    null,
    """{"steamID":"$steamId","redir":"https://steamcommunity.com/login/home/?goto=","transfer_info":[""" +
        """{"url":"$TRANSFER_URL","params":{"nonce":"store-nonce","auth":"store-auth"}},""" +
        """{"url":"https://help.steampowered.com/login/settoken","params":{"nonce":"help-nonce","auth":"help-auth"}}],"primaryDomain":"steamcommunity.com"}""",
)

/** A transfer's answer setting the store's steamLoginSecure cookie around [jwt]. */
fun transferAnswer(jwt: String, steamId: String = STEAM_ID) =
    SteamHttpResponse(200, null, """{"result":1}""", mapOf("steamLoginSecure" to "$steamId%7C%7C$jwt", "steamCountry" to "GB%7Cabc"))

fun asyncConfigAnswer(token: String?) =
    SteamHttpResponse(200, null, if (token == null) """{"success":1,"data":{}}""" else """{"success":1,"data":{"webapi_token":"$token"}}""")
