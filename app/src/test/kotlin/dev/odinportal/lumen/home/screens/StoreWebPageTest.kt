package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Web page on a Store game's page: a second button when the main one opens the store's app, not the browser; A opens it once focused. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class StoreWebPageTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter
    private lateinit var folder: File
    private lateinit var shell: FakeShell

    private val game = StoreItem("steam", "Steam", "620", "Portal 2", null, price = "US$9.99", link = "https://store.steampowered.com/app/620")

    private object Offline : MetadataHttp {
        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
    }

    private fun start(opensInSteam: Boolean) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        folder = Files.createTempDirectory("store").toFile()
        File(folder, "store-cache.json").writeText(StoreCache.write(StoreState(lists = mapOf("steam:sale" to listOf(game)), loadedAt = 1L, country = "US")))
        val catalog = StoreCatalog(scope, Offline, folder, owned = { StoreOwned.NONE }, deviceCountry = { "US" }, io = Dispatchers.Main.immediate)
        shell = FakeShell(games = emptyList(), scope = scope, store = catalog)
        if (opensInSteam) shell.systemActions.appLinks = setOf(game.link)
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.runOnUiThread { controller.navigate(Destination.Store) }
        settle()
        compose.runOnUiThread { controller.navigate(Destination.StoreGame(game.store, game.id)) }
        settle()
    }

    @After
    fun tearDown() {
        if (!::router.isInitialized) return
        router.reset()
        scope.cancel()
        folder.deleteRecursively()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500L)
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        settle()
    }

    /** The check runs off the main thread: wait for the pill. */
    private fun awaitWebPill() {
        compose.waitUntil(5_000L) {
            compose.mainClock.advanceTimeBy(16L)
            compose.onAllNodesWithTag(STORE_GAME_WEB_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** User, 2026-12-07: no letter inside the buttons, so no X shortcut either; A on the focused button is the way. */
    @Test
    fun xDoesNothingAndAOnTheFocusedWebPageOpensIt() {
        start(opensInSteam = true)
        awaitWebPill()
        press(KeyEvent.KEYCODE_BUTTON_X)
        assertTrue("X is not a shortcut", shell.systemActions.openedInBrowser.isEmpty())
        assertTrue(shell.systemActions.openedUrls.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag(STORE_GAME_WEB_TAG).assertIsSelected()
        compose.onNodeWithTag(STORE_GAME_MAIN_TAG).assertIsNotSelected()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(game.link), shell.systemActions.openedInBrowser)
        assertTrue("the main button's link isn't opened", shell.systemActions.openedUrls.isEmpty())
    }

    @Test
    fun rightThenAPicksWebPageAndLeftGoesBackToTheMainPill() {
        start(opensInSteam = true)
        awaitWebPill()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(game.link), shell.systemActions.openedInBrowser)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(game.link), shell.systemActions.openedUrls)
        assertEquals(1, shell.systemActions.openedInBrowser.size)
    }

    @Test
    fun aTapOnThePillOpensTheWebPage() {
        start(opensInSteam = true)
        awaitWebPill()
        compose.onNodeWithTag(STORE_GAME_WEB_TAG).performClick()
        settle()
        assertEquals(listOf(game.link), shell.systemActions.openedInBrowser)
    }

    @Test
    fun noPillWhenTheMainOneAlreadyOpensTheBrowser() {
        start(opensInSteam = false)
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(STORE_GAME_WEB_TAG).fetchSemanticsNodes().isEmpty())
        press(KeyEvent.KEYCODE_BUTTON_X)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(shell.systemActions.openedInBrowser.isEmpty())
        assertEquals(listOf(game.link), shell.systemActions.openedUrls)
    }
}
