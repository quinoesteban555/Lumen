package dev.odinportal.lumen.core.retro

import dev.odinportal.lumen.core.metadata.CredentialState
import dev.odinportal.lumen.core.metadata.CredentialStore
import dev.odinportal.lumen.core.metadata.HttpStatusException
import dev.odinportal.lumen.core.metadata.MetadataHttp
import dev.odinportal.lumen.core.metadata.Sealed
import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.SecretCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.GeneralSecurityException

private fun fixture(name: String): String =
    requireNotNull(RetroAchievementsTest::class.java.getResource("/retroachievements/$name")) { name }.readText()

/** Answers by endpoint; records every URL asked for. */
private class FakeHttp : MetadataHttp {
    val urls = mutableListOf<String>()
    val answers = mutableMapOf<String, () -> String>()
    val threads = mutableListOf<Thread>()

    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray {
        urls += url
        threads += Thread.currentThread()
        val endpoint = url.substringAfter("/API/").substringBefore('?')
        val consoleOrGame = Regex("[?&](i|g)=(\\d+)").find(url)?.groupValues?.get(2)
        val answer = answers["$endpoint:$consoleOrGame"] ?: answers[endpoint] ?: throw HttpStatusException(url, 500)
        return answer().toByteArray()
    }

    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray =
        throw UnsupportedOperationException()
}

private class XorCipher : SecretCipher {
    var broken = false
    override fun encrypt(plaintext: ByteArray) = Sealed(byteArrayOf(3), plaintext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray())
    override fun decrypt(sealed: Sealed): ByteArray {
        if (broken) throw GeneralSecurityException("key invalidated")
        return sealed.ciphertext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }
}

private class MemoryStorage : SealedStorage {
    val values = mutableMapOf<String, Sealed>()
    override suspend fun read(name: String) = values[name]
    override suspend fun write(name: String, sealed: Sealed?) {
        if (sealed == null) values.remove(name) else values[name] = sealed
    }
}

private class FakeRomFiles : RomFiles {
    val files = mutableMapOf<String, Pair<String, ByteArray>>()
    var opens = 0
    override suspend fun info(documentUri: String): RomFileInfo? = files[documentUri]?.let { (name, bytes) -> RomFileInfo(name, bytes.size.toLong(), 1_000L) }
    override fun open(documentUri: String): InputStream? {
        opens++
        return files[documentUri]?.second?.let(::ByteArrayInputStream)
    }
}

