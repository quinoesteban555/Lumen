package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.diagnostics.LumenLog
import dev.odinportal.lumen.home.shell.LocalInputDispatch
import dev.odinportal.lumen.home.shell.swipeSteps
import dev.odinportal.lumen.home.shell.tapToFocus
import dev.odinportal.lumen.home.shell.sliderDrag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import android.os.SystemClock
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.media.Capture
import dev.odinportal.lumen.home.media.CaptureState
import dev.odinportal.lumen.home.media.CaptureStore
import dev.odinportal.lumen.home.media.captureAgo
import dev.odinportal.lumen.home.media.captureDate
import dev.odinportal.lumen.home.media.clipClock
import dev.odinportal.lumen.home.media.plural
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LumenTabs
import dev.odinportal.lumen.home.ui.ArtImage
import dev.odinportal.lumen.home.ui.decodePx
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.SeleneTile
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val FILTERS = listOf("All", "Screenshots", "Clips")

/** Selene's grid, in its 1080p units. */
private const val SIDE = 96f
private const val TILE_W = 330f
private const val TILE_H = 186f
private const val PITCH_X = TILE_W + 22f
private const val PITCH_Y = TILE_H + 64f
private const val TOP = 190f
private const val VISIBLE = 3
private const val MAX_ITEMS = 150
private const val BAR_BOTTOM = 122f

/** Tiles that come into view this long after the grid filled rise in; later ones (scrolled back to) just show. */
private const val RISE_WINDOW_NANOS = 800_000_000L

/** Remembered while Lumen runs, as Selene's. */
private var rememberedFilter = 0
private var clipVolume = 1f

/** The filter's captures: everything, the screenshots, or the clips. */
fun filterCaptures(all: List<Capture>, filter: Int): List<Capture> = when (filter) {
    1 -> all.filter { !it.isVideo }
    2 -> all.filter { it.isVideo }
    else -> all
}.take(MAX_ITEMS)

/** Selene's grid move: null at an edge (nothing moves: Selene dropped the shake, it read as a fault). Down from a full row onto a shorter last row lands on its last tile. */
fun gridMove(index: Int, action: InputAction, count: Int, columns: Int): Int? {
    if (count == 0) return null
    val row = index / columns
    val lastRow = (count - 1) / columns
    return when (action) {
        InputAction.LEFT -> if (index % columns > 0) index - 1 else null
        InputAction.RIGHT -> if (index % columns < columns - 1 && index + 1 < count) index + 1 else null
        InputAction.UP -> if (row > 0) index - columns else null
        InputAction.DOWN -> if (row < lastRow) minOf(index + columns, count - 1) else null
        else -> null
    }
}

/**
 * Selene's Captures (`CapturesScreen`): your screenshots and screen recordings, newest first, each named after the game Lumen
 * had running when it was taken. L1 / R1 switch All / Screenshots / Clips, A opens one full screen (clips play), Left / Right
 * go through them there, B comes back to the grid, then home.
 */
