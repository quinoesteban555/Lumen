package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.core.metadata.MetadataHttp
import dev.odinportal.lumen.core.store.StoreCatalog
import dev.odinportal.lumen.core.store.StoreOwned
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.ui.ChoiceListKeys
import dev.odinportal.lumen.home.ui.hintTag
import java.io.File
import java.io.IOException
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

/** QA 2026-12-05: "Store opens on" (six choices, the last row on screen) opened its list over the hint bar. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SettingsChoiceListTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var router: InputRouter

    private fun offlineStore(scope: CoroutineScope): StoreCatalog {
        val folder = File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "store").apply { deleteRecursively(); mkdirs() }
        val offline = object : MetadataHttp {
            override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray = throw IOException("offline")
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray =
                throw IOException("offline")
        }
        return StoreCatalog(scope, offline, folder, owned = { StoreOwned.NONE }, deviceCountry = { "US" }, io = Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        if (!::router.isInitialized) return
        router.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    private fun focusedTag(): String? = compose.onAllNodes(isFocused()).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    @Test
    fun aLongListOnTheLastRowStaysAboveTheHintBar() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shell = FakeShell(games = listOf(fakeGame(1)), scope = scope, store = offlineStore(scope))
        val controller = ShellController(shell.deps, startWithOnboarding = false)
        controller.navigate(Destination.Settings)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()

        repeat(12) { if (focusedTag() != SettingsGroup.STORE.key) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(SettingsGroup.STORE.key, focusedTag())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(40) { if (focusedTag() != SettingsKeys.STORE_START_TAB) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(SettingsKeys.STORE_START_TAB, focusedTag())
        press(KeyEvent.KEYCODE_BUTTON_A)

        val list = compose.onNodeWithTag(ChoiceListKeys.LIST).fetchSemanticsNode()
        val bottom = list.positionInRoot.y + list.size.height
        val hints = compose.onNodeWithTag(hintTag(InputAction.BACK)).fetchSemanticsNode()
        assertTrue("the list (bottom $bottom) ends above the hints (${hints.positionInRoot.y})", bottom <= hints.positionInRoot.y)
    }
}
