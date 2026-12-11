package dev.odinportal.lumen.home.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.odinportal.lumen.home.shell.HomeMode
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.su

/*
 * A sketch of each home layout beside Settings > Layout's list (user, 2026-12-07: "show them a preview on how it looks so
 * they know what they get"). Drawn, not screenshots: it follows the theme and needs no files.
 */

/** The highlighted [mode]'s sketch, crossfading as the highlight moves. */
@Composable
fun HomeLayoutPreview(mode: HomeMode, modifier: Modifier = Modifier) {
    val colors = Lumen.colors
    Column(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Crossfade(mode, label = "layoutPreview") { shown ->
                // the layout as it last looked on this device; its sketch until it has been used
                val picture = LayoutSnapshots.rememberPicture(shown)
                if (picture != null) {
                    androidx.compose.foundation.Image(
                        picture,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().background(Color.Black),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                } else {
                    val ink = colors.ink
                    Box(Modifier.fillMaxSize()) {
                        Canvas(Modifier.fillMaxSize()) { sketch(shown, ink) }
                        // no picture yet: it is taken the first time the layout is on screen
                        LText(
                            "Open ${shown.label} once to see it here",
                            Lumen.typography.caption,
                            Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 12.su).background(colors.scrimAt(0.6f), RoundedCornerShape(8.su)).padding(horizontal = 12.su, vertical = 4.su),
                            color = colors.ink70,
                        )
                    }
                }
            }
        }
    }
}

private val TILES = listOf(
    Color(0xFF3A6EA5), Color(0xFFB0563A), Color(0xFF4F8A5B), Color(0xFF8A4F8A), Color(0xFFB08A3A),
    Color(0xFF3A8A8A), Color(0xFF9A3A4A), Color(0xFF5A5A9A), Color(0xFF7A6A4A), Color(0xFF4A7A9A),
)

private fun DrawScope.art() {
    drawRect(Brush.radialGradient(listOf(Color(0xFF5B7FA8), Color(0xFF1C2838), Color(0xFF0C1016)), center = Offset(size.width * 0.72f, size.height * 0.3f), radius = size.width * 0.75f))
    drawRect(Brush.horizontalGradient(listOf(Color(0xE60A0C10), Color.Transparent), endX = size.width * 0.6f))
}

private fun DrawScope.block(x: Float, y: Float, w: Float, h: Float, color: Color, r: Float = 0.006f) =
    drawRoundRect(color, Offset(size.width * x, size.height * y), Size(size.width * w, size.height * h), CornerRadius(size.width * r))

private fun DrawScope.focus(x: Float, y: Float, w: Float, h: Float, ink: Color) {
    val pad = size.width * 0.006f
    drawRoundRect(ink, Offset(size.width * x - pad, size.height * y - pad), Size(size.width * w + 2 * pad, size.height * h + 2 * pad), CornerRadius(size.width * 0.01f), style = Stroke(size.width * 0.004f))
}

/** The logo and its figures, at [x], [y] (shares of the sketch). */
private fun DrawScope.header(x: Float, y: Float, ink: Color) {
    block(x, y, 0.24f, 0.07f, Color(0xFFF4D03F))
    for (i in 0..2) block(x + i * 0.085f, y + 0.11f, 0.06f, 0.03f, ink.copy(alpha = 0.55f))
}

private fun DrawScope.sketch(mode: HomeMode, ink: Color) {
    val faint = ink.copy(alpha = 0.35f)
    when (mode) {
        HomeMode.SPOTLIGHT -> {
            art()
            // the row of square tiles along the top, the focused one bigger, then the game's logo low on the left
            var x = 0.06f
            TILES.take(7).forEachIndexed { i, c ->
                val s = if (i == 0) 0.15f else 0.11f
                block(x, 0.1f, s, s * 16f / 9f, c)
                if (i == 0) focus(x, 0.1f, s, s * 16f / 9f, ink)
                x += s + 0.015f
            }
            header(0.06f, 0.62f, ink)
            block(0.06f, 0.84f, 0.1f, 0.05f, ink.copy(alpha = 0.85f), 0.02f)
            block(0.175f, 0.84f, 0.1f, 0.05f, faint, 0.02f)
        }
        HomeMode.LIBRARY -> {
            art()
            header(0.06f, 0.1f, ink)
            for (i in 0..4) block(0.06f + i * 0.1f, 0.33f, 0.07f, 0.02f, if (i == 2) ink else faint)
            for (row in 0..1) for (col in 0..4) {
                val s = 0.166f
                val x = 0.06f + col * (s + 0.016f)
                val y = 0.42f + row * (s * 16f / 9f + 0.03f)
                block(x, y, s, s * 16f / 9f, TILES[(row * 5 + col) % TILES.size])
                if (row == 0 && col == 1) focus(x, y, s, s * 16f / 9f, ink)
            }
        }
        HomeMode.SHELF -> {
            art()
            header(0.06f, 0.36f, ink)
            // one row of covers along the bottom
            var x = 0.06f
            TILES.take(9).forEachIndexed { i, c ->
                val w = if (i == 0) 0.11f else 0.085f
                val h = w * 1.5f * 16f / 9f
                block(x, 0.93f - h, w, h, c)
                if (i == 0) focus(x, 0.93f - h, w, h, ink)
                x += w + 0.012f
            }
        }
        HomeMode.ART_BOOK -> {
            drawRect(Color(0xFF0C0F14))
            // slanted panels across the screen, one per source and console, the selected one wide
            var x = 0.02f
            TILES.take(8).forEachIndexed { i, c ->
                val w = if (i == 2) 0.26f else 0.1f
                val path = Path().apply {
                    moveTo(size.width * (x + 0.04f), size.height * 0.12f)
                    lineTo(size.width * (x + w + 0.04f), size.height * 0.12f)
                    lineTo(size.width * (x + w), size.height * 0.88f)
                    lineTo(size.width * x, size.height * 0.88f)
                    close()
                }
                drawPath(path, if (i == 2) c else c.copy(alpha = 0.55f))
                if (i == 2) {
                    drawPath(path, ink, style = Stroke(size.width * 0.004f))
                    block(x + 0.05f, 0.7f, 0.14f, 0.05f, ink.copy(alpha = 0.9f))
                }
                x += w + 0.012f
            }
        }
    }
}

private const val PREVIEW_W_SU = 760f