@Composable
fun CapturesScreen(controller: ShellController, entry: BackStackEntry, openUri: String? = null) {
    val library = controller.captures
    val store = library.store
    val state by library.state.collectAsStateWithLifecycle()
    LaunchedEffect(library) { library.refresh() }

    // opened on one capture (a game's page): All, whichever filter the grid was left on, so the capture is among them
    var filter by remember { mutableIntStateOf(if (openUri != null) 0 else rememberedFilter) }
    var filterFlash by remember { mutableIntStateOf(0) }
    val all = (state as? CaptureState.Loaded)?.captures.orEmpty()
    val items = remember(all, filter, openUri) {
        val shown = filterCaptures(all, filter)
        // older than the newest the grid shows: still opened, after them
        if (openUri == null || shown.any { it.uri == openUri }) shown else shown + all.filter { it.uri == openUri }
    }
    var index by remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf<Int?>(null) }

    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val k = scale.seleneFit
    val columns = ((scale.viewWidthSu / k - SIDE - 60f + 22f) / PITCH_X).toInt().coerceIn(3, 10)
    val focusIndex = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    LaunchedEffect(items) { if (index >= items.size) index = 0 }
    val viewer = remember { ViewerControls() }
    // opened on one capture (a game's page): straight to it, all of them to step through
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(items, openUri) {
        if (openUri == null || opened) return@LaunchedEffect
        val at = items.indexOfFirst { it.uri == openUri }
        if (at >= 0) {
            opened = true
            index = at
            viewer.show()
            viewing = at
        }
    }

    fun switchFilter(next: Int) {
        filter = Math.floorMod(next, FILTERS.size)
        rememberedFilter = filter
        filterFlash++
        index = 0
        controller.sounds.play(UiSound.MOVE)
    }

    ScreenInput(controller, entry) { action, isRepeat ->
        val open = viewing
        if (open != null) {
            return@ScreenInput handleViewerInput(controller, viewer, items, open, action, isRepeat) { next ->
                if (next == null && openUri != null) {
                    controller.navigator.back()
                    return@handleViewerInput
                }
                viewing = next
                if (next != null) index = next
            }
        }
        when (action) {
            InputAction.PREV_TAB, InputAction.NEXT_TAB -> switchFilter(filter + if (action == InputAction.NEXT_TAB) 1 else -1)
            InputAction.CONFIRM -> when (val current = state) {
                is CaptureState.NoAccess -> {
                    controller.sounds.play(UiSound.CONFIRM)
                    library.requestAccess()
                }
                is CaptureState.Loaded -> if (items.isNotEmpty()) {
                    controller.sounds.play(UiSound.CONFIRM)
                    viewer.show()
                    viewing = focusIndex
                }
                CaptureState.Loading -> Unit
            }
            InputAction.LEFT, InputAction.RIGHT, InputAction.UP, InputAction.DOWN -> {
                // at an edge nothing happens (Selene made Ui.Shake a no-op: it read as a fault)
                gridMove(focusIndex, action, items.size, columns)?.let { to ->
                    index = to
                    controller.sounds.play(UiSound.MOVE)
                }
            }
            else -> return@ScreenInput action != InputAction.BACK
        }
        true
    }

    val gridHints = when {
        state is CaptureState.NoAccess -> HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Allow")))
        items.isNotEmpty() -> HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Open")))
        else -> HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = emptyList())
    }
    val open = viewing
    val viewerHints = HintSet(
        left = listOf(Hint(InputAction.BACK, "Back")),
        right = if (open != null && items.getOrNull(open)?.isVideo == false) listOf(Hint(InputAction.LEFT, "Previous / next")) else emptyList(),
    )
    LaunchedEffect(controller, entry, open, gridHints, viewerHints, viewer.shown) {
        when {
            open == null -> controller.setHints(entry, gridHints)
            viewer.shown -> controller.setHints(entry, viewerHints)
            else -> controller.clearHints(entry)
        }
    }
    DisposableEffect(controller, entry) { onDispose { controller.clearHints(entry) } }

    Box(Modifier.fillMaxSize().background(colors.scrim)) {
        // the focused capture, soft and faint behind everything, once the focus rests on it
        val heroCapture = items.getOrNull(focusIndex)
        var rested by remember { mutableStateOf<Capture?>(null) }
        LaunchedEffect(heroCapture) {
            delay(260)
            rested = heroCapture
        }
        Crossfade(rested, animationSpec = tween(420, easing = LumenEasing.CubicOut), label = "capturesHero") { capture ->
            if (capture != null) {
                val still = rememberStill(store, capture.uri, 480, 270)
                if (still != null) {
                    Image(
                        still,
                        null,
                        Modifier.fillMaxSize().blur(40.dp).graphicsLayer { alpha = 0.55f },
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    0f to colors.scrimAt(0.35f),
                    0.6f to colors.scrimAt(0.6f),
                    1f to colors.scrimAt(0.92f),
                ),
            ),
        )

        CaptureTabs(filter, filterFlash, Modifier.align(Alignment.TopCenter).padding(top = (36f * k).su)) { if (it != filter) switchFilter(it) }

        Rising(delayMillis = 40, fromSu = 14f * k, millis = 320) {
            Column(Modifier.padding(start = (SIDE * k).su, top = (56f * k).su)) {
                LText("Captures", type.title.copy(fontWeight = FontWeight.SemiBold, fontSize = scale.sp(44f * k)))
                // Selene's count line under the title, only once there is something to count
                val caption = when (state) {
                    CaptureState.Loading, is CaptureState.NoAccess -> null
                    is CaptureState.Loaded -> if (items.isEmpty()) {
                        null
                    } else {
                        val clips = items.count { it.isVideo }
                        val shots = items.size - clips
                        (if (shots > 0 || clips == 0) plural(shots, "screenshot") + (if (clips > 0) " · " else "") else "") +
                            (if (clips > 0) plural(clips, "clip") else "") + ", newest first"
                    }
                }
                if (caption != null) LText(caption, type.bodyLarge.copy(fontSize = scale.sp(20f * k)), Modifier.padding(start = 2.su, top = (6f * k).su), color = colors.inkAt(0.65f))
            }
        }

        val note = when (val current = state) {
            CaptureState.Loading -> null
            is CaptureState.NoAccess -> if (current.refused) {
                "Photos and videos access is off. Turn it on in Lumen's app info under Permissions."
            } else {
                "Lumen needs access to your photos and videos. Nothing leaves the device."
            }
            is CaptureState.Loaded -> when {
                items.isNotEmpty() -> null
                all.isNotEmpty() -> if (filter == 1) "No screenshots here." else "No clips here."
                else -> "No screenshots or clips yet. Press Power + Volume down in a game to take one."
            }
        }
        if (note != null) {
            LText(
                note,
                type.body.copy(fontSize = scale.sp(21f * k)),
                Modifier.padding(start = (SIDE * k).su, top = (240f * k).su).widthIn(max = (1100f * k).su),
                maxLines = 4,
                color = colors.ink60,
            )
        }

        if (items.isNotEmpty()) {
            CaptureGrid(store, items, focusIndex, columns, k, filter, focused = viewing == null) { index = it }
        }

        CaptureViewer(store, items, viewing, viewer, k)
    }
}

