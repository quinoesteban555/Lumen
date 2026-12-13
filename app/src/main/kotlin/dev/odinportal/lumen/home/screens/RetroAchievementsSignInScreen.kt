package dev.odinportal.lumen.home.screens

import android.content.ClipboardManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import dev.odinportal.lumen.home.ui.focusGlow
import dev.odinportal.lumen.home.ui.imeHeightPx
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.metadata.RetroAchievementsKeys
import dev.odinportal.lumen.core.retro.RaAccountState
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.ActionPill
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.TextEntry
import dev.odinportal.lumen.home.ui.rememberTextEntry

object RetroAchievementsKeysUi {
    const val USER_FIELD = "ra:user"
    const val KEY_FIELD = "ra:key"
    const val OPEN = "ra:open"
    const val PASTE = "ra:paste"
    const val SAVE = "ra:save"
    const val QR = "ra:qr"
    val PILLS = listOf(OPEN, PASTE, SAVE)

    /** The text field inside a field's frame ([USER_FIELD], [KEY_FIELD]): it has the focus only while typing. */
    fun editor(field: String) = "$field:text"
}

const val RETROACHIEVEMENTS_ABOUT = "Achievements for your ROMs. Your Web API key is at retroachievements.org/settings."

/** RetroAchievements' settings page, where the player's Web API key is shown. */
const val RETROACHIEVEMENTS_KEY_URL = "https://retroachievements.org/settings"

private const val QR_SU = 380f
private const val QR_NARROW_SU = 260f
private const val GAP_SU = 72f
private const val GAP_NARROW_SU = 40f
private const val WORDS_SU = 860f
private const val MARGIN_SU = 112f
private const val MARGIN_NARROW_SU = 40f
private const val MAX_USER_CHARS = 32
private const val MAX_KEY_CHARS = 64

/**
 * Signing in to RetroAchievements: the settings page with the Web API key as a QR code (and Open page), three steps, the
 * username and the key on the system keyboard. Focus starts on Open page; Up reaches the key, then the username. Save
 * checks both with RetroAchievements before keeping them; the key stays in memory here until then.
 */
