package dev.odinportal.lumen.home.ui
import androidx.compose.ui.unit.dp
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.drawBehind

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.indexForKey
import androidx.compose.ui.semantics.scrollToIndex
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import androidx.compose.runtime.Stable
import androidx.compose.runtime.withFrameNanos
import dev.odinportal.lumen.home.shell.LocalInputDispatch
import dev.odinportal.lumen.home.shell.swipeSteps
import dev.odinportal.lumen.home.input.InputAction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.shell.lumenFocusable
import dev.odinportal.lumen.home.shell.sliderDrag
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt
import dev.odinportal.lumen.home.sound.LocalUiSound
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su

@Immutable
sealed interface SettingsItem {
    val key: String

    data class Header(val title: String) : SettingsItem {
        override val key: String get() = "header:$title"
    }

    /**
     * One of [options], [selected] now; [onSelect] takes the index chosen. A [slider] (a number) moves with Left / Right;
     * the others open Selene's list of them on A.
     */
    data class Choice(
        override val key: String,
        val label: String,
        val about: String? = null,
        val options: List<String>,
        val selected: Int,
        val onSelect: (Int) -> Unit,
        val slider: Boolean = false,
    ) : SettingsItem {
        val value: String get() = options.getOrElse(selected) { "" }

        /** The slider moved [step] along, or null at its end (or not a slider). */
        fun stepped(step: Int): Int? = (selected + step).takeIf { slider && it in options.indices }
    }

    data class Toggle(
        override val key: String,
        val label: String,
        val about: String? = null,
        val checked: Boolean,
        val onToggle: (Boolean) -> Unit,
    ) : SettingsItem

    data class Action(
        override val key: String,
        val label: String,
        val about: String? = null,
        val onActivate: (() -> Unit)?,
        val trailingText: String? = null,
        val trailingColor: Color? = null,
        /** A success check before [trailingText] (signed in, set up). */
        val trailingCheck: Boolean = false,
        val chevron: Boolean = onActivate != null,
        /** A live progress row (Selene's ProgressRow): a bar under the label, filled to this share. */
        val progress: Float? = null,
    ) : SettingsItem

    /** A focusable block of text (credits, license paragraphs) so the D-pad can scroll through it. */
    data class Text(override val key: String, val text: String, val strong: Boolean = false) : SettingsItem
}

val SettingsItem.isFocusable: Boolean get() = this !is SettingsItem.Header

/** A row's name (none for headings and text blocks). */
val SettingsItem.rowLabel: String?
    get() = when (this) {
        is SettingsItem.Choice -> label
        is SettingsItem.Toggle -> label
        is SettingsItem.Action -> label
        is SettingsItem.Header, is SettingsItem.Text -> null
    }

/** A row's short description, if it has one. */
val SettingsItem.rowAbout: String?
    get() = when (this) {
        is SettingsItem.Choice -> about
        is SettingsItem.Toggle -> about
        is SettingsItem.Action -> about
        is SettingsItem.Header, is SettingsItem.Text -> null
    }


@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreenFrame(
    title: String,
    items: List<SettingsItem>,
    focus: ScreenFocus,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val type = Lumen.typography
    Box(modifier.fillMaxSize().background(Lumen.colors.scrimAt(SETTINGS_SCRIM))) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                // Selene's 1040 su, less on a narrow panel so the list keeps a margin each side
                .width(minOf(LumenSpacing.SETTINGS_WIDTH, Lumen.scale.viewWidthSu - 2 * FRAME_MIN_MARGIN_SU).su)
                .fillMaxHeight(),
        ) {
            Spacer(Modifier.height(56.su))
            LText(title, type.screenTitle)
            Spacer(Modifier.height(LumenSpacing.S14.su))
            val scale = Lumen.scale
            val footPx = scale.px(LumenSpacing.HINT_BAR_HEIGHT + LumenSpacing.S40)
            val bringIntoViewSpec = remember(footPx) { ClearOfFootBringIntoViewSpec(footPx) }
            val fadeStartPx = scale.px(LumenSpacing.HINT_BAR_HEIGHT + LumenSpacing.S80)
            val fadeEndPx = scale.px(LumenSpacing.HINT_BAR_HEIGHT / 2f)
            val glide = rememberGlideHighlight()
            CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoViewSpec) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = false,
                    modifier = Modifier
                        .glideHost(glide, SETTINGS_OUTLINE_RADIUS_SU)
                        .fillMaxSize()
                        .rowSwipe(items, focus, listState)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.Black,
                                    1f to Color.Transparent,
                                    startY = size.height - fadeStartPx,
                                    endY = size.height - fadeEndPx,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                    contentPadding = PaddingValues(top = LumenSpacing.S6.su, bottom = (LumenSpacing.HINT_BAR_HEIGHT + LumenSpacing.S40).su),
                    verticalArrangement = Arrangement.spacedBy(LumenSpacing.S8.su),
                ) {
                    items(items, key = { it.key }) { item -> SettingsRow(item, focus, glide = glide) }
                }
            }
        }
    }
}