@Composable
private fun CaptureTabs(filter: Int, flash: Int, modifier: Modifier, onTap: (Int) -> Unit) {
    LumenTabs(FILTERS, filter, modifier, flash = flash, onTap = onTap)
}

@Composable
private fun CaptureGrid(
    store: CaptureStore,
    items: List<Capture>,
    focusIndex: Int,
    columns: Int,
    k: Float,
    filter: Int,
    focused: Boolean,
    onTap: (Int) -> Unit,
) {
    val dispatch = LocalInputDispatch.current
    val rows = (items.size + columns - 1) / columns
    val row = focusIndex / columns
    val firstRow = maxOf(0, minOf(row - 1, rows - VISIBLE))
    val shift = remember { Animatable(firstRow.toFloat()) }
    LaunchedEffect(firstRow) { shift.animateTo(firstRow.toFloat(), tween(260, easing = LumenEasing.CubicOut)) }
    LaunchedEffect(filter) { shift.snapTo(firstRow.toFloat()) }
    val fadeIn = remember { Animatable(1f) }
    val filterShownAt = remember(filter) { System.nanoTime() }
    val pxPerSu = Lumen.scale.pxPerSu
    LaunchedEffect(filter) {
        fadeIn.snapTo(0f)
        fadeIn.animateTo(1f, tween(220, easing = LumenEasing.CubicOut))
    }

    val areaHeight = VISIBLE * PITCH_Y + 24f
    Box(
        Modifier
            .padding(top = ((TOP - 24f) * k).su)
            .fillMaxWidth()
            .height((areaHeight * k).su)
            // touch: a drag steps the focus a row at a time (the grid glides as for Up / Down)
            .swipeSteps(horizontal = false, stepPx = Lumen.scale.px(PITCH_Y * k)) { dispatch(if (it > 0) InputAction.DOWN else InputAction.UP) }
            .clipToBounds()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = fadeIn.value
            }
            .drawWithContent {
                drawContent()
                val h = size.height
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        24f / areaHeight to Color.Black,
                        (areaHeight - 70f) / areaHeight to Color.Black,
                        1f to Color.Transparent,
                        endY = h,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        val shownFrom = maxOf(0, firstRow - 1) * columns
        val shownTo = minOf(items.size, (firstRow + VISIBLE + 1) * columns)
        key(filter) {
            for (i in shownFrom until shownTo) {
                val capture = items[i]
                key(capture.uri) {
                    val x = (i % columns) * PITCH_X
                    val y = (i / columns) * PITCH_Y
                    Box(
                        Modifier
                            .padding(start = (SIDE * k).su, top = (24f * k).su)
                            .graphicsLayer { translationY = (y - shift.value * PITCH_Y) * k * pxPerSu }
                            .offset(x = (x * k).su)
                            .testTag("$CAPTURE_TILE_TAG:$i")
                            .tapToFocus(focused && i == focusIndex, onFocus = { onTap(i) }),
                    ) {
                        val tile: @Composable () -> Unit = {
                            CaptureTile(store, capture, focused && i == focusIndex, k)
                        }
                        val rise = remember { i < columns * VISIBLE && System.nanoTime() - filterShownAt < RISE_WINDOW_NANOS }
                        if (rise) Rising(delayMillis = 60 + i * 35, fromSu = 14f * k, millis = 300) { tile() } else tile()
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureTile(store: CaptureStore, capture: Capture, focused: Boolean, k: Float) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    Column(Modifier.width((TILE_W * k).su)) {
        SeleneTile(TILE_W * k, TILE_H * k, 12f * k, focused, gapSu = 5f * k, strokeSu = 3f * k, focusScale = 1.05f) {
            if (capture.isVideo) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Canvas(Modifier.size((40f * k).su)) { drawFilm(colors.inkAt(0.85f)) }
                    LText("Clip", type.label.copy(fontSize = scale.sp(14f * k)), Modifier.padding(top = (8f * k).su), color = colors.ink60)
                }
            }
            val still = rememberStill(store, capture.uri, decodePx(scale, TILE_W * k, 1.05f), decodePx(scale, TILE_H * k, 1.05f))
            val appear by animateFloatAsState(if (still != null) 1f else 0f, tween(240), label = "captureStill")
            if (still != null) {
                Image(still, null, Modifier.fillMaxSize().graphicsLayer { alpha = appear }, contentScale = ContentScale.Crop)
            }
            if (capture.isVideo && still != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = (10f * k).su, end = (10f * k).su)
                        .background(Color(0xB0000000), Lumen.shapes.chip)
                        .padding(horizontal = (7f * k).su, vertical = (4f * k).su),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size((16f * k).su, (12f * k).su)) { drawFilm(Color.White) }
                }
            }
        }
        Row(Modifier.padding(start = (2f * k).su, top = (10f * k).su), verticalAlignment = Alignment.CenterVertically) {
            if (capture.isVideo) {
                Canvas(Modifier.padding(end = (7f * k).su).size((14f * k).su, (11f * k).su)) { drawFilm(colors.inkAt(0.8f)) }
            }
            LText(capture.game, type.label.copy(fontSize = scale.sp(15f * k)), Modifier.widthIn(max = ((TILE_W - 90f) * k).su), color = colors.ink)
            LText("  " + captureAgo(capture.takenAt), type.label.copy(fontSize = scale.sp(14f * k)), color = colors.ink60)
        }
    }
}