@Composable
fun RetroAchievementsSignInScreen(controller: ShellController, entry: BackStackEntry) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val context = LocalContext.current
    val focus = rememberScreenFocus(entry)
    val userField = rememberTextEntry(controller.onKeyboardToggled)
    val keyField = rememberTextEntry(controller.onKeyboardToggled)
    // the last username (or a restored backup's) fills in the field once
    val account by controller.deps.retro.state.collectAsStateWithLifecycle()
    var user by remember { mutableStateOf((account as? RaAccountState.SignedOut)?.username.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val complete = RetroAchievementsKeys.isValidUsername(user) && RetroAchievementsKeys.isValidKey(key)
    val keyboardUp = userField.keyboardUp || keyField.keyboardUp

    fun save() {
        if (saving) return
        error = when {
            !RetroAchievementsKeys.isValidUsername(user) -> "Enter your RetroAchievements username."
            !RetroAchievementsKeys.isValidKey(key) -> "A Web API key is letters and digits only."
            else -> null
        }
        if (error != null) {
            controller.sounds.play(UiSound.ALERT)
            return
        }
        saving = true
        userField.hideKeyboard()
        keyField.hideKeyboard()
        controller.signInToRetroAchievements(user.trim(), key.trim()) { failure ->
            saving = false
            if (failure == null) controller.navigator.back() else error = failure
        }
    }

    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (pasted.isNullOrBlank()) {
            error = "The clipboard is empty. Copy the key on retroachievements.org first."
            return
        }
        key = pasted.filterNot(Char::isWhitespace).take(MAX_KEY_CHARS)
        error = null
        controller.sounds.play(UiSound.KEY)
        if (RetroAchievementsKeys.isValidUsername(user) && RetroAchievementsKeys.isValidKey(key)) {
            focus.focus(RetroAchievementsKeysUi.SAVE)
        }
    }

    fun openPage() {
        controller.sounds.play(UiSound.CONFIRM)
        if (!controller.deps.systemActions.openUrl(RETROACHIEVEMENTS_KEY_URL)) {
            error = "No browser to open the page. Scan the code with your phone."
        }
    }

    fun leaveFields(to: String): Boolean {
        userField.hideKeyboard()
        keyField.hideKeyboard()
        return focus.focus(to)
    }

    LaunchedEffect(userField, keyField) {
        withFrameNanos { }
        if (focus.focusedKey == null) focus.focus(RetroAchievementsKeysUi.OPEN)
    }

    ScreenInput(controller, entry) { action, _ ->
        val focused = focus.focusedKey
        when {
            // the D-pad only moves between the fields; A brings up the keyboard (QA 2026-12-05)
            userField.selected -> when (action) {
                InputAction.CONFIRM -> {
                    userField.open()
                    true
                }
                InputAction.MENU -> {
                    save()
                    true
                }
                InputAction.DOWN -> {
                    keyField.select()
                    true
                }
                // B puts the keyboard away and the focus back on the frame, ending the input session
                InputAction.BACK -> userField.putKeyboardAway().also { if (it) userField.select() }
                else -> action.isMove
            }
            keyField.selected -> when (action) {
                InputAction.CONFIRM -> {
                    if (complete) save() else keyField.open()
                    true
                }
                InputAction.MENU -> {
                    save()
                    true
                }
                InputAction.UP -> {
                    userField.select()
                    true
                }
                InputAction.DOWN -> leaveFields(if (complete) RetroAchievementsKeysUi.SAVE else RetroAchievementsKeysUi.OPEN)
                InputAction.BACK -> keyField.putKeyboardAway().also { if (it) keyField.select() }
                else -> action.isMove
            }
            focused != null && focused in RetroAchievementsKeysUi.PILLS -> when (action) {
                InputAction.LEFT, InputAction.RIGHT -> {
                    val index = RetroAchievementsKeysUi.PILLS.indexOf(focused) + if (action == InputAction.RIGHT) 1 else -1
                    RetroAchievementsKeysUi.PILLS.getOrNull(index)?.let(focus::focus)
                    true
                }
                InputAction.UP -> {
                    keyField.select()
                    true
                }
                InputAction.CONFIRM -> focus.activateFocused()
                else -> action.isMove
            }
            action.isMove || action == InputAction.CONFIRM -> {
                focus.focus(RetroAchievementsKeysUi.OPEN)
                true
            }
            else -> false
        }
    }
    val fieldFocused = userField.selected || keyField.selected
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, if (keyboardUp) "Hide keyboard" else "Back")),
            right = listOf(Hint(InputAction.CONFIRM, if (keyField.selected && complete) "Save" else if (fieldFocused) "Keyboard" else "Select")),
        ),
    )

    // the system keyboard covers the lower half: the page rises so the fields stay clear of it
    val lift by animateFloatAsState(if (keyboardUp) 1f else 0f, Lumen.motion.tween(220), label = "raLift")
    // and further while the focused field would still be under it: the key's keyboard (with its number row) is taller
    // than the username's and covered the key field whole (QA 2026-12-05)
    val imeHeight = imeHeightPx()
    var windowHeight by remember { mutableIntStateOf(0) }
    var userBottom by remember { mutableFloatStateOf(0f) }
    var keyBottom by remember { mutableFloatStateOf(0f) }
    val clearPx = Lumen.scale.px(LumenSpacing.S26)
    val focusedBottom = if (keyField.selected) keyBottom else if (userField.selected) userBottom else 0f
    val riseTarget = if (keyboardUp && imeHeight > 0 && focusedBottom > 0f) maxOf(0f, kotlin.math.ceil(focusedBottom + clearPx - (windowHeight - imeHeight))) else 0f
    val rise = animateFloatAsState(riseTarget, Lumen.motion.tween(220), label = "raRise")
    Box(
        Modifier.fillMaxSize().background(colors.scrimAt(0.35f)).onGloballyPositioned { windowHeight = it.findRootCoordinates().size.height },
        contentAlignment = BiasAlignment(0f, -lift),
    ) {
        val scale = Lumen.scale
        val qr = scale.byWidth(QR_NARROW_SU, QR_SU)
        val gap = scale.byWidth(GAP_NARROW_SU, GAP_SU)
        val words = minOf(WORDS_SU, scale.viewWidthSu - qr - gap - 2 * scale.byWidth(MARGIN_NARROW_SU, MARGIN_SU) - 2 * scale.byWidth(QR_PANEL_PAD_NARROW_SU, QR_PANEL_PAD_SU))
        QrPanel(Modifier.padding(top = (IME_TOP * lift).su).offset { IntOffset(0, -rise.value.roundToInt()) }) { Row(horizontalArrangement = Arrangement.spacedBy(gap.su), verticalAlignment = Alignment.Top) {
            Column(Modifier.width(qr.su), horizontalAlignment = Alignment.CenterHorizontally) {
                LinkQrCard(RETROACHIEVEMENTS_KEY_URL, qr, "QR code for the RetroAchievements settings page", RetroAchievementsKeysUi.QR)
                Spacer(Modifier.height(LumenSpacing.S18.su))
                LText(RETROACHIEVEMENTS_KEY_URL.removePrefix("https://"), type.caption, maxLines = 2, color = colors.ink70, textAlign = TextAlign.Center)
            }
            Column(Modifier.width(words.su)) {
                LText("RetroAchievements", type.screenTitle)
                Spacer(Modifier.height(LumenSpacing.S22.su))
                PanelRule()
                Spacer(Modifier.height(LumenSpacing.S26.su))
                Column(verticalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su)) {
                    StepRow(1, "Choose Open page, or scan the code with your phone.")
                    StepRow(2, "Sign in and copy your Web API key under Keys.")
                    StepRow(3, "Enter your username, then paste or type the key.")
                }
                Spacer(Modifier.height(LumenSpacing.S26.su))
                EntryField(
                    controller = controller,
                    field = userField,
                    value = user,
                    placeholder = "Username",
                    tag = RetroAchievementsKeysUi.USER_FIELD,
                    onBottom = { userBottom = it + rise.value.roundToInt() },
                    secret = false,
                    imeAction = ImeAction.Next,
                    onDone = { keyField.open() },
                ) {
                    user = it.filterNot(Char::isWhitespace).take(MAX_USER_CHARS)
                    error = null
                }
                Spacer(Modifier.height(LumenSpacing.S14.su))
                EntryField(
                    controller = controller,
                    field = keyField,
                    value = key,
                    placeholder = "Web API key",
                    tag = RetroAchievementsKeysUi.KEY_FIELD,
                    onBottom = { keyBottom = it + rise.value.roundToInt() },
                    secret = true,
                    imeAction = ImeAction.Done,
                    onDone = ::save,
                ) {
                    key = it.filterNot(Char::isWhitespace).take(MAX_KEY_CHARS)
                    error = null
                }
                val status = error
                if (status != null) {
                    Spacer(Modifier.height(LumenSpacing.S10.su))
                    LText(status, type.caption, Modifier.padding(start = LumenSpacing.S6.su), maxLines = 2, color = colors.warning)
                }
                Spacer(Modifier.height(LumenSpacing.S26.su))
                Row(horizontalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su)) {
                    ActionPill("Open page", focus, RetroAchievementsKeysUi.OPEN, ::openPage)
                    ActionPill("Paste", focus, RetroAchievementsKeysUi.PASTE, ::paste)
                    ActionPill(if (saving) "Checking" else "Save", focus, RetroAchievementsKeysUi.SAVE, ::save)
                }
            }
        } }
    }
}

