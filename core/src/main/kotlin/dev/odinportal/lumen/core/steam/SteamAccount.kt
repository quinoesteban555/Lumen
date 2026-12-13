package dev.odinportal.lumen.core.steam

import dev.odinportal.lumen.core.metadata.CredentialState
import dev.odinportal.lumen.core.metadata.CredentialStore
import dev.odinportal.lumen.core.metadata.SealedStorage
import dev.odinportal.lumen.core.metadata.SecretCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

sealed interface SteamAccountState {
    data object Loading : SteamAccountState

    /** [reason] explains a sign-out Lumen did on its own, e.g. a saved sign-in it can no longer decrypt. */
    data class SignedOut(val reason: String? = null) : SteamAccountState

    /**
     * [gameCount] is null until the owned games were fetched once; [syncError] names the HTTP status/eresult of the last
     * failure. [signInAgain]: Steam no longer renews this sign-in (refused, or the sign-in ran out), so the player's data
     * can't be kept up to date until they sign in again. [signInByMillis]: the sign-in runs out soon, at this time.
     * [familyGames]: how many games the player's Steam Family shares with them (null: none, or not fetched);
     * [familyError]: why the family's games couldn't be fetched (they need the QR sign-in's token, a Web API key won't do).
     * [ownProfile]: the signed-in profile's own account, not the one shared by everyone on this device.
     */
    data class SignedIn(
        val accountName: String?,
        val steamId: String,
        val gameCount: Int?,
        val syncing: Boolean = false,
        val syncError: String? = null,
        val signInAgain: Boolean = false,
        val signInByMillis: Long? = null,
        val familyGames: Int? = null,
        val familyError: String? = null,
        val ownProfile: Boolean = false,
    ) : SteamAccountState {
        val displayName: String get() = accountName ?: steamId
    }
}

/** The optional Steam account: QR sign-in, the owned-games list and sign-out. Lumen works the same without it. */
interface SteamAccount {
    val state: StateFlow<SteamAccountState>
    val qrState: StateFlow<SteamQrState>

    /** Starts a new QR sign-in, replacing any running one. */
    fun startQrSignIn()

    /** A QR sign-in for the signed-in profile only ([forProfile]); others keep the device's shared account. */
    fun startQrSignIn(forProfile: Boolean) = startQrSignIn()

    /** The profile now signed in to Lumen (null: no profiles); its own Steam account, if it has one, is used. */
    fun useProfile(id: String?) = Unit

    /** Deletes the Steam sign-in and games of a removed profile. */
    suspend fun forgetProfile(id: String) = Unit

    /** Stops polling and returns [qrState] to [SteamQrState.Idle]. */
    fun cancelQrSignIn()

    /** Fetches the owned games when signed in and the list is older than the sync age, or always with [force]. */
    fun syncOwnedGames(force: Boolean)

    /** Deletes the tokens and the owned-games list. */
    suspend fun signOut()

    /** [appId]'s achievements, with the player's unlocks when signed in. Throws [IOException] when Steam can't be read. */
    suspend fun achievements(appId: Int): GameAchievements

    /**
     * Whether the player's own Steam Web API key is stored (null until read). The sign-in's token is tried first (it reads
     * private profiles too); the key is the fallback when Steam won't renew the sign-in (public profiles only).
     */
    val webApiKey: StateFlow<CredentialState?>

    /** Keeps [key] encrypted, or removes it with null. Throws [IllegalArgumentException] when it isn't a Web API key. */
    suspend fun setWebApiKey(key: String?)
}

/**
 * One achievement and whether the player has it. [unlockedAtSeconds] is Steam's time with a Web API key; the token's API
 * doesn't say when, so it is 0 unless the caller knows (Lumen notes when it first sees an unlock). [hardcore]: unlocked
 * in RetroAchievements' hardcore mode.
 */
data class GameAchievement(val info: SteamAchievementInfo, val unlocked: Boolean, val unlockedAtSeconds: Long, val hardcore: Boolean = false)

/**
 * A game's achievements. [playerKnown] is false when signed out or when Steam wouldn't give the player's unlocks
 * ([playerError] then says why, e.g. a private profile); every achievement then reads as locked.
 */
data class GameAchievements(val items: List<GameAchievement>, val playerKnown: Boolean, val playerError: String?)

