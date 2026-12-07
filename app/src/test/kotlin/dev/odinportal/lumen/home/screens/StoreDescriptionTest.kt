package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import dev.odinportal.lumen.core.metadata.MetadataHttp
import dev.odinportal.lumen.core.store.StoreCache
import dev.odinportal.lumen.core.store.StoreCatalog
import dev.odinportal.lumen.core.store.StoreDetails
import dev.odinportal.lumen.core.store.StoreItem
import dev.odinportal.lumen.core.store.StoreLookup
import dev.odinportal.lumen.core.store.StoreOwned
import dev.odinportal.lumen.core.store.StoreState
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Store game's page with and without a description: it fills in when a store has one, and leaves no gap when not. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class StoreDescriptionTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var folder: File

    private val alice = StoreItem("gog", "GOG", "1170675521", "Alice VR", null, price = "US$0.49", oldPrice = "US$9.99", discount = 95, link = "https://www.gog.com/en/game/alice_vr")
    private val quiet = StoreItem("gog", "GOG", "42", "Quiet Game", null, price = "US$1.49", link = "https://www.gog.com/en/game/quiet")

    private class RouteHttp(private val routes: Map<String, String>) : MetadataHttp {
        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray =
            routes.entries.firstOrNull { url.contains(it.key) }?.value?.toByteArray() ?: throw IOException("offline: $url")

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
    }

    private fun start() {
        resetStoreSpot()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        folder = Files.createTempDirectory("store").toFile()
        File(folder, "store-cache.json").writeText(StoreCache.write(StoreState(lists = mapOf("gog:sale" to listOf(alice, quiet)), loadedAt = 1L, country = "US")))
        val http = RouteHttp(
            mapOf(
                "api.gog.com/products/1170675521" to """{"description":{"lead":"<p>Alice VR is a story-driven exploration game rich with puzzles and designed to be a singular VR adventure.</p>"},"screenshots":[]}""",
                "api.gog.com/products/42" to """{"description":{"lead":"<img src=\"https://items.gog.com/banner.png\">"},"screenshots":[]}""",
                "cheapshark.com/api/1.0/games?exact=1" to "[]",
            ),
        )
        val catalog = StoreCatalog(scope, http, folder, owned = { StoreOwned.NONE }, deviceCountry = { "US" }, io = Dispatchers.Main.immediate)
        val shell = FakeShell(games = emptyList(), scope = scope, store = catalog)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.runOnUiThread { controller.navigate(Destination.Store) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        resetStoreSpot()
        if (!::router.isInitialized) return
        router.reset()
        scope.cancel()
        folder.deleteRecursively()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
    }

    @Test
    fun aGogGameWithoutAFeedDescriptionGetsItsProductPageOne() {
        start()
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("Alice VR is a story-driven", substring = true).assertIsDisplayed()
    }

    @Test
    fun aGameWithNoDescriptionAnywhereShowsNoneAndKeepsNoRoom() {
        start()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(0, compose.onAllNodesWithText("story-driven", substring = true).fetchSemanticsNodes().size)
        compose.onNodeWithText("Quiet Game").assertIsDisplayed()
    }

    @Test
    fun theFactsLineKeepsItsRoomOnlyWhenFactsAreComing() {
        val steam = alice.copy(store = "steam", steamAppId = "1")
        assertTrue("Steam's details always bring facts", storeFactsRoom(steam, lookup = null))
        assertFalse("once they're in, the facts decide", storeFactsRoom(steam, StoreLookup(null)))
        assertFalse("an Epic game has no facts to wait for", storeFactsRoom(alice.copy(store = "epic"), lookup = null))
        assertFalse(storeFactsRoom(steam.copy(steamAppId = "0"), lookup = null))
    }

    @Test
    fun factsComeFromTheDetailsElseFromTheList() {
        val listed = alice.copy(genres = "Adventure · Puzzle", released = "27 Oct, 2016")
        assertEquals("the comma goes (QA 2026-12-05)", "Adventure · Puzzle   ·   27 Oct 2016", storeFacts(listed, null))
        val details = StoreDetails(about = null, released = "9 Dec, 2020", genres = "RPG", score = "Metacritic 86", shots = emptyList())
        assertEquals("RPG   ·   9 Dec 2020   ·   Metacritic 86", storeFacts(listed, details))
        assertEquals("", storeFacts(alice, null))
    }

    @Test
    fun aGamePageKeepsADescriptionLineOnlyWhileLookingOrWhenThereIsOne() {
        assertTrue(storeAboutRoom(null))
        assertTrue(storeAboutRoom(StoreLookup(StoreDetails("About it.", null, null, null, emptyList()))))
        assertFalse(storeAboutRoom(StoreLookup(null)))
        assertFalse(storeAboutRoom(StoreLookup(StoreDetails("", null, null, null, emptyList()))))
    }
}
