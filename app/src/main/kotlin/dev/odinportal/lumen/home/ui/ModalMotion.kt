package dev.odinportal.lumen.home.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenMotion

/**
 * One motion for every modal (dialog, PIN pad, quick menu and its cards, profile menu, dropdowns, sort menu, game options,
 * the in-game panel), user 2026-12-07: it fades in over 200 ms while its panel rises [RISE_SU] (CubicOut), and fades out
 * in place over 170 ms: no slide, no scale, no drifting toward a corner. The dim behind fades with it. Reduced motion:
 * fades only.
 */
object ModalMotion {
    const val ENTER_MILLIS = 200
    const val EXIT_MILLIS = 170
    const val RISE_SU = 10f

    /** The fade out: holds a moment, then goes (the Yes/No dialog's, which the user picked). */
    val ExitEasing: Easing = Easing { it * it * it }

    fun <T> enterSpec(motion: LumenMotion): FiniteAnimationSpec<T> = motion.fade(ENTER_MILLIS)

    fun <T> exitSpec(motion: LumenMotion): FiniteAnimationSpec<T> =
        if (motion.reduced) motion.fade(motion.fast) else tween(EXIT_MILLIS, easing = ExitEasing)

    /** The whole modal (its dim and panel) appearing, for an AnimatedContent / AnimatedVisibility. */
    fun enter(motion: LumenMotion): EnterTransition = fadeIn(enterSpec(motion))

    /** The whole modal leaving: a fade only. */
    fun exit(motion: LumenMotion): ExitTransition = fadeOut(exitSpec(motion))

    /** The panel's own rise as it comes in (nothing with reduced motion); it leaves with [exit] and no movement. */
    fun panelEnter(motion: LumenMotion, risePx: Int): EnterTransition =
        if (motion.reduced) EnterTransition.None else slideInVertically(motion.tween(ENTER_MILLIS)) { risePx }

    /**
     * How far (px) the panel sits below its place at [shown] (0 hidden, 1 in place): only while it comes in, never while it
     * leaves, and never with reduced motion.
     */
    fun panelOffsetPx(shown: Float, entering: Boolean, reduced: Boolean, risePx: Float): Float =
        if (!entering || reduced) 0f else risePx * (1f - shown.coerceIn(0f, 1f))
}

/** A modal shown while [open], with its fade running in and out: composed while [visible]. */
@Stable
class ModalState internal constructor(internal val progress: Animatable<Float, AnimationVector1D>) {
    /** True from opening until it starts to close. */
    var entering by mutableStateOf(true)
        internal set

    /** 0 hidden … 1 shown. Read it in a layer or draw block so its frames don't recompose the modal. */
    val shown: Float get() = progress.value

    /** Still on screen: open, or fading out (derived: the fade's frames don't recompose whoever reads it). */
    val visible: Boolean by derivedStateOf { entering || progress.value > 0f }
}

/** The [ModalMotion] fade for a modal that is up while [open]. */
@Composable
fun rememberModalState(open: Boolean): ModalState {
    val motion = Lumen.motion
    val state = remember { ModalState(Animatable(0f)) }
    state.entering = open
    LaunchedEffect(open) {
        state.progress.animateTo(if (open) 1f else 0f, if (open) ModalMotion.enterSpec(motion) else ModalMotion.exitSpec(motion))
    }
    return state
}

/** The modal's whole layer (dim and panel) fading with [state]. */
fun Modifier.modalFade(state: ModalState): Modifier = graphicsLayer { alpha = state.shown }

/** The modal's panel: rises [ModalMotion.RISE_SU] into place as it opens, still as it closes; [fade] also fades it. */
@Composable
fun Modifier.modalPanel(state: ModalState, fade: Boolean = false): Modifier {
    val reduced = Lumen.motion.reduced
    val risePx = Lumen.scale.px(ModalMotion.RISE_SU)
    return graphicsLayer {
        if (fade) alpha = state.shown
        translationY = ModalMotion.panelOffsetPx(state.shown, state.entering, reduced, risePx)
    }
}
