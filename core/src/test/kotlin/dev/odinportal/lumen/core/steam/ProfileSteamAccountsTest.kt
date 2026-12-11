package dev.odinportal.lumen.core.steam

import dev.odinportal.lumen.core.metadata.CredentialStore
import dev.odinportal.lumen.core.metadata.PrefixedSealedStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #22: a Steam account per profile, the device's shared account for every profile without its own. Runs in backgroundScope (the state flows never end), so [runCurrent], not advanceUntilIdle. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileSteamAccountsTest {
    private val http = FakeSteamHttp()
    private val cipher = XorCipher()
    private val storage = MemoryStorage()
    private val sharedCache = MemoryOwnedGamesCache()
    private val profileCaches = mutableMapOf<String, MemoryOwnedGamesCache>()
    private val now = 1_700_000_000_000L
    private var accountChanges = 0

    private val ownedGamesUrl = "https://api.steampowered.com/IPlayerService/GetOwnedGames/v1/"

    private fun TestScope.account(storage: dev.odinportal.lumen.core.metadata.SealedStorage, cache: OwnedGamesCache) = SteamAccountManager(
        client = SteamClient(http),
        tokens = SteamTokenStore(cipher, storage),
        cache = cache,
        scope = backgroundScope,
        deviceName = "Lumen (test)",
        onLibraryChanged = {},
        keys = CredentialStore(cipher, storage),
        clock = { now },
        sleep = {},
    )

    private fun TestScope.accounts(profile: String?) = ProfileSteamAccounts(
        shared = account(storage, sharedCache),
        scope = backgroundScope,
        initialProfile = profile,
        onAccountChanged = { accountChanges++ },
    ) { id -> account(PrefixedSealedStorage(storage, "profile.$id."), profileCaches.getOrPut(id) { MemoryOwnedGamesCache() }) }

    private suspend fun signedInBeforeTheUpdate() {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 + 7200), STEAM_ID, "family"))
        sharedCache.snapshot = OwnedGamesSnapshot(STEAM_ID, now, listOf(OwnedSteamGame(10, "Counter-Strike", 0, 0)))
    }

    private fun qrAnswers(steamId: String, name: String) {
        http.on(SteamWebApi.BEGIN_QR_URL, { ok("""{"response":{"client_id":"1","challenge_url":"https://s.team/q/1/1","request_id":"cmVx","interval":5}}""") })
        http.on(
            SteamWebApi.POLL_URL,
            { ok("""{"response":{"refresh_token":"${jwt(sub = steamId)}","access_token":"${jwt(sub = steamId, exp = now / 1000 + 7200)}","account_name":"$name"}}""") },
        )
        http.on(ownedGamesUrl, { ok("""{"response":{"game_count":1,"games":[{"appid":1145350,"name":"Hades II","playtime_forever":0}]}}""") })
    }

    private fun profileKeys(id: String) = storage.values.keys.filter { it.startsWith("profile.$id.") }

    @Test
    fun everyProfileKeepsTheSignInFromBeforeTheUpdate() = runTest {
        signedInBeforeTheUpdate()
        val steam = accounts(profile = "p1")
        runCurrent()

        assertEquals(SteamAccountState.SignedIn("family", STEAM_ID, gameCount = 1), steam.state.value)
        assertEquals(listOf(10), steam.ownedGames()!!.map { it.appId })
        steam.useProfile("p2")
        runCurrent()
        assertEquals(SteamAccountState.SignedIn("family", STEAM_ID, gameCount = 1), steam.state.value)
        assertEquals("the account in use didn't change", 0, accountChanges)
    }

    @Test
    fun aProfilesOwnSignInIsUsedOnlyByThatProfile() = runTest {
        signedInBeforeTheUpdate()
        qrAnswers(OTHER_ID, "kid")
        val steam = accounts(profile = "p1")
        runCurrent()

        steam.startQrSignIn(forProfile = true)
        runCurrent()

        assertEquals(SteamAccountState.SignedIn("kid", OTHER_ID, gameCount = 1, ownProfile = true), steam.state.value)
        assertEquals(listOf(1145350), steam.ownedGames()!!.map { it.appId })
        assertTrue(profileKeys("p1").isNotEmpty())
        // the shared account is untouched
        assertEquals(STEAM_ID, (SteamTokenStore(cipher, storage).load() as SteamTokenStore.Stored.Present).session.steamId)

        steam.useProfile("p2")
        runCurrent()
        assertEquals(SteamAccountState.SignedIn("family", STEAM_ID, gameCount = 1), steam.state.value)
        assertEquals(listOf(10), steam.ownedGames()!!.map { it.appId })

        steam.useProfile("p1")
        runCurrent()
        assertEquals(OTHER_ID, (steam.state.value as SteamAccountState.SignedIn).steamId)
        assertEquals("the library is read again at each change of account", 2, accountChanges)
    }

    @Test
    fun signingOutOfAProfilesOwnAccountGoesBackToTheSharedOne() = runTest {
        signedInBeforeTheUpdate()
        qrAnswers(OTHER_ID, "kid")
        val steam = accounts(profile = "p1")
        runCurrent()
        steam.startQrSignIn(forProfile = true)
        runCurrent()

        steam.signOut()
        runCurrent()

        assertEquals(SteamAccountState.SignedIn("family", STEAM_ID, gameCount = 1), steam.state.value)
        assertTrue(profileKeys("p1").isEmpty())
        assertEquals(null, profileCaches.getValue("p1").snapshot)
    }

    @Test
    fun signingInAgainWithoutAnOwnAccountSignsInTheSharedOne() = runTest {
        qrAnswers(STEAM_ID, "family")
        val steam = accounts(profile = "p1")
        runCurrent()

        steam.startQrSignIn()
        runCurrent()

        assertEquals(SteamAccountState.SignedIn("family", STEAM_ID, gameCount = 1), steam.state.value)
        assertTrue(profileKeys("p1").isEmpty())
        assertTrue(SteamTokenStore(cipher, storage).load() is SteamTokenStore.Stored.Present)
    }

    @Test
    fun aRemovedProfilesSignInIsDeleted() = runTest {
        signedInBeforeTheUpdate()
        SteamTokenStore(cipher, PrefixedSealedStorage(storage, "profile.p2.")).save(SteamSession(jwt(sub = OTHER_ID), null, OTHER_ID, "kid"))
        val steam = accounts(profile = "p1")
        runCurrent()

        steam.forgetProfile("p2")
        runCurrent()

        assertTrue(profileKeys("p2").isEmpty())
        assertFalse("the shared sign-in stays", storage.values.isEmpty())
    }

    private companion object {
        const val OTHER_ID = "76561198000000002"
    }
}
