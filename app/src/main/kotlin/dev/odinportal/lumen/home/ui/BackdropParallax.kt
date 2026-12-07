package dev.odinportal.lumen.home.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/*
 * Tilt parallax on the background art (user, 2026-12-07: not in the tiles, the background instead, "just minimal"): the
 * game's art sits a touch zoomed and slides a little against the tilt ([LocalTilt]), like a view through a window.
 * Settings > Theme and Display > Parallax ([ChromeState.parallax]; off with Reduce motion and Battery saver too).
 */

/** The art's shift (a share of the screen) for a [tilt] of -1 to 1 at [strength]: against it, inside the zoom's room. */
internal fun parallaxShift(tilt: Float, strength: Float = 1f): Float = -tilt.coerceIn(-1f, 1f) * PARALLAX_SHIFT * strength

/** The zoom that leaves room for the shift at [strength] each side, and a little more. */
internal fun parallaxZoom(strength: Float = 1f): Float = 1f + 2f * PARALLAX_SHIFT * strength + PARALLAX_ZOOM_SPARE

/** The background art zoomed a touch and shifted by the tilt, read while drawing (no recomposition). */
@Composable
fun Modifier.backdropParallax(): Modifier {
    val chrome = LocalChrome.current
    if (!chrome.parallax) return this
    val tilt = LocalTilt.current
    val strength = chrome.parallaxStrength
    val zoom = parallaxZoom(strength)
    return graphicsLayer {
        scaleX = zoom
        scaleY = zoom
        translationX = parallaxShift(tilt.x, strength) * size.width
        translationY = parallaxShift(tilt.y, strength) * size.height
    }
}

/** The art's zoom, and how far it slides at most: always inside the room the zoom gives ((zoom - 1) / 2 each side). */
internal const val PARALLAX_ZOOM_SPARE = 0.008f
internal const val PARALLAX_SHIFT = 0.006f
