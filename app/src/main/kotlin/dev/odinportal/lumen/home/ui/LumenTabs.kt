package dev.odinportal.lumen.home.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import dev.odinportal.lumen.home.shell.tapAction

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import kotlinx.coroutines.launch

/**
 * Lumen's tab strip: the labels in a row, the chosen one bright and semibold over a short glowing bar in the focus colour
 * that glides to it (the others dimmed). [flash] pops the chosen label (0.86 → 1 over 200 ms) when L1 / R1 change it.
 */
@Composable
fun LumenTabs(
    labels: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    flash: Int = 0,
    style: TextStyle = Lumen.typography.label,
    pills: Boolean = false,
    /** A number after each label, dimmer (the Library's game counts); null: none. */
    counts: List<Int>? = null,
    /** A tap on a tab (touch): its index. Null: the tabs only show. */
    onTap: ((Int) -> Unit)? = null,
) {
    if (pills) {
        PillTabs(labels, selected, modifier, flash, style, onTap)
        return
    }
    val colors = Lumen.colors
    val scale = Lumen.scale
    val pop = remember { Animatable(1f) }
    LaunchedEffect(flash) {
        if (flash == 0) return@LaunchedEffect
        pop.snapTo(0.86f)
        pop.animateTo(1f, tween(200, easing = LumenEasing.CubicOut))
    }
    // where each label sits (px in the row), for the bar to glide under the chosen one
    val placed = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val barX = remember { Animatable(Float.NaN) }
    val barW = remember { Animatable(0f) }
    val target = placed[selected]
    LaunchedEffect(target) {
        val (x, w) = target ?: return@LaunchedEffect
        val barWidth = maxOf(w * BAR_SHARE, scale.px(BAR_MIN_SU))
        val left = x + (w - barWidth) / 2f
        if (barX.value.isNaN()) {
            barX.snapTo(left)
            barW.snapTo(barWidth)
        } else {
            launch { barX.animateTo(left, tween(220, easing = LumenEasing.CubicOut)) }
            barW.animateTo(barWidth, tween(220, easing = LumenEasing.CubicOut))
        }
    }
    // a strip wider than its room scrolls (the RomM tab has a tab per console): the chosen tab is always in view
    val scroll = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    LaunchedEffect(target, viewport) {
        val (x, w) = target ?: return@LaunchedEffect
        if (viewport <= 0) return@LaunchedEffect
        scroll.animateScrollTo(tabScrollFor(x, w, viewport.toFloat(), scroll.maxValue), tween(220, easing = LumenEasing.CubicOut))
    }
    val fadePx = scale.px(EDGE_FADE_SU)
    Box(
        modifier
            .onSizeChanged { viewport = it.width }
            // a tab cut by an edge fades out there rather than stopping mid-letter
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = minOf(fadePx, size.width / 4f)
                val clear = androidx.compose.ui.graphics.Color.Transparent
                val solid = androidx.compose.ui.graphics.Color.Black
                val dstIn = androidx.compose.ui.graphics.BlendMode.DstIn
                if (scroll.value > 0) {
                    drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(clear, solid), 0f, fade), size = androidx.compose.ui.geometry.Size(fade, size.height), blendMode = dstIn)
                }
                if (scroll.value < scroll.maxValue) {
                    drawRect(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(solid, clear), size.width - fade, size.width),
                        topLeft = androidx.compose.ui.geometry.Offset(size.width - fade, 0f),
                        size = androidx.compose.ui.geometry.Size(fade, size.height),
                        blendMode = dstIn,
                    )
                }
            }
            .horizontalScroll(scroll),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            labels.forEachIndexed { i, label ->
                val on = i == selected
                val ink by animateColorAsState(if (on) colors.ink else colors.inkAt(DIM), tween(160), label = "tabInk")
                Box(
                    Modifier
                        .onPlaced { placed[i] = it.positionInParent().x to it.size.width.toFloat() }
                        .tabTap(i, onTap)
                        .padding(start = 14.su, end = 14.su, top = 6.su, bottom = 14.su),
                ) {
                    Row(
                        Modifier.graphicsLayer {
                            val grow = if (on) pop.value else 1f
                            scaleX = grow
                            scaleY = grow
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LText(label, style.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = ink)
                        counts?.getOrNull(i)?.let { count ->
                            Spacer(Modifier.width(COUNT_GAP_SU.su))
                            LText(count.toString(), style.copy(fontWeight = FontWeight.Normal), color = ink.copy(alpha = ink.alpha * COUNT_DIM))
                        }
                    }
                }
            }
        }
        if (!barX.value.isNaN()) {
            val focus = colors.focus
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .offset { androidx.compose.ui.unit.IntOffset(barX.value.toInt(), -scale.px(4f).toInt()) }
                    .width(with(androidx.compose.ui.platform.LocalDensity.current) { barW.value.toDp() })
                    .height(3.su)
                    .drawBehind {
                        drawIntoCanvas { canvas ->
                            val paint = android.graphics.Paint().apply {
                                isAntiAlias = true
                                color = focus.toArgb()
                                setShadowLayer(scale.px(9f), 0f, 0f, focus.copy(alpha = 0.75f).toArgb())
                            }
                            val r = size.height / 2f
                            canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
                        }
                    },
            )
        }
    }
}

