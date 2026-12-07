package dev.odinportal.lumen.home.screens

import android.content.ClipboardManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.metadata.ArtServer
import dev.odinportal.lumen.home.ui.focusGlow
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
import dev.odinportal.lumen.home.ui.rememberTextEntry

object ArtworkServerKeys {
    const val FIELD = "artserver:field"
    const val PASTE = "artserver:paste"
    const val SAVE = "artserver:save"
    const val TURN_OFF = "artserver:off"
}

const val ART_SERVER_ABOUT = "SteamGridDB art without a personal key."

const val ART_SERVER_INVALID = "Use an https:// address."

/** The Settings row's value: the host the user set, "Default" for the build's server, else "Off". */
fun artServerLabel(userUrl: String?, buildDefault: String?): String = when {
    userUrl != null -> ArtServer.host(userUrl) ?: userUrl
    buildDefault != null -> "Default"
    else -> "Off"
}

/**
 * Entering the artwork server (D-6, `server/art-proxy`): one https address on the system keyboard. Focus starts on Paste
 * so the keyboard doesn't cover the page; Up reaches the field. Turn off is there only while an address is set.
 */
@Composable
fun ArtworkServerScreen(controller: ShellController, entry: BackStackEntry) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val shapes = Lumen.shapes
    val context = LocalContext.current
    val focus = rememberScreenFocus(entry)
    val field = rememberTextEntry(controller.onKeyboardToggled)
    val fieldFocused = field.focused
    val stored by controller.deps.artworkKeys.artServer.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf(stored.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val pills = listOfNotNull(ArtworkServerKeys.PASTE, ArtworkServerKeys.SAVE, ArtworkServerKeys.TURN_OFF.takeIf { stored != null })

    fun finish(url: String?) {
        saving = true
        field.hideKeyboard()
        controller.setArtServer(url) { saved ->
            saving = false
            if (saved) controller.navigator.back()
        }
    }

    fun save() {
        if (saving) return
        val url = ArtServer.normalize(text)
        if (url == null) {
            error = ART_SERVER_INVALID
            controller.sounds.play(UiSound.ALERT)
            return
        }
        finish(url)
    }

    fun turnOff() {
        if (!saving) finish(null)
    }

    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        if (pasted.isNullOrEmpty()) {
            error = "The clipboard is empty."
            return
        }
        text = pasted.filterNot(Char::isWhitespace).take(ArtServer.MAX_URL_LENGTH)
        error = null
        controller.sounds.play(UiSound.KEY)
        if (ArtServer.isValid(text)) focus.focus(ArtworkServerKeys.SAVE)
    }

    LaunchedEffect(field) {
        withFrameNanos { }
        if (focus.focusedKey == null) focus.focus(ArtworkServerKeys.PASTE)
    }

    ScreenInput(controller, entry) { action, _ ->
        val key = focus.focusedKey
        when {
            fieldFocused -> when (action) {
                InputAction.CONFIRM -> {
                    if (ArtServer.isValid(text)) save() else field.open()
                    true
                }
                InputAction.MENU -> {
                    save()
                    true
                }
                InputAction.DOWN -> {
                    field.hideKeyboard()
                    focus.focus(if (ArtServer.isValid(text)) ArtworkServerKeys.SAVE else ArtworkServerKeys.PASTE)
                }
                InputAction.BACK -> field.putKeyboardAway()
                else -> action.isMove
            }
            key != null && key in pills -> when (action) {
                InputAction.LEFT, InputAction.RIGHT -> {
                    val index = pills.indexOf(key) + if (action == InputAction.RIGHT) 1 else -1
                    pills.getOrNull(index)?.let(focus::focus)
                    true
                }
                InputAction.UP -> {
                    field.open()
                    true
                }
                InputAction.CONFIRM -> focus.activateFocused()
                else -> action.isMove
            }
            action.isMove || action == InputAction.CONFIRM -> {
                focus.focus(ArtworkServerKeys.PASTE)
                true
            }
            else -> false
        }
    }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, if (field.keyboardUp) "Hide keyboard" else "Back")),
            right = listOf(Hint(InputAction.CONFIRM, if (fieldFocused && !ArtServer.isValid(text)) "Keyboard" else if (fieldFocused) "Save" else "Select")),
        ),
    )

    // the system keyboard covers the lower half: the page rises so the field stays clear of it
    val lift by animateFloatAsState(if (field.keyboardUp) 1f else 0f, Lumen.motion.tween(220), label = "artServerLift")
    Box(Modifier.fillMaxSize().background(colors.scrimAt(0.35f)), contentAlignment = BiasAlignment(0f, -lift)) {
        Column(Modifier.padding(top = (IME_TOP * lift).su).width(860.su)) {
            LText("Artwork server", type.screenTitle)
            Spacer(Modifier.height(LumenSpacing.S10.su))
            LText(ART_SERVER_ABOUT, type.bodySmall, maxLines = 2, color = colors.ink82)
            Spacer(Modifier.height(LumenSpacing.S26.su))
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(colors.glass70, shapes.settingsRow)
                    .border(Lumen.strokes.focusBorder, if (fieldFocused) Color.Transparent else colors.ink15, shapes.settingsRow)
                    .focusGlow(fieldFocused, fill = false)
                    .padding(horizontal = LumenSpacing.S26.su, vertical = LumenSpacing.S22.su),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { typed ->
                        text = typed.filterNot(Char::isWhitespace).take(ArtServer.MAX_URL_LENGTH)
                        error = null
                        // typing on the system keyboard reaches Lumen only here: it counts as input
                        controller.deps.idle.onInput()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ArtworkServerKeys.FIELD)
                        .focusRequester(field.focusRequester)
                        .onFocusChanged { field.focused = it.isFocused },
                    singleLine = true,
                    textStyle = type.body.copy(color = colors.ink),
                    cursorBrush = SolidColor(colors.focus),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) LText("https://", type.body, color = colors.ink55)
                            inner()
                        }
                    },
                )
            }
            val status = error
            if (status != null) {
                Spacer(Modifier.height(LumenSpacing.S10.su))
                LText(status, type.caption, Modifier.padding(start = LumenSpacing.S6.su), maxLines = 2, color = colors.warning)
            }
            Spacer(Modifier.height(LumenSpacing.S26.su))
            Row(horizontalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su)) {
                ActionPill("Paste", focus, ArtworkServerKeys.PASTE, ::paste)
                ActionPill(if (saving) "Saving" else "Save", focus, ArtworkServerKeys.SAVE, ::save)
                if (stored != null) ActionPill("Turn off", focus, ArtworkServerKeys.TURN_OFF, ::turnOff)
            }
        }
    }
}
