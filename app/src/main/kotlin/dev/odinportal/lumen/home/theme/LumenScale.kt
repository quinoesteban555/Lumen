package dev.odinportal.lumen.home.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Selene's 1080-su canvas mapped onto the window (DESIGN_SYSTEM §2):
 * pxPerSu = k × windowHeightPx / 1080, with k the UI size setting.
 */
@Immutable
class LumenScale(
    val pxPerSu: Float,
    val density: Float,
    val viewWidthSu: Float,
    val viewHeightSu: Float,
    val textMultiplier: Float,
) {
    val dpPerSu: Float get() = pxPerSu / density

    /**
     * The factor that maps a screen laid out in Selene's 1080-px coordinates onto this canvas, above the hint bar. At the
     * default UI size it is the canvas height over 1080 (0.8, the hint bar 130 of Selene's px). The hint bar keeps its
     * su height at every UI size, so on a larger UI (or a small panel, [uiScaleFor]) it takes more of the screen: the
     * composition then shrinks to the room left above it, so nothing at its foot runs under the bar.
     */
    val seleneFit: Float
        get() {
            val byHeight = viewHeightSu / CANVAS_HEIGHT_SU
            val aboveBar = (viewHeightSu - LumenSpacing.HINT_BAR_HEIGHT) / (CANVAS_HEIGHT_SU - SELENE_HINT_BAR_PX)
            return if (aboveBar >= byHeight - FIT_EPSILON) byHeight else aboveBar
        }

    fun px(su: Float): Float = su * pxPerSu

    fun dp(su: Float): Dp = (su * dpPerSu).dp

    fun sp(su: Float): TextUnit = (su * dpPerSu * textMultiplier).sp

    fun strokePx(su: Float): Float = max(1, (su * pxPerSu).roundToInt()).toFloat()

    fun strokeDp(su: Float): Dp = (strokePx(su) / density).dp

    /**
     * A horizontal measure (a margin, a column) that is [wide] on a canvas as wide as the device's (16:9 at the default UI
     * size, [WIDE_CANVAS_SU]) and tightens linearly to [narrow] on the narrowest (a near-square or 4:3 panel at a large
     * UI size, [NARROW_CANVAS_SU]); wider canvases keep [wide], narrower ones [narrow].
     */
    fun byWidth(narrow: Float, wide: Float): Float {
        val t = ((viewWidthSu - NARROW_CANVAS_SU) / (WIDE_CANVAS_SU - NARROW_CANVAS_SU)).coerceIn(0f, 1f)
        return narrow + (wide - narrow) * t
    }

    companion object {
        const val CANVAS_HEIGHT_SU = 1080f

        /** The device's canvas width at the default UI size (1920 px at 1.25 px/su). */
        const val WIDE_CANVAS_SU = 1536f

        /** What the hint bar ([LumenSpacing.HINT_BAR_HEIGHT]) measures in Selene's px at the default UI size (104 / 0.8). */
        private const val SELENE_HINT_BAR_PX = 130f
        private const val FIT_EPSILON = 1e-4f

        /** About the narrowest canvas:a 1240x1080 panel (Retroid Pocket Mini V2, the Thor's lower screen) at its UI size. */
        const val NARROW_CANVAS_SU = 880f

        /**
         * The panel height (inches) the UI sizes are tuned for: a 6" 16:9 panel such as the device's, 2.94" tall. On a
         * shorter panel everything would shrink with it, so the UI size grows by the shortfall ([uiScaleFor]).
         */
        const val REFERENCE_PANEL_HEIGHT_INCHES = 2.9f

        /** The largest UI scale the layouts are designed for (UI size Large on the device: a 720-su-tall canvas). */
        const val MAX_UI_SCALE = 1.5f

        /**
         * The UI scale for the UI size setting's [chosen] scale on a panel [panelHeightInches] tall: unchanged on the
         * reference panel and taller ones (the device keeps Selene's look), grown in proportion on shorter ones (a 3.9"
         * Retroid Pocket Mini or the Thor's lower screen) so letters keep about the same physical size, up to
         * [MAX_UI_SCALE]. A chosen scale above that is kept as it is. Null (the display doesn't say) changes nothing.
         */
        fun uiScaleFor(chosen: Float, panelHeightInches: Float?): Float {
            if (panelHeightInches == null || panelHeightInches <= 0f) return chosen
            val grown = chosen * REFERENCE_PANEL_HEIGHT_INCHES / panelHeightInches
            return if (grown <= chosen) chosen else minOf(grown, maxOf(chosen, MAX_UI_SCALE))
        }

        /**
         * The window's physical height in inches: its height in px ([heightDp] at [densityDpi]) over the panel's real
         * pixel density ([xdpi], [ydpi], averaged so a rotated panel reads the same). Null when the display reports a
         * density that can't be the panel's (zero, or more than twice off its logical density), as some do.
         */
        fun physicalHeightInches(heightDp: Int, densityDpi: Int, xdpi: Float, ydpi: Float): Float? {
            if (heightDp <= 0 || densityDpi <= 0 || xdpi <= 0f || ydpi <= 0f) return null
            val ppi = (xdpi + ydpi) / 2f
            if (ppi < densityDpi / 2f || ppi > densityDpi * 2f) return null
            return heightDp * densityDpi / 160f / ppi
        }

        fun from(windowWidthPx: Int, windowHeightPx: Int, density: Float, uiScale: Float, textMultiplier: Float): LumenScale {
            require(windowHeightPx > 0) { "window height must be positive, was $windowHeightPx" }
            val pxPerSu = uiScale * windowHeightPx / CANVAS_HEIGHT_SU
            return LumenScale(
                pxPerSu = pxPerSu,
                density = density,
                viewWidthSu = windowWidthPx / pxPerSu,
                viewHeightSu = windowHeightPx / pxPerSu,
                textMultiplier = textMultiplier,
            )
        }
    }
}

val LocalLumenScale = staticCompositionLocalOf<LumenScale> { error("LumenTheme missing") }

/**
 * The panel's physical height in inches when it is known better than the display reports it (the screenshot harness
 * renders other handhelds' panels); null reads it from the display ([LumenScale.physicalHeightInches]).
 */
val LocalPanelHeightInches = staticCompositionLocalOf<Float?> { null }

val Int.su: Dp
    @Composable @ReadOnlyComposable
    get() = LocalLumenScale.current.dp(this.toFloat())

val Float.su: Dp
    @Composable @ReadOnlyComposable
    get() = LocalLumenScale.current.dp(this)

val Double.su: Dp
    @Composable @ReadOnlyComposable
    get() = LocalLumenScale.current.dp(this.toFloat())
