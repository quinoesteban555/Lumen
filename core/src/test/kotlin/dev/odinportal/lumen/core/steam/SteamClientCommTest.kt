package dev.odinportal.lumen.core.steam

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Steam's client-comm answers. The fixtures follow the field names and types of SteamDatabase's
 * `webui/service_clientcomm.proto` in Steam's usual JSON shape (`{"response":{...}}`, uint64 as strings); they are not
 * recorded from a live account.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SteamClientCommTest {
    private val sessionsAnswer = """{"response":{"sessions":[
        {"client_instanceid":"8174012930419834112","protocol_version":65580,"os_name":"Windows 11","machine_name":"TONKY","os_type":20,"device_type":1,"realm":1},
        {"client_instanceid":"5019283746501928374","protocol_version":65580,"os_name":"SteamOS","machine_name":"steamdeck","os_type":-184,"device_type":3,"realm":1}
    ],"refetch_interval_sec":60}}"""

    private val appsAnswer = """{"response":{"bytes_available":"512000000000","apps":[
        {"appid":1145350,"app":"Hades II","category":"","app_type":"game","favorite":false,"auto_update":true,"installed":true,"available_on_platform":true,"bytes_required":"10000000"},
        {"appid":228980,"app":"Steamworks Common Redistributables","app_type":"tool","installed":true},
        {"appid":"620","app":"Portal 2","app_type":"Game","installed":true},
        {"appid":400,"app":"Portal","app_type":"game"},
        {"appid":220,"app":"Half-Life 2","app_type":"game","installed":true,"uninstalling":true},
        {"appid":0,"app":"bad"},
        {"app":"no id"},
        "junk"
    ],"refetch_interval_sec_full":60}}"""

    @Test
    fun theSessionsAreRead() {
        val sessions = SteamClientComm.parseSessions(ok(sessionsAnswer))
        assertEquals(listOf("8174012930419834112", "5019283746501928374"), sessions.map { it.instanceId })
        assertEquals("TONKY", sessions[0].machineName)
        assertEquals(20, sessions[0].osType)
        assertEquals(-184, sessions[1].osType)
        // a number id, a missing one and an empty answer
        assertEquals("42", SteamClientComm.parseSessions(ok("""{"response":{"sessions":[{"client_instanceid":42},{"machine_name":"x"}]}}""")).single().instanceId)
        assertEquals(emptyList<SteamClientSession>(), SteamClientComm.parseSessions(ok("""{"response":{}}""")))
    }

    @Test
    fun refusalsAndBadAnswersThrow() {
        assertThrows(SteamApiException::class.java) { SteamClientComm.parseSessions(SteamHttpResponse(401, null, "")) }
        assertThrows(SteamApiException::class.java) { SteamClientComm.parseSessions(ok("{}", eresult = EResult.ACCESS_DENIED)) }
        assertThrows(SteamApiException::class.java) { SteamClientComm.parseApps(ok("<html>")) }
    }

    @Test
    fun onlyInstalledAppsAreKept() {
        val apps = SteamClientComm.parseApps(ok(appsAnswer))
        // Portal: no "installed" while others have it (protobuf JSON leaves false out); Half-Life 2 is being uninstalled
        assertEquals(listOf(1145350, 228980, 620), apps.map { it.appId })
        assertEquals("game", apps[2].appType)
        assertEquals("tool", apps[1].appType)
        // no app says either way: the installed filter of the request is trusted
        val unflagged = SteamClientComm.parseApps(ok("""{"response":{"apps":[{"appid":400,"app":"Portal"}]}}"""))
        assertEquals(listOf(SteamClientApp(400, "Portal", null, null)), unflagged)
        assertEquals(emptyList<SteamClientApp>(), SteamClientComm.parseApps(ok("""{"response":{}}""")))
    }

    @Test
    fun thePcIsTheClientOfItsNameElseTheOnlyDesktop() {
        val windows = SteamClientSession("1", "TONKY", 20, "Windows 11")
        val other = SteamClientSession("2", "DESKTOP-AB12", 16, "Windows 10")
        val deck = SteamClientSession("3", "steamdeck", -184, "SteamOS")
        val phone = SteamClientSession("4", "Pixel", -500, "Android")
        assertEquals(windows, SteamClientComm.pickClient(listOf(other, windows, deck), "tonky"))
        assertEquals(windows, SteamClientComm.pickClient(listOf(other, windows), "Tonky.local"))
        // no name match: the only desktop online, never a phone
        assertEquals(other, SteamClientComm.pickClient(listOf(other, phone), "gaming-pc"))
        // two desktops and none of that name: no guess
        assertNull(SteamClientComm.pickClient(listOf(other, deck), "gaming-pc"))
        assertNull(SteamClientComm.pickClient(listOf(phone), "gaming-pc"))
        assertNull(SteamClientComm.pickClient(emptyList(), "gaming-pc"))
        assertFalse(SteamClientComm.isDesktop(null))
        assertFalse(SteamClientComm.isDesktop(-1))
        assertTrue(SteamClientComm.isDesktop(0))
        assertTrue(SteamClientComm.isDesktop(-102))
    }

    @Test
    fun theUrlsCarryTheTokenAndTheInstalledFilter() {
        assertEquals("https://api.steampowered.com/IClientCommService/GetAllClientLogonInfo/v1/?access_token=a.b.c", SteamClientComm.logonInfoUrl("a.b.c"))
        val url = SteamClientComm.appListUrl("a.b.c", "8174012930419834112")
        assertTrue(url.startsWith(SteamClientComm.APP_LIST_URL))
        assertTrue(url.contains("client_instanceid=8174012930419834112"))
        assertTrue(url.contains("filters=installed"))
        assertThrows(IllegalArgumentException::class.java) { SteamClientComm.appListUrl("a.b.c", "1&x=2") }
    }

    // --- through the account ---

    private val http = FakeSteamHttp()
    private val cipher = XorCipher()
    private val storage = MemoryStorage()
    private val now = 1_700_000_000_000L

    private suspend fun TestScope.signedIn(): SteamAccountManager {
        SteamTokenStore(cipher, storage).save(SteamSession(jwt(), jwt(exp = now / 1000 + 7200), STEAM_ID, "gaben"))
        val cache = MemoryOwnedGamesCache(OwnedGamesSnapshot(STEAM_ID, now, listOf(OwnedSteamGame(400, "Portal", 0, 0))))
        return SteamAccountManager(SteamClient(http), SteamTokenStore(cipher, storage), cache, this, "Lumen (test)", {}, clock = { now }, sleep = {})
    }

    @Test
    fun theAccountReadsTheGamesOfThePcsClient() = runTest {
        http.on(SteamClientComm.LOGON_INFO_URL, { ok(sessionsAnswer) })
        http.on(SteamClientComm.APP_LIST_URL, { ok("""{"response":{"apps":[{"appid":1145350,"app":"Hades II","app_type":"game","installed":true},{"appid":400,"installed":true}]}}""") })
        val account = signedIn()
        advanceUntilIdle()

        val found = account.installedGamesOn("tonky") as PcSteamApps.Found
        assertEquals("TONKY", found.machineName)
        // a missing name comes from the owned games
        assertEquals(listOf("Hades II", "Portal"), found.apps.map { it.name })
        assertTrue(http.callsTo(SteamClientComm.APP_LIST_URL).single().url.contains("client_instanceid=8174012930419834112"))
    }

    @Test
    fun noClientOrARefusalIsUnavailableAndSignedOutSaysSo() = runTest {
        http.on(SteamClientComm.LOGON_INFO_URL, { ok("""{"response":{"sessions":[]}}""") }, { SteamHttpResponse(500, null, "") })
        val account = signedIn()
        advanceUntilIdle()
        assertEquals(PcSteamApps.Unavailable(), account.installedGamesOn("tonky"))
        assertEquals(PcSteamApps.Unavailable(), account.installedGamesOn("tonky"))
        assertTrue(http.callsTo(SteamClientComm.APP_LIST_URL).isEmpty())

        account.signOut()
        assertEquals(PcSteamApps.SignedOut, account.installedGamesOn("tonky"))
    }

    @Test
    fun noMessageHoldsTheToken() = runTest {
        http.on(SteamClientComm.LOGON_INFO_URL, { throw java.io.IOException("UnknownHostException") })
        val account = signedIn()
        advanceUntilIdle()
        val result = account.installedGamesOn("tonky") as PcSteamApps.Unavailable
        assertEquals("Can't reach Steam.", result.reason)
    }
}
