package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.input.InputRouter
import dev.odinportal.lumen.home.shell.rememberBatteryInfo
import dev.odinportal.lumen.home.shell.rememberClockText
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.LumenTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * The in-game quick panel's window (ADR-0020): an accessibility overlay of Lumen's service over the running game, shown
 * while Home is held. The game keeps running behind it.
 *
 * The window takes input focus while it is up: controller keys already reach Lumen first through the service's key
 * filter ([GameKeys]), but the D-pad's hat and the sticks are motion events that only the focused window gets, so the
 * panel takes them too and the game sees none of it. Nothing runs while the panel is closed: no window, no receiver.
 * Main thread only.
 */
internal class OverlayQuickPanel(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val uiSettings: StateFlow<UiSettings>,
    private val swapConfirmBack: () -> Boolean,
    private val controls: QuickControls,
    private val keys: GameKeys,
    private val onCloseGame: () -> Unit,
    /** The panel's Screenshot: it removes the panel itself before the shot ([QuickScreenshot]). */
    private val onScreenshot: () -> Unit = {},
    /** This session's and today's play time at the given wall-clock time; read once a minute while the panel is open. */
    private val playFigures: suspend (Long) -> PlayFigures? = { null },
) : GameKeys.Panel {
    private val main = Handler(Looper.getMainLooper())
    private var shown: Shown? = null

    /** The control focused when the panel last closed, so the next opening starts there (this run of Lumen only). */
    private var lastFocus: QuickItem? = null

    /** Registered only while the panel is up: the screen going off, and the status its rows show changing elsewhere. */
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                // asleep with the panel up: the game, not the panel, is what the player wakes to
                removeNow()
                return
            }
            val current = shown ?: return
            if (!current.leaving) current.state.refresh()
        }
    }

    val isShown: Boolean get() = shown != null

    /** Shows the panel over the game; false when it couldn't be added. */
    fun show(title: String?): Boolean {
        removeNow()
        val settings = uiSettings.value
        val owner = OverlayOwner()
        val router = InputRouter(scope, swapConfirmBack)
        lateinit var current: Shown
        val actions = object : QuickActions {
            override fun close() = this@OverlayQuickPanel.close()
            override fun goHome() = keys.goToLumen()
            override fun closeGame() {
                close()
                onCloseGame()
            }

            override fun screenshot() = onScreenshot()

            override fun openNotifications() {
                // an accessibility overlay is drawn above the shade: the panel goes first
                removeNow()
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            }
        }
        val state = QuickPanelState(controls, actions, title, lastFocus)
        router.sink = dev.odinportal.lumen.home.input.InputSink { action, isRepeat ->
            if (shown === current && !current.leaving) state.onAction(action, isRepeat)
        }
        val windowManager = service.getSystemService(WindowManager::class.java)
        val compose = ComposeView(service)
        val root = PanelRoot(service, router).withContent(owner, compose)
        val visual = PanelVisual()
        compose.setContent {
            val alpha = androidx.compose.runtime.remember { Animatable(0f) }
            LaunchedEffect(visual.leaving) {
                if (!visual.leaving) {
                    alpha.animateTo(1f, androidx.compose.animation.core.tween(if (settings.reducedMotion) 0 else ENTER_MS, easing = LumenEasing.CubicOut))
                } else {
                    // fades out in place, as every modal ([dev.odinportal.lumen.home.ui.ModalMotion])
                    alpha.animateTo(0f, androidx.compose.animation.core.tween(if (settings.reducedMotion) 0 else EXIT_MS, easing = dev.odinportal.lumen.home.ui.ModalMotion.ExitEasing))
                    main.post { if (shown === current) removeNow() }
                }
            }
            LumenTheme(settings = settings, reducedMotion = settings.reducedMotion) {
                val battery by rememberBatteryInfo()
                val clock by rememberClockText(settings.clock24Hour)
                val slide = if (settings.reducedMotion) 0f else SLIDE_PX_FRACTION
                QuickPanel(
                    state = state,
                    battery = battery,
                    clock = clock,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        this.alpha = alpha.value
                        // only coming in from its edge: leaving, it doesn't move
                        translationX = if (visual.leaving) 0f else -(1f - alpha.value) * size.width * slide
                    },
                )
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // focusable on purpose (see the class comment); the game's own window is untouched
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("LumenQuickPanel")
        }
        if (runCatching { windowManager.addView(root, params) }.onFailure { LumenLog.w(TAG, "quick panel: add failed", error = it) }.isFailure) {
            owner.destroy()
            return false
        }
        current = Shown(root, windowManager, owner, router, state, visual)
        shown = current
        service.registerReceiver(receiver, STATUS_FILTER, Context.RECEIVER_NOT_EXPORTED)
        current.ticker = scope.launch {
            // the play time, once a minute, only while this panel is up (cancelled as it closes)
            while (isActive) {
                val figures = try {
                    playFigures(System.currentTimeMillis())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LumenLog.w(TAG, "quick panel: no play time", error = e)
                    null
                }
                if (shown === current && !current.leaving) state.play = figures
                delay(PlayFigures.nextChangeMillis(figures))
            }
        }
        keys.panelOpened(this)
        return true
    }

    override fun onKey(keyCode: Int, action: Int, repeatCount: Int) {
        val current = shown ?: return
        if (current.leaving) return
        if (action == KeyEvent.ACTION_DOWN) current.router.onKeyDown(keyCode, repeatCount) else current.router.onKeyUp(keyCode)
    }

    override fun systemKeyPassed() {
        val current = shown ?: return
        // the system applies the volume key after the filter lets it go
        main.postDelayed({ if (shown === current) current.state.refresh() }, VOLUME_SETTLE_MS)
    }

    /** Fades the panel out ([immediately]: no fade); it stops taking keys at once. */
    override fun close(immediately: Boolean) {
        if (immediately) {
            removeNow()
            return
        }
        val current = shown ?: return
        if (current.leaving) return
        current.leaving = true
        keepFocus(current.state.focused)
        stopTakingInput(current)
        current.visual.leaving = true
        // the fade's end removes the window; this is the safety net if no frame comes (screen off)
        main.postDelayed({ if (shown === current) removeNow() }, EXIT_MS + REMOVE_GRACE_MS)
    }

    /** When the panel's window was last removed ([android.os.SystemClock.uptimeMillis]), 0 if never. */
    var removedAt = 0L
        private set

    /** Gone at once, with no fade (the game left the front, the screen went off, a new panel). */
    fun removeNow() {
        val current = shown ?: return
        shown = null
        removedAt = android.os.SystemClock.uptimeMillis()
        if (!current.leaving) keepFocus(current.state.focused)
        current.leaving = true
        stopTakingInput(current)
        current.owner.destroy()
        runCatching { current.windowManager.removeView(current.root) }.onFailure { LumenLog.w(TAG, "quick panel: remove failed", error = it) }
    }

    /** A control row is kept for the next opening; one-off actions (Home, Screenshot, Close game) are never where it reopens. */
    private fun keepFocus(item: QuickItem) {
        lastFocus = item.takeIf { it !in QuickPanelState.ONE_OFF }
    }

    private fun stopTakingInput(current: Shown) {
        current.router.reset()
        current.router.sink = null
        keys.panelClosed(this)
        current.ticker?.cancel()
        current.ticker = null
        if (!current.receiverGone) {
            current.receiverGone = true
            runCatching { service.unregisterReceiver(receiver) }
        }
    }

    private class PanelVisual {
        var leaving by mutableStateOf(false)
    }

    private class Shown(
        val root: PanelRoot,
        val windowManager: WindowManager,
        val owner: OverlayOwner,
        val router: InputRouter,
        val state: QuickPanelState,
        val visual: PanelVisual,
    ) {
        var leaving = false
        var receiverGone = false
        var ticker: Job? = null
    }

    /**
     * The panel's root: controller keys and joystick motion that reach the window (the hat and sticks, or keys the filter
     * didn't see) go to the panel's router, and the system bars stay hidden as the game had them.
     */
    @SuppressLint("ViewConstructor")
    private class PanelRoot(context: Context, private val router: InputRouter) : FrameLayout(context) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            windowInsetsController?.let {
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                it.hide(WindowInsets.Type.systemBars())
            }
        }

        /**
         * Holds [content], with the owners on this root: Compose looks for them from the window's root view, so set only
         * on a child ComposeView it finds none and the panel crashes as it opens.
         */
        fun withContent(owner: OverlayOwner, content: View): PanelRoot = apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            addView(content)
        }

        /** Controller keys are the panel's; the rest (volume) goes on to the system's fallback handling. */
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = router.onKeyEvent(event)

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            router.onGenericMotionEvent(event)
            return true
        }
    }

    private companion object {
        const val TAG = "LumenQuickPanel"
        const val ENTER_MS = dev.odinportal.lumen.home.ui.ModalMotion.ENTER_MILLIS
        const val EXIT_MS = dev.odinportal.lumen.home.ui.ModalMotion.EXIT_MILLIS
        const val REMOVE_GRACE_MS = 200L
        const val VOLUME_SETTLE_MS = 120L

        /** The screen going off, and Do Not Disturb, Wi-Fi and Bluetooth changing while the panel is up. */
        val STATUS_FILTER = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(android.app.NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED)
            addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }

        /** The panel slides in from the left by this share of its window's width as it fades in. */
        const val SLIDE_PX_FRACTION = 0.02f
    }
}
