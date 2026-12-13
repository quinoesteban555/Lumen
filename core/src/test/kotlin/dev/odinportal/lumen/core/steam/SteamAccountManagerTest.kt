package dev.odinportal.lumen.core.steam

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SteamAccountManagerTest {
    private val http = FakeSteamHttp()
    private val cipher = XorCipher()
    private val storage = MemoryStorage()
    private val cache = MemoryOwnedGamesCache()
    private val now = 1_700_000_000_000L
    private var time = now
    private val pauses = mutableListOf<Long>()
    private var libraryChanges = 0

    private val gamesAnswer = """{"response":{"game_count":2,"games":[{"appid":10,"name":"Counter-Strike","playtime_forever":5},""" +
        """{"appid":1687950,"name":"Persona 5 Royal","playtime_forever":0,"rtime_last_played":0}]}}"""

    private val keys = dev.odinportal.lumen.core.metadata.CredentialStore(cipher, storage)
    private val ownedGamesUrl = "https://api.steampowered.com/IPlayerService/GetOwnedGames/v1/"

    private fun TestScope.manager() = SteamAccountManager(
        client = SteamClient(http),
        tokens = SteamTokenStore(cipher, storage),
        cache = cache,
        scope = this,
        deviceName = "Lumen (test)",
        onLibraryChanged = { libraryChanges++ },
        keys = keys,
        clock = { time },
        sleep = { pauses += it },
    )

    private fun signInAnswers(access: String = jwt(exp = now / 1000 + 7200)) {
        http.on(SteamWebApi.BEGIN_QR_URL, { ok("""{"response":{"client_id":"1","challenge_url":"https://s.team/q/1/1","request_id":"cmVx","interval":5}}""") })
        http.on(SteamWebApi.POLL_URL, { ok("""{"response":{"refresh_token":"${jwt()}","access_token":"$access","account_name":"gaben"}}""") })
    }

    @Test
    fun theFamilysSharedGamesAreKnownBesideTheOwnedOnes() = runTest {
        signInAnswers()
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        http.on(FakeSteamHttp.FAMILY_GROUP_URL, { ok("""{"response":{"family_groupid":"123456789"}}""") })
        http.on(
            FakeSteamHttp.SHARED_LIBRARY_URL,
            {
                ok(
                    """{"response":{"apps":[{"appid":1145350,"name":"Hades II","exclude_reason":0},""" +
                        """{"appid":10,"name":"Counter-Strike","exclude_reason":0},""" +
                        """{"appid":555,"name":"Not shareable","exclude_reason":3}]}}""",
                )
            },
        )
        val account = manager()
        account.startQrSignIn()
        advanceUntilIdle()

        // its own Counter-Strike and the one Steam won't share are left out
        assertEquals(listOf(OwnedSteamGame(1145350, "Hades II", 0, 0L)), account.familyGamesNow())
        // Settings' Steam Family row counts them
        val signedIn = account.state.value as SteamAccountState.SignedIn
        assertEquals(1, signedIn.familyGames)
        assertNull(signedIn.familyError)
        assertTrue(http.callsTo(FakeSteamHttp.SHARED_LIBRARY_URL).single().url.contains("family_groupid=123456789"))
        account.signOut()
        assertEquals(emptyList<OwnedSteamGame>(), account.familyGamesNow())
    }

    /** GitHub #7: family games missing with no word from Lumen; a failed fetch now says why. */
    @Test
    fun aFamilyThatCantBeFetchedIsSaidInTheAccountsStateAndClearedOnceItIs() = runTest {
        signInAnswers()
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        http.on(
            FakeSteamHttp.FAMILY_GROUP_URL,
            { SteamHttpResponse(500, null, "") },
            { ok("""{"response":{"family_groupid":"123456789"}}""") },
        )
        http.on(FakeSteamHttp.SHARED_LIBRARY_URL, { ok("""{"response":{"apps":[{"appid":1145350,"name":"Hades II","exclude_reason":0}]}}""") })
        val account = manager()
        account.startQrSignIn()
        advanceUntilIdle()

        val failed = account.state.value as SteamAccountState.SignedIn
        assertEquals("the owned games still come", 2, failed.gameCount)
        assertEquals(SteamAccountManager.FAMILY_NOT_FETCHED, failed.familyError)
        assertNull(failed.familyGames)

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val fetched = account.state.value as SteamAccountState.SignedIn
        assertNull(fetched.familyError)
        assertEquals(1, fetched.familyGames)
    }

    @Test
    fun signedOutWhenNothingIsStored() = runTest {
        val account = manager()
        advanceUntilIdle()

        assertEquals(SteamAccountState.SignedOut(), account.state.value)
        assertNull(account.ownedGames())
    }

    @Test
    fun qrSignInStoresEncryptedTokensAndFetchesOwnedGames() = runTest {
        signInAnswers()
        http.on("https://api.steampowered.com/IPlayerService/GetOwnedGames/v1/", { ok(gamesAnswer) })
        val account = manager()

        account.startQrSignIn()
        advanceUntilIdle()

        assertEquals(SteamQrState.Approved, account.qrState.value)
        assertEquals(SteamAccountState.SignedIn("gaben", STEAM_ID, gameCount = 2), account.state.value)
        assertEquals(listOf(10, 1687950), account.ownedGames()!!.map { it.appId })
        assertEquals(STEAM_ID, cache.snapshot!!.steamId)
        assertEquals(1, libraryChanges)
        val stored = String(storage.values.values.single().ciphertext, Charsets.UTF_8)
        assertFalse(stored.contains("eyJ"))
        assertFalse(stored.contains("gaben"))
        assertTrue(http.calls.none { it.url.contains("GenerateAccessTokenForApp") })
    }

    @Test
    fun storedSessionIsRestored() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 + 7200), STEAM_ID, "gaben"))
        cache.snapshot = OwnedGamesSnapshot(STEAM_ID, now, listOf(OwnedSteamGame(10, "Counter-Strike", 0, 0)))
        val account = manager()
        advanceUntilIdle()

        assertEquals(SteamAccountState.SignedIn("gaben", STEAM_ID, gameCount = 1), account.state.value)
        assertEquals(1, account.ownedGames()!!.size)

        account.syncOwnedGames(force = false)
        advanceUntilIdle()
        assertTrue("a fresh list is not fetched again", http.callsTo(ownedGamesUrl).isEmpty())
        // the family's games aren't kept: fetched once a run
        assertEquals(1, http.callsTo(FakeSteamHttp.FAMILY_GROUP_URL).size)
        account.syncOwnedGames(force = false)
        advanceUntilIdle()
        assertEquals(1, http.callsTo(FakeSteamHttp.FAMILY_GROUP_URL).size)
    }

    private fun renewalAnswers(webToken: String?, cookieJwt: String = jwt(exp = now / 1000 + 86_400)) {
        http.on(SteamWebLogin.FINALIZE_URL, { finalizeAnswer() })
        http.on(TRANSFER_URL, { transferAnswer(cookieJwt) })
        http.on(SteamWebLogin.ASYNC_CONFIG_URL, { asyncConfigAnswer(webToken) })
    }

    @Test
    fun nearlyExpiredAccessTokenIsRenewedThroughTheBrowserSignIn() = runTest {
        val refresh = jwt(exp = now / 1000 + 100 * 86_400)
        // under an hour left: renewed first
        SteamTokenStore(cipher, storage).save(SteamSession(refresh, jwt(exp = now / 1000 + 1800), STEAM_ID, null))
        val webToken = jwt(exp = now / 1000 + 86_400)
        renewalAnswers(webToken)
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        val finalize = http.callsTo(SteamWebLogin.FINALIZE_URL).single()
        assertEquals(refresh, finalize.fields!!["nonce"])
        assertTrue(Regex("[0-9a-f]{24}").matches(finalize.fields["sessionid"]!!))
        assertEquals("https://steamcommunity.com/login/home/?goto=", finalize.fields["redir"])
        assertEquals(
            mapOf("nonce" to "store-nonce", "auth" to "store-auth", "steamID" to STEAM_ID),
            http.callsTo(TRANSFER_URL).single().fields,
        )
        assertTrue("never a host outside the allowlist", http.calls.none { it.url.contains("help.steampowered.com") })
        val config = http.callsTo(SteamWebLogin.ASYNC_CONFIG_URL).single()
        assertTrue(config.cookies!!.getValue("steamLoginSecure").startsWith("$STEAM_ID%7C%7C"))
        assertEquals(finalize.fields["sessionid"], config.cookies["sessionid"])
        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains(webToken))
        assertTrue("the refused Web API renewal isn't asked for", http.calls.none { it.url.contains("GenerateAccessTokenForApp") })
        val stored = (SteamTokenStore(cipher, storage).load() as SteamTokenStore.Stored.Present).session
        assertEquals(webToken, stored.accessToken)
        assertEquals(now, stored.renewedAtMillis)
        assertFalse(String(storage.values.values.single().ciphertext, Charsets.UTF_8).contains(webToken))
        val state = account.state.value as SteamAccountState.SignedIn
        assertEquals(2, state.gameCount)
        assertFalse(state.signInAgain)
        assertNull(state.syncError)
    }

    @Test
    fun withoutAWebApiTokenTheCookiesJwtIsTheAccessToken() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), null, STEAM_ID, null))
        val cookieJwt = jwt(exp = now / 1000 + 86_400)
        renewalAnswers(webToken = null, cookieJwt = cookieJwt)
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains(cookieJwt))
        assertEquals(2, (account.state.value as SteamAccountState.SignedIn).gameCount)
    }

    @Test
    fun aFailedTransferIsTriedAgainAfterAPause() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), null, STEAM_ID, null))
        val webToken = jwt(exp = now / 1000 + 86_400)
        http.on(SteamWebLogin.FINALIZE_URL, { finalizeAnswer() })
        http.on(TRANSFER_URL, { networkDown() }, { SteamHttpResponse(200, null, "{}") }, { transferAnswer(jwt(exp = now / 1000 + 86_400)) })
        http.on(SteamWebLogin.ASYNC_CONFIG_URL, { asyncConfigAnswer(webToken) })
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        assertEquals(3, http.callsTo(TRANSFER_URL).size)
        assertEquals(listOf(500L, 500L), pauses)
        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains(webToken))
    }

    @Test
    fun unauthorizedFetchRenewsTheTokenOnceAndRetries() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 + 7200), STEAM_ID, null))
        renewalAnswers(jwt(exp = now / 1000 + 86_400))
        http.on(ownedGamesUrl, { SteamHttpResponse(401, null, "") }, { ok(gamesAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        assertEquals(1, http.callsTo(SteamWebLogin.FINALIZE_URL).size)
        val state = account.state.value as SteamAccountState.SignedIn
        assertEquals(2, state.gameCount)
        assertNull(state.syncError)
    }

    @Test
    fun aRefusedRenewalAsksToSignInAgainAndIsNotRetriedAtOnce() = runTest {
        lapsedSignIn()
        http.on(schemaUrl, { ok(schemaAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val set = account.achievements(1687950)

        val state = account.state.value as SteamAccountState.SignedIn
        assertTrue(state.signInAgain)
        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, state.syncError)
        assertFalse(set.playerKnown)
        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, set.playerError)
        assertEquals("backs off instead of asking again", 1, http.callsTo(SteamWebLogin.FINALIZE_URL).size)

        // still refused after a restart, without asking Steam
        val restarted = manager()
        advanceUntilIdle()
        assertTrue((restarted.state.value as SteamAccountState.SignedIn).signInAgain)
        assertEquals(1, http.callsTo(SteamWebLogin.FINALIZE_URL).size)
    }

    @Test
    fun aLaterSuccessfulRenewalClearsTheSignInAgainState() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 - 10), STEAM_ID, "gaben"))
        http.on(SteamWebLogin.FINALIZE_URL, { ok("""{"error":15}""", eresult = null) }, { finalizeAnswer() })
        val account = manager()
        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        assertTrue((account.state.value as SteamAccountState.SignedIn).signInAgain)

        time = now + SteamAccountManager.RENEW_BACKOFF_MS + 1
        val webToken = jwt(exp = time / 1000 + 86_400)
        http.on(TRANSFER_URL, { transferAnswer(jwt(exp = time / 1000 + 86_400)) })
        http.on(SteamWebLogin.ASYNC_CONFIG_URL, { asyncConfigAnswer(webToken) })
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        val state = account.state.value as SteamAccountState.SignedIn
        assertFalse(state.signInAgain)
        assertNull(state.syncError)
        assertEquals(2, state.gameCount)
    }

    @Test
    fun rateLimitedRenewalBacksOffAndDoublesTheWait() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 - 10), STEAM_ID, null))
        http.on(SteamWebLogin.FINALIZE_URL, { SteamHttpResponse(429, null, "") }, { ok("""{"error":84}""", eresult = null) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        var state = account.state.value as SteamAccountState.SignedIn
        assertEquals(SteamPlayerErrors.RENEWAL_PAUSED, state.syncError)
        assertFalse("a rate limit isn't a refusal", state.signInAgain)

        time = now + SteamAccountManager.RENEW_BACKOFF_MS - 1
        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        assertEquals("waits out the backoff", 1, http.callsTo(SteamWebLogin.FINALIZE_URL).size)

        time = now + SteamAccountManager.RENEW_BACKOFF_MS + 1
        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        assertEquals(2, http.callsTo(SteamWebLogin.FINALIZE_URL).size)
        val stored = (SteamTokenStore(cipher, storage).load() as SteamTokenStore.Stored.Present).session
        assertEquals(2, stored.renewFailures)
        assertEquals(time + 2 * SteamAccountManager.RENEW_BACKOFF_MS, stored.renewAfterMillis)
        state = account.state.value as SteamAccountState.SignedIn
        assertEquals(SteamPlayerErrors.RENEWAL_PAUSED, state.syncError)
    }

    @Test
    fun aStillValidTokenIsUsedWhileRenewingBacksOff() = runTest {
        // half an hour left: renewal is due, but Steam asks to wait
        val token = jwt(exp = now / 1000 + 1800)
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), token, STEAM_ID, null))
        http.on(SteamWebLogin.FINALIZE_URL, { SteamHttpResponse(429, null, "") })
        http.on(ownedGamesUrl, { ok(gamesAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()

        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains(token))
        assertNull((account.state.value as SteamAccountState.SignedIn).syncError)
    }

    @Test
    fun theSignInIsAnnouncedTwoWeeksBeforeItRunsOut() = runTest {
        val expiresAt = now + 10L * 24 * 60 * 60 * 1000
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(exp = expiresAt / 1000), jwt(exp = now / 1000 + 7200), STEAM_ID, null))
        val account = manager()
        advanceUntilIdle()

        val state = account.state.value as SteamAccountState.SignedIn
        assertEquals(expiresAt, state.signInByMillis)
        assertFalse(state.signInAgain)
        assertEquals(
            "Sign in to Steam again by 24 November 2023 to keep achievements up to date.",
            SteamPlayerErrors.signInBy(expiresAt, java.time.ZoneOffset.UTC),
        )
    }

    @Test
    fun aSignInFarFromRunningOutIsNotAnnounced() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(exp = now / 1000 + 100 * 86_400), jwt(exp = now / 1000 + 7200), STEAM_ID, null))
        val account = manager()
        advanceUntilIdle()

        assertNull((account.state.value as SteamAccountState.SignedIn).signInByMillis)
    }

    @Test
    fun aSignInThatRanOutAsksToSignInAgainWithoutAskingSteam() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(exp = now / 1000 - 10), jwt(exp = now / 1000 - 10), STEAM_ID, null))
        http.on(schemaUrl, { ok(schemaAnswer) })
        val account = manager()
        advanceUntilIdle()
        assertTrue((account.state.value as SteamAccountState.SignedIn).signInAgain)

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val set = account.achievements(1687950)

        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, (account.state.value as SteamAccountState.SignedIn).syncError)
        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, set.playerError)
        assertTrue(http.callsTo(SteamWebLogin.FINALIZE_URL).isEmpty())
    }

    @Test
    fun noMessageEverHoldsATokenOrCookie() = runTest {
        val refresh = jwt(exp = now / 1000 + 100 * 86_400)
        SteamTokenStore(cipher, storage).save(SteamSession(refresh, jwt(exp = now / 1000 - 10), STEAM_ID, null))
        val cookieJwt = jwt(sub = STEAM_ID, exp = now / 1000 + 3)
        http.on(SteamWebLogin.FINALIZE_URL, { finalizeAnswer() })
        // a transfer that never sets the cookie, then a refusal on the data call
        http.on(TRANSFER_URL, { SteamHttpResponse(500, 2, "steamLoginSecure=$STEAM_ID%7C%7C$cookieJwt") })
        http.on(schemaUrl, { ok(schemaAnswer) })
        val account = manager()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val messages = listOfNotNull(
            (account.state.value as SteamAccountState.SignedIn).syncError,
            account.achievements(1687950).playerError,
            account.state.value.toString(),
            (SteamTokenStore(cipher, storage).load() as SteamTokenStore.Stored.Present).session.toString(),
        )

        assertTrue(messages.first().contains("HTTP 500"))
        val secrets = listOf(refresh, cookieJwt, "store-nonce", "store-auth") + refresh.split('.') + cookieJwt.split('.').take(2)
        messages.forEach { message -> secrets.forEach { assertFalse(message, message.contains(it)) } }
    }

    @Test
    fun theAllowlistRefusesEveryOtherHost() {
        val allowed = listOf("login.steampowered.com", "steamcommunity.com", "store.steampowered.com")
        allowed.forEach { UrlConnectionSteamHttp.requireAllowed("https", it, web = true) }
        UrlConnectionSteamHttp.requireAllowed("https", "api.steampowered.com", web = false)
        val refused = listOf(
            Triple("http", "store.steampowered.com", true),
            Triple("https", "help.steampowered.com", true),
            Triple("https", "steamcommunity.com.evil.example", true),
            Triple("https", "evil.example", true),
            Triple("https", "api.steampowered.com", true),
            Triple("https", "login.steampowered.com", false),
            Triple("http", "api.steampowered.com", false),
        )
        refused.forEach { (protocol, host, web) ->
            try {
                UrlConnectionSteamHttp.requireAllowed(protocol, host, web)
                throw AssertionError("$protocol://$host was allowed")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun fetchFailureIsShownWithStatusAndKeepsTheOldList() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 + 7200), STEAM_ID, "gaben"))
        cache.snapshot = OwnedGamesSnapshot(STEAM_ID, 0L, listOf(OwnedSteamGame(10, "Counter-Strike", 0, 0)))
        http.on("https://api.steampowered.com/IPlayerService/GetOwnedGames/v1/", { SteamHttpResponse(500, 2, "") })
        val account = manager()

        account.syncOwnedGames(force = false)
        advanceUntilIdle()

        val state = account.state.value as SteamAccountState.SignedIn
        assertEquals("Steam didn't send your games: HTTP 500 (eresult 2)", state.syncError)
        assertEquals(1, state.gameCount)
        assertFalse(state.syncing)
        assertEquals(1, account.ownedGames()!!.size)
    }

    @Test
    fun unreadableStoredSessionSignsOutWithAReason() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), null, STEAM_ID, null))
        cipher.broken = true
        val account = manager()
        advanceUntilIdle()

        assertTrue((account.state.value as SteamAccountState.SignedOut).reason!!.contains("Sign in again"))
        assertTrue(storage.values.isEmpty())
    }

    @Test
    fun signOutDeletesTokensAndOwnedGames() = runTest {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(), STEAM_ID, "gaben"))
        cache.snapshot = OwnedGamesSnapshot(STEAM_ID, now, listOf(OwnedSteamGame(10, "Counter-Strike", 0, 0)))
        val account = manager()
        advanceUntilIdle()

        account.signOut()

        assertEquals(SteamAccountState.SignedOut(), account.state.value)
        assertTrue(storage.values.isEmpty())
        assertNull(cache.snapshot)
        assertNull(account.ownedGames())
        assertEquals(1, libraryChanges)
    }

    @Test
    fun ownedGamesCacheRoundTripsAndRevalidates() {
        val snapshot = OwnedGamesSnapshot(STEAM_ID, 42L, listOf(OwnedSteamGame(10, "Counter-Strike", 5, 1_700_000_000L)))

        val decoded = FileOwnedGamesCache.decode(FileOwnedGamesCache.encode(snapshot))!!

        assertEquals(STEAM_ID, decoded.steamId)
        assertEquals(42L, decoded.fetchedAtMillis)
        assertEquals(snapshot.games, decoded.games)
        assertNull(FileOwnedGamesCache.decode("garbage"))
        assertEquals(
            listOf(10),
            FileOwnedGamesCache.decode("""{"steamid":"$STEAM_ID","games":[{"appid":10,"name":"a"},{"appid":0,"name":"b"}]}""")!!.games.map { it.appId },
        )
    }

    // ---- the player's own Web API key ----

    private val webKey = "ABCDEF0123456789abcdef0123456789"
    private val schemaUrl = "https://api.steampowered.com/IPlayerService/GetGameAchievements/v1/"
    private val playerUrl = "https://api.steampowered.com/ISteamUserStats/GetPlayerAchievements/v1/"
    private val schemaAnswer = """{"response":{"achievements":[{"internal_name":"WON","localized_name":"Won"},{"internal_name":"LOST","localized_name":"Lost"}]}}"""

    /** A sign-in whose access token has lapsed and whose browser renewal Steam refuses (eresult 15). */
    private suspend fun lapsedSignIn() {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 - 10), STEAM_ID, "gaben"))
        http.on(SteamWebLogin.FINALIZE_URL, { ok("""{"error":15}""", eresult = null) })
    }

    @Test
    fun aRefusedRenewalFallsBackToTheKey() = runTest {
        lapsedSignIn()
        keys.setSteamWebApiKey(webKey)
        http.on(ownedGamesUrl, { ok(gamesAnswer, eresult = null) })
        http.on(schemaUrl, { ok(schemaAnswer) })
        http.on(playerUrl, {
            ok("""{"playerstats":{"achievements":[{"apiname":"WON","achieved":1,"unlocktime":1690000000},{"apiname":"LOST","achieved":0}],"success":true}}""", eresult = null)
        })
        val account = manager()
        advanceUntilIdle()
        assertEquals(dev.odinportal.lumen.core.metadata.CredentialState.PRESENT, account.webApiKey.value)

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val set = account.achievements(1687950)

        assertEquals(2, (account.state.value as SteamAccountState.SignedIn).gameCount)
        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains("key=$webKey"))
        assertTrue(http.calls.none { it.url.contains("access_token") })
        assertEquals("renewal tried once, then backed off", 1, http.callsTo(SteamWebLogin.FINALIZE_URL).size)
        assertTrue("the key reads the data, but the sign-in still needs renewing", (account.state.value as SteamAccountState.SignedIn).signInAgain)
        assertNull((account.state.value as SteamAccountState.SignedIn).syncError)
        assertTrue(set.playerKnown)
        assertNull(set.playerError)
        assertEquals(listOf(true, false), set.items.map { it.unlocked })
        assertEquals(1_690_000_000L, set.items[0].unlockedAtSeconds)
    }

    @Test
    fun aRefusedRenewalAndAPrivateProfileAskToSignInAgainAndNoMessageHoldsTheKey() = runTest {
        lapsedSignIn()
        keys.setSteamWebApiKey(webKey)
        http.on(ownedGamesUrl, { ok("""{"response":{}}""", eresult = null) })
        http.on(schemaUrl, { ok(schemaAnswer) })
        http.on(playerUrl, { SteamHttpResponse(403, null, """{"playerstats":{"error":"Profile is not public","success":false}}""") })
        val account = manager()
        advanceUntilIdle()

        account.syncOwnedGames(force = true)
        advanceUntilIdle()
        val set = account.achievements(1687950)

        // the key can't read a private profile: signing in again is what helps
        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, set.playerError)
        val syncError = (account.state.value as SteamAccountState.SignedIn).syncError!!
        assertEquals(SteamPlayerErrors.SIGN_IN_AGAIN, syncError)
        listOf(set.playerError!!, syncError).forEach { assertFalse(it, it.contains(webKey, ignoreCase = true)) }
    }

    @Test
    fun aRefusedKeyOrANetworkFailureNeverPutsTheKeyInTheMessage() = runTest {
        // renewing is rate-limited (not refused), so the key's own answer is what the player sees
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 - 10), STEAM_ID, "gaben"))
        http.on(SteamWebLogin.FINALIZE_URL, { SteamHttpResponse(429, null, "") })
        keys.setSteamWebApiKey(webKey)
        http.on(schemaUrl, { ok(schemaAnswer) })
        http.on(playerUrl, { SteamHttpResponse(403, null, "<html>Forbidden</html>") }, { networkDown() })
        val account = manager()
        advanceUntilIdle()

        val refused = account.achievements(1687950).playerError!!
        val offline = account.achievements(1687950).playerError!!

        assertEquals(SteamPlayerErrors.KEY_REJECTED, refused)
        assertFalse(offline, offline.contains(webKey, ignoreCase = true))
    }

    @Test
    fun savingAKeyFetchesTheGamesWithItAndSigningOutRemovesIt() = runTest {
        lapsedSignIn()
        http.on(ownedGamesUrl, { ok(gamesAnswer, eresult = null) })
        val account = manager()
        advanceUntilIdle()
        assertEquals(dev.odinportal.lumen.core.metadata.CredentialState.ABSENT, account.webApiKey.value)

        account.setWebApiKey(webKey)
        advanceUntilIdle()

        assertEquals(dev.odinportal.lumen.core.metadata.CredentialState.PRESENT, account.webApiKey.value)
        assertTrue(http.callsTo(ownedGamesUrl).single().url.contains("key=$webKey"))
        assertThrowsIllegal { account.setWebApiKey("not-a-key") }
        assertEquals(webKey, keys.steamWebApiKey())

        account.signOut()

        assertNull(keys.steamWebApiKey())
        assertEquals(dev.odinportal.lumen.core.metadata.CredentialState.ABSENT, account.webApiKey.value)
        assertTrue(storage.values.isEmpty())
    }

    private suspend fun assertThrowsIllegal(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("expected IllegalArgumentException")
    }
}