@RunWith(RobolectricTestRunner::class)
class RetroAchievementsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val key = "AbCdEf0123456789AbCdEf0123456789"

    @Test
    fun theGameListIsReadWithItsHashes() {
        val games = RetroAchievementsApi.parseGameList(fixture("game_list.json"))
        assertEquals(2, games.size)
        assertEquals(RaGame(3684, "Advanced Busterhawk: Gley Lancer", setOf("8bd4a97783cda077c342173df0a9b51e", "a9a24a9b3da37b2b10b5b1d1b7f1f1aa"), 44), games[0])
        assertEquals(emptySet<String>(), games[1].hashes)
    }

    @Test
    fun progressIsReadInDisplayOrderWithUnlocksPointsAndHardcore() {
        val progress = RetroAchievementsApi.parseProgress(fixture("game_progress.json"))
        assertEquals(1, progress.id)
        assertEquals("Sonic the Hedgehog", progress.title)
        val items = progress.achievements.items
        assertEquals(listOf("That Was Easy", "Ring Collector", "Super Sonic"), items.map { it.info.name })
        assertEquals(listOf(3, 5, 25), items.map { it.info.points })
        assertEquals(listOf(true, true, false), items.map { it.unlocked })
        assertEquals(listOf(true, false, false), items.map { it.hardcore })
        assertEquals("https://media.retroachievements.org/Badge/250336.png", items[0].info.iconUrl)
        // 2016-03-12 17:47:29 UTC
        assertEquals(1457804849L, items[0].unlockedAtSeconds)
        assertEquals(24273 * 100.0 / 27080, items[0].info.percent!!, 0.0001)
        assertTrue(progress.achievements.playerKnown)
    }

    @Test
    fun aGameWithoutAchievementsSendsAnEmptyList() {
        val progress = RetroAchievementsApi.parseProgress("""{"ID":5,"Title":"X","NumDistinctPlayers":0,"Achievements":[]}""")
        assertTrue(progress.achievements.items.isEmpty())
    }

    @Test
    fun theProfileGivesTheUsernameAsSpelled() {
        assertEquals("MaxMilyin", RetroAchievementsApi.parseProfile(fixture("user_profile.json")))
        assertNull(RetroAchievementsApi.parseProfile("{}"))
        assertThrows(RaException::class.java) { RetroAchievementsApi.parseProfile("<html>") }
    }

    @Test
    fun callsCarryTheKeyAndUsernameAndErrorsNeverShowTheKey() = runBlocking {
        val http = FakeHttp()
        http.answers["API_GetGameList.php"] = { fixture("game_list.json") }
        val api = RetroAchievementsApi(http)
        api.gameList(1, key)
        val url = http.urls.single()
        assertTrue(url, url.startsWith("https://retroachievements.org/API/API_GetGameList.php?"))
        assertTrue(url.contains("i=1") && url.contains("h=1") && url.contains("f=1") && url.contains("y=$key"))

        http.answers["API_GetGameInfoAndUserProgress.php"] = { throw HttpStatusException("https://retroachievements.org/API/x?y=$key", 401) }
        val unauthorized = assertThrows(RaException::class.java) { runBlocking { api.gameProgress(1, "me", key) } }
        assertEquals(RetroAchievementsApi.WRONG_ACCOUNT, unauthorized.message)
        assertTrue(http.urls.last().contains("u=me") && http.urls.last().contains("g=1"))

        http.answers["API_GetGameInfoAndUserProgress.php"] = { throw HttpStatusException("https://retroachievements.org/API/x?y=$key", 429) }
        val busy = assertThrows(RaException::class.java) { runBlocking { api.gameProgress(1, "me", key) } }
        assertEquals(RetroAchievementsApi.BUSY, busy.message)

        http.answers["API_GetGameInfoAndUserProgress.php"] = { throw java.io.IOException("timeout for https://retroachievements.org/API/x") }
        val offline = assertThrows(RaException::class.java) { runBlocking { api.gameProgress(1, "me", key) } }
        assertEquals(RetroAchievementsApi.UNREACHABLE, offline.message)
        listOf(unauthorized, busy, offline).forEach { assertFalse(it.message!!.contains(key)) }
    }

    @Test
    fun credentialsAreStoredEncryptedAndCanBeRemoved() = runBlocking {
        val storage = MemoryStorage()
        val cipher = XorCipher()
        val store = CredentialStore(cipher, storage)
        assertEquals(CredentialState.ABSENT, store.retroAchievementsState())

        store.setRetroAchievements(" Player ", " $key ")
        assertEquals("Player", store.retroAchievementsUser())
        assertEquals(key, store.retroAchievementsKey())
        assertEquals(CredentialState.PRESENT, store.retroAchievementsState())
        storage.values.values.forEach { assertFalse(String(it.ciphertext, Charsets.UTF_8).contains(key)) }

        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.setRetroAchievements("Player", "not a key!") } }
        assertEquals(key, store.retroAchievementsKey())

        cipher.broken = true
        assertEquals(CredentialState.NEEDS_REENTRY, store.retroAchievementsState())
        cipher.broken = false

        store.setRetroAchievements("Player", null)
        assertEquals("Player", store.retroAchievementsUser())
        assertEquals(CredentialState.ABSENT, store.retroAchievementsState())
        store.setRetroAchievements(null, null)
        assertTrue(storage.values.isEmpty())
    }

    private class Harness(temp: TemporaryFolder) {
        val http = FakeHttp()
        val storage = MemoryStorage()
        val credentials = CredentialStore(XorCipher(), storage)
        val files = FakeRomFiles()
        var now = 1_000_000L
        val hashFile = temp.newFile("hashes.json").also { it.delete() }
        val listFolder = temp.newFolder("lists")
        fun manager() = RetroAchievementsManager(
            api = RetroAchievementsApi(http),
            credentials = credentials,
            files = files,
            hashes = RaHashCache(hashFile),
            lists = RaGameListCache(listFolder),
            scope = CoroutineScope(Dispatchers.Unconfined),
            clock = { now },
        )
    }

    private fun gameList(vararg games: Triple<Int, String, String?>): String = org.json.JSONArray().apply {
        games.forEach { (id, title, hash) ->
            put(org.json.JSONObject().put("ID", id).put("Title", title).put("NumAchievements", 3).put("Hashes", org.json.JSONArray(listOfNotNull(hash))))
        }
    }.toString()

    @Test
    fun signInChecksTheAccountThenSignOutForgetsIt() = runBlocking {
        val h = Harness(temp)
        h.http.answers["API_GetUserProfile.php"] = { fixture("user_profile.json") }
        val manager = h.manager()
        assertEquals(RaAccountState.SignedOut(), manager.state.value)

        manager.signIn("maxmilyin", key)
        assertEquals(RaAccountState.SignedIn("MaxMilyin"), manager.state.value)
        assertEquals(key, h.credentials.retroAchievementsKey())
        assertEquals("MaxMilyin", manager.backupUsername())
        // a new start reads the saved sign-in
        assertEquals(RaAccountState.SignedIn("MaxMilyin"), h.manager().state.value)

        manager.signOut()
        assertEquals(RaAccountState.SignedOut(), manager.state.value)
        assertNull(h.credentials.retroAchievementsKey())
    }

    @Test
    fun signInAndProgressCalledOnTheMainThreadReachTheNetworkOffIt() {
        // GitHub #3: Save on the sign-in page ran the request on the main thread (NetworkOnMainThreadException)
        val h = Harness(temp)
        h.http.answers["API_GetUserProfile.php"] = { fixture("user_profile.json") }
        h.http.answers["API_GetGameList.php"] = { fixture("game_list.json") }
        h.http.answers["API_GetGameInfoAndUserProgress.php"] = { fixture("game_progress.json") }
        var mainThread: Thread? = null
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "main").also { mainThread = it } }.asCoroutineDispatcher()
        main.use { dispatcher ->
            runBlocking(dispatcher) {
                h.manager().signIn("maxmilyin", key)
                val api = RetroAchievementsApi(h.http)
                api.gameList(1, key)
                api.gameProgress(1, "MaxMilyin", key)
            }
        }
        assertEquals(3, h.http.threads.size)
        assertTrue(mainThread != null)
        assertFalse(h.http.threads.toString(), mainThread in h.http.threads)
    }

    @Test
    fun aRejectedSignInKeepsNothing() = runBlocking {
        val h = Harness(temp)
        h.http.answers["API_GetUserProfile.php"] = { throw HttpStatusException("https://retroachievements.org/API/x", 401) }
        val manager = h.manager()
        val error = assertThrows(RaException::class.java) { runBlocking { manager.signIn("someone", key) } }
        assertEquals(RetroAchievementsApi.WRONG_ACCOUNT, error.message)
        assertTrue(h.storage.values.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { manager.signIn("someone", "short") } }
        Unit
    }

    @Test
    fun storedCredentialsThatCantBeReadStartSignedOut() = runBlocking {
        // issue 3 (2.0.0): unreadable stored credentials must not take the app down at start
        val h = Harness(temp)
        val unreadable = object : SealedStorage {
            override suspend fun read(name: String): Sealed? = throw IllegalArgumentException("bad base64")
            override suspend fun write(name: String, sealed: Sealed?) = Unit
        }
        val manager = RetroAchievementsManager(
            api = RetroAchievementsApi(h.http),
            credentials = CredentialStore(XorCipher(), unreadable),
            files = h.files,
            hashes = RaHashCache(h.hashFile),
            lists = RaGameListCache(h.listFolder),
            scope = CoroutineScope(Dispatchers.Unconfined),
            clock = { h.now },
        )
        val state = manager.state.value
        assertTrue(state.toString(), state is RaAccountState.SignedOut && state.reason != null)
        assertNull(manager.progress(RomRef("rom:gb:x", "gb", "u", "primary:ROMs/gb/x.gb", "X")))
    }

    @Test
    fun aKeystoreThatCantSealFailsWithASecurityExceptionAndKeepsNothing() = runBlocking {
        // issue 3: the sign-in screen answers this with a message (ShellController.signInToRetroAchievements)
        val h = Harness(temp)
        h.http.answers["API_GetUserProfile.php"] = { fixture("user_profile.json") }
        val failing = object : SecretCipher {
            override fun encrypt(plaintext: ByteArray): Sealed = throw GeneralSecurityException("Keystore")
            override fun decrypt(sealed: Sealed): ByteArray = throw GeneralSecurityException("Keystore")
        }
        val manager = RetroAchievementsManager(
            api = RetroAchievementsApi(h.http),
            credentials = CredentialStore(failing, h.storage),
            files = h.files,
            hashes = RaHashCache(h.hashFile),
            lists = RaGameListCache(h.listFolder),
            scope = CoroutineScope(Dispatchers.Unconfined),
            clock = { h.now },
        )
        assertThrows(GeneralSecurityException::class.java) { runBlocking { manager.signIn("maxmilyin", key) } }
        assertEquals(RaAccountState.SignedOut(), manager.state.value)
        assertTrue(h.storage.values.isEmpty())
    }

    @Test
    fun aRestoredUsernameFillsInTheSignInOnly() = runBlocking {
        val h = Harness(temp)
        val manager = h.manager()
        manager.restoreUsername("Player")
        assertEquals(RaAccountState.SignedOut("Player"), manager.state.value)
        assertNull(h.credentials.retroAchievementsKey())
        assertNull(manager.progress(RomRef("rom:gb:x", "gb", "u", "primary:ROMs/gb/x.gb", "X")))
    }

    @Test
    fun aCartridgeIsMatchedByHashOnceAndAnotherByTitle() = runBlocking {
        val h = Harness(temp)
        h.credentials.setRetroAchievements("Player", key)
        val prg = ByteArray(32_768) { (it % 251).toByte() }
        val headered = byteArrayOf('N'.code.toByte(), 'E'.code.toByte(), 'S'.code.toByte(), 0x1A) + ByteArray(12) + prg
        h.files.files["content://rom1"] = "Renamed (USA).nes" to headered
        h.files.files["content://rom2"] = "Super Game (Europe).nes" to ByteArray(100)
        h.http.answers["API_GetGameList.php:7"] = { gameList(Triple(10, "Some Game", RaHasher.md5(prg)), Triple(11, "~Homebrew~ Super Game", null)) }
        h.http.answers["API_GetGameList.php:81"] = { gameList() }
        h.http.answers["API_GetGameInfoAndUserProgress.php"] = { fixture("game_progress.json") }
        val manager = h.manager()

        val byHash = manager.progress(RomRef("rom:nes:1", "nes", "content://rom1", "primary:ROMs/nes/Renamed (USA).nes", "Renamed"))!!
        assertEquals(10, byHash.raGameId)
        assertEquals(RaMatch.HASH, byHash.match)
        assertEquals(2, byHash.unlocked)
        assertEquals(3, byHash.total)
        assertTrue(h.http.urls.last().contains("g=10") && h.http.urls.last().contains("u=Player"))

        val byTitle = manager.progress(RomRef("rom:nes:2", "nes", "content://rom2", "primary:ROMs/nes/Super Game (Europe).nes", "Super Game"))!!
        assertEquals(11, byTitle.raGameId)
        assertEquals(RaMatch.TITLE, byTitle.match)

        // the lists are fetched once a day, not per game
        assertEquals(2, h.http.urls.count { "API_GetGameList" in it })

        // a library refresh (a new manager, same files) doesn't read the ROM again or fetch the lists again
        val opens = h.files.opens
        val again = h.manager()
        h.now += 60_000
        assertEquals(10, again.progress(RomRef("rom:nes:1", "nes", "content://rom1", "primary:ROMs/nes/Renamed (USA).nes", "Renamed"))!!.raGameId)
        assertEquals(opens, h.files.opens)
        assertEquals(2, h.http.urls.count { "API_GetGameList" in it })

        // a day later the lists are fetched again
        h.now += RetroAchievementsManager.LIST_FRESH_MS
        h.manager().progress(RomRef("rom:nes:1", "nes", "content://rom1", "primary:ROMs/nes/Renamed (USA).nes", "Renamed"))
        assertEquals(4, h.http.urls.count { "API_GetGameList" in it })
    }

    @Test
    fun aDiscGameIsMatchedByTitleWithoutReadingTheFile() = runBlocking {
        val h = Harness(temp)
        h.credentials.setRetroAchievements("Player", key)
        h.files.files["content://disc"] = "Final Fantasy VII (USA) (Disc 1).chd" to ByteArray(10)
        h.http.answers["API_GetGameList.php:12"] = { gameList(Triple(11171, "Final Fantasy VII", "00000000000000000000000000000000")) }
        h.http.answers["API_GetGameInfoAndUserProgress.php"] = { fixture("game_progress.json") }
        val result = h.manager().progress(RomRef("rom:psx:1", "psx", "content://disc", "primary:ROMs/psx/ff7.chd", "Final Fantasy VII"))!!
        assertEquals(11171, result.raGameId)
        assertEquals(RaMatch.TITLE, result.match)
        assertEquals(0, h.files.opens)
    }

    @Test
    fun noMatchIsNullAndABusyServerIsAShortMessage() = runBlocking {
        val h = Harness(temp)
        h.credentials.setRetroAchievements("Player", key)
        h.files.files["content://gb"] = "Unknown.gb" to ByteArray(64)
        h.http.answers["API_GetGameList.php:4"] = { gameList(Triple(1, "Another Game", "11111111111111111111111111111111")) }
        val manager = h.manager()
        assertNull(manager.progress(RomRef("rom:gb:1", "gb", "content://gb", "primary:ROMs/gb/Unknown.gb", "Unknown")))

        h.http.answers["API_GetGameList.php:5"] = { throw HttpStatusException("https://retroachievements.org/API/x", 429) }
        h.files.files["content://gba"] = "Game.gba" to ByteArray(64)
        val error = assertThrows(RaException::class.java) {
            runBlocking { manager.progress(RomRef("rom:gba:1", "gba", "content://gba", "primary:ROMs/gba/Game.gba", "Game")) }
        }
        assertEquals(RetroAchievementsApi.BUSY, error.message)
    }
}
