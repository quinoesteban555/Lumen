package dev.odinportal.lumen.home.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenColors
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.LumenShapes
import dev.odinportal.lumen.home.theme.LumenStrokes
import dev.odinportal.lumen.home.theme.su

/**
 * Selene's Tile (`Ui.Tile`): a glass face with a faint edge; focused, it grows, the focus outline ([drawFocusGlowLine])
 * runs [gapSu] outside its edge and the PS5's sheen ([drawFocusSheen]) sweeps over its face. Sizes are in su.
 */
@Composable
fun SeleneTile(
    widthSu: Float,
    heightSu: Float,
    radiusSu: Float,
    focused: Boolean,
    modifier: Modifier = Modifier,
    gapSu: Float = 5f,
    strokeSu: Float = 3f,
    focusScale: Float = 1.07f,
    shiftSu: () -> Float = { 0f },
    /** A fixed ring colour instead of the theme's focus colour (each profile glows in its own theme's accent). */
    ringColor: androidx.compose.ui.graphics.Color? = null,
    /** Keep [radiusSu] as given (Spotlight's cards); every other tile goes sharp unless it is a circle. */
    keepRound: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val cornerSu = LumenShapes.tileRadiusSu(radiusSu, widthSu, heightSu, keepRound)
    val sharp = cornerSu < radiusSu
    val colors = Lumen.colors
    val scale = Lumen.scale
    val strokes = Lumen.strokes
    val grow by animateFloatAsState(if (focused) focusScale else 1f, tween(if (focused) 200 else 160, easing = LumenEasing.CubicOut), label = "tileGrow")
    val ring by animateFloatAsState(if (focused) 1f else 0f, tween(if (focused) 180 else 140), label = "tileRing")
    val shape = RoundedCornerShape(cornerSu.su)
    val sheen = rememberFocusSheen(focused)
    Box(
        modifier
            .size(widthSu.su, heightSu.su)
            .graphicsLayer {
                scaleX = grow
                scaleY = grow
                translationX = shiftSu() * scale.pxPerSu
            }
            .drawWithContent {
                drawContent()
                if (ring > 0f) {
                    val gap = scale.px(gapSu)
                    val (tint, stroke) = tileRing(colors, strokes, ringColor, scale.px(strokeSu))
                    val radius = scale.px(cornerSu) + if (sharp) 0f else gap
                    // the focus look (the gliding outline's), its line centred where Selene's was
                    val out = gap + stroke / 2f
                    drawFocusGlowLine(
                        Rect(-out, -out, size.width + out, size.height + out),
                        tint,
                        stroke,
                        radius + stroke / 2f,
                        ring,
                    )
                }
            }
            .clip(shape)
            // the sheen over the face and its content, cut to its shape by the clip
            .drawWithContent {
                drawContent()
                drawFocusSheen(Rect(Offset.Zero, size), 0f, sheen.phase, ring)
            }
            .background(colors.glass86)
            .border(scale.strokeDp(1f), colors.inkAt(0.16f), shape),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * The ring's colour and width in px: [ringColor] (or the focus colour) at [strokePx]; in High contrast the focus colour,
 * at least as thick as the focus ring token, as every other focus ring (QA 2026-12-05: Who's playing? kept its thin
 * accent rings).
 */
internal fun tileRing(colors: LumenColors, strokes: LumenStrokes, ringColor: androidx.compose.ui.graphics.Color?, strokePx: Float): Pair<androidx.compose.ui.graphics.Color, Float> =
    if (colors.highContrast) colors.focus to maxOf(strokePx, strokes.focusRingPx) else (ringColor ?: colors.focus) to strokePx