/**
 * The tokens of one signed-in account, and how renewing [accessToken] went: after a failure no renewal is tried before
 * [renewAfterMillis] ([renewFailures] in a row, [renewRefused] when Steam refused rather than asked to wait);
 * [renewedAtMillis] is the last success. [toString] never prints the tokens.
 */
data class SteamSession(
    val refreshToken: String,
    val accessToken: String?,
    val steamId: String,
    val accountName: String?,
    val renewAfterMillis: Long = 0L,
    val renewFailures: Int = 0,
    val renewRefused: Boolean = false,
    val renewedAtMillis: Long = 0L,
) {
    override fun toString(): String = "SteamSession(steamId=$steamId, accountName=$accountName)"
}

/** The Steam tokens, encrypted with a Keystore key (AES-GCM) before they reach storage. */
class SteamTokenStore(private val cipher: SecretCipher, private val storage: SealedStorage) {
    sealed interface Stored {
        data object Absent : Stored
        class Present(val session: SteamSession) : Stored

        /** Ciphertext exists but can't be decrypted or read (key invalidated, data tampered with). */
        data object Unreadable : Stored
    }

    suspend fun load(): Stored {
        val sealed = storage.read(NAME) ?: return Stored.Absent
        val json = try {
            JSONObject(String(cipher.decrypt(sealed), Charsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            return Stored.Unreadable
        } catch (_: JSONException) {
            return Stored.Unreadable
        }
        val refreshToken = json.optString("refresh_token")
        val steamId = json.optString("steamid")
        if (refreshToken.isEmpty() || steamId.isEmpty()) return Stored.Unreadable
        return Stored.Present(
            SteamSession(
                refreshToken = refreshToken,
                accessToken = json.optString("access_token").takeIf { it.isNotEmpty() },
                steamId = steamId,
                accountName = json.optString("account_name").takeIf { it.isNotEmpty() },
                renewAfterMillis = json.optLong("renew_after", 0L),
                renewFailures = json.optInt("renew_failures", 0).coerceAtLeast(0),
                renewRefused = json.optBoolean("renew_refused", false),
                renewedAtMillis = json.optLong("renewed_at", 0L),
            ),
        )
    }

    suspend fun save(session: SteamSession) {
        val json = JSONObject()
            .put("refresh_token", session.refreshToken)
            .put("access_token", session.accessToken ?: "")
            .put("steamid", session.steamId)
            .put("account_name", session.accountName ?: "")
            .put("renew_after", session.renewAfterMillis)
            .put("renew_failures", session.renewFailures)
            .put("renew_refused", session.renewRefused)
            .put("renewed_at", session.renewedAtMillis)
        storage.write(NAME, cipher.encrypt(json.toString().toByteArray(Charsets.UTF_8)))
    }

    suspend fun clear() = storage.write(NAME, null)

    companion object {
        /** Keystore alias of the Steam token key, separate from the provider-key alias. */
        const val KEY_ALIAS = "lumen.steam.v1"
        private const val NAME = "steam.session"
    }
}

class OwnedGamesSnapshot(val steamId: String, val fetchedAtMillis: Long, val games: List<OwnedSteamGame>)

interface OwnedGamesCache {
    suspend fun read(): OwnedGamesSnapshot?
    suspend fun write(snapshot: OwnedGamesSnapshot?)
}

/** The owned-games list as JSON in app-private storage (no tokens). Entries are validated again when read. */
class FileOwnedGamesCache(private val file: File) : OwnedGamesCache {
    override suspend fun read(): OwnedGamesSnapshot? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        decode(file.readText())
    }

    override suspend fun write(snapshot: OwnedGamesSnapshot?) {
        withContext(Dispatchers.IO) {
            if (snapshot == null) {
                if (file.exists() && !file.delete()) throw IOException("Couldn't delete ${file.name}")
                return@withContext
            }
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(encode(snapshot))
            if (!temp.renameTo(file)) throw IOException("Couldn't save ${file.name}")
        }
    }

    companion object {
        fun encode(snapshot: OwnedGamesSnapshot): String {
            val games = JSONArray()
            snapshot.games.forEach { game ->
                games.put(
                    JSONObject()
                        .put("appid", game.appId)
                        .put("name", game.name)
                        .put("playtime_forever", game.playtimeForeverMinutes)
                        .put("rtime_last_played", game.lastPlayedEpochSeconds),
                )
            }
            return JSONObject()
                .put("steamid", snapshot.steamId)
                .put("fetched_at", snapshot.fetchedAtMillis)
                .put("games", games)
                .toString()
        }

        /** Null when the file is not a snapshot; it is then fetched again. */
        fun decode(text: String): OwnedGamesSnapshot? = try {
            val json = JSONObject(text)
            val steamId = json.optString("steamid")
            val games = SteamWebApi.parseOwnedGames(SteamHttpResponse(200, null, JSONObject().put("response", json).toString()))
            if (steamId.isEmpty()) null else OwnedGamesSnapshot(steamId, json.optLong("fetched_at", 0L), games)
        } catch (_: JSONException) {
            null
        } catch (_: SteamApiException) {
            null
        }
    }
}

/**
 * [SteamAccount] over [SteamClient]. Tokens live in [tokens] (encrypted), the owned games in [cache]. The access token is
 * renewed through Steam's browser sign-in ([SteamClient.webAccessToken]) when it is within [REFRESH_MARGIN_MS] of its JWT
 * `exp`, or once after a 401/403. A failed renewal backs off ([RENEW_BACKOFF_MS], doubling up to [RENEW_BACKOFF_MAX_MS]),
 * so Steam isn't asked again on every call. The player's data is read with the token first (it works on private
 * profiles), then with the player's own Web API key in [keys] (public profiles), else the account shows it needs signing
 * in again. [onLibraryChanged] runs whenever the owned games change (fetched, or gone after sign-out). Nothing here logs.
 */
class SteamAccountManager(
    private val client: SteamClient,
    private val tokens: SteamTokenStore,
    private val cache: OwnedGamesCache,
    private val scope: CoroutineScope,
    private val deviceName: String,
    private val onLibraryChanged: () -> Unit,
    private val keys: CredentialStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : SteamAccount {
    private val accountState = MutableStateFlow<SteamAccountState>(SteamAccountState.Loading)
    private val qr = MutableStateFlow<SteamQrState>(SteamQrState.Idle)
    override val state: StateFlow<SteamAccountState> = accountState.asStateFlow()
    override val qrState: StateFlow<SteamQrState> = qr.asStateFlow()
    private val keyState = MutableStateFlow<CredentialState?>(null)
    override val webApiKey: StateFlow<CredentialState?> = keyState.asStateFlow()

    private val loaded = CompletableDeferred<Unit>()
    private val syncLock = Mutex()

    @Volatile private var session: SteamSession? = null

    /** Whether a sign-in is loaded; false until [awaitLoaded]. */
    val hasSession: Boolean get() = session != null

    @Volatile private var owned: OwnedGamesSnapshot? = null

    /** The games the player's Steam Family shares (not their own), for this run; null until fetched. */
    @Volatile private var family: Pair<String, List<OwnedSteamGame>>? = null
    private var qrJob: Job? = null
    private var syncJob: Job? = null

    /** Steam won't renew the sign-in (refused, or it ran out): only a new QR sign-in helps. */
    private class SignInNeeded : IOException(SteamPlayerErrors.SIGN_IN_AGAIN)

    /** Renewing is backing off after Steam asked to wait or failed; the old token has run out meanwhile. */
    private class RenewalPaused : IOException(SteamPlayerErrors.RENEWAL_PAUSED)

    private val renewLock = Mutex()

    init {
        scope.launch { load() }
    }

    private suspend fun load() {
        try {
            keyState.value = keys?.steamWebApiKeyState() ?: CredentialState.ABSENT
            when (val stored = tokens.load()) {
                SteamTokenStore.Stored.Absent -> accountState.value = SteamAccountState.SignedOut()
                SteamTokenStore.Stored.Unreadable -> {
                    tokens.clear()
                    cache.write(null)
                    accountState.value = SteamAccountState.SignedOut("Lumen couldn't read the saved Steam sign-in. Sign in again.")
                }
                is SteamTokenStore.Stored.Present -> {
                    val current = stored.session
                    session = current
                    owned = cache.read()?.takeIf { it.steamId == current.steamId }
                    accountState.value = withExpiry(SteamAccountState.SignedIn(current.accountName, current.steamId, owned?.games?.size), current)
                }
            }
        } finally {
            loaded.complete(Unit)
        }
    }

    /** Returns once the saved sign-in was read. */
    suspend fun awaitLoaded() = loaded.await()

    /**
     * The games the signed-in player's Steam Family shares with them, not owned by them: a game app (GameNative) may have
     * one installed. Empty when signed out, in no family, or not fetched yet. Doesn't wait.
     */
    fun familyGamesNow(): List<OwnedSteamGame> {
        val current = session ?: return emptyList()
        val (steamId, games) = family ?: return emptyList()
        if (steamId != current.steamId) return emptyList()
        val own = owned?.games.orEmpty().map { it.appId }.toSet()
        return games.filter { it.appId !in own }
    }

    /** The owned games of the signed-in account, or null when signed out or never fetched. */
    suspend fun ownedGames(): List<OwnedSteamGame>? {
        loaded.await()
        val current = session ?: return null
        return owned?.takeIf { it.steamId == current.steamId }?.games
    }

    /**
     * What is installed on the Steam client of the PC called [hostName] ([SteamClientComm.pickClient]), read with the
     * sign-in's token. Unavailable when Steam isn't open there, the PC is off, or Steam refuses; never a guess.
     */
    suspend fun installedGamesOn(hostName: String): PcSteamApps {
        loaded.await()
        val current = session ?: return PcSteamApps.SignedOut
        return try {
            val pc = SteamClientComm.pickClient(withToken(current) { client.clientSessions(it) }, hostName)
                ?: return PcSteamApps.Unavailable()
            val apps = withToken(current) { client.clientApps(it, pc.instanceId) }
            val names = ownedGames().orEmpty().associate { it.appId to it.name }
            PcSteamApps.Found(pc.machineName, apps.map { if (it.name == null) it.copy(name = names[it.appId]) else it })
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignInNeeded) {
            PcSteamApps.Unavailable("Sign in to Steam again in Settings.")
        } catch (_: SteamApiException) {
            PcSteamApps.Unavailable()
        } catch (e: RenewalPaused) {
            PcSteamApps.Unavailable(e.message)
        } catch (_: IOException) {
            PcSteamApps.Unavailable("Can't reach Steam.")
        } catch (_: IllegalArgumentException) {
            PcSteamApps.Unavailable()
        }
    }

    override fun startQrSignIn() {
        qrJob?.cancel()
        qr.value = SteamQrState.Idle
        qrJob = scope.launch {
            SteamQrSession(client, deviceName, ::completeSignIn, sleep).states().collect { qr.value = it }
        }
    }

    override fun cancelQrSignIn() {
        qrJob?.cancel()
        qrJob = null
        qr.value = SteamQrState.Idle
    }

    private suspend fun completeSignIn(login: SteamLogin) {
        loaded.await()
        syncJob?.cancelAndJoin()
        val next = SteamSession(login.refreshToken, login.accessToken, login.steamId, login.accountName)
        tokens.save(next)
        session = next
        if (owned?.steamId != next.steamId) {
            owned = null
            cache.write(null)
        }
        accountState.value = withExpiry(SteamAccountState.SignedIn(next.accountName, next.steamId, owned?.games?.size), next)
        syncOwnedGames(force = true)
    }

    override fun syncOwnedGames(force: Boolean) {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            loaded.await()
            if (!syncLock.tryLock()) return@launch
            try {
                val current = session ?: return@launch
                val last = owned
                val fresh = last != null && last.steamId == current.steamId && clock() - last.fetchedAtMillis < SYNC_MAX_AGE_MS
                if (!force && fresh) {
                    if (family?.first != current.steamId) fetchFamilyGames(current)
                    return@launch
                }
                updateSignedIn { it.copy(syncing = true) }
                val error = try {
                    fetchOwnedGames(current)
                    null
                } catch (e: CancellationException) {
                    updateSignedIn { it.copy(syncing = false) }
                    throw e
                } catch (e: IOException) {
                    when (e) {
                        is SignInNeeded, is RenewalPaused, is SteamApiException -> e.message
                        else -> "Can't reach Steam. (${e.message ?: e.javaClass.simpleName})"
                    }
                }
                val latest = session ?: current
                updateSignedIn { withExpiry(it.copy(syncing = false, syncError = error, gameCount = owned?.games?.size), latest) }
            } finally {
                syncLock.unlock()
            }
        }
    }

    private suspend fun fetchOwnedGames(start: SteamSession) {
        val games = try {
            withToken(start) { client.ownedGames(it, start.steamId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val key = keys?.steamWebApiKey()
            if (key == null || !keyMayHelp(e)) throw e
            try {
                client.ownedGamesWithKey(key, start.steamId)
            } catch (c: CancellationException) {
                throw c
            } catch (k: IOException) {
                throw if (e is SignInNeeded) e else k
            }
        }
        val snapshot = OwnedGamesSnapshot(start.steamId, clock(), games)
        cache.write(snapshot)
        owned = snapshot
        fetchFamilyGames(start, notify = false)
        onLibraryChanged()
    }

    /**
     * The family's shared games, best effort: a failure leaves them out until the next sync and says why in the account's
     * state (GitHub #7: family games missing with no word from Lumen).
     */
    private suspend fun fetchFamilyGames(start: SteamSession, notify: Boolean = true) {
        val shared = try {
            withToken(start) { client.familyGames(it, start.steamId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val reason = when (e) {
                is SignInNeeded, is RenewalPaused -> FAMILY_SIGN_IN_AGAIN
                else -> FAMILY_NOT_FETCHED
            }
            updateSignedIn { it.copy(familyError = reason) }
            return
        }
        val changed = family?.second != shared
        family = start.steamId to shared
        updateSignedIn { it.copy(familyGames = familyGamesNow().size.takeIf { count -> count > 0 }, familyError = null) }
        if (notify && changed && shared.isNotEmpty()) onLibraryChanged()
    }

    /** Calls [call] with a valid access token; after a 401/403 renews the token once (unless it was just renewed) and retries. */
    private suspend fun <T> withToken(start: SteamSession, call: suspend (String) -> T): T {
        val token = accessToken(start, forceRefresh = false)
        return try {
            call(token)
        } catch (e: SteamApiException) {
            if (!e.isUnauthorized) throw e
            val again = accessToken(session ?: start, forceRefresh = true)
            if (again == token) throw e
            call(again)
        }
    }

    /** Whether the Web API key is worth a try after the token path failed with [e]: not when Steam is merely unreachable. */
    private fun keyMayHelp(e: IOException) = e is SignInNeeded || e is RenewalPaused || e is SteamApiException

    private suspend fun accessToken(start: SteamSession, forceRefresh: Boolean): String = renewLock.withLock {
        val current = session?.takeIf { it.steamId == start.steamId && it.refreshToken == start.refreshToken } ?: start
        val now = clock()
        val token = current.accessToken
        val expiresAt = token?.let(SteamJwt::expiresAtMillis)
        // renewed by another caller while this one waited for the lock: that one is the fresh token
        val renewedMeanwhile = token != null && token != start.accessToken
        if (token != null && (!forceRefresh || renewedMeanwhile) && (expiresAt == null || expiresAt - now > REFRESH_MARGIN_MS)) return token
        // a token renewed moments ago that Steam still refuses won't be helped by another renewal
        if (forceRefresh && token != null && now - current.renewedAtMillis < MIN_FORCED_RENEWAL_MS) return token
        val refreshExpiresAt = SteamJwt.expiresAtMillis(current.refreshToken)
        if (refreshExpiresAt != null && refreshExpiresAt <= now) {
            updateSignedIn { it.copy(signInAgain = true, signInByMillis = null) }
            throw SignInNeeded()
        }
        val stillValid = token != null && !forceRefresh && (expiresAt == null || expiresAt > now)
        if (now < current.renewAfterMillis) {
            if (stillValid) return token!!
            throw if (current.renewRefused) SignInNeeded() else RenewalPaused()
        }
        val renewed = try {
            client.webAccessToken(current.refreshToken, current.steamId, sleep)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SteamApiException) {
            val limited = SteamWebLogin.isRateLimited(e.status, e.eresult)
            val refused = !limited && e.isUnauthorized
            val failures = current.renewFailures + 1
            val wait = (RENEW_BACKOFF_MS shl (failures - 1).coerceAtMost(BACKOFF_STEPS)).coerceAtMost(RENEW_BACKOFF_MAX_MS)
            keep(current.copy(renewAfterMillis = now + wait, renewFailures = failures, renewRefused = refused))
            if (refused) updateSignedIn { it.copy(signInAgain = true) }
            if (stillValid) return token!!
            throw when {
                refused -> SignInNeeded()
                limited -> RenewalPaused()
                else -> e
            }
        } catch (e: IOException) {
            // Steam unreachable: no backoff, the old token while it lasts
            if (stillValid) return token!!
            throw e
        }
        keep(current.copy(accessToken = renewed, renewAfterMillis = 0L, renewFailures = 0, renewRefused = false, renewedAtMillis = now))
        updateSignedIn { it.copy(signInAgain = false) }
        renewed
    }

    /** Saves [next] when it is still the signed-in session (not replaced by a sign-out or a new sign-in meanwhile). */
    private suspend fun keep(next: SteamSession) {
        val now = session ?: return
        if (now.steamId != next.steamId || now.refreshToken != next.refreshToken) return
        tokens.save(next)
        session = next
    }

    /** [state] with the sign-in's expiry: signing in again is needed once it ran out, and announced [EXPIRY_NOTICE_MS] before. */
    private fun withExpiry(state: SteamAccountState.SignedIn, current: SteamSession): SteamAccountState.SignedIn {
        val expiresAt = SteamJwt.expiresAtMillis(current.refreshToken)
        val now = clock()
        val expired = expiresAt != null && expiresAt <= now
        val soon = expiresAt?.takeIf { !expired && it - now <= EXPIRY_NOTICE_MS }
        return state.copy(signInAgain = expired || current.renewRefused, signInByMillis = soon)
    }

    override suspend fun achievements(appId: Int): GameAchievements {
        loaded.await()
        val infos = client.gameAchievements(appId)
        val current = session ?: return GameAchievements(infos.map { GameAchievement(it, false, 0L) }, playerKnown = false, playerError = null)
        fun locked(error: String?) = GameAchievements(infos.map { GameAchievement(it, false, 0L) }, playerKnown = false, playerError = error)
        val unlocked = try {
            withToken(current) { client.unlockedAchievements(it, current.steamId, appId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val key = keys?.steamWebApiKey()
            if (key == null || !keyMayHelp(e)) return locked(e.message)
            try {
                client.playerAchievements(key, current.steamId, appId)
            } catch (c: CancellationException) {
                throw c
            } catch (k: IOException) {
                return locked(if (e is SignInNeeded) e.message else k.message)
            }
        }
        return GameAchievements(
            infos.map { info -> GameAchievement(info, unlocked.matches(info), unlockedAtSeconds = unlocked.unlockedAt(info)) },
            playerKnown = true,
            playerError = null,
        )
    }

    override suspend fun signOut() {
        cancelQrSignIn()
        syncJob?.cancelAndJoin()
        loaded.await()
        tokens.clear()
        cache.write(null)
        // the key reads this account's data: it goes with the account
        keys?.setSteamWebApiKey(null)
        keyState.value = CredentialState.ABSENT
        session = null
        owned = null
        family = null
        accountState.value = SteamAccountState.SignedOut()
        onLibraryChanged()
    }

    override suspend fun setWebApiKey(key: String?) {
        loaded.await()
        val store = checkNotNull(keys) { "Lumen can't keep a Web API key here" }
        store.setSteamWebApiKey(key)
        keyState.value = store.steamWebApiKeyState()
        // fetched again at once with the key (or the token), so a wrong key or a private profile shows on the account row
        if (session != null) {
            syncJob?.cancelAndJoin()
            syncOwnedGames(force = true)
        }
    }

    private fun updateSignedIn(transform: (SteamAccountState.SignedIn) -> SteamAccountState.SignedIn) {
        accountState.update { if (it is SteamAccountState.SignedIn) transform(it) else it }
    }

    companion object {
        const val FAMILY_SIGN_IN_AGAIN = "Sign in to Steam again to see your family's games."
        const val FAMILY_NOT_FETCHED = "Steam didn't send your family's games. A tries again."
        const val SYNC_MAX_AGE_MS = 12L * 60 * 60 * 1000
        /** The access token is renewed when less than this is left of it. */
        const val REFRESH_MARGIN_MS = 60L * 60 * 1000

        /** After a failed renewal, the first wait; it doubles with each failure in a row up to [RENEW_BACKOFF_MAX_MS]. */
        const val RENEW_BACKOFF_MS = 15L * 60 * 1000
        const val RENEW_BACKOFF_MAX_MS = 12L * 60 * 60 * 1000
        private const val BACKOFF_STEPS = 8

        /** A 401/403 within this of the last renewal doesn't renew again (the token isn't the problem). */
        const val MIN_FORCED_RENEWAL_MS = 10L * 60 * 1000

        /** How long before the sign-in runs out the player is asked to sign in again. */
        const val EXPIRY_NOTICE_MS = 14L * 24 * 60 * 60 * 1000
    }
}
