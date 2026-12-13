package dev.odinportal.lumen.core.steam

import dev.odinportal.lumen.core.metadata.CredentialState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The Steam account per profile (GitHub/Reddit #22): a profile without its own sign-in uses the device's [shared] account;
 * signing in for a profile only ([startQrSignIn] with `forProfile`) gives it its own, which it uses instead. The shared
 * account keeps the storage it always had, so nothing changes for anyone after the update. [profileAccount] makes the
 * account of one profile (its own encrypted tokens, games list and Web API key); [onAccountChanged] runs when the account
 * in use changes with the profile.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSteamAccounts(
    private val shared: SteamAccountManager,
    private val scope: CoroutineScope,
    initialProfile: String?,
    private val onAccountChanged: () -> Unit,
    private val profileAccount: (String) -> SteamAccountManager,
) : SteamAccount {
    private val accounts = mutableMapOf<String, SteamAccountManager>()
    private val profile = MutableStateFlow(initialProfile?.let(::accountOf))
    private var profileId: String? = initialProfile
    private val qrAccount = MutableStateFlow(shared)

    private fun accountOf(id: String): SteamAccountManager = synchronized(accounts) { accounts.getOrPut(id) { profileAccount(id) } }

    override val state: StateFlow<SteamAccountState> = profile
        .flatMapLatest { own -> if (own == null) shared.state else combine(shared.state, own.state, ::pick) }
        .stateIn(scope, SharingStarted.Eagerly, profile.value?.let { pick(shared.state.value, it.state.value) } ?: shared.state.value)

    override val qrState: StateFlow<SteamQrState> = qrAccount
        .flatMapLatest { it.qrState }
        .stateIn(scope, SharingStarted.Eagerly, SteamQrState.Idle)

    override val webApiKey: StateFlow<CredentialState?> = state
        .flatMapLatest { (if ((it as? SteamAccountState.SignedIn)?.ownProfile == true) profile.value ?: shared else shared).webApiKey }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The profile's own account once signed in, else the shared one; [own] still loading reads as loading. */
    private fun pick(shared: SteamAccountState, own: SteamAccountState): SteamAccountState = when (own) {
        is SteamAccountState.SignedIn -> own.copy(ownProfile = true)
        SteamAccountState.Loading -> SteamAccountState.Loading
        is SteamAccountState.SignedOut -> shared
    }

    /** The account in use now, without waiting for the profile's sign-in to be read. */
    private fun inUseNow(): SteamAccountManager = profile.value?.takeIf { it.hasSession } ?: shared

    /** The account in use, once the profile's sign-in was read. */
    private suspend fun inUse(): SteamAccountManager {
        val own = profile.value ?: return shared
        own.awaitLoaded()
        return if (own.hasSession) own else shared
    }

    override fun useProfile(id: String?) {
        if (id == profileId) return
        profileId = id
        val before = profile.value?.takeIf { it.hasSession }
        val next = id?.let(::accountOf)
        profile.value = next
        scope.launch {
            next?.awaitLoaded()
            if (before != null || next?.hasSession == true) onAccountChanged()
        }
    }

    override suspend fun forgetProfile(id: String) {
        if (id == profileId) return
        val account = accountOf(id)
        account.awaitLoaded()
        account.signOut()
        synchronized(accounts) { accounts.remove(id) }
    }

    override fun startQrSignIn() = startQrSignIn(forProfile = false)

    override fun startQrSignIn(forProfile: Boolean) {
        val own = profile.value
        val target = if (own != null && (forProfile || own.hasSession)) own else shared
        if (qrAccount.value !== target) qrAccount.value.cancelQrSignIn()
        qrAccount.value = target
        target.startQrSignIn()
    }

    override fun cancelQrSignIn() = qrAccount.value.cancelQrSignIn()

    override fun syncOwnedGames(force: Boolean) {
        scope.launch { inUse().syncOwnedGames(force) }
    }

    /** Signs the account in use out: a profile's own account gives way to the shared one, the shared one signs everyone out. */
    override suspend fun signOut() = inUse().signOut()

    override suspend fun achievements(appId: Int): GameAchievements = inUse().achievements(appId)

    override suspend fun setWebApiKey(key: String?) = inUse().setWebApiKey(key)

    suspend fun ownedGames(): List<OwnedSteamGame>? = inUse().ownedGames()

    fun familyGamesNow(): List<OwnedSteamGame> = inUseNow().familyGamesNow()

    suspend fun installedGamesOn(hostName: String): PcSteamApps = inUse().installedGamesOn(hostName)
}
