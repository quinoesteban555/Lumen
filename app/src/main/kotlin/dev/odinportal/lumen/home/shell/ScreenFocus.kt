package dev.odinportal.lumen.home.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * Per-destination focus bookkeeping. Items register under a stable key; the focused key is written
 * back to the [BackStackEntry] so that returning to the destination re-focuses the same item as soon
 * as it is composed again.
 */
@Stable
class ScreenFocus(private val entry: BackStackEntry, private val onMoved: () -> Unit = {}) {
    private val requesters = LinkedHashMap<String, FocusRequester>()
    private val activators = HashMap<String, () -> Unit>()
    private var pendingKey: String? = entry.focusKey

    var focusedKey: String? by mutableStateOf(null)
        private set

    private var lastFocusedKey: String? = null

    val hasFocus: Boolean get() = focusedKey != null

    /** False while another destination is on top of this screen (it may still be fading out). */
    val onTop: Boolean get() = entry.onTop

    internal fun register(key: String, requester: FocusRequester, activate: () -> Unit) {
        requesters[key] = requester
        activators[key] = activate
    }

    internal fun unregister(key: String, requester: FocusRequester) {
        if (requesters[key] === requester) {
            requesters.remove(key)
            activators.remove(key)
        }
    }

    /** Runs the focused element's action (CONFIRM). Returns false when nothing is focused. */
    fun activateFocused(): Boolean {
        val key = focusedKey ?: return false
        val activate = activators[key] ?: return false
        activate()
        return true
    }

    internal fun consumePending(key: String): Boolean {
        if (pendingKey != key) return false
        pendingKey = null
        return true
    }

    internal fun onFocusChanged(key: String, focused: Boolean) {
        if (focused) {
            if (lastFocusedKey != null && lastFocusedKey != key) onMoved()
            lastFocusedKey = key
            focusedKey = key
            // a screen sliding out keeps the focus the player left it with
            if (entry.onTop) entry.focusKey = key
            pendingKey = null
        } else if (focusedKey == key) {
            focusedKey = null
        }
    }

    fun isRegistered(key: String): Boolean = requesters.containsKey(key)

    fun focus(key: String): Boolean {
        val requester = requesters[key] ?: return false
        requester.requestFocus()
        return true
    }

    /** Focuses the first registered key from [candidates], in order. */
    fun focusFirst(candidates: List<String>): Boolean = candidates.any { focus(it) }

    /** Restores the saved key if it is composed, otherwise falls back to [candidates]. */
    fun ensureFocus(candidates: List<String>): Boolean {
        if (hasFocus) return true
        val saved = pendingKey ?: entry.focusKey
        if (saved != null && focus(saved)) return true
        return focusFirst(candidates)
    }
}

/** Told when focus moves between elements of a screen (the shell plays the move tick). */
val LocalFocusMoved = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun rememberScreenFocus(entry: BackStackEntry): ScreenFocus {
    val onMoved = LocalFocusMoved.current
    return remember(entry) { ScreenFocus(entry, onMoved) }
}

/**
 * Makes this element a focus target registered in [focus] under [key]. Touch: a tap focuses the element;
 * with [tapActivatesUnfocused] it also activates at once, otherwise the second tap activates.
 */
@Composable
fun Modifier.lumenFocusable(
    focus: ScreenFocus,
    key: String,
    onActivate: (() -> Unit)? = null,
    tapActivatesUnfocused: Boolean = true,
    onFocusChanged: (Boolean) -> Unit = {},
): Modifier {
    val requester = remember { FocusRequester() }
    val focusedNow = remember { BooleanArray(1) }
    val currentActivate by rememberUpdatedState(onActivate)
    DisposableEffect(focus, key, requester) {
        focus.register(key, requester) { currentActivate?.invoke() }
        onDispose { focus.unregister(key, requester) }
    }
    LaunchedEffect(focus, key) {
        if (focus.consumePending(key)) requester.requestFocus()
    }
    return this
        .testTag(key)
        .semantics {
            currentActivate?.let { activate ->
                onClick { activate(); true }
            }
        }
        .pointerInput(focus, key, tapActivatesUnfocused) {
            detectTapGestures {
                val wasFocused = focusedNow[0]
                requester.requestFocus()
                if (wasFocused || tapActivatesUnfocused) currentActivate?.invoke()
            }
        }
        .focusRequester(requester)
        .onFocusChanged { state ->
            focusedNow[0] = state.isFocused
            focus.onFocusChanged(key, state.isFocused)
            onFocusChanged(state.isFocused)
        }
        .focusable()
}