@Composable
private fun rememberStill(store: CaptureStore, uri: String, widthPx: Int, heightPx: Int): ImageBitmap? {
    val still by produceState<ImageBitmap?>(null, store, uri, widthPx) { value = store.still(uri, widthPx, heightPx) }
    return still
}

/** The viewer's state the input handler and the drawing share: the words and buttons over it, a clip's player. */
/**
 * Touch in the open viewer: a swipe across steps to the next or previous capture (L1 / R1); up and down on a clip is its
 * volume. A tap brings the words back when they've faded, then on a clip plays or pauses it (A) and on a screenshot fades
 * them again.
 */
@Composable
private fun Modifier.viewerTouch(viewer: ViewerControls, isClip: Boolean, dispatch: (InputAction) -> Unit): Modifier {
    val scale = Lumen.scale
    val clip by rememberUpdatedState(isClip)
    return this
        .swipeSteps(horizontal = true, stepPx = scale.px(VIEWER_SWIPE_SU), fling = false) { dispatch(if (it > 0) InputAction.NEXT_TAB else InputAction.PREV_TAB) }
        .swipeSteps(horizontal = false, stepPx = scale.px(VOLUME_SWIPE_SU), enabled = isClip) { dispatch(if (it > 0) InputAction.DOWN else InputAction.UP) }
        .pointerInput(viewer) {
            detectTapGestures {
                when {
                    !viewer.shown -> viewer.show()
                    clip -> dispatch(InputAction.CONFIRM)
                    else -> viewer.shown = false
                }
            }
        }
}

/** A drag this long on a clip is one volume step. */
private const val VOLUME_SWIPE_SU = 60f

internal const val CAPTURE_TILE_TAG = "capture"
internal const val CAPTURE_VIEWER_TAG = "capture:viewer"

@VisibleForTesting
internal class ViewerControls {
    var shown by mutableStateOf(true)
    var shownAt by mutableLongStateOf(0L)
    var paused by mutableStateOf(false)
    var positionMillis by mutableLongStateOf(0L)
    var durationMillis by mutableLongStateOf(0L)
    /** The player couldn't play the clip: Selene says so where the date is. */
    var failed by mutableStateOf(false)
    var volumeShownAt by mutableLongStateOf(0L)
    var volume by mutableFloatStateOf(clipVolume)
    var player: ExoPlayer? = null
    /** Holding Left / Right on a clip (Selene's scrub). */
    val scrub = ClipScrub()

    fun show() {
        shown = true
        shownAt = System.nanoTime()
    }
}