/**
 * Touch on a settings list: a drag (or the mouse wheel) steps the focus a row at a time, as Up / Down, so the list follows
 * it the way it does for the D-pad and the focus is always on a row in view. With the focus elsewhere (the groups), the
 * first row in view takes it.
 */
@Composable
internal fun Modifier.rowSwipe(items: List<SettingsItem>, focus: ScreenFocus, listState: LazyListState): Modifier {
    val dispatch = LocalInputDispatch.current
    val rows by rememberUpdatedState(items)
    val scope = rememberCoroutineScope()
    // the list doesn't scroll under a finger, but stays scrollable by index for a screen reader (and tests)
    return semantics {
        indexForKey { key -> rows.indexOfFirst { it.key == key } }
        scrollToIndex { index ->
            scope.launch { listState.scrollToItem(index) }
            true
        }
    }.swipeSteps(horizontal = false, stepPx = Lumen.scale.px(ROW_SWIPE_SU)) { step ->
        val focused = focus.focusedKey
        if (focused != null && rows.any { it.key == focused && it.isFocusable }) {
            dispatch(if (step > 0) InputAction.DOWN else InputAction.UP)
        } else {
            listState.layoutInfo.visibleItemsInfo
                .firstNotNullOfOrNull { info -> rows.getOrNull(info.index)?.takeIf { it.isFocusable }?.key }
                ?.let(focus::focus)
        }
    }
}

/**
 * Up / Down on a [SettingsScreenFrame] list by index (QA 2026-12-05): Compose's focus search only sees the rows the lazy list
 * has composed, so Up stopped at the top row on screen. A row out of the list scrolls in first, then takes the focus.
 */
@Stable
class SettingsRowSteps internal constructor(
    private val scope: CoroutineScope,
    private val focus: ScreenFocus,
    private val listState: LazyListState,
) {
    internal var rows: List<SettingsItem> = emptyList()
    private var job: Job? = null
    /** The row a move is still scrolling to: a held direction goes on from it. */
    private var pending: String? = null

    /** Moves the focus a row Up or Down; with nothing focused, focuses the first of [candidates]. */
    fun move(action: InputAction, candidates: List<String>): Boolean {
        val step = when (action) {
            InputAction.UP -> -1
            InputAction.DOWN -> 1
            else -> return false
        }
        val from = pending ?: focus.focusedKey ?: return focus.ensureFocus(candidates)
        val items = rows
        val at = items.indexOfFirst { it.key == from }
        if (at < 0) return focus.ensureFocus(candidates)
        var to = at + step
        while (to in items.indices && !items[to].isFocusable) to += step
        if (to !in items.indices) return true
        val target = items[to].key
        job?.cancel()
        pending = null
        if (focus.focus(target)) return true
        pending = target
        job = scope.launch {
            try {
                val visible = listState.layoutInfo.visibleItemsInfo
                if (step < 0) {
                    // Up: the row above is uncomposed, so bring the target (plus its group heading, if any) to the top.
                    // A fixed per-row target steps one row at a time on a held Up (user, 2026-12-08: the old offset-reuse
                    // math scrolled an extra row and skipped rows, while Down stayed smooth).
                    val headingAbove = if (to > 0 && !items[to - 1].isFocusable) 1 else 0
                    listState.scrollToItem((to - headingAbove).coerceAtLeast(0))
                } else {
                    val index = listState.firstVisibleItemIndex + (to - (visible.lastOrNull()?.index ?: to))
                    listState.scrollToItem(index.coerceIn(0, items.lastIndex), listState.firstVisibleItemScrollOffset)
                }
                repeat(2) {
                    withFrameNanos { }
                    if (focus.focus(target)) return@launch
                }
            } finally {
                if (pending == target) pending = null
            }
        }
        return true
    }
}

