package dev.odinportal.lumen.home.launch

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.PowerManager
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The performance overlay (Quick settings > Performance > Overlay): the frame rate and, at higher levels, loads,
 * temperatures, memory and power, in a small box at the top left over the game. Shown only while a game Lumen started is
 * in front, the screen is on and root reads the figures; read once a second only while it shows. Takes no touch or focus.
 * Main thread.
 */
internal class PerfOverlay(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val ui: StateFlow<UiSettings>,
    private val root: QuickRoot,
    /** The quick panel is open: the overlay steps aside so it never covers the panel's title. */
    private val panelShown: () -> Boolean = { false },
) {
    private val gameInFront = MutableStateFlow(false)
    private var shown: Pair<ComposeView, OverlayOwner>? = null
    private var reader: Job? = null
    private var figures by mutableStateOf(OverlayFigures())
    private var level by mutableStateOf(0)

    private var watcher: Job? = null

    fun start() {
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            combine(ui, gameInFront) { settings, inFront -> if (inFront) settings.perfOverlay else 0 }
                .distinctUntilChanged()
                .collect { wanted -> apply(wanted) }
        }
    }

    /** Whether the game Lumen started is in front (from the service's window events). */
    fun gameInFront(inFront: Boolean) {
        gameInFront.value = inFront
    }

    fun stop() {
        watcher?.cancel()
        watcher = null
        apply(0)
    }

    private fun apply(wanted: Int) {
        level = wanted
        if (wanted <= 0) {
            remove()
            return
        }
        if (shown == null) add()
        if (reader?.isActive != true) reader = scope.launch { read() }
    }

    private suspend fun read() {
        val power = service.getSystemService(PowerManager::class.java)
        while (scope.isActive && shown != null) {
            refreshVisibility()
            if (power?.isInteractive != false) {
                root.readPerf { figures = figures.copy(perf = root.perf) }
                // temperatures and draw only where the level shows them
                if (level >= 2) root.readVitals { figures = figures.copy(vitals = root.vitals) }
            }
            delay(EVERY_MS)
            // root went away (it never reads without it): nothing to show
            if (root.perf == null && root.lastPrepared && !root.available) {
                remove()
                return
            }
        }
    }

    /** Hidden while the panel is open; back within a second of it closing. */
    fun refreshVisibility() {
        val view = shown?.first ?: return
        view.visibility = if (panelShown()) android.view.View.INVISIBLE else android.view.View.VISIBLE
    }

    private fun add() {
        val owner = OverlayOwner()
        val settings = ui.value
        val view = ComposeView(service).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                LumenTheme(settings = settings, reducedMotion = true) {
                    PerfOverlayBox(level, figures)
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "LumenPerfOverlay"
        }
        val added = runCatching { service.getSystemService(WindowManager::class.java).addView(view, params) }
            .onFailure { LumenLog.w(TAG, "perf overlay: add failed", error = it) }
            .isSuccess
        if (added) shown = view to owner else owner.destroy()
    }

    private fun remove() {
        reader?.cancel()
        reader = null
        val (view, owner) = shown ?: return
        shown = null
        owner.destroy()
        runCatching { service.getSystemService(WindowManager::class.java).removeView(view) }
    }

    private companion object {
        const val TAG = "LumenPerfOverlay"
        const val EVERY_MS = 1_000L
    }
}

/** What the overlay last read. */
internal data class OverlayFigures(val perf: PerfStats? = null, val vitals: DeviceVitals? = null)

/** The overlay's lines at [level]: 1 the frame rate, 2 adds loads and power, 3 frame time, temperatures and memory, 4 the GPU clock. */
internal fun overlayLines(level: Int, figures: OverlayFigures): List<List<String>> {
    val perf = figures.perf
    val vitals = figures.vitals
    val fps = perf?.fps?.roundToInt()?.let { "$it FPS" } ?: "– FPS"
    if (level <= 1) return listOf(listOf(fps))
    val first = buildList {
        add(fps)
        perf?.cpuPercent?.let { add("CPU $it%") }
        perf?.gpuPercent?.let { add("GPU $it%") }
        vitals?.drawMilliwatts?.takeIf { it > 0 }?.let { add("%.1f W".format(java.util.Locale.ROOT, it / 1000f)) }
    }
    if (level == 2) return listOf(first)
    val second = buildList {
        perf?.fps?.takeIf { it > 0f }?.let { add("%.1f ms".format(java.util.Locale.ROOT, 1000f / it)) }
        vitals?.cpuTempC?.let { add("CPU $it°C") }
        vitals?.gpuTempC?.let { add("GPU $it°C") }
        perf?.ramUsedMb?.let { add("RAM %.1f GB".format(java.util.Locale.ROOT, it / 1024f)) }
        if (level >= 4) perf?.gpuMhz?.let { add("$it MHz") }
    }
    return listOf(first, second).filter { it.isNotEmpty() }
}

@Composable
private fun PerfOverlayBox(level: Int, figures: OverlayFigures) {
    if (level <= 0) return
    val lines = overlayLines(level, figures)
    Column(
        Modifier
            .padding(start = 18.su, top = 14.su)
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.su))
            .padding(horizontal = 14.su, vertical = 8.su)
            .testTag(PERF_OVERLAY_TAG),
        verticalArrangement = Arrangement.spacedBy(2.su),
    ) {
        for (line in lines) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.su)) {
                for (item in line) LText(item, Lumen.typography.captionStrong, color = Color.White, maxLines = 1)
            }
        }
    }
}

internal const val PERF_OVERLAY_TAG = "perf:overlay"
