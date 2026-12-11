package dev.odinportal.lumen.home.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.su
import kotlinx.coroutines.flow.drop

/** Whether the system keyboard is on screen. Null reads the window's IME insets; tests provide their own. */
val LocalImeVisible = staticCompositionLocalOf<State<Boolean>?> { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun imeVisible(): Boolean = LocalImeVisible.current?.value ?: WindowInsets.isImeVisible

/** The system keyboard's height over the bottom of the window, in px. Null reads the window's IME insets; tests provide their own. */
val LocalImeHeight = staticCompositionLocalOf<State<Int>?> { null }

@Composable
fun imeHeightPx(): Int = LocalImeHeight.current?.value ?: WindowInsets.ime.getBottom(LocalDensity.current)

/**
 * A text field typed on the system keyboard (the device's own: Gboard, AOSP, AYN), driven with a controller. [open]
 * focuses the field and brings the keyboard up; [putKeyboardAway] is B's first press: it hides a keyboard that is up and
 * says so, so B leaves the screen only once the keyboard is gone.
 */
@Stable
class TextEntry internal constructor(
    val focusRequester: FocusRequester,
    private val keyboard: () -> SoftwareKeyboardController?,
    private val ime: State<Boolean>,
) {
    /** The field has the focus (the keyboard may still be hidden). */
    var focused by mutableStateOf(false)
        internal set

    /** The system keyboard is on screen. */
    val keyboardUp: Boolean get() = ime.value

    fun open() {
        focusRequester.requestFocus()
        keyboard()?.show()
    }

    /**
     * Where the focus sits while the field is chosen but not typed in, on a screen that puts [holder] on the field's
     * frame (`focusRequester(holder)` + `onFocusChanged { holderFocused = it.isFocused }` + `focusable()`): the text
     * field itself never takes the focus from the D-pad. A focused text field starts an input session, and on the device
     * the system then brings its keyboard up whatever `showKeyboardOnFocus` says (QA 2026-12-05), so only [open] (A, a
     * tap) moves the focus into it.
     */
    val holder = FocusRequester()

    /** The field's frame has the focus ([select]ed, no input session, no keyboard). */
    var holderFocused by mutableStateOf(false)

    /** The field is chosen: its frame or the text field itself has the focus. */
    val selected: Boolean get() = focused || holderFocused

    /** Chooses the field without typing in it (the D-pad onto it): the focus goes to its frame, A then [open]s it. */
    fun select() {
        holder.requestFocus()
    }

    fun hideKeyboard() {
        keyboard()?.hide()
    }

    /** True when there was a keyboard to hide, and it is now going away. */
    fun putKeyboardAway(): Boolean {
        if (!keyboardUp) return false
        hideKeyboard()
        return true
    }
}

/**
 * [onKeyboardToggled] runs each time the keyboard comes up or goes away (the keyboard may take the release of a held
 * key, so held directions are dropped then).
 */
@Composable
fun rememberTextEntry(onKeyboardToggled: () -> Unit = {}): TextEntry {
    val keyboard = rememberUpdatedState(LocalSoftwareKeyboardController.current)
    val ime = rememberUpdatedState(imeVisible())
    val entry = remember { TextEntry(FocusRequester(), { keyboard.value }, ime) }
    val toggled = rememberUpdatedState(onKeyboardToggled)
    LaunchedEffect(entry) {
        snapshotFlow { ime.value }.drop(1).collect { toggled.value() }
    }
    return entry
}

/** Lumen's field (Selene's search field): 760 su wide, round, ink 10 %, the focus edge while it has the focus. */
@Composable
fun FieldFrame(k: Float, active: Boolean, modifier: Modifier = Modifier, searchIcon: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val colors = Lumen.colors
    val scale = Lumen.scale
    val shape = Lumen.shapes.settingsRow
    Box(
        modifier
            .width(760.su)
            .height((68f * k).su)
            .background(colors.inkAt(0.1f), shape)
            .focusGlow(active, fill = false)
            .padding(horizontal = 26.su),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (searchIcon) {
                SearchGlyph(k)
                Spacer(Modifier.width(14.su))
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart, content = content)
        }
    }
}

@Composable
private fun SearchGlyph(k: Float) {
    val ink = Lumen.colors.inkAt(0.6f)
    Canvas(Modifier.size((22f * k).su)) {
        val w = size.width
        drawCircle(ink, radius = w * 0.32f, center = Offset(w * 0.42f, w * 0.42f), style = Stroke(width = w * 0.12f, cap = StrokeCap.Round))
        drawLine(ink, Offset(w * 0.66f, w * 0.66f), Offset(w * 0.92f, w * 0.92f), strokeWidth = w * 0.12f, cap = StrokeCap.Round)
    }
}

/** [FieldFrame] holding a single-line [BasicTextField] on the system keyboard; [entry] drives its focus and keyboard. */
@Composable
fun TextEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    entry: TextEntry,
    k: Float,
    placeholder: String,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
    searchIcon: Boolean = true,
    tag: String? = null,
) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    // the cursor opens at the end of a name already there (a rename), not before it (QA 2026-12-05); text set from
    // outside (cleared, cut to the longest name) puts it at the end again
    var edited by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val field = if (edited.text == value) edited else TextFieldValue(value, TextRange(value.length))
    FieldFrame(k, active = entry.focused, modifier = modifier, searchIcon = searchIcon) {
        if (value.isEmpty()) LText(placeholder, type.bodyLarge.copy(fontSize = scale.sp(24f * k)), color = colors.inkAt(0.4f))
        BasicTextField(
            value = field,
            onValueChange = { typed ->
                edited = typed
                if (typed.text != value) onValueChange(typed.text)
            },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .focusRequester(entry.focusRequester)
                .onFocusChanged { entry.focused = it.isFocused },
            singleLine = true,
            textStyle = type.figure.copy(fontSize = scale.sp(28f * k), fontWeight = FontWeight.Normal, color = colors.ink),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
        )
    }
}
