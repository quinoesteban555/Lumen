package dev.odinportal.lumen.home.screens

import android.app.Application
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import dev.odinportal.lumen.home.fakes.FakeIme
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.LumenShell
import dev.odinportal.lumen.home.shell.ProfileManager
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every text entry is a real field on the system keyboard (user, 2026-12-05: "let's just use the built-in default
 * keyboard"): it comes up with the screen, B puts it away before B leaves, and its action key searches, goes on or saves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SystemKeyboardTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scope: CoroutineScope
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private lateinit var router: InputRouter
    private val ime = FakeIme()
    private var toggles = 0

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val games = listOf("Halo", "Hades", "Hades II", "Portal").mapIndexed { i, title -> fakeGame(i + 1).copy(title = title) }
        shell = FakeShell(games = games, scope = scope)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        controller.onKeyboardToggled = { toggles++ }
        router = InputRouter(scope, swapConfirmBack = { false })
        router.sink = controller
        compose.setContent { ime.Provide { LumenShell(controller, systemReducedMotion = true) } }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        router.reset()
        scope.cancel()
    }

    private fun go(destination: Destination) {
        compose.runOnUiThread { controller.navigate(destination) }
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        compose.runOnUiThread {
            router.onKeyDown(keyCode)
            router.onKeyUp(keyCode)
        }
        compose.waitForIdle()
    }

    /** Text from the system keyboard, then past the search's 120 ms settle (nothing animates to move the test clock). */
    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performTextInput(text)
        compose.mainClock.advanceTimeBy(SETTLE_MILLIS)
        compose.waitForIdle()
    }

    private fun destination() = controller.navigator.current.destination

    /** The bottom of [tag] as a share of the screen's height. */
    private fun bottomShare(tag: String): Float {
        val root = compose.onRoot().fetchSemanticsNode().size.height.toFloat()
        return compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom / root
    }

    // Find a game

    @Test
    fun searchOpensOnTheFieldWithTheKeyboardUp() {
        go(Destination.Search)
        compose.onNodeWithTag(SearchKeys.FIELD).assertIsFocused()
        assertTrue(ime.visible.value)
        assertEquals("the keyboard coming up drops held directions", 1, toggles)
        compose.onNodeWithText("q").assertDoesNotExist() // no drawn keyboard any more
    }

    @Test
    fun typingShowsTheMatchesAndCountsAsInput() {
        var inputs = 0
        shell.idle.onAnyInput = { inputs++ }
        go(Destination.Search)
        type(SearchKeys.FIELD, "had")
        compose.onNodeWithTag(SearchKeys.FIELD).assertTextEquals("had")
        compose.onNodeWithTag(SearchKeys.result("g2")).assertExists()
        compose.onNodeWithTag(SearchKeys.result("g3")).assertExists()
        compose.onNodeWithTag(SearchKeys.result("g1")).assertDoesNotExist()
        assertTrue("typing on the system keyboard keeps the screen awake", inputs > 0)

        type(SearchKeys.FIELD, "zz")
        compose.onNodeWithText("No game called that.").assertExists()
    }

    /** QA 2026-12-05: "Open first" showed with nothing to open. */
    @Test
    fun openFirstShowsOnlyWithMatches() {
        go(Destination.Search)
        val openFirst = dev.odinportal.lumen.home.ui.hintTag(dev.odinportal.lumen.home.input.InputAction.MENU)
        type(SearchKeys.FIELD, "zz")
        compose.onNodeWithText("No game called that.").assertExists()
        compose.onNodeWithTag(openFirst).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFalse(ime.visible.value)
        compose.onNodeWithTag(openFirst).assertDoesNotExist()
        compose.onNodeWithTag(SearchKeys.FIELD).performTextClearance()
        type(SearchKeys.FIELD, "hades")
        compose.onNodeWithTag(openFirst).assertExists()
    }

    /** QA 2026-12-05: the matches were covers alone; the focused one's name shows under it, as on Spotlight. */
    @Test
    fun theFocusedMatchsNameShowsUnderIt() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "had")
        compose.onNodeWithTag(SearchKeys.TITLE).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        // Hades II, the second match ("Hades" starts the same and comes first)
        compose.onNodeWithTag(SearchKeys.TITLE, useUnmergedTree = true).assertTextEquals("Hades II")
        val title = compose.onNodeWithTag(SearchKeys.TITLE, useUnmergedTree = true).fetchSemanticsNode()
        val tile = compose.onNodeWithTag(SearchKeys.result("g3")).fetchSemanticsNode()
        assertTrue("under the match", title.positionInRoot.y >= tile.positionInRoot.y + tile.size.height)
        assertEquals("centred on it", tile.positionInRoot.x + tile.size.width / 2f, title.positionInRoot.x + title.size.width / 2f, 2f)
    }

    @Test
    fun theSearchKeyPutsTheKeyboardAwayAndAOpensTheFirstMatch() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "hades")
        compose.onNodeWithTag(SearchKeys.FIELD).performImeAction()
        compose.waitForIdle()
        assertFalse(ime.visible.value)
        compose.onNodeWithTag(SearchKeys.RESULTS).assertIsFocused()

        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.Home, destination())
    }

    @Test
    fun downGoesIntoTheMatchesAndUpComesBackToTheField() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "ha")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFalse("Down puts the keyboard away", ime.visible.value)
        compose.onNodeWithTag(SearchKeys.RESULTS).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT) // past the last of the three matches: stays on it

        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag(SearchKeys.FIELD).assertIsFocused()
        assertTrue("back on the field, the keyboard comes back", ime.visible.value)

        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(Destination.Home, destination())
    }

    @Test
    fun downWithNoMatchesOnlyPutsTheKeyboardAwayAndABringsItBack() {
        go(Destination.Search)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFalse(ime.visible.value)
        compose.onNodeWithTag(SearchKeys.FIELD).assertIsFocused()
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(ime.visible.value)
        assertEquals(Destination.Search, destination())
    }

    @Test
    fun bPutsTheKeyboardAwayThenCloses() {
        go(Destination.Search)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.Search, destination())
        assertFalse(ime.visible.value)
        compose.onNodeWithTag(SearchKeys.FIELD).assertIsFocused()

        press(KeyEvent.KEYCODE_BUTTON_B)
        assertNotEquals(Destination.Search, destination())
    }

    @Test
    fun aKeyboardPutAwayByItselfLeavesBToClose() {
        go(Destination.Search)
        compose.runOnUiThread { ime.dismiss() } // its own hide key, or the system Back
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertNotEquals(Destination.Search, destination())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theKeyboardsOwnKeysPassLumensNavigationToTheField() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "ha")
        fun fromKeyboard(action: Int, keyCode: Int) = KeyEvent(0L, 0L, action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD)
        compose.runOnUiThread {
            listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_ENTER).forEach { code ->
                assertFalse(router.onKeyEvent(fromKeyboard(KeyEvent.ACTION_DOWN, code)))
                assertFalse(router.onKeyEvent(fromKeyboard(KeyEvent.ACTION_UP, code)))
            }
        }
        compose.waitForIdle()
        // handed on to the field, its arrows move the caret and never the focus
        compose.onNodeWithTag(SearchKeys.FIELD).performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
        }
        compose.waitForIdle()
        compose.onNodeWithTag(SearchKeys.FIELD).assertIsFocused()
        compose.onNodeWithTag(SearchKeys.RESULTS).assertIsNotFocused()
        assertTrue("an arrow on the keyboard is not Lumen's Down", ime.visible.value)
    }

    @Test
    fun startOpensTheFirstMatchWithTheKeyboardUp() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "por")
        press(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(Destination.Home, destination())
    }

    @Test
    fun aTapOnAMatchOpensIt() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "halo")
        compose.onNodeWithTag(SearchKeys.result("g1")).performClick()
        compose.waitForIdle()
        assertEquals(Destination.Home, destination())
    }

    @Test
    fun theFieldAndMatchesStayAboveTheKeyboard() {
        go(Destination.Search)
        type(SearchKeys.FIELD, "ha")
        assertTrue(ime.visible.value)
        val share = bottomShare(SearchKeys.RESULTS)
        assertTrue("the matches end at $share of the height, clear of a keyboard over the lower half", share <= 0.5f)
    }

    // Find a setting

    private fun openSettingsSearch() {
        go(Destination.Settings)
        // Settings opens on Home Screen, the first group; Search is the last (user, 2026-12-07)
        repeat(SettingsGroup.entries.size - 1) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("Find a setting").assertExists()
    }

    @Test
    fun settingsSearchTypesOnTheKeyboardAndItsSearchKeyGoesIntoTheMatches() {
        openSettingsSearch()
        compose.onNodeWithTag(SettingsSearchKeys.FIELD).assertIsFocused()
        assertTrue(ime.visible.value)
        type(SettingsSearchKeys.FIELD, "oled")
        compose.onNodeWithTag(SettingsSearchKeys.hit("oled_black")).assertExists()
        compose.onNodeWithTag(SettingsSearchKeys.FIELD).performImeAction()
        compose.waitForIdle()
        assertFalse(ime.visible.value)

        press(KeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText("Find a setting").assertDoesNotExist()
        compose.onNodeWithTag("oled_black").assertIsFocused()
    }

    @Test
    fun settingsSearchBPutsTheKeyboardAwayThenCloses() {
        openSettingsSearch()
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.onNodeWithText("Find a setting").assertExists()
        assertFalse(ime.visible.value)
        press(KeyEvent.KEYCODE_BUTTON_B)
        compose.onNodeWithText("Find a setting").assertDoesNotExist()
        compose.onNodeWithTag(SettingsGroup.SEARCH.key).assertIsFocused()
    }

    // A profile's name

    @Test
    fun aNameIsTypedOnTheKeyboardAndItsNextKeyGoesOn() {
        go(Destination.ProfileEdit(null))
        compose.onNodeWithTag(PROFILE_NAME_FIELD).assertIsFocused()
        assertTrue(ime.visible.value)
        type(PROFILE_NAME_FIELD, "Ada ")
        compose.onNodeWithTag(PROFILE_NAME_FIELD).performImeAction()
        compose.waitForIdle()
        assertEquals(Destination.AvatarPicker(ProfileManager.DRAFT_ID), destination())
        assertEquals("Ada", controller.profiles.draft?.name)
    }

    @Test
    fun theNameStepsBPutsTheKeyboardAwayThenLeavesAndDropsTheDraft() {
        go(Destination.ProfileEdit(null))
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.ProfileEdit(null), destination())
        assertFalse(ime.visible.value)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.Home, destination())
        assertNull(controller.profiles.draft)
    }

    // SteamGridDB key

    @Test
    fun theKeysFieldBPutsTheKeyboardAwayBeforeLeaving() {
        go(Destination.SteamGridDbKey)
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag(SteamGridDbKeyKeys.FIELD).assertIsFocused()
        assertTrue(ime.visible.value)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(Destination.SteamGridDbKey, destination())
        assertFalse(ime.visible.value)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertNotEquals(Destination.SteamGridDbKey, destination())
    }

    @Test
    fun theKeysFieldRisesAboveTheKeyboardAndAWholeKeySaves() {
        go(Destination.SteamGridDbKey)
        press(KeyEvent.KEYCODE_DPAD_UP)
        val share = bottomShare(SteamGridDbKeyKeys.FIELD)
        assertTrue("the field ends at $share of the height, clear of a keyboard over the lower half", share <= 0.5f)
        // the last character of a whole key saves it (user, 2026-12-07); Done isn't needed
        type(SteamGridDbKeyKeys.FIELD, "0123456789abcdef0123456789abcdef")
        compose.waitForIdle()
        assertEquals("0123456789abcdef0123456789abcdef", shell.artworkKeys.stored)
        assertNotEquals(Destination.SteamGridDbKey, destination())
    }
}

private const val SETTLE_MILLIS = 200L