/**
 * Selene's Store tabs (`StorePage` tab bar): L1 / R1 badges either side, the chosen tab a filled pill in the focus colour
 * with its label semibold in the on-focus ink, the others plain at 70 %; changing it pops the pill (0.86 → 1, 220 ms).
 */
@Composable
private fun PillTabs(labels: List<String>, selected: Int, modifier: Modifier, flash: Int, style: TextStyle, onTap: ((Int) -> Unit)?) {
    val colors = Lumen.colors
    val pop = remember { Animatable(1f) }
    LaunchedEffect(flash) {
        if (flash == 0) return@LaunchedEffect
        pop.snapTo(0.86f)
        pop.animateTo(1f, tween(220, easing = LumenEasing.CubicOut))
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        ButtonGlyph(InputAction.PREV_TAB, swapConfirmBack = false, modifier = Modifier.tapAction(InputAction.PREV_TAB).padding(horizontal = 8.su))
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .padding(horizontal = 2.su)
                    .tabTap(i, onTap)
                    .graphicsLayer {
                        val grow = if (on) pop.value else 1f
                        scaleX = grow
                        scaleY = grow
                    }
                    .then(if (on) Modifier.background(colors.focus.copy(alpha = 0.95f), Lumen.shapes.pill) else Modifier)
                    .padding(start = 18.su, end = 20.su, top = 5.su, bottom = 7.su),
            ) {
                LText(
                    label,
                    style.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (on) colors.onFocus else colors.inkAt(0.7f),
                )
            }
        }
        ButtonGlyph(InputAction.NEXT_TAB, swapConfirmBack = false, modifier = Modifier.tapAction(InputAction.NEXT_TAB).padding(horizontal = 8.su))
    }
}

/** A tab under the finger: [onTap] gets its index. */
private fun Modifier.tabTap(index: Int, onTap: ((Int) -> Unit)?): Modifier =
    if (onTap == null) this else testTag(tabTag(index)).pointerInput(index, onTap) { detectTapGestures { onTap(index) } }

/** Where the strip scrolls to so the tab at [x] wide [w] sits mid-view in [viewport] (0 when every tab fits). */
internal fun tabScrollFor(x: Float, w: Float, viewport: Float, max: Int): Int =
    (x + w / 2f - viewport / 2f).toInt().coerceIn(0, max.coerceAtLeast(0))

/** A tab's test tag (touch tests). */
fun tabTag(index: Int): String = "tabs:$index"

private const val DIM = 0.55f
private const val BAR_SHARE = 0.6f
private const val BAR_MIN_SU = 26f

/** How far a scrolled strip fades out at an edge a tab runs past. */
private const val EDGE_FADE_SU = 56f

/** Between a tab's label and its count, and how much dimmer the count is than the label. */
private const val COUNT_GAP_SU = 8f
private const val COUNT_DIM = 0.6f
