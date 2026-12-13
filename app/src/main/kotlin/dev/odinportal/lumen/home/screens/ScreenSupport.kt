package dev.odinportal.lumen.home.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.shell.ScreenInputHandler
import dev.odinportal.lumen.home.shell.ShellController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Registers [handler] as the input handler for [entry] while it is composed; always calls the latest lambda. */
@Composable
fun ScreenInput(controller: ShellController, entry: BackStackEntry, handler: (InputAction, Boolean) -> Boolean) {
    val current = rememberUpdatedState(handler)
    val stable = remember(entry) { ScreenInputHandler { action, isRepeat -> current.value(action, isRepeat) } }
    DisposableEffect(controller, entry, stable) {
        controller.registerHandler(entry, stable)
        onDispose { controller.unregisterHandler(entry, stable) }
    }
}

@Composable
fun ScreenHints(controller: ShellController, entry: BackStackEntry, hints: HintSet) {
    LaunchedEffect(controller, entry, hints) { controller.setHints(entry, hints) }
    DisposableEffect(controller, entry) { onDispose { controller.clearHints(entry) } }
}

/** After the first frames, focus the saved key or the first available candidate if nothing has focus. */
@Composable
fun InitialFocus(focus: ScreenFocus, vararg keys: Any?, candidates: () -> List<String>) {
    val currentCandidates = rememberUpdatedState(candidates)
    LaunchedEffect(focus, *keys) {
        withFrameNanos { }
        withFrameNanos { }
        // left already (Back pressed within these frames): focus taken now would be stolen from the screen on top, and
        // dropped again when this one goes, landing Android's focus on whatever it finds first there
        if (focus.onTop) focus.ensureFocus(currentCandidates.value())
    }
}

/**
 * [value] after it has rested for [settleMillis] when its identity changes (content updates of the same
 * item pass through at once). Keeps held D-pad scrolling from decoding art on every step.
 */
@Composable
fun <T> rememberSettled(value: T, settleMillis: Long = 150L, identity: (T) -> Any?): State<T> {
    val settled = remember { mutableStateOf(value) }
    val currentIdentity = rememberUpdatedState(identity)
    LaunchedEffect(value) {
        if (currentIdentity.value(settled.value) != currentIdentity.value(value)) delay(settleMillis)
        settled.value = value
    }
    return settled
}

/**
 * Like [rememberSettled], for a value read from snapshot state: the caller's composition never reads [source],
 * so a focus move recomposes only the readers of the returned state, once the value has rested.
 */
@Composable
fun <T> rememberSettledState(source: State<T>, settleMillis: Long = 150L, identity: (T) -> Any?): State<T> {
    val settled = remember { mutableStateOf(source.value) }
    val currentIdentity = rememberUpdatedState(identity)
    LaunchedEffect(source) {
        snapshotFlow { source.value }.collectLatest { value ->
            if (currentIdentity.value(settled.value) != currentIdentity.value(value)) delay(settleMillis)
            settled.value = value
        }
    }
    return settled
}

fun InputAction.toFocusDirection(): FocusDirection? = when (this) {
    InputAction.UP -> FocusDirection.Up
    InputAction.DOWN -> FocusDirection.Down
    InputAction.LEFT -> FocusDirection.Left
    InputAction.RIGHT -> FocusDirection.Right
    else -> null
}

/** Default directional handling: move Compose focus; if nothing is focused yet, focus a candidate. */
fun FocusManager.moveOrEnsure(action: InputAction, focus: ScreenFocus, candidates: List<String>): Boolean {
    val direction = action.toFocusDirection() ?: return false
    if (!focus.hasFocus) return focus.ensureFocus(candidates)
    moveFocus(direction)
    return true
}

/** A game's play time, worded everywhere as on Activity ([playHours]): never "0m" for a game played under a minute. */
fun formatPlaytime(totalMillis: Long): String = playHours(totalMillis)

fun formatLastPlayed(lastPlayedAtMillis: Long?, nowMillis: Long = System.currentTimeMillis()): String {
    if (lastPlayedAtMillis == null) return "Never"
    val zone = java.time.ZoneId.systemDefault()
    val played = java.time.Instant.ofEpochMilli(lastPlayedAtMillis).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(played, today)
    return when {
        days <= 0L -> "Today"
        days == 1L -> "Yesterday"
        days < 7L -> "$days days ago"
        else -> played.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
    }
}
