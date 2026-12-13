package dev.odinportal.lumen.home.launch

import android.content.ComponentName
import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.LaunchCoverPort
import dev.odinportal.lumen.home.shell.ServiceTurnOn
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.ui.GameView
import dev.odinportal.lumen.privileged.AccessibilityEnableResult
import dev.odinportal.lumen.privileged.PrivilegedGateway
import dev.odinportal.lumen.privileged.PrivilegedState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.cos

/**
 * Selene's launch cover on Android, in the accessibility overlay of Lumen's loading-screen service: it fades in over
 * Lumen, the game starts behind it, and when [GameScreenWatch] sees the game itself on screen (not its black loading
 * screen) the cover fades smoothly into it. An accessibility overlay is drawn over everything and, unlike an app overlay,
 * hides nothing from the service watching beneath it. It never takes focus, so the game keeps its own system-bar and
 * input state. Like Selene it gives up after [GIVE_UP_MS] (a dialog may be waiting for the player), B reveals what's
 * behind only when held (a press does nothing, as on a console), and it goes at once when Lumen comes back. Main thread only.
 */
class OverlayLaunchCover(
    private val context: Context,
    private val uiSettings: StateFlow<UiSettings>,
    private val privileged: PrivilegedGateway? = null,
    private val connectWaitMillis: Long = CONNECT_WAIT_MS,
    /** False while the game will open on another display than the main one, where the overlay is drawn. */
    private val gameOnMainDisplay: () -> Boolean = { true },
    private val swapConfirmBack: () -> Boolean,
) : LaunchCoverPort {
    private val main = Handler(Looper.getMainLooper())
    private var shown: Shown? = null

    // (the overlay is drawn on the main display: over a game opening on another it would hide the wrong screen)
    override fun canCoverGames(): Boolean = GameScreenService.isConnected() && gameOnMainDisplay()

    override fun isTurnedOn(): Boolean = GameScreenService.isEnabled(context).also { on -> if (on) serviceMemory.seenOn() }

    override suspend fun awaitCover(): Boolean {
        if (canCoverGames()) return true
        if (!gameOnMainDisplay() || !GameScreenService.isEnabled(context)) return false
        withTimeoutOrNull(connectWaitMillis) { GameScreenService.connectedState.first { it } }
        return canCoverGames()
    }

    /**
     * The service's own page where Settings lets Lumen open it; otherwise Android's accessibility list with the service
     * highlighted (the details page needs a system-only permission on stock Android, so this is the usual result).
     */
    override fun openWatchSettings(): Boolean = WatchSettings.open(context)

    private val serviceMemory = ServiceMemory(context)

    override fun serviceLost(): Boolean = !isTurnedOn() && serviceMemory.wasOn() && !serviceMemory.askedThisRun

    override fun serviceLostAsked() {
        serviceMemory.askedThisRun = true
    }

    override fun mayTurnOnItself(): Boolean = privileged != null

    override fun askShizukuPermission() {
        // the backend that writes the setting: Shizuku, even beside an active PServer
        privileged?.requestAppFreezePermission()
    }

    /**
     * D-4 through the privileged service's one secure-settings op, which adds only Lumen's own component to the enabled
     * list and keeps every other entry. At a cold start Lumen looks after the first frame, when the backend has just been
     * started (a no-op when it runs). Once on, Android binds the service in a moment: a launch waiting on this gets its
     * loading screen.
     */
    override suspend fun turnOn(): ServiceTurnOn {
        val gateway = privileged ?: return ServiceTurnOn.NO_BACKEND
        gateway.start()
        // (the Shizuku backend waits for its own connection: the combined state is PServer's on the device)
        val result = gateway.enableOwnAccessibilityService()
        serviceMemory.recordRestore("${System.currentTimeMillis()} $result")
        if (result != AccessibilityEnableResult.Enabled && result != AccessibilityEnableResult.AlreadyOn) {
            LumenLog.w(TAG, "loading-screen service not turned on", "$result (backend ${gateway.state.value})")
            val needsPermission = result is AccessibilityEnableResult.Unavailable && result.state == PrivilegedState.PermissionRequired
            return if (needsPermission) ServiceTurnOn.NEEDS_SHIZUKU_PERMISSION else ServiceTurnOn.NO_BACKEND
        }
        LumenLog.w(TAG, "loading-screen service turned on through Shizuku")
        if (!isTurnedOn()) return ServiceTurnOn.NO_BACKEND
        withTimeoutOrNull(connectWaitMillis) { GameScreenService.connectedState.first { it } }
        return ServiceTurnOn.ON
    }

    override fun show(game: GameView, launch: () -> Boolean, onShowing: () -> Unit) {
        dismissNow()
        val service = GameScreenService.service()
        if (service == null) {
            if (!launch()) LumenLog.e(TAG, "launch cover: the game did not start")
            return
        }
        val settings = uiSettings.value
        val owner = OverlayOwner()
        val state = CoverState()
        val windowManager = service.getSystemService(WindowManager::class.java)
        val view = ComposeView(service).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                val melt = remember { Animatable(1f) }
                LaunchedEffect(state.melting) {
                    if (!state.melting) return@LaunchedEffect
                    melt.animateTo(0f, tween(REVEAL_MS, easing = SineInOut))
                    main.post { if (shown?.state === state) remove() }
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = melt.value }) {
                    LumenTheme(settings = settings, reducedMotion = settings.reducedMotion) {
                        LaunchCover(
                            game = game,
                            fadeIn = true,
                            revealing = false,
                            reducedMotion = settings.reducedMotion,
                            onBlack = {},
                        )
                        CoverVolumeIndicator(state.volume)
                    }
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Neither focusable nor touchable: the game behind keeps focus (its immersive mode, its keys) and touches.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "LumenLaunchCover"
        }
        windowManager.addView(view, params)
        val current = Shown(view, windowManager, owner, state)
        GameScreenService.keyHandler = { event -> onKey(event.keyCode, event) }
        shown = current
        main.postDelayed({
            if (shown !== current) return@postDelayed
            if (!launch()) {
                dismissNow()
                return@postDelayed
            }
            current.watchScreen(game, onShowing)
            main.postDelayed({ if (shown === current) reveal("the game did not show within ${GIVE_UP_MS / 1000} s") }, GIVE_UP_MS)
        }, LaunchCoverTiming.FADE_IN_MS.toLong())
    }

    override fun dismissNow() {
        remove()
    }

    override fun covering(): Boolean = shown?.state?.melting == false

    private fun reveal(why: String) {
        val current = shown ?: return
        if (current.state.melting) return
        Log.i(TAG, "launch cover: reveal ($why)")
        current.stopWatching()
        GameScreenService.keyHandler = null
        current.state.melting = true
    }

    private fun onKey(keyCode: Int, event: KeyEvent): Boolean {
        val current = shown ?: return false
        if (current.state.melting) return false
        if (CoverVolume.passesToSystem(keyCode)) {
            // the system's volume panel is drawn under the cover: the cover shows the level once the system has set it
            if (CoverVolume.isVolumeKey(keyCode)) main.postDelayed({ if (shown === current) showVolume(current.state.volume) }, VOLUME_READ_DELAY_MS)
            return false
        }
        // a press of B does nothing, as on a console; holding it lifts the cover (a dialog may be waiting behind it)
        if (CoverBackHold.isBack(keyCode, swapConfirmBack())) {
            current.backHold.onKey(event.action, event.repeatCount) { if (shown === current) reveal("B held") }
        }
        return true
    }

    private fun showVolume(volume: CoverVolume) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        volume.show(
            audio.getStreamVolume(AudioManager.STREAM_MUSIC),
            audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            audio.isStreamMute(AudioManager.STREAM_MUSIC),
        )
    }

    private fun remove() {
        val current = shown ?: return
        shown = null
        current.stopWatching()
        current.owner.destroy()
        GameScreenService.keyHandler = null
        runCatching { current.windowManager.removeView(current.view) }
            .onFailure { LumenLog.w(TAG, "launch cover: remove failed", error = it) }
    }

    private class CoverState {
        var melting by mutableStateOf(false)
        val volume = CoverVolume()
    }

    private inner class Shown(val view: View, val windowManager: WindowManager, val owner: OverlayOwner, val state: CoverState) {
        private var screenWatch: GameScreenWatch? = null
        val backHold = CoverBackHold(schedule = { r -> main.postDelayed(r, CoverBackHold.HOLD_MS) }, cancel = { r -> main.removeCallbacks(r) })

        fun watchScreen(game: GameView, onShowing: () -> Unit) {
            screenWatch = GameScreenWatch.start(
                packageName = game.entry.packageName,
                source = game.entry.source,
                onShowing = { why ->
                    if (shown === this) {
                        if (why == GameScreenWatch.Reveal.GAME) {
                            onShowing()
                            reveal("the game is on screen")
                        } else {
                            reveal("the runner waits for the player")
                        }
                    }
                },
            )
        }

        fun stopWatching() {
            backHold.cancel()
            screenWatch?.stop()
            screenWatch = null
        }
    }

    internal companion object {
        private const val TAG = "LumenLaunch"

        /** Selene gives up after 45 s: a launcher or dialog may be waiting for the player. A safety net, not the trigger. */
        private const val GIVE_UP_MS = 45_000L

        /** Android sets the volume a moment after the key reaches it; the level is read this long after (down and up). */
        private const val VOLUME_READ_DELAY_MS = 60L

        /** Android binds a service turned back on within a moment; a launch waits no longer than this for it. */
        const val CONNECT_WAIT_MS = 1_500L

        /** The cover fades into the game; slower than Selene's melt (no black step in between). */
        private const val REVEAL_MS = 900

        val SineInOut = Easing { -(cos(PI.toFloat() * it) - 1f) / 2f }
    }
}

