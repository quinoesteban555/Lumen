package dev.odinportal.lumen.core.library

import dev.odinportal.lumen.core.db.LumenDatabase
import dev.odinportal.lumen.core.db.SessionEntity
import dev.odinportal.lumen.core.pchost.HostApp
import dev.odinportal.lumen.core.pchost.PcHostApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The PC host's apps in the library: added, hidden when utility, gone with their history kept, pins left alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PcHostLibraryTest {
    private lateinit var db: LumenDatabase
    private lateinit var scope: CoroutineScope
    private val moonlight = PinSource()
    private val host = "11111111-2222-3333-4444-555555555555"

    @Before
    fun setUp() {
        db = LumenDatabase.createInMemory(RuntimeEnvironment.getApplication())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun app(name: String, id: String) = HostApp(name, id, null, null, emptyList(), remoteSession = false, lumenSteamAppId = null)

    private fun game(name: String, id: String) = PcHostApi.game(host, "gaming-pc", app(name, id))

    @Test
    fun newAppsComeInAndUtilityOnesHidden() = runBlocking {
        val repo = repository()
        val desktop = game("Desktop", "1")
        repo.applyHostApps(host, listOf(desktop, game("Hades II", "2"), game("Portal 2", "3")), hideIfNew = setOf(desktop.id))

        assertEquals(listOf("Hades II", "Portal 2"), repo.games.awaitSize(2).map { it.title })
        assertEquals(listOf("Desktop"), repo.hiddenGames.first { it.isNotEmpty() }.map { it.title })
    }

    @Test
    fun anUnhiddenUtilityAppStaysShown() = runBlocking {
        val repo = repository()
        val desktop = game("Desktop", "1")
        repo.applyHostApps(host, listOf(desktop), hideIfNew = setOf(desktop.id))
        repo.setHidden(desktop.id, false)
        repo.applyHostApps(host, listOf(desktop), hideIfNew = setOf(desktop.id))
        assertEquals(listOf("Desktop"), repo.games.awaitSize(1).map { it.title })
    }

    /** Lossless Scaling came in shown before it was a known utility: it hides once, and later the player's choice stands. */
    @Test
    fun anAppAlreadyShownHidesOnceWhenItsNameBecomesAUtility() = runBlocking {
        val repo = repository()
        val tool = game("Lossless Scaling", "1")
        repo.applyHostApps(host, listOf(tool, game("Hades II", "2")), emptySet())
        repo.games.awaitSize(2)

        repo.applyHostApps(host, listOf(tool, game("Hades II", "2")), setOf(tool.id), hideNow = setOf(tool.id))
        assertEquals(listOf("Lossless Scaling"), repo.hiddenGames.first { it.isNotEmpty() }.map { it.title })

        repo.setHidden(tool.id, false)
        repo.applyHostApps(host, listOf(tool, game("Hades II", "2")), setOf(tool.id))
        assertEquals(2, repo.games.awaitSize(2).size)
    }

    @Test
    fun anAppGoneFromTheHostLeavesButKeepsItsHistoryAndComesBackWithIt() = runBlocking {
        val repo = repository()
        val hades = game("Hades II", "2")
        repo.applyHostApps(host, listOf(hades, game("Portal 2", "3")), emptySet())
        repo.setFavourite(hades.id, true)
        db.sessionDao().insert(SessionEntity(0, hades.id, Integrations.MOONLIGHT_PACKAGE, 1_000, 61_000, "MOONLIGHT", null))

        repo.applyHostApps(host, listOf(game("Portal 2", "3")), emptySet())
        assertEquals(listOf("Portal 2"), repo.games.awaitSize(1).map { it.title })

        repo.applyHostApps(host, listOf(hades, game("Portal 2", "3")), emptySet())
        val back = repo.games.awaitSize(2).first { it.id == hades.id }
        assertEquals(60_000L, back.totalPlayMillis)
        assertTrue(back.isFavourite)
    }

    @Test
    fun pinsAndHandAddedAppsAreNeverTouched() = runBlocking {
        val repo = repository()
        // a pin of another app of the same host, and one added by hand
        moonlight.games = listOf(MoonlightSource.entry(host, "gaming-pc", "50", "Pinned game", false))
        repo.refresh()
        val manual = repo.addMoonlightApp(host, "gaming-pc", "60", "By hand", false)
        val manualBefore = db.gameDao().get(manual)!!

        repo.applyHostApps(host, listOf(game("Hades II", "2")), emptySet())
        repo.applyHostApps(host, emptyList(), emptySet())
        repo.forgetHost(host)

        assertEquals(listOf("Pinned game"), repo.games.awaitSize(1).map { it.title })
        assertEquals(manualBefore, db.gameDao().get(manual))
    }

    @Test
    fun aRescanOfThePinsKeepsTheImportsAndAPinOfAnImportIsOneGame() = runBlocking {
        val repo = repository()
        repo.applyHostApps(host, listOf(game("Hades II", "2"), game("Portal 2", "3")), emptySet())
        // the player also pinned Hades II in Moonlight: same host and app id
        moonlight.games = listOf(MoonlightSource.entry(host, "gaming-pc", "2", "Hades II", false))

        repo.refresh()

        val games = repo.games.awaitSize(2)
        assertEquals(setOf("Hades II", "Portal 2"), games.map { it.title }.toSet())
        assertEquals(host, games.first { it.title == "Hades II" }.launchExtras[PcHostApi.EXTRA_HOST])
    }

    @Test
    fun forgettingTheHostTakesItsGamesOut() = runBlocking {
        val repo = repository()
        repo.applyHostApps(host, listOf(game("Hades II", "2")), emptySet())
        repo.games.awaitSize(1)
        repo.forgetHost(host)
        repo.games.awaitSize(0)
        repo.refresh()
        assertEquals(0, repo.games.awaitSize(0).size)
    }

    @Test
    fun anOfflineHostsGamesSaySo() = runBlocking {
        val repo = repository()
        moonlight.games = listOf(MoonlightSource.entry("99999999-0000-0000-0000-000000000000", "other-pc", "7", "Other PC game", false))
        repo.refresh()
        repo.applyHostApps(host, listOf(game("Hades II", "2")), emptySet())
        repo.games.awaitSize(2)

        repo.setOfflineHosts(setOf(host))
        val offline = withTimeout(5_000) { repo.games.first { list -> list.any { it.hostOffline } } }
        assertTrue(offline.first { it.title == "Hades II" }.hostOffline)
        assertFalse(offline.first { it.title == "Other PC game" }.hostOffline)

        repo.setOfflineHosts(emptySet())
        withTimeout(5_000) { repo.games.first { list -> list.size == 2 && list.none { it.hostOffline } } }
        Unit
    }

    private fun repository() = AndroidLibraryRepository(
        context = RuntimeEnvironment.getApplication(),
        database = db,
        scope = scope,
        sources = listOf(moonlight),
        clock = { 5_000L },
    )

    private suspend fun StateFlow<List<GameEntry>>.awaitSize(size: Int): List<GameEntry> =
        withTimeout(5_000) { first { it.size == size } }

    private class PinSource : LibrarySource {
        override val source = GameSource.MOONLIGHT
        override val providerPackage: String? = null
        @Volatile var games: List<DiscoveredGame> = emptyList()
        override suspend fun discover(): List<DiscoveredGame> = games
    }
}
