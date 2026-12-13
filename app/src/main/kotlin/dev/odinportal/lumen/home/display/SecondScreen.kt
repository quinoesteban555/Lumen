package dev.odinportal.lumen.home.display

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.screens.formatPlaytime
import dev.odinportal.lumen.home.ui.GameView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** A display Android reports, as much of it as [SecondScreenPick] needs. */
data class DisplayCandidate(val id: Int, val presentation: Boolean, val private: Boolean)

/** What the second screen shows: [game]'s art, name and play time; [playing] while it runs and Lumen is behind it. */
data class SecondScreenContent(val game: GameView, val playing: Boolean) {
    /** Wide art first (the hero, else a screenshot), else the cover; null leaves the generated cover. */
    val art: String? get() = game.heroArt ?: game.screenshotsLarge.firstOrNull() ?: game.coverArt

    /** The play time, or null for a game not played yet. */
    val playTime: String? get() = game.entry.totalPlayMillis.takeIf { it > 0L }?.let(::formatPlaytime)
}

/** The second screen's choices, kept free of Android so they can be tested. */
object SecondScreenPick {
    /**
     * The display to show the second screen on, or null for none. Only while Lumen is on the main display: Lumen on
     * the Thor's lower panel already has that panel, and its games open on the main one. A presentation display (one
     * plugged in, or a simulated one) comes first, then any other public display; private ones (another app's
     * virtual display, a screen recording) never.
     */
    fun target(lumenDisplayId: Int, displays: List<DisplayCandidate>): Int? {
        if (lumenDisplayId != Display.DEFAULT_DISPLAY) return null
        val usable = displays.filter { it.id != Display.DEFAULT_DISPLAY && !it.private }.sortedBy { it.id }
        return (usable.firstOrNull { it.presentation } ?: usable.firstOrNull())?.id
    }

    /** The game shown: the running one while Lumen is behind it, else the one the home has selected. */
    fun content(homeGame: GameView?, runningGame: GameView?, lumenInFront: Boolean): SecondScreenContent? = when {
        !lumenInFront && runningGame != null -> SecondScreenContent(runningGame, playing = true)
        homeGame != null -> SecondScreenContent(homeGame, playing = false)
        else -> null
    }
}

/**
 * Apps Lumen opens go on the main display while the second screen is up. Without a display named, Android opens an app
 * started from Lumen's process on the display of Lumen's top-most window, which could be the second screen.
 */
object MainDisplayLaunch {
    @Volatile
    var pinned: Boolean = false
        internal set

    /** Options naming the main display while [pinned], else null (Android's choice, as before). */
    fun options(): Bundle? = if (pinned) ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle() else null
}

/**
 * The second screen (the AYN Thor's lower panel, or a display plugged in): [SecondScreenActivity] on it shows
 * [content]. An activity of its own task rather than an [android.app.Presentation]: a presentation is a window of
 * Lumen's activity and goes when a game covers Lumen, while the activity stays on its display beside the game, with no
 * extra permission. Lumen starts it while it is in front (Android doesn't let an app start activities from the
 * background); it goes when the display does or the setting is turned off.
 */
