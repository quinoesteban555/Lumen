package dev.odinportal.lumen.home.launch

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.home.LumenApp
import dev.odinportal.lumen.home.MainActivity
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.ui.LText
import kotlinx.coroutines.launch

/**
 * What Lumen's accessibility service does with GameNative's screens (see [GameNativeScreens]): while GameNative is in
 * front it reads its windows now and then (at most every [PASSIVE_GAP_MS], only GameNative's own windows, never while a
 * launch is being watched) for a game's page or its not-installed messages, and on request runs the one-time
 * [GameNativeScan] behind a cover. Only derived appid verdicts reach Lumen's store. Main thread.
 */
internal class GameNativeEyes(private val service: AccessibilityService, private val main: Handler) {
    private val detector get() = LumenApp.graph(service).gameNativeDetector

    private var passivePending = false
    private var lastPassiveAt = 0L
    private val passive = Runnable { readPassively() }

    private var scan: Running? = null
    private var search: Searching? = null

    /** An event from any app: GameNative's are a reason to look at it soon. */
    fun onEvent(packageName: String?) {
        if (packageName != Integrations.GAMENATIVE_PACKAGE || scan != null || passivePending) return
        passivePending = true
        val wait = maxOf(PASSIVE_DELAY_MS, lastPassiveAt + PASSIVE_GAP_MS - SystemClock.uptimeMillis())
        main.postDelayed(passive, wait)
    }

    private fun readPassively() {
        passivePending = false
        if (scan != null || GameScreenWatch.current != null) return
        lastPassiveAt = SystemClock.uptimeMillis()
        val detector = detector
        val candidates = detector.candidates()
        if (candidates.isEmpty()) return
        val windows = runCatching { gameNativeWindows().map { it.nodes } }.getOrDefault(emptyList())
        if (windows.isEmpty()) return
        // title matching is the heavy part: off the main thread
        LumenApp.graph(service).backgroundScope.launch {
            val seen = GameNativeScreens.sightings(windows, detector.labels, candidates)
            if (seen.isNotEmpty()) detector.sighted(seen)
        }
    }

    /** GameNative's application windows, top first, with whether each covers the screen. */
    private fun gameNativeWindows(): List<GameNativeScan.Window> {
        val screen = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val screenArea = screen.width().toLong() * screen.height()
        val bounds = Rect()
        return service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { window ->
                val root = window.root ?: return@mapNotNull null
                if (root.packageName?.toString() != Integrations.GAMENATIVE_PACKAGE) return@mapNotNull null
                window.getBoundsInScreen(bounds)
                val full = bounds.width().toLong() * bounds.height() >= screenArea * FULL_SHARE
                GameNativeScan.Window(GameNativeScreens.flatten(AccessibilityGnNode(root)), full)
            }
    }

    private fun topAppIsGameNative(): Boolean {
        val top = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return false
        return top.root?.packageName?.toString() == Integrations.GAMENATIVE_PACKAGE
    }