private fun handleViewerInput(
    controller: ShellController,
    viewer: ViewerControls,
    items: List<Capture>,
    open: Int,
    action: InputAction,
    isRepeat: Boolean,
    setViewing: (Int?) -> Unit,
): Boolean {
    if (action == InputAction.BACK) {
        controller.sounds.play(UiSound.BACK)
        // Selene: B first leaves a waiting spot, then the viewer
        if (viewer.scrub.leave()) return true
        setViewing(null)
        return true
    }
    val isClip = items.getOrNull(open)?.isVideo == true
    viewer.show()
    fun step(forward: Boolean) {
        val next = open + if (forward) 1 else -1
        if (next !in items.indices) return
        controller.sounds.play(UiSound.MOVE)
        viewer.scrub.reset()
        setViewing(next)
    }
    when (action) {
        InputAction.CONFIRM -> if (isClip) {
            controller.sounds.play(UiSound.MOVE)
            viewer.player?.let { player ->
                if (player.isPlaying) player.pause() else player.play()
                viewer.paused = !player.playWhenReady
            }
        }
        InputAction.LEFT, InputAction.RIGHT -> if (isClip) {
            if (!isRepeat) controller.sounds.play(UiSound.MOVE)
            viewer.player?.let { player ->
                val length = player.duration.takeIf { it > 0 } ?: viewer.durationMillis
                viewer.scrub.press(action == InputAction.RIGHT, isRepeat, SystemClock.uptimeMillis(), player.currentPosition, length)?.let { to ->
                    player.seekTo(to)
                    viewer.positionMillis = to
                }
            }
        } else if (!isRepeat) {
            step(action == InputAction.RIGHT)
        }
        InputAction.UP, InputAction.DOWN -> if (isClip) {
            controller.sounds.play(UiSound.MOVE)
            clipVolume = ((((clipVolume + if (action == InputAction.UP) 0.1f else -0.1f) * 10f).roundToInt()) / 10f).coerceIn(0f, 1f)
            viewer.volume = clipVolume
            viewer.player?.volume = clipVolume
            viewer.volumeShownAt = System.nanoTime()
        }
        InputAction.PREV_TAB, InputAction.NEXT_TAB -> if (!isRepeat) step(action == InputAction.NEXT_TAB)
        // Selene's "Y Jump here": the waiting spot at once
        InputAction.ALT -> if (isClip) {
            viewer.scrub.jump()?.let { to ->
                controller.sounds.play(UiSound.CONFIRM)
                viewer.player?.seekTo(to)
                viewer.positionMillis = to
            }
        }
        else -> Unit
    }
    return true
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun CaptureViewer(store: CaptureStore, items: List<Capture>, open: Int?, viewer: ViewerControls, k: Float) {
    val reveal by animateFloatAsState(if (open != null) 1f else 0f, tween(if (open != null) 220 else 200), label = "captureViewer")
    val last = remember { mutableStateOf<Capture?>(null) }
    val current = open?.let { items.getOrNull(it) }
    LaunchedEffect(current) { if (current != null) last.value = current }
    val capture = current ?: last.value
    if (reveal > 0f && capture != null) {
        CaptureViewerContent(store, capture, open, viewer, k, reveal)
    }
}

@Composable
private fun CaptureViewerContent(store: CaptureStore, capture: Capture, open: Int?, viewer: ViewerControls, k: Float, reveal: Float) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale

    // the words, the bar and the buttons fade after a moment while it plays (any press brings them back)
    LaunchedEffect(viewer.shownAt, viewer.paused, open, viewer.scrub.active) {
        if (open == null) return@LaunchedEffect
        delay(3000)
        if (!viewer.paused && !viewer.scrub.active) viewer.shown = false
    }
    if (capture.isVideo) ScrubClock(viewer)
    val preview = if (capture.isVideo) rememberScrubPreview(store, capture.uri, viewer.scrub, k) else null
    // the preview is drawn over the game's name and date: they step aside while it shows
    val wordsAlpha by animateFloatAsState(if (preview != null) 0f else 1f, tween(if (preview != null) 120 else 160, easing = LumenEasing.CubicOut), label = "captureWords")
    val controlsAlpha by animateFloatAsState(if (viewer.shown) 1f else 0f, tween(if (viewer.shown) 160 else 400), label = "captureControls")

    val dispatch = LocalInputDispatch.current
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = reveal }.background(colors.scrim)
            .then(if (open != null) Modifier.testTag(CAPTURE_VIEWER_TAG).viewerTouch(viewer, capture.isVideo, dispatch) else Modifier),
    ) {
        key(capture.uri) {
            if (capture.isVideo) {
                ClipPlayer(capture, viewer, playing = open != null)
            } else {
                val appear = remember { Animatable(0f) }
                LaunchedEffect(Unit) { appear.animateTo(1f, tween(320, easing = LumenEasing.CubicOut)) }
                val placeholder = rememberStill(store, capture.uri, 480, 270)
                if (placeholder != null) {
                    Image(placeholder, null, Modifier.fillMaxSize().graphicsLayer { alpha = appear.value }, contentScale = ContentScale.Fit)
                }
                ArtImage(
                    capture.uri,
                    Modifier.fillMaxSize().graphicsLayer { alpha = appear.value },
                    decodeWidth = scale.px(scale.viewWidthSu).roundToInt(),
                    decodeHeight = scale.px(scale.viewHeightSu).roundToInt(),
                    contentScale = ContentScale.Fit,
                )
            }
        }

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = controlsAlpha }) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height((300f * k).su)
                    .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0xB8000000))),
            )
            Column(Modifier.align(Alignment.BottomStart).padding(start = (SIDE * k).su, bottom = (150f * k).su).graphicsLayer { alpha = wordsAlpha }) {
                LText(
                    capture.game,
                    type.headline.copy(fontSize = scale.sp(30f * k), fontWeight = FontWeight.SemiBold),
                    Modifier.widthIn(max = (1200f * k).su),
                    color = Color.White,
                )
                LText(if (capture.isVideo && viewer.failed) "This clip can't be played here." else captureDate(capture.takenAt), type.label.copy(fontSize = scale.sp(17f * k)), Modifier.padding(start = 1.su, top = (4f * k).su), color = Color.White.copy(alpha = 0.7f))
            }
            if (capture.isVideo) {
                val trackWidth = scale.viewWidthSu / k - 2 * SIDE - 150f
                val scrub = viewer.scrub
                val at = if (scrub.active) scrub.positionMillis else viewer.positionMillis
                val fraction = if (viewer.durationMillis > 0) (at.toFloat() / viewer.durationMillis).coerceIn(0f, 1f) else 0f
                Box(
                    Modifier.align(Alignment.BottomStart).padding(start = (SIDE * k).su, bottom = (BAR_BOTTOM * k).su)
                        // touch: the bar under the finger seeks there
                        .sliderDrag { at ->
                            val length = viewer.durationMillis
                            if (length > 0) {
                                viewer.show()
                                val to = (at * length).toLong()
                                viewer.player?.seekTo(to)
                                viewer.positionMillis = to
                            }
                        }
                        .size((trackWidth * k).su, (6f * k).su)
                        .background(Color(0x59FFFFFF), Lumen.shapes.chip),
                ) {
                    Box(Modifier.size((trackWidth * k * fraction).su, (6f * k).su).background(colors.focus, Lumen.shapes.chip))
                }
                if (scrub.active) ScrubMarks(at, fraction, trackWidth, scrub.pending, preview, k)
                LText(
                    clipClock(at) + if (viewer.durationMillis > 0) " / " + clipClock(viewer.durationMillis) else "",
                    type.label.copy(fontSize = scale.sp(17f * k)),
                    Modifier.align(Alignment.BottomEnd).padding(end = (SIDE * k).su, bottom = ((BAR_BOTTOM - 8f) * k).su),
                    color = Color.White,
                )
                PlayerButtons(viewer.paused, viewer.volume, k, Modifier.align(Alignment.BottomCenter).padding(bottom = (22f * k).su))
            }
        }

        if (capture.isVideo) {
            // paused: a big see-through pause sign in the middle
            val badge by animateFloatAsState(if (viewer.paused) 1f else 0f, tween(if (viewer.paused) 110 else 0, easing = LumenEasing.CubicOut), label = "pauseBadge")
            if (badge > 0f) {
                Box(
                    Modifier.align(Alignment.Center)
                        .graphicsLayer {
                            alpha = badge
                            scaleX = 0.94f + 0.06f * badge
                            scaleY = 0.94f + 0.06f * badge
                        }
                        .size((132f * k).su)
                        .background(Color(0x8C000000), RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size((56f * k).su)) { drawPause(Color(0xEEFFFFFF)) }
                }
            }
            VolumePanel(viewer, k, Modifier.align(Alignment.CenterEnd).padding(end = (70f * k).su))
        }
    }
}