class SecondScreen(
    context: Context,
    private val lumenDisplay: LumenDisplay,
    settings: StateFlow<UiSettings>,
    scope: CoroutineScope,
) {
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val displays = MutableStateFlow(readDisplays())
    private val lumenDisplayId = MutableStateFlow(lumenDisplay.displayId)
    private val homeGame = MutableStateFlow<GameView?>(null)
    private val runningGame = MutableStateFlow<GameView?>(null)
    private val lumenInFront = MutableStateFlow(true)

    /** The display the second screen would use, setting aside the setting: Settings offers the switch only then. */
    private val candidate: StateFlow<Int?> = combine(displays, lumenDisplayId) { list, lumen -> SecondScreenPick.target(lumen, list) }
        .stateIn(scope, SharingStarted.Eagerly, SecondScreenPick.target(lumenDisplay.displayId, displays.value))

    val available: StateFlow<Boolean> = candidate.map { it != null }.stateIn(scope, SharingStarted.Eagerly, candidate.value != null)

    /** The display the second screen belongs on now, or null for none. */
    val target: StateFlow<Int?> = combine(candidate, settings) { id, ui -> id.takeIf { ui.secondScreen } }
        .stateIn(scope, SharingStarted.Eagerly, candidate.value.takeIf { settings.value.secondScreen })

    val content: StateFlow<SecondScreenContent?> = combine(homeGame, runningGame, lumenInFront, SecondScreenPick::content)
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The display [SecondScreenActivity] is on, null while there is none. */
    @Volatile
    var shownOn: Int? = null
        private set

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()

        override fun onDisplayRemoved(displayId: Int) = refresh()

        override fun onDisplayChanged(displayId: Int) = refresh()
    }

    init {
        runCatching { displayManager?.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }
    }

    /** Lumen's window moved to another display ([LumenDisplay] already updated). */
    fun lumenMoved() {
        lumenDisplayId.value = lumenDisplay.displayId
    }

    fun update(homeGame: GameView?, runningGame: GameView?) {
        this.homeGame.value = homeGame
        this.runningGame.value = runningGame
    }

    fun setLumenInFront(inFront: Boolean) {
        lumenInFront.value = inFront
    }

    /** Starts the second screen from Lumen's [activity] (in front) when it belongs on a display and isn't there yet. */
    fun showFrom(activity: Activity) {
        val id = target.value ?: return
        if (shownOn == id) return
        val intent = Intent(activity, SecondScreenActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val started = runCatching { activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle()) }
            .onFailure { Log.w(TAG, "second screen not started on display $id", it) }
            .isSuccess
        if (!started) return
        // games and apps go on the main display from now on, not to the display of Lumen's newest window
        MainDisplayLaunch.pinned = true
        // starting it made its display the focused one; Lumen takes focus straight back
        refocusLumen(activity)
    }

    /** Whether Lumen's home is in front (not behind a game or another app). */
    val isLumenInFront: Boolean get() = lumenInFront.value

    /**
     * Brings Lumen's activity forward on the main display, so the main display is the focused one again. Starting an
     * activity on the second screen makes its display the focused one (on a device without focus per display), and as
     * its window takes no keys, the next key would wait on it until Android called Lumen not responding.
     */
    fun refocusLumen(from: Context) {
        runCatching { from.startActivity(refocusIntent(from), ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()) }
            .onFailure { Log.w(TAG, "Lumen not brought back to the main display", it) }
    }

    /** What [SecondScreenActivity] does on becoming the focused activity: Lumen in front takes focus back; behind a game it closes. */
    internal fun onSecondScreenFocused(activity: Activity): Boolean {
        if (isLumenInFront) {
            refocusLumen(activity)
            return true
        }
        return false
    }

    /** [SecondScreenActivity] came up on [displayId]; false when it doesn't belong there (it closes). */
    internal fun attach(displayId: Int): Boolean {
        if (target.value != displayId) return false
        shownOn = displayId
        MainDisplayLaunch.pinned = true
        return true
    }

    internal fun detach(displayId: Int) {
        if (shownOn != displayId) return
        shownOn = null
        MainDisplayLaunch.pinned = false
    }

    private fun refresh() {
        displays.value = readDisplays()
    }

    private fun readDisplays(): List<DisplayCandidate> = runCatching {
        displayManager?.displays.orEmpty().map {
            DisplayCandidate(it.displayId, it.flags and Display.FLAG_PRESENTATION != 0, it.flags and Display.FLAG_PRIVATE != 0)
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "LumenSecondScreen"

        /** Marks [refocusIntent]: not the player's doing, so MainActivity takes it as nothing more than focus. */
        const val EXTRA_REFOCUS = "dev.odinportal.lumen.extra.REFOCUS"

        fun refocusIntent(context: Context): Intent = Intent(context, dev.odinportal.lumen.home.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(EXTRA_REFOCUS, true)
    }
}
