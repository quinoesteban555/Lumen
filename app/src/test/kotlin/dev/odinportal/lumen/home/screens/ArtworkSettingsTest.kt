package dev.odinportal.lumen.home.screens

import android.app.Application
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.odinportal.lumen.core.metadata.CredentialState
import dev.odinportal.lumen.core.metadata.GameMetadata
import dev.odinportal.lumen.home.fakes.FakeMetadataRepository
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class ArtworkSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val withArt = mapOf("g1" to GameMetadata(gameId = "g1", coverUri = "file:///cover.png"))
        shell = FakeShell(games = (1..3).map { fakeGame(it) }, scope = scope, metadata = FakeMetadataRepository(withArt))
        controller = ShellController(shell.deps, startWithOnboarding = false)
        compose.setContent { LumenShell(controller, systemReducedMotion = true) }
        compose.runOnUiThread { controller.navigate(Destination.Settings) }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun openArtworkRow(key: String) {
        compose.showSettingsRow(key)
        compose.onNodeWithTag(key).performClick()
        compose.waitForIdle()
    }

    @Test
    fun savingAKeyRefetchesGamesWithoutArt() {
        openArtworkRow(SettingsKeys.STEAMGRIDDB_KEY)
        assertEquals(Destination.SteamGridDbKey, controller.navigator.current.destination)
        // a whole key typed saves at once, no Save press (user, 2026-12-07)
        compose.onNodeWithTag(SteamGridDbKeyKeys.FIELD).performTextInput(" 0123456789abcdef0123456789ABCDEF ")
        compose.waitForIdle()

        assertEquals("0123456789abcdef0123456789ABCDEF", shell.artworkKeys.stored)
        assertEquals("g1 has a cover but no logo or background", listOf("g1", "g2", "g3"), shell.metadata.ingestRequests.last().toList())
        assertEquals(Destination.Settings, controller.navigator.current.destination)
        compose.onNodeWithText("Set").assertExists()
    }

    @Test
    fun aMalformedKeyIsNotSaved() {
        openArtworkRow(SettingsKeys.STEAMGRIDDB_KEY)
        compose.onNodeWithTag(SteamGridDbKeyKeys.FIELD).performTextInput("not-a-key")
        compose.onNodeWithTag(SteamGridDbKeyKeys.SAVE).performClick()
        compose.waitForIdle()

        assertNull(shell.artworkKeys.stored)
        assertEquals(Destination.SteamGridDbKey, controller.navigator.current.destination)
        compose.onNodeWithText("A SteamGridDB key is 32 characters: digits 0-9 and letters a-f.").assertExists()
    }

    @Test
    fun removeKeyForgetsTheStoredKey() {
        shell.artworkKeys.state.value = CredentialState.PRESENT
        shell.artworkKeys.stored = "0123456789abcdef0123456789abcdef"
        compose.waitForIdle()
        openArtworkRow(SettingsKeys.STEAMGRIDDB_REMOVE)

        assertNull(shell.artworkKeys.stored)
        compose.showSettingsRow(SettingsKeys.STEAMGRIDDB_KEY)
        compose.onNodeWithText("Add SteamGridDB key").assertExists()
    }
}
