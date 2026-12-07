package dev.odinportal.lumen.home.images

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** A source app's logo for the top-bar carousel: a white alpha glyph, or none usable (draw Lumen's own glyph). */
@Immutable
sealed interface SourceLogo {
    data object Loading : SourceLogo
    data object Unavailable : SourceLogo
    /** [coverage]: the share of the glyph's own (trimmed) box its ink fills, 0..1, which sizes it so all logos look even. */
    data class Glyph(val bitmap: ImageBitmap, val coverage: Float = 1f) : SourceLogo
}

/**
 * Monochrome logos derived from the source apps' launcher icons: the adaptive icon's monochrome layer, else its
 * foreground, cropped to the safe zone and trimmed. A layer that is only a solid shape is keyed by brightness to
 * pull the glyph off its plate; when that still gives no legible glyph the logo is [SourceLogo.Unavailable].
 * Each package is rendered once per process.
 */
object SourceLogos {
    // large enough to stay sharp at Art Book's panel size, not only the tab bar's (user, 2026-12-07: blurry)
    private const val LAYER_PX = 648
    private const val SAFE_ZONE_PX = LAYER_PX * 66 / 108
    private const val SOLID_ALPHA = 128
    private const val MIN_COVERAGE = 0.03f
    private const val MIN_COMPACTNESS = 22f
    private const val MIN_LUMINANCE_GAP = 0.18f
    private const val TRIM_ALPHA = 24

    private val cache = ConcurrentHashMap<String, SourceLogo>()

    fun cached(packageName: String): SourceLogo = cache[packageName] ?: SourceLogo.Loading

    fun load(context: Context, packageName: String): SourceLogo =
        cache.getOrPut(packageName) { derive(context, packageName) ?: SourceLogo.Unavailable }

    private fun derive(context: Context, packageName: String): SourceLogo.Glyph? {
        val icon = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        if (icon is AdaptiveIconDrawable) {
            icon.monochrome?.let { mono -> alphaGlyph(renderSafeZone(mono))?.let { return it } }
            val foreground = icon.foreground ?: return null
            val layer = renderSafeZone(foreground)
            return alphaGlyph(layer) ?: luminanceGlyph(layer)
        }
        val whole = render(icon, 0, LAYER_PX)
        return alphaGlyph(whole) ?: luminanceGlyph(whole)
    }

    /** Draws an adaptive layer over its full 108-unit extent and keeps the central 66-unit safe zone. */
    private fun renderSafeZone(layer: Drawable): Pixels {
        val inset = (LAYER_PX - SAFE_ZONE_PX) / 2
        return render(layer, inset, SAFE_ZONE_PX)
    }

    private fun render(drawable: Drawable, inset: Int, size: Int): Pixels {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(-inset.toFloat(), -inset.toFloat())
        drawable.setBounds(0, 0, size + inset * 2, size + inset * 2)
        drawable.draw(canvas)
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        bitmap.recycle()
        return Pixels(pixels, size)
    }

    /** The layer's own alpha as the glyph, unless it is empty or a plain solid shape. */
    private fun alphaGlyph(layer: Pixels): SourceLogo.Glyph? {
        val alpha = IntArray(layer.argb.size) { layer.argb[it] ushr 24 }
        return alpha.takeIf { isLegible(it, layer.size) }?.let { glyphFromAlpha(it, layer.size, layer.size) }
    }

    /** The brighter or darker part of the layer, whichever is smaller, split at Otsu's threshold. */
    private fun luminanceGlyph(layer: Pixels): SourceLogo.Glyph? {
        val luminance = FloatArray(layer.argb.size)
        val histogram = IntArray(256)
        var opaque = 0
        layer.argb.forEachIndexed { index, color ->
            if (color ushr 24 < SOLID_ALPHA) return@forEachIndexed
            val l = (0.2126f * (color shr 16 and 0xFF) + 0.7152f * (color shr 8 and 0xFF) + 0.0722f * (color and 0xFF)) / 255f
            luminance[index] = l
            histogram[(l * 255f).toInt().coerceIn(0, 255)]++
            opaque++
        }
        if (opaque == 0) return null
        val split = otsu(histogram, opaque)
        var brightCount = 0
        var brightSum = 0f
        var darkSum = 0f
        layer.argb.forEachIndexed { index, color ->
            if (color ushr 24 < SOLID_ALPHA) return@forEachIndexed
            if (luminance[index] * 255f > split) {
                brightCount++
                brightSum += luminance[index]
            } else {
                darkSum += luminance[index]
            }
        }
        val darkCount = opaque - brightCount
        if (brightCount == 0 || darkCount == 0) return null
        if (brightSum / brightCount - darkSum / darkCount < MIN_LUMINANCE_GAP) return null
        val keepBright = brightCount <= darkCount
        val alpha = IntArray(layer.argb.size) { index ->
            val color = layer.argb[index]
            val a = color ushr 24
            if (a < SOLID_ALPHA) return@IntArray 0
            val bright = luminance[index] * 255f > split
            if (bright == keepBright) a else 0
        }
        return alpha.takeIf { isLegible(it, layer.size) }?.let { glyphFromAlpha(it, layer.size, layer.size) }
    }

