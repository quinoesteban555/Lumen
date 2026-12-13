package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import dev.odinportal.lumen.core.metadata.MetadataHttp
import dev.odinportal.lumen.core.store.StoreCache
import dev.odinportal.lumen.core.store.StoreCatalog
import dev.odinportal.lumen.core.store.StoreItem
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The PS5-style Store (user, 2026-12-07): store tabs, rows of square cards, a featured banner, "See more", Browse with sort. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class StoreLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var folder: File
    private lateinit var controller: ShellController

    private fun game(store: String, id: String, title: String, price: String?, discount: Int = 0, free: Boolean = false, note: String? = null) =
        StoreItem(store, store.uppercase(), id, title, null, price = price, discount = discount, free = free, note = note, link = "https://example.com/$id")

    private val alice = game("gog", "1", "Alice VR", "US$0.49", discount = 95)
    private val disco = game("gog", "2", "Disco Elysium", "US$9.99", discount = 50)
    private val portal = game("steam", "3", "Portal 2", "US$1,234.00")
    private val hades = game("steam", "4", "Hades", "US$24.99", discount = 20)
    private val soon = game("steam", "5", "Zelda-like", null, note = "Coming soon")

    private object Offline : MetadataHttp {
        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
    }

    private fun start(
        lists: Map<String, List<StoreItem>> = mapOf("gog:sale" to listOf(alice, disco), "steam:top" to listOf(portal, hades), "steam:soon" to listOf(soon)),
        artBackground: Boolean = true,
    ) {
        resetStoreSpot()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        folder = Files.createTempDirectory("store").toFile()
        File(folder, "store-cache.json").writeText(StoreCache.write(StoreState(lists = lists, loadedAt = 1L, country = "US")))
        val catalog = StoreCatalog(scope, Offline, folder, owned = { StoreOwned.NONE }, deviceCountry = { "US" }, io = Dispatchers.Main.immediate)
        val shell = FakeShell(games = emptyList(), scope = scope, store = catalog)
        shell.settings.state.value = shell.settings.state.value.copy(storeArtBackground = artBackground)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.runOnUiThread { controller.navigate(Destination.Store) }
        settle()
    }

    private fun settle() {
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
        settle()
    }

    private fun noTabFocused() {
        STORE_PAGE_TABS.indices.forEach { i ->
            compose.onNode(hasTestTag(STORE_FOCUSED_TAG) and hasAnyAncestor(hasTestTag("$STORE_TAB_TAG:$i")), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private fun assertFocusIn(tag: String) {
        compose.onNode(hasTestTag(STORE_FOCUSED_TAG) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertExists()
    }

    @Test
    fun aTabsPageIsItsFirstRowThenTheBannerThenTheOtherRowsThenSeeMore() {
        val state = StoreState(lists = mapOf("gog:sale" to listOf(alice, disco), "steam:top" to listOf(portal, hades), "steam:soon" to listOf(soon)))
        val sections = storeSections(0, state)
        assertEquals(listOf("On sale", "Featured", "Top sellers", "Coming soon", "See more"), sections.map { it.title })
        assertEquals("the biggest discount is featured", alice, (sections[1] as StoreFeatured).item)
        val more = sections.last() as StoreSeeMore
        assertEquals(listOf(STORE_ALL_GAMES, "On sale", "Top sellers", "Coming soon"), more.sets.map { it.title })
        assertEquals(listOf("steam:sale", "epic:sale", "gog:sale", "steam:top", "epic:next", "steam:soon"), more.sets.first().keys)
        assertTrue("nothing loaded, no page", storeSections(0, StoreState()).isEmpty())
        assertNull(storeFeatured(emptyList()))
    }

    @Test
    fun pricesReadInEveryCurrencyAndBrowseSortsByThem() {
        assertEquals(0.49, storePriceValue(alice)!!, 0.001)
        assertEquals(1234.0, storePriceValue(portal)!!, 0.001)
        assertEquals(1234.56, storePriceValue(game("x", "a", "a", "1.234,56 €"))!!, 0.001)
        assertEquals(1980.0, storePriceValue(game("x", "a", "a", "¥1,980"))!!, 0.001)
        assertEquals(779.7, storePriceValue(game("x", "a", "a", "₱779.70"))!!, 0.001)
        assertEquals(0.0, storePriceValue(game("x", "a", "a", null, free = true))!!, 0.001)
        assertNull(storePriceValue(soon))
        val all = listOf(alice, disco, portal, hades, soon)
        assertEquals(all, sortStoreItems(all, StoreSort.FEATURED))
        assertEquals(listOf(alice, disco, hades, portal, soon), sortStoreItems(all, StoreSort.DISCOUNT))
        assertEquals("no price goes last", listOf(alice, disco, hades, portal, soon), sortStoreItems(all, StoreSort.PRICE_LOW))
        assertEquals(listOf(portal, hades, disco, alice, soon), sortStoreItems(all, StoreSort.PRICE_HIGH))
        assertEquals(listOf(alice, disco, hades, portal, soon), sortStoreItems(all, StoreSort.NAME))
    }

    @Test
    fun upAndDownMoveBetweenSectionsAndOnlyL1R1ChangeTheTabs() {
        start()
        compose.onNodeWithText("Featured").assertExists()
        assertFocusIn("$STORE_TILE_TAG:On sale:0")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocusIn("$STORE_TILE_TAG:On sale:1")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocusIn(STORE_FEATURED_TAG)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocusIn("$STORE_TILE_TAG:Top sellers:0")
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFocusIn("$STORE_TILE_TAG:On sale:1")
        // Up from the top row stays on it: the tabs never take the focus (user, 2026-12-07)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFocusIn("$STORE_TILE_TAG:On sale:1")
        noTabFocused()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        // Epic has nothing loaded here: nothing to focus, and still not the tabs
        compose.onNodeWithText("Nothing here right now.").assertExists()
        press(KeyEvent.KEYCODE_DPAD_UP)
        noTabFocused()
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertFocusIn("$STORE_TILE_TAG:Top sellers:0")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFocusIn("$STORE_TILE_TAG:Top sellers:0")
        noTabFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.StoreGame("steam", "3"), controller.navigator.current.destination)
    }

    @Test
    fun seeMoreOpensBrowseWhoseSortButtonReordersTheGridAndBackReturnsToTheTile() {
        start()
        repeat(4) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertFocusIn("$STORE_MORE_TAG:$STORE_ALL_GAMES")
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(STORE_SORT_LABEL_TAG).assertTextEquals("Sort by: Featured")
        assertFocusIn("$STORE_GRID_TAG:0")
        compose.onNode(hasText("Alice VR") and hasAnyAncestor(hasTestTag("$STORE_GRID_TAG:0"))).assertExists()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        repeat(3) { press(KeyEvent.KEYCODE_BUTTON_A) }
        compose.onNodeWithTag(STORE_SORT_LABEL_TAG).assertTextEquals("Sort by: Highest price")
        compose.onNode(hasText("Portal 2") and hasAnyAncestor(hasTestTag("$STORE_GRID_TAG:0"))).assertExists()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocusIn("$STORE_GRID_TAG:0")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocusIn("$STORE_GRID_TAG:1")
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(Destination.Store, controller.navigator.current.destination)
        assertFocusIn("$STORE_MORE_TAG:$STORE_ALL_GAMES")
    }

    @Test
    fun browseReachedByTheTabsShowsEveryGame() {
        start()
        // L1 from All wraps round to Browse: the grid was worked out (empty) on All and kept (seen on the device, 12-09)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        compose.onNodeWithTag(STORE_SORT_LABEL_TAG).assertExists()
        compose.onNodeWithText("Nothing here right now.").assertDoesNotExist()
        compose.onNode(hasText("Alice VR") and hasAnyAncestor(hasTestTag("$STORE_GRID_TAG:0"))).assertExists()
    }

    @Test
    fun touchTapsFocusThenOpen() {
        start()
        compose.onNodeWithTag(STORE_FEATURED_TAG).performClick()
        settle()
        assertFocusIn(STORE_FEATURED_TAG)
        compose.onNodeWithTag("$STORE_TAB_TAG:$BROWSE_TAB").performClick()
        settle()
        compose.onNodeWithTag(STORE_SORT_LABEL_TAG).assertExists()
        compose.onNodeWithTag(STORE_SORT_TAG).performClick()
        settle()
        compose.onNodeWithTag(STORE_SORT_LABEL_TAG).assertTextEquals("Sort by: Biggest discount")
        // Up from Browse's top row stays in the grid too
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFocusIn("$STORE_GRID_TAG:0")
        noTabFocused()
    }

    private fun pictured(item: StoreItem) = item.copy(image = "file:///nowhere/${item.id}.jpg")

    private fun backdrops(game: String?) = compose.onAllNodesWithTag(storeBackdropTag(game)).fetchSemanticsNodes().size

    @Test
    fun theBackgroundShowsTheFocusedGamesArt() {
        start(lists = mapOf("gog:sale" to listOf(pictured(alice), pictured(disco)), "steam:top" to listOf(pictured(portal))))
        assertEquals(1, backdrops("gog:1"))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("the backdrop follows the focus", 1, backdrops("gog:2"))
        assertEquals(0, backdrops("gog:1"))
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertFocusIn("$STORE_TILE_TAG:Top sellers:0")
        assertEquals(1, backdrops("steam:3"))
    }

    @Test
    fun theGameArtBackgroundCanBeTurnedOff() {
        start(lists = mapOf("gog:sale" to listOf(pictured(alice), pictured(disco))), artBackground = false)
        assertFocusIn("$STORE_TILE_TAG:On sale:0")
        assertEquals(0, backdrops("gog:1"))
        assertEquals(0, backdrops(null))
    }
}