/** What a Compose view outside an activity needs: always resumed until the overlay goes. */
internal class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    init {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

/**
 * Whether the loading-screen service has ever been seen on (kept), and whether the player was asked about it being lost
 * since Lumen started (this process only: D-3 asks once per start).
 */
internal class ServiceMemory(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile
    var askedThisRun = false

    fun wasOn(): Boolean = prefs.getBoolean(KEY_SEEN_ON, false)

    fun seenOn() {
        if (!wasOn()) prefs.edit().putBoolean(KEY_SEEN_ON, true).apply()
    }

    /** The last turn-back-on's outcome, kept for System status and device checks (the log buffer here is tiny). */
    fun recordRestore(outcome: String) {
        prefs.edit().putString(KEY_LAST_RESTORE, outcome).apply()
    }

    fun lastRestore(): String? = prefs.getString(KEY_LAST_RESTORE, null)

    /** The player turned it off: it counts as lost again only once it has been seen on again. */
    fun turnedOff() {
        if (wasOn()) prefs.edit().putBoolean(KEY_SEEN_ON, false).apply()
    }

    private companion object {
        const val PREFS = "lumen_game_screen_service"
        const val KEY_SEEN_ON = "seen_on"
        const val KEY_LAST_RESTORE = "last_restore"
    }
}

/** Opens the accessibility settings for Lumen's loading-screen service ([GameScreenService]). */
internal object WatchSettings {
    /** Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS: a system API, so not in the public SDK. */
    const val ACTION_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    fun intents(context: Context): List<Intent> {
        val service = ComponentName(context, GameScreenService::class.java).flattenToString()
        val details = Intent(ACTION_DETAILS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, service)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val list = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, service)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, service) })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return listOf(details, list)
    }

    /** The first that opens; a missing activity or Settings' permission check falls through to the next. */
    fun open(context: Context): Boolean = intents(context).any { runCatching { context.startActivity(it, dev.odinportal.lumen.home.display.MainDisplayLaunch.options()) }.isSuccess }
}
