package dev.odinportal.lumen.home.display

import android.view.Display
import dev.odinportal.lumen.core.library.GameArtwork
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.ui.GameView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowLooper

/** Which display the second screen uses, what it shows, and that it never pins launches when it isn't up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecondScreenTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        scope.cancel()
        MainDisplayLaunch.pinned = false
    }

    private fun game(id: String, playMillis: Long = 0L, hero: String? = null, cover: String? = null) = GameView(
        GameEntry(id, "Game $id", "com.example.$id", null, GameSource.ANDROID_NATIVE, null, playMillis, GameArtwork(coverUri = cover, heroUri = hero)),
        null,
    )

    @Test
    fun noSecondDisplayMeansNoSecondScreen() {
        assertNull(SecondScreenPick.target(Display.DEFAULT_DISPLAY, emptyList()))
        assertNull(SecondScreenPick.target(Display.DEFAULT_DISPLAY, listOf(DisplayCandidate(Display.DEFAULT_DISPLAY, false, false))))
    }

    @Test
    fun aPresentationDisplayComesFirstAndPrivateOnesNever() {
        val main = DisplayCandidate(Display.DEFAULT_DISPLAY, presentation = false, private = false)
        val lower = DisplayCandidate(4, presentation = false, private = false)
        val plugged = DisplayCandidate(7, presentation = true, private = false)
        val recording = DisplayCandidate(2, presentation = false, private = true)
        assertEquals(4, SecondScreenPick.target(Display.DEFAULT_DISPLAY, listOf(main, lower)))
        assertEquals(7, SecondScreenPick.target(Display.DEFAULT_DISPLAY, listOf(main, lower, plugged)))
        assertNull(SecondScreenPick.target(Display.DEFAULT_DISPLAY, listOf(main, recording)))
        assertEquals(4, SecondScreenPick.target(Display.DEFAULT_DISPLAY, listOf(recording, lower, main)))
    }

    /** Lumen on the Thor's lower panel already has it; the main display is never taken for the second screen. */
    @Test
    fun lumenOnTheLowerPanelShowsNoSecondScreen() {
        val displays = listOf(DisplayCandidate(Display.DEFAULT_DISPLAY, false, false), DisplayCandidate(4, false, false))
        assertNull(SecondScreenPick.target(4, displays))
    }

    @Test
    fun theRunningGameShowsOnlyWhileLumenIsBehindIt() {
        val selected = game("a")
        val running = game("b")
        assertEquals(SecondScreenContent(selected, playing = false), SecondScreenPick.content(selected, running, lumenInFront = true))
        assertEquals(SecondScreenContent(running, playing = true), SecondScreenPick.content(selected, running, lumenInFront = false))
        // away from Lumen with no game of Lumen's open: the last selected game stays
        assertEquals(SecondScreenContent(selected, playing = false), SecondScreenPick.content(selected, null, lumenInFront = false))
        assertNull(SecondScreenPick.content(null, null, lumenInFront = true))
    }

    @Test
    fun wideArtFirstThenTheCoverAndPlayTimeOnlyOncePlayed() {
        val both = SecondScreenContent(game("a", hero = "/art/hero.webp", cover = "/art/cover.webp"), playing = false)
        assertEquals("/art/hero.webp", both.art)
        assertEquals("/art/cover.webp", SecondScreenContent(game("b", cover = "/art/cover.webp"), false).art)
        // never fetched from the network
        assertNull(SecondScreenContent(game("c", hero = "https://example.com/hero.jpg"), false).art)
        assertNull(both.playTime)
        assertEquals("2h 5m", SecondScreenContent(game("d", playMillis = (2 * 60 + 5) * 60_000L), false).playTime)
    }

    @Test
    fun launchesArePinnedToTheMainDisplayOnlyWhileTheSecondScreenIsUp() {
        assertNull(MainDisplayLaunch.options())
        MainDisplayLaunch.pinned = true
        val options = MainDisplayLaunch.options()
        assertEquals(Display.DEFAULT_DISPLAY, options?.getInt("android.activity.launchDisplayId", -1))
    }

    /**
     * Device check (Odin, simulated display): starting the second screen made its display the focused one, and the next
     * key hung Lumen (ANR). Lumen is brought straight back to the front on the main display, after the second screen.
     */
    @Test
    fun startingTheSecondScreenGivesFocusBackToLumenOnTheMainDisplay() {
        val app = RuntimeEnvironment.getApplication()
        val second = SecondScreen(app, LumenDisplay(), MutableStateFlow(UiSettings(secondScreen = true)), scope)
        val added = ShadowDisplayManager.addDisplay("w800dp-h480dp")
        ShadowLooper.idleMainLooper()
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        second.showFrom(activity)

        // Robolectric hands back the newest start first: Lumen's, then the second screen's before it
        val started = shadowOf(activity)
        val back = started.nextStartedActivityForResult
        val screen = started.nextStartedActivityForResult
        assertEquals(SecondScreenActivity::class.java.name, screen.intent.component?.className)
        assertEquals(added, screen.options?.getInt(LAUNCH_DISPLAY, -1))
        assertNull(started.nextStartedActivityForResult)
        assertEquals(dev.odinportal.lumen.home.MainActivity::class.java.name, back.intent.component?.className)
        assertTrue(back.intent.flags and android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
        assertTrue(back.intent.getBooleanExtra(SecondScreen.EXTRA_REFOCUS, false))
        assertEquals(Display.DEFAULT_DISPLAY, back.options?.getInt(LAUNCH_DISPLAY, -1))
        // a game started now names the main display
        assertTrue(MainDisplayLaunch.pinned)
        assertEquals(Display.DEFAULT_DISPLAY, LumenDisplay().gameDisplayId())
        ShadowDisplayManager.removeDisplay(added)
        ShadowLooper.idleMainLooper()
    }

    /** The second screen focused on its own: Lumen in front takes focus back; behind a game it closes instead. */
    @Test
    fun theSecondScreenNeverKeepsFocus() {
        val app = RuntimeEnvironment.getApplication()
        val second = SecondScreen(app, LumenDisplay(), MutableStateFlow(UiSettings(secondScreen = true)), scope)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        assertTrue(second.onSecondScreenFocused(activity))
        assertEquals(dev.odinportal.lumen.home.MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
        second.setLumenInFront(false)
        assertFalse(second.onSecondScreenFocused(activity))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aDisplayAddedOffersTheSwitchAndTheSettingDecides() {
        val app = RuntimeEnvironment.getApplication()
        val settings = MutableStateFlow(UiSettings(secondScreen = true))
        val second = SecondScreen(app, LumenDisplay(), settings, scope)
        assertFalse(second.available.value)
        assertNull(second.target.value)

        val added = ShadowDisplayManager.addDisplay("w800dp-h480dp")
        ShadowLooper.idleMainLooper()
        assertTrue(second.available.value)
        assertEquals(added, second.target.value)

        settings.value = UiSettings(secondScreen = false)
        ShadowLooper.idleMainLooper()
        assertTrue(second.available.value)
        assertNull(second.target.value)
        // the second screen doesn't belong there now: it closes and launches go back to Android's choice
        assertFalse(second.attach(added))
        assertFalse(MainDisplayLaunch.pinned)

        settings.value = UiSettings(secondScreen = true)
        ShadowLooper.idleMainLooper()
        assertTrue(second.attach(added))
        assertTrue(MainDisplayLaunch.pinned)
        assertEquals(added, second.shownOn)

        ShadowDisplayManager.removeDisplay(added)
        ShadowLooper.idleMainLooper()
        assertFalse(second.available.value)
        assertNull(second.target.value)
        second.detach(added)
        assertFalse(MainDisplayLaunch.pinned)
        assertNull(second.shownOn)
        shadowOf(app.mainLooper).idle()
    }
}

private const val LAUNCH_DISPLAY = "android.activity.launchDisplayId"