    private fun otsu(histogram: IntArray, total: Int): Int {
        val sum = histogram.indices.sumOf { it.toDouble() * histogram[it] }
        var sumBelow = 0.0
        var weightBelow = 0
        var best = 0.0
        var threshold = 127
        for (t in 0 until 256) {
            weightBelow += histogram[t]
            if (weightBelow == 0) continue
            val weightAbove = total - weightBelow
            if (weightAbove == 0) break
            sumBelow += t.toDouble() * histogram[t]
            val meanBelow = sumBelow / weightBelow
            val meanAbove = (sum - sumBelow) / weightAbove
            val between = weightBelow.toDouble() * weightAbove * (meanBelow - meanAbove) * (meanBelow - meanAbove)
            if (between > best) {
                best = between
                threshold = t
            }
        }
        return threshold
    }

    /**
     * Not empty, and not a plain blob: perimeter² / area is ~12.6 for a disc and 16 for a square, far higher for a
     * glyph with strokes, holes or several parts.
     */
    private fun isLegible(alpha: IntArray, size: Int): Boolean {
        var area = 0
        var edge = 0
        for (y in 0 until size) for (x in 0 until size) {
            if (alpha[y * size + x] < SOLID_ALPHA) continue
            area++
            val boundary = x == 0 || y == 0 || x == size - 1 || y == size - 1 ||
                alpha[y * size + x - 1] < SOLID_ALPHA || alpha[y * size + x + 1] < SOLID_ALPHA ||
                alpha[(y - 1) * size + x] < SOLID_ALPHA || alpha[(y + 1) * size + x] < SOLID_ALPHA
            if (boundary) edge++
        }
        if (area < size * size * MIN_COVERAGE) return false
        return edge.toFloat() * edge / area >= MIN_COMPACTNESS
    }

    /**
     * White pixels carrying [alpha] (a [width] x [height] mask), trimmed to the glyph's bounds so it fills the logo slot,
     * with the share of that box its ink covers; null when nothing is drawn.
     */
    fun glyphFromAlpha(alpha: IntArray, width: Int, height: Int): SourceLogo.Glyph? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (alpha[y * width + x] < TRIM_ALPHA) continue
            left = min(left, x)
            top = min(top, y)
            right = max(right, x)
            bottom = max(bottom, y)
        }
        if (right < 0) return null
        val w = right - left + 1
        val h = bottom - top + 1
        var ink = 0L
        val pixels = IntArray(w * h) { index ->
            val a = alpha[(top + index / w) * width + left + index % w]
            ink += a
            (a shl 24) or 0xFFFFFF
        }
        val bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        return SourceLogo.Glyph(bitmap.asImageBitmap(), ink / (255f * w * h))
    }

    private class Pixels(val argb: IntArray, val size: Int)

    private const val DRAWN_PX = 576
    private val drawnCache = ConcurrentHashMap<String, SourceLogo>()

    /** One of Lumen's own drawn glyphs as a logo like the apps' ones (a trimmed white mask with its ink share), cached by [key]. */
    fun drawn(key: String, draw: DrawScope.() -> Unit): SourceLogo = drawnCache.getOrPut(key) { rasterize(draw) ?: SourceLogo.Unavailable }

    /** Null when there is no bitmap to draw into (Robolectric's legacy graphics, a failed allocation). */
    internal fun rasterize(draw: DrawScope.() -> Unit, side: Int = DRAWN_PX): SourceLogo.Glyph? {
        val image = try {
            ImageBitmap(side, side)
        } catch (_: RuntimeException) {
            return null
        }
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, ComposeCanvas(image), Size(side.toFloat(), side.toFloat()), draw)
        val pixels = IntArray(side * side)
        image.readPixels(pixels)
        return glyphFromAlpha(IntArray(pixels.size) { pixels[it] ushr 24 }, side, side)
    }
}

/** The carousel logo for [packageName], derived off the main thread the first time and cached after. */
@Composable
fun rememberSourceLogo(packageName: String): State<SourceLogo> {
    val context = LocalContext.current.applicationContext
    // a state per package: produceState keeps one state across packages, which showed the last game's source logo
    // (a GameNative game's Platform kept Moonlight's after Detroit, user 2026-12-07)
    val state = remember(packageName) { mutableStateOf(SourceLogos.cached(packageName)) }
    LaunchedEffect(packageName) {
        if (state.value is SourceLogo.Loading) state.value = withContext(Dispatchers.Default) { SourceLogos.load(context, packageName) }
    }
    return state
}

/** Lumen's own glyph drawn by [draw] as a carousel logo (see [SourceLogos.drawn]). */
@Composable
fun rememberDrawnLogo(key: String, draw: DrawScope.() -> Unit): SourceLogo = remember(key) { SourceLogos.drawn(key, draw) }
