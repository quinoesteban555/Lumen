package dev.odinportal.lumen.home.screens

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import dev.odinportal.lumen.core.metadata.CredentialState
import dev.odinportal.lumen.core.steam.SteamAccountState
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.FakeSteamAccount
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Steam Web API key: its row under the Steam account in Settings > Games, and its entry page, by controller and touch. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SteamWebApiKeyTest {
    @get:Rule
    val compose = createComposeRule()

    private val key = "0123456789ABCDEF0123456789abcdef"
    private var scope: CoroutineScope? = null
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter

    @After
    fun tearDown() {
        if (scope != null) router.reset()
        scope?.cancel()
    }

    private fun start(steam: FakeSteamAccount = FakeSteamAccount(SteamAccountState.SignedIn("gaben", "76561198000000001", gameCount = 3))) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { this.scope = it }
        shell = FakeShell(games = listOf(fakeGame(1)), scope = scope, steam = steam)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        controller.navigate(Destination.Settings)
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.waitForIdle()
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
    fun theRowSitsUnderTheSteamAccountAndTheDpadOpensIt() {
        start()
        repeat(12) { if (focusedTag() != SettingsGroup.ACCOUNTS.key) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(SettingsGroup.ACCOUNTS.key, focusedTag())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(SettingsKeys.STEAM_ACCOUNT, focusedTag())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(SettingsKeys.STEAM_WEB_API_KEY, focusedTag())
        compose.onNodeWithText("Steam Web API key").assertExists()
        compose.onNode(hasText("Not set") and hasAnyAncestor(hasTestTag(SettingsKeys.STEAM_WEB_API_KEY))).assertExists()
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY_REMOVE).assertDoesNotExist()

        press(KeyEvent.KEYCODE_BUTTON_A)

        assertEquals(Destination.SteamWebApiKey, controller.navigator.current.destination)
        compose.onNodeWithTag(SteamWebApiKeyKeys.OPEN).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.Settings, controller.navigator.current.destination)
        assertEquals("back on the key row, not the account row", SettingsKeys.STEAM_WEB_API_KEY, focusedTag())
    }

    @Test
    fun aSignInSteamNoLongerRenewsAsksToSignInAgainAndAOpensTheQrCode() {
        start(FakeSteamAccount(SteamAccountState.SignedIn("gaben", "76561198000000001", gameCount = 3, signInAgain = true)))
        repeat(12) { if (focusedTag() != SettingsGroup.ACCOUNTS.key) press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(SettingsKeys.STEAM_ACCOUNT, focusedTag())
        compose.onNode(hasText("Sign in again") and hasAnyAncestor(hasTestTag(SettingsKeys.STEAM_ACCOUNT))).assertExists()
        compose.onNodeWithText(dev.odinportal.lumen.core.steam.SteamPlayerErrors.SIGN_IN_AGAIN).assertExists()

        press(KeyEvent.KEYCODE_BUTTON_A)

        assertEquals(Destination.SteamSignIn, controller.navigator.current.destination)
        assertTrue("not a reload of the games", shell.steam.syncs.isEmpty())
    }

    @Test
    fun aSignInRunningOutSaysByWhen() {
        val at = java.time.LocalDate.of(2027, 6, 3).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        start(FakeSteamAccount(SteamAccountState.SignedIn("gaben", "76561198000000001", gameCount = 3, signInByMillis = at)))
        compose.showSettingsRow(SettingsKeys.STEAM_ACCOUNT)
        // a row's caption shows while it is focused
        compose.focusSettingsRow(SettingsKeys.STEAM_ACCOUNT)

        val text = "Sign in to Steam again by 3 June 2027 to keep achievements up to date."
        compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(SettingsKeys.STEAM_ACCOUNT))).assertExists()
        assertEquals("said once as a notice too, briefly", "Sign in by 3 Jun", controller.notice?.body)
        compose.onNode(hasText("gaben") and hasAnyAncestor(hasTestTag(SettingsKeys.STEAM_ACCOUNT))).assertExists()
    }

    @Test
    fun withoutASteamSignInThereIsNoKeyRow() {
        start(FakeSteamAccount())
        compose.showSettingsRow(SettingsKeys.STEAM_ACCOUNT)
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY).assertDoesNotExist()
    }

    @Test
    fun theEntryPageOpensSteamsKeyPageAndPasteSavesTheKey() {
        start()
        compose.runOnUiThread { controller.navigate(Destination.SteamWebApiKey) }
        compose.waitForIdle()
        compose.onNodeWithTag(SteamWebApiKeyKeys.QR).assertExists()
        compose.onNodeWithText("steamcommunity.com/dev/apikey").assertExists()
        compose.onNodeWithText(STEAM_WEB_API_KEY_ABOUT).assertExists()

        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(STEAM_WEB_API_KEY_URL), shell.systemActions.openedUrls)

        val context = ApplicationProvider.getApplicationContext<Application>()
        compose.runOnUiThread {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("key", " $key\n"))
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag(SteamWebApiKeyKeys.PASTE).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithTag(SteamWebApiKeyKeys.FIELD).assertTextEquals(key)
        compose.onNodeWithTag(SteamWebApiKeyKeys.SAVE).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)

        assertEquals(key, shell.steam.storedWebApiKey)
        assertEquals(Destination.Settings, controller.navigator.current.destination)
        compose.showSettingsRow(SettingsKeys.STEAM_WEB_API_KEY)
        compose.onNode(hasText("Set") and hasAnyAncestor(hasTestTag(SettingsKeys.STEAM_WEB_API_KEY))).assertExists()
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY_REMOVE).assertExists()
    }

    @Test
    fun aMalformedKeyIsRefusedByTouch() {
        start()
        compose.showSettingsRow(SettingsKeys.STEAM_WEB_API_KEY)
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY).performClick()
        compose.waitForIdle()
        assertEquals(Destination.SteamWebApiKey, controller.navigator.current.destination)

        compose.onNodeWithTag(SteamWebApiKeyKeys.FIELD).performTextInput("not-a-key")
        compose.onNodeWithTag(SteamWebApiKeyKeys.SAVE).performClick()
        compose.waitForIdle()

        assertNull(shell.steam.storedWebApiKey)
        assertEquals(Destination.SteamWebApiKey, controller.navigator.current.destination)
        compose.onNodeWithText("A Steam Web API key is 32 characters: digits 0-9 and letters A-F.").assertExists()
    }

    @Test
    fun anEmptyClipboardSaysWhereToCopyTheKey() {
        start()
        compose.runOnUiThread { controller.navigate(Destination.SteamWebApiKey) }
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("The clipboard is empty. Copy the key on steamcommunity.com first.").assertExists()
    }

    @Test
    fun removeForgetsTheKey() {
        val steam = FakeSteamAccount(SteamAccountState.SignedIn("gaben", "76561198000000001", gameCount = 3))
        start(steam)
        compose.runOnUiThread { kotlinx.coroutines.runBlocking { steam.setWebApiKey(key) } }
        compose.waitForIdle()
        compose.showSettingsRow(SettingsKeys.STEAM_WEB_API_KEY_REMOVE)
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY_REMOVE).performClick()
        compose.waitForIdle()

        assertNull(steam.storedWebApiKey)
        assertEquals(CredentialState.ABSENT, steam.webApiKey.value)
        compose.onNodeWithTag(SettingsKeys.STEAM_WEB_API_KEY_REMOVE).assertDoesNotExist()
    }

    @Test
    fun aBackupNeverHoldsTheKey() {
        val steam = FakeSteamAccount(SteamAccountState.SignedIn("gaben", "76561198000000001", gameCount = 3))
        start(steam)
        compose.runOnUiThread { kotlinx.coroutines.runBlocking { steam.setWebApiKey(key) } }

        val json = controller.currentBackup().toJson()

        assertFalse(json.contains(key, ignoreCase = true))
        assertFalse(json.contains("webapi", ignoreCase = true))
    }
}