/**
 * A clip playing in the viewer. Lumen going behind something (a game, the screen off) pauses it, so nothing plays or
 * polls unseen; A plays it again on the way back.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
@VisibleForTesting
internal fun ClipPlayer(capture: Capture, viewer: ViewerControls, playing: Boolean) {
    val context = LocalContext.current
    val player = remember(capture.uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(capture.uri))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = clipVolume
            prepare()
            playWhenReady = true
        }
    }
    var firstFrameSeen by remember(capture.uri) { mutableStateOf(false) }
    val firstFrame by animateFloatAsState(if (firstFrameSeen) 1f else 0f, tween(360, easing = LumenEasing.CubicOut), label = "clipFirstFrame")
    DisposableEffect(player) {
        viewer.player = player
        viewer.paused = false
        viewer.failed = false
        viewer.positionMillis = 0L
        viewer.durationMillis = capture.file.durationMillis
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameSeen = true
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                viewer.paused = !playWhenReady
            }

            override fun onPlayerError(error: PlaybackException) {
                LumenLog.w("LumenCaptures", "Clip can't play: ${error.errorCodeName}")
                viewer.failed = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            if (viewer.player === player) viewer.player = null
            player.release()
        }
    }
    LaunchedEffect(playing) { if (!playing) player.pause() }
    // from the lifecycle itself: Compose doesn't recompose while Lumen is stopped
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewer.positionMillis = player.currentPosition
                player.duration.takeIf { it > 0 }?.let { viewer.durationMillis = it }
                delay(250)
            }
        }
    }
    PlayerSurface(player = player, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = firstFrame }, surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
}

@Composable
private fun PlayerButtons(paused: Boolean, volume: Float, k: Float, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        PlayerButton("L1", k, 54f) { drawSkip(Color.White, forward = false) }
        PlayerButton("◀", k, 54f) { drawSeek(Color.White, forward = false) }
        PlayerButton("A", k, 66f) { if (paused) drawPlay(Color.White) else drawPause(Color.White) }
        PlayerButton("▶", k, 54f) { drawSeek(Color.White, forward = true) }
        PlayerButton("▲▼", k, 54f) { drawVolume(Color.White, volume) }
        PlayerButton("R1", k, 54f) { drawSkip(Color.White, forward = true) }
    }
}

@Composable
private fun PlayerButton(button: String, k: Float, sizeSelene: Float, icon: DrawScope.() -> Unit) {
    val type = Lumen.typography
    val scale = Lumen.scale
    Column(Modifier.padding(horizontal = (14f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size((sizeSelene * k).su)
                .background(Color(0x30FFFFFF), RoundedCornerShape(50))
                .border(scale.strokeDp(1f), Color(0x40FFFFFF), RoundedCornerShape(50)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size((sizeSelene * 0.46f * k).su)) { icon() }
        }
        Box(
            Modifier.padding(top = (7f * k).su).height((22f * k).su).widthIn(min = (26f * k).su)
                .background(Color(0xE6FFFFFF), RoundedCornerShape(50))
                .padding(horizontal = (7f * k).su),
            contentAlignment = Alignment.Center,
        ) {
            LText(button, type.microCaps.copy(fontSize = scale.sp(11f * k), fontWeight = FontWeight.Bold), color = Color(0xFF1A1A1A))
        }
    }
}

@Composable
private fun VolumePanel(viewer: ViewerControls, k: Float, modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(viewer.volumeShownAt) {
        if (viewer.volumeShownAt == 0L) return@LaunchedEffect
        visible = true
        delay(1600)
        visible = false
    }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(if (visible) 120 else 300), label = "clipVolume")
    if (alpha == 0f) return
    Column(
        modifier.graphicsLayer { this.alpha = alpha }
            .background(Color(0x8C000000), Lumen.shapes.dialog)
            .padding(start = (16f * k).su, end = (16f * k).su, top = (18f * k).su, bottom = (20f * k).su),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size((30f * k).su)) { drawVolume(Color.White, viewer.volume) }
        Box(
            Modifier.padding(top = (14f * k).su).size((8f * k).su, (220f * k).su)
                .background(Color(0x4DFFFFFF), Lumen.shapes.chip),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.size((8f * k).su, (220f * k * viewer.volume).su).background(Color.White, Lumen.shapes.chip))
        }
    }
}

private fun DrawScope.drawFilm(color: Color) {
    val w = size.width
    val h = size.height
    drawRoundRect(color, Offset(0f, h * 0.18f), Size(w * 0.68f, h * 0.64f), CornerRadius(w * 0.1f))
    val lens = Path().apply {
        moveTo(w * 0.72f, h * 0.5f)
        lineTo(w, h * 0.22f)
        lineTo(w, h * 0.78f)
        close()
    }
    drawPath(lens, color)
}

private fun DrawScope.drawPlay(color: Color) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w * 0.22f, h * 0.1f)
        lineTo(w * 0.9f, h * 0.5f)
        lineTo(w * 0.22f, h * 0.9f)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawPause(color: Color) {
    val w = size.width
    val h = size.height
    drawRoundRect(color, Offset(w * 0.18f, h * 0.1f), Size(w * 0.22f, h * 0.8f), CornerRadius(w * 0.04f))
    drawRoundRect(color, Offset(w * 0.6f, h * 0.1f), Size(w * 0.22f, h * 0.8f), CornerRadius(w * 0.04f))
}

private fun DrawScope.drawSkip(color: Color, forward: Boolean) {
    val w = size.width
    val h = size.height
    fun x(v: Float) = if (forward) w * v else w * (1f - v)
    val path = Path().apply {
        moveTo(x(0.12f), h * 0.14f)
        lineTo(x(0.72f), h * 0.5f)
        lineTo(x(0.12f), h * 0.86f)
        close()
    }
    drawPath(path, color)
    val barLeft = if (forward) w * 0.74f else w * 0.1f
    drawRect(color, Offset(barLeft, h * 0.14f), Size(w * 0.16f, h * 0.72f))
}

private fun DrawScope.drawSeek(color: Color, forward: Boolean) {
    val w = size.width
    val h = size.height
    fun x(v: Float) = if (forward) w * v else w * (1f - v)
    listOf(0.04f, 0.48f).forEach { start ->
        val path = Path().apply {
            moveTo(x(start), h * 0.2f)
            lineTo(x(start + 0.46f), h * 0.5f)
            lineTo(x(start), h * 0.8f)
            close()
        }
        drawPath(path, color)
    }
}

private fun DrawScope.drawVolume(color: Color, level: Float) {
    val w = size.width
    val h = size.height
    val speaker = Path().apply {
        moveTo(w * 0.06f, h * 0.36f)
        lineTo(w * 0.24f, h * 0.36f)
        lineTo(w * 0.46f, h * 0.14f)
        lineTo(w * 0.46f, h * 0.86f)
        lineTo(w * 0.24f, h * 0.64f)
        lineTo(w * 0.06f, h * 0.64f)
        close()
    }
    drawPath(speaker, color)
    val stroke = Stroke(width = w * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (level <= 0f) {
        drawLine(color, Offset(w * 0.6f, h * 0.36f), Offset(w * 0.88f, h * 0.64f), w * 0.08f, StrokeCap.Round)
        drawLine(color, Offset(w * 0.88f, h * 0.36f), Offset(w * 0.6f, h * 0.64f), w * 0.08f, StrokeCap.Round)
        return
    }
    drawArc(color, -45f, 90f, false, Offset(w * 0.36f, h * 0.3f), Size(w * 0.36f, h * 0.4f), style = stroke)
    if (level >= 0.5f) drawArc(color, -50f, 100f, false, Offset(w * 0.3f, h * 0.14f), Size(w * 0.64f, h * 0.72f), style = stroke)
}

/** While the scrub runs, the spot moves every frame; a waiting spot is checked now and then for its 5 s (no frames). */
@Composable
private fun ScrubClock(viewer: ViewerControls) {
    val scrub = viewer.scrub
    if (!scrub.active) return
    LaunchedEffect(scrub) {
        while (scrub.active) {
            if (scrub.scrubbing) withFrameNanos { } else delay(SCRUB_WAIT_CHECK_MILLIS)
            scrub.step(SystemClock.uptimeMillis(), viewer.durationMillis)?.let { to ->
                viewer.player?.seekTo(to)
                viewer.positionMillis = to
            }
        }
    }
}