    /**
     * Opens GameNative behind a cover and reads its library; [onFinished] gets the scan's last step (Done or Abort)
     * once Lumen is back in front. False when it couldn't start (a scan or a launch already running, GameNative missing).
     */
    fun scan(labels: GameNativeLabels, onFinished: (GameNativeScan.Step) -> Unit): Boolean {
        if (scan != null || GameScreenWatch.current != null || GameScreenService.keyHandler != null) {
            android.util.Log.i(TAG, "scan not started: scan ${scan != null}, launch ${GameScreenWatch.current != null}, keys ${GameScreenService.keyHandler != null}")
            return false
        }
        val open = service.packageManager.getLaunchIntentForPackage(Integrations.GAMENATIVE_PACKAGE) ?: return false
        android.util.Log.i(TAG, "scan started")
        val running = Running(GameNativeScan(labels, SystemClock.uptimeMillis()), onFinished)
        scan = running
        main.removeCallbacks(passive)
        passivePending = false
        running.cover = showCover()
        val keys: (KeyEvent) -> Boolean = { event ->
            // B or Back: the player wants out; every other key is held back from GameNative
            if (event.action == KeyEvent.ACTION_UP && (event.keyCode == KeyEvent.KEYCODE_BUTTON_B || event.keyCode == KeyEvent.KEYCODE_BACK)) {
                finish(running, GameNativeScan.Step.Abort("the player pressed B"))
            }
            true
        }
        running.keys = keys
        GameScreenService.keyHandler = keys
        val started = runCatching { service.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), dev.odinportal.lumen.home.display.MainDisplayLaunch.options()) }.isSuccess
        if (!started) {
            finish(running, GameNativeScan.Step.Abort("GameNative didn't open"))
            return true
        }
        main.postDelayed(running.look, GameNativeScan.LOOK_EVERY_MS)
        return true
    }

    private inner class Running(val logic: GameNativeScan, val onFinished: (GameNativeScan.Step) -> Unit) {
        var cover: Pair<ComposeView, OverlayOwner>? = null
        var keys: ((KeyEvent) -> Boolean)? = null
        val look: Runnable = object : Runnable {
            override fun run() {
                if (scan !== this@Running) return
                val step = try {
                    val front = topAppIsGameNative()
                    logic.step(GameNativeScan.Look(front, if (front) gameNativeWindows() else emptyList(), SystemClock.uptimeMillis()))
                } catch (e: RuntimeException) {
                    GameNativeScan.Step.Abort("couldn't read GameNative: ${e.javaClass.simpleName}")
                }
                when (step) {
                    GameNativeScan.Step.Wait -> main.postDelayed(this, GameNativeScan.LOOK_EVERY_MS)
                    GameNativeScan.Step.Back -> {
                        if (topAppIsGameNative()) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        main.postDelayed(this, GameNativeScan.LOOK_EVERY_MS)
                    }
                    is GameNativeScan.Step.Done, is GameNativeScan.Step.Abort -> finish(this@Running, step)
                }
            }
        }
    }

    private fun finish(running: Running, step: GameNativeScan.Step) {
        if (scan !== running) return
        scan = null
        main.removeCallbacks(running.look)
        if (GameScreenService.keyHandler === running.keys) GameScreenService.keyHandler = null
        val result = when (step) {
            is GameNativeScan.Step.Abort -> step.reason
            is GameNativeScan.Step.Done -> "read ${step.installed.size} installed, ${step.notInstalled.size} not"
            else -> step.toString()
        }
        android.util.Log.i(TAG, "scan finished: $result")
        // back to Lumen first; the cover goes once Lumen has had time to come up under it
        runCatching {
            service.startActivity(
                Intent(service, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }
        main.postDelayed({ removeCover(running) }, COVER_LINGER_MS)
        running.onFinished(step)
    }

    private fun showCover(): Pair<ComposeView, OverlayOwner>? {
        val settings = LumenApp.graph(service).uiSettings.value
        val owner = OverlayOwner()
        val view = ComposeView(service).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                LumenTheme(settings = settings, reducedMotion = settings.reducedMotion) {
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        LText("Checking GameNative", Lumen.typography.headlineQuiet, color = Lumen.colors.ink70)
                    }
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // touches stop here: nothing reaches GameNative while Lumen reads it
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.OPAQUE,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "LumenGameNativeScan"
        }
        val added = runCatching { service.getSystemService(WindowManager::class.java).addView(view, params) }
            .onFailure { LumenLog.w(TAG, "scan cover: add failed", error = it) }
            .isSuccess
        if (!added) {
            owner.destroy()
            return null
        }
        return view to owner
    }

    private fun removeCover(running: Running) {
        val (view, owner) = running.cover ?: return
        running.cover = null
        owner.destroy()
        runCatching { service.getSystemService(WindowManager::class.java).removeView(view) }
    }

    /**
     * Lumen is opening GameNative so the player can install [title]: once its library is up, types the title into
     * GameNative's search (see [GameNativeSearch]). Not while a scan or a launch is being watched.
     */
    fun search(title: String) {
        main.post {
            if (scan != null || GameScreenWatch.current != null) return@post
            search?.let { main.removeCallbacks(it.look) }
            val searching = Searching(GameNativeSearch(title, LumenApp.graph(service).gameNativeDetector.labels, SystemClock.uptimeMillis()))
            search = searching
            main.postDelayed(searching.look, GameNativeSearch.LOOK_EVERY_MS)
        }
    }

    private inner class Searching(val logic: GameNativeSearch) {
        val look: Runnable = object : Runnable {
            override fun run() {
                if (search !== this@Searching) return
                val step = try {
                    val front = topAppIsGameNative()
                    logic.step(GameNativeScan.Look(front, if (front) gameNativeWindows() else emptyList(), SystemClock.uptimeMillis()))
                } catch (e: RuntimeException) {
                    GameNativeSearch.Step.Done(false, "couldn't read GameNative: ${e.javaClass.simpleName}")
                }
                when (step) {
                    GameNativeSearch.Step.Wait -> main.postDelayed(this, GameNativeSearch.LOOK_EVERY_MS)
                    GameNativeSearch.Step.Back -> {
                        if (topAppIsGameNative()) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        main.postDelayed(this, GameNativeSearch.LOOK_EVERY_MS)
                    }
                    is GameNativeSearch.Step.Done -> {
                        search = null
                        android.util.Log.i(TAG, "search ${if (step.typed) "typed" else "not typed"}: ${step.reason}")
                    }
                }
            }
        }
    }

    /** The service is going away: a scan stops where it is and Lumen comes back. */
    fun stop() {
        search?.let { main.removeCallbacks(it.look) }
        search = null
        main.removeCallbacks(passive)
        passivePending = false
        val running = scan ?: return
        finish(running, GameNativeScan.Step.Abort("the service stopped"))
        removeCover(running)
    }

    private companion object {
        const val TAG = "LumenGameNative"
        const val PASSIVE_DELAY_MS = 700L
        const val PASSIVE_GAP_MS = 3_000L
        const val FULL_SHARE = 0.8
        const val COVER_LINGER_MS = 600L
    }
}