@Composable
internal fun EntryField(
    controller: ShellController,
    field: TextEntry,
    value: String,
    placeholder: String,
    tag: String,
    onBottom: (Float) -> Unit,
    secret: Boolean,
    imeAction: ImeAction,
    onDone: () -> Unit,
    onChange: (String) -> Unit,
) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val shapes = Lumen.shapes
    Box(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            // the D-pad focuses the frame, never the text field: a focused text field starts an input session and the
            // Android then shows the keyboard whatever showKeyboardOnFocus says (QA 2026-12-05); A or a tap opens it
            .focusRequester(field.holder)
            .onFocusChanged { field.holderFocused = it.isFocused }
            .focusable()
            // where its bottom is on screen, for the page to rise above the keyboard
            .onGloballyPositioned { onBottom(it.positionInRoot().y + it.size.height) }
            // a tap brings up the keyboard at once (focus alone no longer does)
            .pointerInput(field) {
                awaitEachGesture {
                    awaitFirstDown(pass = PointerEventPass.Initial)
                    if (waitForUpOrCancellation(PointerEventPass.Initial) != null) field.open()
                }
            }
            .background(colors.glass70, shapes.settingsRow)
            .border(Lumen.strokes.focusBorder, if (field.selected) Color.Transparent else colors.ink15, shapes.settingsRow)
            .focusGlow(field.selected, fill = false)
            .padding(horizontal = LumenSpacing.S26.su, vertical = LumenSpacing.S22.su),
    ) {
        BasicTextField(
            value = value,
            onValueChange = { typed ->
                onChange(typed)
                // typing on the system keyboard reaches Lumen only here: it counts as input
                controller.deps.idle.onInput()
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(RetroAchievementsKeysUi.editor(tag))
                .focusRequester(field.focusRequester)
                .onFocusChanged { field.focused = it.isFocused },
            singleLine = true,
            textStyle = type.body.copy(color = colors.ink, fontFamily = if (secret) FontFamily.Monospace else type.body.fontFamily),
            cursorBrush = SolidColor(colors.focus),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii,
                imeAction = imeAction,
                showKeyboardOnFocus = false,
            ),
            keyboardActions = KeyboardActions(onNext = { onDone() }, onDone = { onDone() }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) LText(placeholder, type.body, color = colors.ink55)
                    inner()
                }
            },
        )
    }
}