private const val SCRUB_WAIT_CHECK_MILLIS = 100L

/** Selene's scrub preview: 288 x 162 frames of the spot; asked again while busy, only the latest spot is fetched. */
private const val PREVIEW_W = 288f
private const val PREVIEW_H = 162f

@Composable
private fun rememberScrubPreview(store: CaptureStore, uri: String, scrub: ClipScrub, k: Float): ImageBitmap? {
    val scale = Lumen.scale
    val active = scrub.active
    val frame by produceState<ImageBitmap?>(null, uri, active) {
        if (!active) {
            value = null
            return@produceState
        }
        var fetched = -1L
        while (true) {
            val at = scrub.positionMillis
            if (at != fetched) {
                fetched = at
                store.frameAt(uri, at, scale.px(PREVIEW_W * k).roundToInt(), scale.px(PREVIEW_H * k).roundToInt())?.let { value = it }
            }
            delay(16)
        }
    }
    return if (active) frame else null
}

/**
 * Over the bar while scrubbing (`CapturesScreen.ShowScrub`): the frame at the spot, the time under it, and once let go
 * "Y Jump here" beside the time. All in Selene's 1080 units times [k].
 */
@Composable
private fun ScrubMarks(atMillis: Long, fraction: Float, trackWidth: Float, pending: Boolean, preview: ImageBitmap?, k: Float) {
    val type = Lumen.typography
    val scale = Lumen.scale
    val x = SIDE + trackWidth * fraction
    Box(Modifier.fillMaxSize().testTag(SCRUB_TAG)) {
        if (preview != null) {
            val left = (x - PREVIEW_W / 2f).coerceIn(8f, scale.viewWidthSu / k - PREVIEW_W - 8f)
            Image(
                preview,
                null,
                Modifier.align(Alignment.BottomStart).padding(start = (left * k).su, bottom = ((BAR_BOTTOM + 6f + 40f) * k).su)
                    .size((PREVIEW_W * k).su, (PREVIEW_H * k).su),
                contentScale = ContentScale.Crop,
            )
        }
        LText(
            clipClock(atMillis),
            type.label.copy(fontSize = scale.sp(17f * k), fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            Modifier.align(Alignment.BottomStart).padding(start = ((x - 45f).coerceAtLeast(0f) * k).su, bottom = ((BAR_BOTTOM + 14f) * k).su).width((90f * k).su),
            color = Color.White,
        )
        if (pending) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = ((x + 52f) * k).su, bottom = ((BAR_BOTTOM + 12f) * k).su),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.height((24f * k).su).widthIn(min = (24f * k).su).background(Color(0xE6FFFFFF), RoundedCornerShape(50)).padding(horizontal = (6f * k).su),
                    contentAlignment = Alignment.Center,
                ) {
                    LText("Y", type.keyLetter.copy(fontSize = scale.sp(12f * k), color = Color(0xFF1A1A1A)))
                }
                LText("Jump here", type.label.copy(fontSize = scale.sp(16f * k)), Modifier.padding(start = (8f * k).su), color = Color.White)
            }
        }
    }
}

internal const val SCRUB_TAG = "captures:scrub"