@Composable
fun rememberSettingsRowSteps(items: List<SettingsItem>, focus: ScreenFocus, listState: LazyListState): SettingsRowSteps {
    val scope = rememberCoroutineScope()
    return remember(focus, listState) { SettingsRowSteps(scope, focus, listState) }.also { it.rows = items }
}

/** A drag this long on a settings list steps one row. */
private const val ROW_SWIPE_SU = 90f

/**
 * Scrolls a focused row fully above the faded foot (hint bar zone) instead of to the viewport edge. With [list] given, a
 * scroll down also never leaves the top row half cut off under the group's name (QA 2026-12-05): it goes on to the start of
 * the next row, as long as the focused row stays whole and the list can scroll that far.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class ClearOfFootBringIntoViewSpec(private val footPx: Float, private val list: LazyListState? = null) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val visibleEnd = containerSize - footPx
        val distance = when {
            offset < 0f -> offset
            offset + size > visibleEnd -> minOf(offset + size - visibleEnd, offset)
            else -> 0f
        }
        if (distance < 0f || list == null) return distance
        return wholeTopRow(list.layoutInfo, distance, offset)
    }

    /** [distance], or more so the first row showing after the scroll starts at the top, keeping the focused row (at [offset]) whole. */
    private fun wholeTopRow(info: LazyListLayoutInfo, distance: Float, offset: Float): Float {
        val items = info.visibleItemsInfo
        val start = info.viewportStartOffset
        val cut = items.firstOrNull { it.offset - start - distance + it.size > 0.5f } ?: return distance
        if (cut.offset - start - distance >= -0.5f) return distance
        val next = items.firstOrNull { it.index == cut.index + 1 } ?: return distance
        val wanted = (next.offset - start).toFloat()
        if (offset - wanted < 0f) return distance
        // how far the list can still scroll: only known while its last row is laid out
        val last = items.lastOrNull() ?: return distance
        if (last.index == info.totalItemsCount - 1) {
            val room = last.offset + last.size + info.afterContentPadding - info.viewportEndOffset
            if (wanted > room) return distance
        }
        return wanted
    }
}

/**
 * How far to scroll so no item rests cut across the list's top (QA 2026-12-05: a row opened from the search left its
 * section's title half hidden): back to the cut item's start while the focused row stays clear of the foot, else on to the
 * next item's start while the focused row stays whole and the list can scroll that far. 0 when nothing is cut or neither fits.
 */
internal fun wholeTopCorrection(info: LazyListLayoutInfo, focusedKey: Any?, footPx: Float): Float {
    val items = info.visibleItemsInfo
    val start = info.viewportStartOffset
    val cut = items.firstOrNull { it.offset + it.size - start > 0.5f } ?: return 0f
    val over = (start - cut.offset).toFloat()
    if (over <= 0.5f) return 0f
    val focused = items.firstOrNull { it.key == focusedKey } ?: return 0f
    // at the list's end the top row is cut by the last row resting on the foot: Up there leaves the list where it is
    // (user, 2026-12-07: it pulled back a row on every Up from the bottom, then down again on Down, a jump each time)
    val end = items.last()
    val atEnd = end.index == info.totalItemsCount - 1 && end.offset + end.size + info.afterContentPadding <= info.viewportEndOffset + 0.5f
    if (atEnd && focused.index != cut.index) return 0f
    if (focused.offset + focused.size + over <= info.viewportEndOffset - footPx) return -over
    val next = items.firstOrNull { it.index == cut.index + 1 } ?: return 0f
    val wanted = (next.offset - start).toFloat()
    if (focused.offset - start - wanted < -0.5f) return 0f
    val last = items.last()
    if (last.index == info.totalItemsCount - 1) {
        val room = last.offset + last.size + info.afterContentPadding - info.viewportEndOffset
        if (wanted > room + 0.5f) return 0f
    }
    return wanted
}

