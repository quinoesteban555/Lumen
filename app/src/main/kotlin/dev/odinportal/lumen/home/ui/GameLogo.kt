package dev.odinportal.lumen.home.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Game logos all about the same size (user, 2026-12-07: "some custom titles are smaller compared to others"): fitted into
 * a box, a wide logo met the width and came out short while a tall one filled the height. Each is now drawn with the same
 * area, within the box, so a wide and a tall logo weigh the same.
 */

/**
 * A logo of [aspect] (width / height) in a box of [maxWidth] x [maxHeight]: heights kept close, wide logos a little shorter,
 * shrunk to fit the box. Returns width and height.
 */
internal fun logoSize(aspect: Float, maxWidth: Float, maxHeight: Float, coverage: Float = REF_COVERAGE): Pair<Float, Float> {
    if (aspect <= 0f || aspect.isNaN() || maxWidth <= 0f || maxHeight <= 0f) return maxWidth to maxHeight
    // heights kept close, a wide logo only a little shorter (between the same height and the same area: the logo-wall
    // rule), so a stacked or outlined logo (GTA V, Graveyard Keeper) isn't the small one (user 2026-12-07); a light
    // touch for how much of it is drawn
    val shape = Math.pow((LOGO_REF_ASPECT / aspect).toDouble(), LOGO_SHAPE_EXPONENT).toFloat()
    val ink = Math.pow((REF_COVERAGE / coverage.coerceIn(0.05f, 1f)).toDouble(), INK_EXPONENT).toFloat().coerceIn(MIN_INK_SCALE, MAX_INK_SCALE)
    var h = maxHeight * LOGO_BASE_HEIGHT * shape * ink
    var w = h * aspect
    // a tall logo may stand a little taller than the box; the box's width stays the limit
    val fit = minOf(1f, maxWidth / w, maxHeight * TALL_ALLOWANCE / h)
    w *= fit
    h *= fit
    return w to h
}

/**
 * [model] (a game's logo) drawn by [logoSize] inside the box [modifier] gives it, placed by [alignment]. Hidden until
 * its shape is known, so it never shows at one size and then jumps. [fallback] stands in when it can't be read.
 */
@Composable
fun GameLogo(
    model: String,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
    fallback: (@Composable () -> Unit)? = null,
    onLoaded: ((Int, Int) -> Unit)? = null,
) {
    BoxWithConstraints(modifier, contentAlignment = alignment) {
        val density = LocalDensity.current
        var aspect by remember(model) { mutableFloatStateOf(Float.NaN) }
        var failed by remember(model) { mutableStateOf(false) }
        if (failed && fallback != null) {
            fallback()
            return@BoxWithConstraints
        }
        val maxW = if (constraints.hasBoundedWidth) maxWidth.value else 600f
        val maxH = if (constraints.hasBoundedHeight) maxHeight.value else 200f
        val known = !aspect.isNaN()
        val trim = remember(model) { listOf<coil3.transform.Transformation>(TrimTransparent(model)) }
        val (w, h) = if (known) logoSize(aspect, maxW, maxH, LogoCoverage[model] ?: REF_COVERAGE) else maxW to maxH
        val decodePx = with(density) { (maxW.dp.toPx() * 1.5f).roundToInt() }
        // placed by [alignment] even where it is taller than the box: it stands out from the anchored edge
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val p = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w.dp.roundToPx(), h.dp.roundToPx()))
                    val space = androidx.compose.ui.unit.IntSize(constraints.maxWidth, constraints.maxHeight)
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        p.place(alignment.align(androidx.compose.ui.unit.IntSize(p.width, p.height), space, layoutDirection))
                    }
                }
                .graphicsLayer { alpha = if (known) 1f else 0f },
        ) {
            ArtImage(
                model,
                Modifier.size(w.dp, h.dp),
                decodeWidth = decodePx,
                contentScale = ContentScale.Fit,
                alignment = alignment,
                fallback = fallback?.let { { LaunchedEffect(Unit) { failed = true } } },
                transformations = trim,
                onLoaded = { pw, ph ->
                    if (pw > 0 && ph > 0) aspect = pw.toFloat() / ph
                    onLoaded?.invoke(pw, ph)
                },
            )
        }
    }
}

/** A logo of [LOGO_REF_ASPECT] : 1 stands [LOGO_BASE_HEIGHT] of the box's height; others by [LOGO_SHAPE_EXPONENT]. */
internal const val LOGO_REF_ASPECT = 2.5f
internal const val LOGO_BASE_HEIGHT = 0.82f
private const val LOGO_SHAPE_EXPONENT = 0.3
private const val INK_EXPONENT = 0.25

/** How much taller than its box a tall logo may stand. */
private const val TALL_ALLOWANCE = 1.35f

/** The share of a logo's trimmed box that is drawn, for a typical logo; and how far that may scale a logo's area. */
internal const val REF_COVERAGE = 0.42f
private const val MIN_INK_SCALE = 0.9f
private const val MAX_INK_SCALE = 1.15f

/** Each logo's drawn share, measured as its border is trimmed (by its picture's address). */
internal val LogoCoverage = java.util.concurrent.ConcurrentHashMap<String, Float>()

/**
 * Cuts a logo's see-through border off, so its size is the drawing's own: logo files come with anything from none to a
 * wide empty margin, which made the same box draw some logos far smaller than others (user, 2026-12-07).
 */
internal class TrimTransparent(private val model: String) : coil3.transform.Transformation() {
    override val cacheKey: String = "trimTransparent"

    override suspend fun transform(input: android.graphics.Bitmap, size: coil3.size.Size): android.graphics.Bitmap {
        val w = input.width
        val h = input.height
        if (w <= 2 || h <= 2 || !input.hasAlpha()) return input
        val row = IntArray(w)
        var top = -1
        var bottom = -1
        var left = w
        var right = -1
        for (y in 0 until h) {
            input.getPixels(row, 0, w, 0, y, w, 1)
            var first = -1
            var last = -1
            for (x in 0 until w) {
                if ((row[x] ushr 24) > TRIM_ALPHA) {
                    if (first < 0) first = x
                    last = x
                }
            }
            if (first >= 0) {
                if (top < 0) top = y
                bottom = y
                if (first < left) left = first
                if (last > right) right = last
            }
        }
        if (top < 0) return input
        val cw = right - left + 1
        val ch = bottom - top + 1
        // how much of the trimmed box is drawn, from every other row and column
        var drawn = 0L
        var seen = 0L
        val line = IntArray(cw)
        var y = top
        while (y <= bottom) {
            input.getPixels(line, 0, cw, left, y, cw, 1)
            var x = 0
            while (x < cw) {
                seen++
                drawn += (line[x] ushr 24)
                x += 2
            }
            y += 2
        }
        if (seen > 0) LogoCoverage[model] = drawn / (seen * 255f)
        if (cw >= w - 1 && ch >= h - 1) return input
        return android.graphics.Bitmap.createBitmap(input, left, top, cw, ch)
    }
}

/** Pixels at or under this alpha (of 255) count as the empty border. */
private const val TRIM_ALPHA = 12
