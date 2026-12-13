package dev.odinportal.lumen.home.screens

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The SteamGridDB key screen with a controller: the page as a QR code and Open page, Paste, Save. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SteamGridDbKeyScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = (1..2).map { fakeGame(it) }, scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.runOnUiThread { controller.navigate(Destination.SteamGridDbKey) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        router.reset()
        scope.cancel()
    }

    private fun press(keyCode: Int, times: Int = 1) {
        repeat(times) {
            compose.runOnUiThread {
                router.onKeyDown(keyCode)
                router.onKeyUp(keyCode)
            }
            compose.waitForIdle()
        }
    }

    @Test
    fun theScreenShowsWhereToGetAKey() {
        compose.onNodeWithTag(SteamGridDbKeyKeys.QR).assertExists()
        compose.onNodeWithText("steamgriddb.com/profile/preferences/api").assertExists()
        compose.onNodeWithText(STEAMGRIDDB_ABOUT).assertExists()
        compose.onNodeWithText("Sign in with Steam, then generate an API key.").assertExists()
    }

    @Test
    fun focusStartsOnOpenPageWhichOpensTheKeyPage() {
        compose.onNodeWithTag(SteamGridDbKeyKeys.OPEN).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(STEAMGRIDDB_KEY_URL), shell.systemActions.openedUrls)
    }

    @Test
    fun pasteSavesAWholeKeyAtOnce() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        compose.runOnUiThread {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("key", " 0123456789abcdef0123456789abcdef\n"))
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag(SteamGridDbKeyKeys.PASTE).assertIsFocused()
        // a whole key pasted saves at once, no Save press (user, 2026-12-07)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals("0123456789abcdef0123456789abcdef", shell.artworkKeys.stored)
        assertNotEquals("saved, the screen closes", Destination.SteamGridDbKey, controller.navigator.current.destination)
    }

    @Test
    fun anEmptyClipboardSaysWhatToDo() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("The clipboard is empty. Copy the key on steamgriddb.com first.").assertExists()
    }

    @Test
    fun upReachesTheFieldAndDownComesBack() {
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag(SteamGridDbKeyKeys.FIELD).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag(SteamGridDbKeyKeys.OPEN).assertIsFocused()
    }
}