@Composable
internal fun SettingsRow(
    item: SettingsItem,
    focus: ScreenFocus,
    modifier: Modifier = Modifier,
    /** Opens a choice's list (A, or a tap on the row). */
    onOpenChoice: (SettingsItem.Choice) -> Unit = {},
    /** Told where this row's value sits on screen while its list is open. */
    onValueBounds: ((Rect) -> Unit)? = null,
    /** The list's moving outline; without one the row draws its own. */
    glide: GlideHighlight? = null,
    /** Settings' own rows (the PS5's): the caption shows on the focused row only, which grows to it. */
    captionOnFocus: Boolean = false,
    /**
     * How far the row has risen in through [modifier] (0 to 1), read while drawing. Given, the outline reports from inside
     * the rise and comes in with the row, not before it (user, 2026-12-07).
     */
    glideAppear: (() -> Float)? = null,
) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val shapes = Lumen.shapes
    if (item is SettingsItem.Header) {
        LText(item.title.uppercase(), type.captionStrong, Modifier.padding(top = LumenSpacing.S18.su, start = LumenSpacing.S6.su))
        return
    }
    var focused by remember { mutableStateOf(false) }
    val playSound = LocalUiSound.current
    val activate: (() -> Unit)? = when (item) {
        // a tap on a number goes one along, round to the start (Selene's Cycle); on a choice it opens the list
        is SettingsItem.Choice -> if (item.slider) {
            { item.onSelect((item.selected + 1) % item.options.size.coerceAtLeast(1)); playSound(UiSound.MOVE) }
        } else {
            { onOpenChoice(item) }
        }
        is SettingsItem.Toggle -> { { item.onToggle(!item.checked); playSound(UiSound.KEY) } }
        // every row that does something sounds Confirm (one that plays its own sound too is heard once: UiSounds)
        is SettingsItem.Action -> item.onActivate?.let { run -> { playSound(UiSound.CONFIRM); run() } }
        is SettingsItem.Text, is SettingsItem.Header -> null
    }
    val isText = item is SettingsItem.Text
    val divider = colors.inkAt(0.12f)
    val reduced = Lumen.motion.reduced
    val about = item.rowAbout
    // with [captionOnFocus], once grown to its caption the row comes into view whole
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(focused) {
        if (!captionOnFocus || !focused || about.isNullOrEmpty()) return@LaunchedEffect
        delay(if (reduced) 0L else CAPTION_GROW_MILLIS.toLong())
        withFrameNanos { }
        bringIntoView.bringIntoView()
    }
    Row(
        // with [glideAppear] the outline is live inside the rise; otherwise it reports outside it (a layer's move alone
        // doesn't report a new place)
        when {
            glide == null -> modifier
            glideAppear != null -> modifier.glideTarget(glide, item.key, focused, GlideLook(live = true, alpha = glideAppear))
            else -> Modifier.glideTarget(glide, item.key, focused).then(modifier)
        }
            .fillMaxWidth()
            // the PS5's rows: plain, a thin line under each, the focused one outlined
            .drawBehind {
                if (!isText && !focused) drawLine(divider, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
            }
            .then(if (glide != null) Modifier else Modifier.focusGlow(focused, SETTINGS_OUTLINE_RADIUS_SU))
            .bringIntoViewRequester(bringIntoView)
            .lumenFocusable(focus, item.key, activate, onFocusChanged = { focused = it })
            .padding(start = LumenSpacing.S26.su, top = LumenSpacing.S18.su, end = 24.su, bottom = LumenSpacing.S18.su),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item) {
            is SettingsItem.Text -> LText(
                item.text,
                if (item.strong) type.bodyStrong else type.bodySmall,
                maxLines = Int.MAX_VALUE,
                color = if (item.strong) colors.ink else colors.ink82,
            )
            else -> {
                val label = item.rowLabel.orEmpty()
                Column(
                    Modifier
                        .weight(1f)
                        .then(if (reduced || !captionOnFocus) Modifier else Modifier.animateContentSize(tween(CAPTION_GROW_MILLIS, easing = LumenEasing.CubicOut))),
                ) {
                    LText(label, type.bodyStrong)
                    if ((focused || !captionOnFocus) && !about.isNullOrEmpty()) {
                        Spacer(Modifier.height(LumenSpacing.S2.su))
                        // the caption fades in and rises a little as the row opens for it (user, 2026-12-07: it popped)
                        val reveal = remember { androidx.compose.animation.core.Animatable(if (captionOnFocus && !reduced) 0f else 1f) }
                        LaunchedEffect(Unit) {
                            reveal.animateTo(1f, tween(CAPTION_FADE_MILLIS, delayMillis = CAPTION_FADE_DELAY_MILLIS, easing = LumenEasing.CubicOut))
                        }
                        val risePx = Lumen.scale.px(CAPTION_RISE_SU)
                        LText(
                            about,
                            type.caption,
                            Modifier.graphicsLayer {
                                alpha = reveal.value
                                translationY = (1f - reveal.value) * risePx
                            },
                            maxLines = 3,
                        )
                    }
                    (item as? SettingsItem.Action)?.progress?.let { progress ->
                        val fill by androidx.compose.animation.core.animateFloatAsState(
                            progress,
                            Lumen.motion.tween(PROGRESS_FILL_MILLIS),
                            label = "settingsProgress",
                        )
                        Spacer(Modifier.height(LumenSpacing.S10.su))
                        ProgressLine(fill, Modifier.fillMaxWidth().testTag(SETTINGS_PROGRESS_TAG))
                    }
                }
                Spacer(Modifier.width(LumenSpacing.S22.su))
                when (item) {
                    is SettingsItem.Choice -> {
                        val bounds = if (onValueBounds == null) Modifier else Modifier.onGloballyPositioned { onValueBounds(it.boundsInRoot()) }
                        if (item.slider) SliderValue(item, bounds) else ChoiceValue(item.value, bounds.popOnChange(item.value))
                    }
                    is SettingsItem.Toggle -> SwitchVisual(item.checked)
                    is SettingsItem.Action -> Row(verticalAlignment = Alignment.CenterVertically) {
                        item.trailingText?.let {
                            ValuePill(it, item.trailingColor ?: colors.ink, check = item.trailingCheck)
                        }
                        if (item.chevron) {
                            Spacer(Modifier.width(LumenSpacing.S10.su))
                            ChevronGlyph(colors.ink70)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** Selene's `Ui.Pop`: a changed value springs from 86 % back to full size over 220 ms (not on first showing). */
@Composable
internal fun Modifier.popOnChange(value: Any): Modifier {
    val reduced = Lumen.motion.reduced
    val pop = remember { Animatable(1f) }
    val shown = remember { arrayOf(value) }
    LaunchedEffect(value) {
        if (shown[0] == value) return@LaunchedEffect
        shown[0] = value
        if (reduced) return@LaunchedEffect
        pop.snapTo(POP_FROM)
        pop.animateTo(1f, tween(POP_MILLIS, easing = LumenEasing.CubicOut))
    }
    return graphicsLayer {
        scaleX = pop.value
        scaleY = pop.value
    }
}

private const val PROGRESS_FILL_MILLIS = 240
const val SETTINGS_PROGRESS_TAG = "settings_progress"

private const val POP_FROM = 0.86f
private const val POP_MILLIS = 220

/** A choice's value (the PS5's dropdown rows): plain dim text at the row's right; A opens the list beside it. */
@Composable
private fun ChoiceValue(value: String, modifier: Modifier) {
    LText(
        value,
        Lumen.typography.label,
        modifier.widthIn(max = LumenSpacing.SETTINGS_CHIP_MAX.su).testTag(CHOICE_VALUE_TAG),
        color = Lumen.colors.ink60,
        textAlign = TextAlign.End,
    )
}

/** A choice row's value text, for tests. */
internal const val CHOICE_VALUE_TAG = "settings:choice_value"

/** How long a focused row takes to grow to its caption. */
private const val CAPTION_GROW_MILLIS = 220
private const val CAPTION_FADE_MILLIS = 240
private const val CAPTION_FADE_DELAY_MILLIS = 60
private const val CAPTION_RISE_SU = 8f

/** Selene's number (`SliderBar`): the value, then a 220-su line filled to it with a knob; a step glides over 160 ms. */
@Composable
private fun SliderValue(item: SettingsItem.Choice, modifier: Modifier) {
    val colors = Lumen.colors
    val motion = Lumen.motion
    val target = if (item.options.size > 1) item.selected.toFloat() / item.options.lastIndex else 1f
    val fraction = remember { Animatable(target) }
    LaunchedEffect(target) {
        if (fraction.targetValue != target) fraction.animateTo(target, motion.tween(SLIDER_MILLIS))
    }
    val track = colors.inkAt(0.2f)
    val fill = colors.accent
    val knob = colors.ink
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LText(item.value, Lumen.typography.chip, Modifier.widthIn(min = 56.su).padding(end = 18.su), color = colors.ink, textAlign = TextAlign.End)
        // touch: the line follows the finger, in the slider's own steps
        val playSound = LocalUiSound.current
        val drag = Modifier.testTag(sliderTag(item.key)).sliderDrag { at ->
            val next = (at * item.options.lastIndex).roundToInt().coerceIn(0, item.options.lastIndex.coerceAtLeast(0))
            if (next != item.selected && item.options.isNotEmpty()) {
                item.onSelect(next)
                playSound(UiSound.MOVE)
            }
        }
        Canvas(Modifier.padding(end = 6.su).size(Lumen.scale.byWidth(SLIDER_NARROW_SU, SLIDER_LENGTH_SU).su, 24.su).then(drag)) {
            val line = size.height * 0.25f
            val y = size.height / 2f
            val radius = CornerRadius(line / 2f)
            val knobRadius = size.height * 10f / 24f
            drawRoundRect(track, topLeft = Offset(0f, y - line / 2f), size = Size(size.width, line), cornerRadius = radius)
            val x = size.width * fraction.value
            drawRoundRect(fill, topLeft = Offset(0f, y - line / 2f), size = Size(x, line), cornerRadius = radius)
            drawCircle(knob, radius = knobRadius, center = Offset(x.coerceIn(knobRadius, size.width - knobRadius), y))
        }
    }
}

/** The least margin beside a settings-style list, on the narrowest panels. */
private const val FRAME_MIN_MARGIN_SU = 48f

private const val SLIDER_LENGTH_SU = 220f

/** A settings slider's line, for touch tests. */
internal fun sliderTag(key: String) = "slider:$key"

/** The line on the narrowest panels, where the label beside it needs the room. */
private const val SLIDER_NARROW_SU = 140f
private const val SLIDER_MILLIS = 160

/**
 * Selene's setting value (`ChoiceLook.Pill`): the value in 17-su SemiBold on a soft pill (ink 12 %, radius 17); [check]
 * puts a success check before a done state.
 */
@Composable
private fun ValuePill(text: String, color: Color, check: Boolean = false) {
    val colors = Lumen.colors
    Row(
        Modifier
            .widthIn(max = LumenSpacing.SETTINGS_CHIP_MAX.su)
            .background(colors.inkAt(0.12f), RoundedCornerShape(17.su))
            .padding(start = 14.su, end = 14.su, top = 4.su, bottom = 5.su),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (check) {
            Canvas(Modifier.size(16.su)) {
                val w = size.width
                val h = size.height
                drawCircle(colors.success)
                val tick = Path().apply {
                    moveTo(w * 0.28f, h * 0.52f)
                    lineTo(w * 0.44f, h * 0.68f)
                    lineTo(w * 0.73f, h * 0.36f)
                }
                drawPath(tick, colors.scrim, style = Stroke(width = w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            Spacer(Modifier.width(8.su))
        }
        LText(text, Lumen.typography.chip, color = color, textAlign = TextAlign.Center)
    }
}
