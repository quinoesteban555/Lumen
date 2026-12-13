package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.romm.RomMPlayTime
import dev.odinportal.lumen.core.romm.SaveEmulator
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
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.ui.rememberTextEntry
import kotlinx.coroutines.launch

object RomMKeys {
    const val ADDRESS = "romm:address"
    const val USER = "romm:user"
    const val SECRET = "romm:secret"
    const val CONNECT = "romm:connect"
    const val ENABLE = "romm:enable"
    const val DISCONNECT = "romm:disconnect"
    const val BIOS = "romm:bios"

    /** The save sync button of [emulator]. */
    fun saves(emulator: SaveEmulator) = "romm:saves:${emulator.name}"
}

internal const val ROMM_OFF = "Turned off. Your login is saved; Lumen doesn't contact the server."
internal const val ROMM_PLAY_OLD = "Play time syncs with RomM 4.9 or later."

internal const val ROMM_LOGIN_ABOUT = "Your RomM server's address and your RomM username and password. A client API token (rmm_…) works in place of the password, with no username."

/**
 * Game sources > RomM server (players on Reddit, 2026-12-07): its address, then a user and password or a client API
 * token. Connect checks them with the server; its games then show in Emulators. The D-pad moves between the fields and
 * the buttons; A on a field brings up the keyboard; B puts it away, then goes back.
 */
@Composable
fun RomMLoginScreen(controller: ShellController, entry: BackStackEntry) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val focus = rememberScreenFocus(entry)
    val state by controller.deps.romm.state.collectAsStateWithLifecycle()
    val playTime by controller.deps.romm.playTime.collectAsStateWithLifecycle()
    val addressField = rememberTextEntry(controller.onKeyboardToggled)
    val userField = rememberTextEntry(controller.onKeyboardToggled)
    val secretField = rememberTextEntry(controller.onKeyboardToggled)
    val fields = listOf(addressField, userField, secretField)
    var address by remember { mutableStateOf(state.address.orEmpty()) }
    var user by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val keyboardUp = fields.any { it.keyboardUp }
    val connected = state.address != null
    val enabled = state.enabled
    // Get BIOS only while the server is on: an off server isn't contacted
    val biosShown = connected && enabled
    val saveFolders by controller.deps.romm.saveFolders.collectAsStateWithLifecycle()
    // rows: the login's buttons, then what the server offers, then save sync per emulator (too many for one row)
    val loginButtons = listOfNotNull(RomMKeys.CONNECT, RomMKeys.ENABLE.takeIf { connected }, RomMKeys.DISCONNECT.takeIf { connected })
    val rows = listOf(loginButtons) +
        if (biosShown) {
            listOf(
                listOf(RomMKeys.BIOS, RomMKeys.saves(SaveEmulator.RETROARCH)),
                (SaveEmulator.entries - SaveEmulator.RETROARCH).map(RomMKeys::saves),
            )
        } else {
            emptyList()
        }
    val buttons = rows.flatten()

    fun connect() {
        if (busy) return
        error = when {
            address.isBlank() -> "Enter the server's address, such as http://192.168.1.50:8080."
            secret.isEmpty() -> "Enter the password, or a client API token."
            else -> null
        }
        if (error != null) {
            controller.sounds.play(UiSound.ALERT)
            return
        }
        busy = true
        fields.forEach { it.hideKeyboard() }
        controller.deps.scope.launch {
            val failure = controller.deps.romm.connect(address.trim(), user.trim(), secret)
            busy = false
            if (failure == null) {
                controller.sounds.play(UiSound.SUCCESS)
                if (controller.navigator.current == entry) controller.navigator.back()
            } else {
                error = failure
                controller.sounds.play(UiSound.ALERT)
            }
        }
    }

    /** Off keeps the login: the server is left alone and its games leave the library until it's turned on again. */
    fun toggle() {
        if (busy) return
        busy = true
        checking = !enabled
        controller.deps.scope.launch {
            controller.deps.romm.setEnabled(!enabled)
            busy = false
            checking = false
            controller.sounds.play(UiSound.CONFIRM)
        }
    }

    fun disconnect() {
        if (busy) return
        busy = true
        controller.deps.scope.launch {
            controller.deps.romm.disconnect()
            busy = false
            controller.sounds.play(UiSound.CONFIRM)
            if (controller.navigator.current == entry) controller.navigator.back()
        }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (focus.focusedKey == null) fields.first().select()
    }

    ScreenInput(controller, entry) { action, _ ->
        val selected = fields.indexOfFirst { it.selected }
        val button = buttons.indexOf(focus.focusedKey)
        when {
            selected >= 0 -> {
                val field = fields[selected]
                when (action) {
                    InputAction.CONFIRM -> {
                        if (field === secretField && secret.isNotEmpty()) connect() else field.open()
                        true
                    }
                    InputAction.MENU -> {
                        connect()
                        true
                    }
                    InputAction.UP -> {
                        fields.getOrNull(selected - 1)?.select()
                        true
                    }
                    InputAction.DOWN -> {
                        val next = fields.getOrNull(selected + 1)
                        if (next != null) next.select() else {
                            field.hideKeyboard()
                            focus.focus(RomMKeys.CONNECT)
                        }
                        true
                    }
                    InputAction.BACK -> field.putKeyboardAway().also { if (it) field.select() }
                    else -> action.isMove
                }
            }
            button >= 0 -> {
                val rowAt = rows.indexOfFirst { focus.focusedKey in it }
                val row = rows[rowAt]
                val at = row.indexOf(focus.focusedKey)
                when (action) {
                InputAction.UP -> {
                    if (rowAt > 0) focus.focus(rows[rowAt - 1].first()) else fields.last().select()
                    true
                }
                InputAction.DOWN -> {
                    rows.getOrNull(rowAt + 1)?.firstOrNull()?.let { focus.focus(it) }
                    true
                }
                InputAction.LEFT -> {
                    row.getOrNull(at - 1)?.let { focus.focus(it) }
                    true
                }
                InputAction.RIGHT -> {
                    row.getOrNull(at + 1)?.let { focus.focus(it) }
                    true
                }
                InputAction.CONFIRM -> focus.activateFocused()
                else -> action.isMove
            }
            }
            action.isMove || action == InputAction.CONFIRM -> {
                fields.first().select()
                true
            }
            else -> false
        }
    }
    val onField = fields.any { it.selected }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, if (keyboardUp) "Hide keyboard" else "Back")),
            right = listOf(Hint(InputAction.CONFIRM, if (secretField.selected && secret.isNotEmpty()) "Connect" else if (onField) "Keyboard" else "Select")),
        ),
    )

    val lift by animateFloatAsState(if (keyboardUp) 1f else 0f, Lumen.motion.tween(220), label = "rommLoginLift")
    Box(Modifier.fillMaxSize().background(colors.scrimAt(0.35f)), contentAlignment = BiasAlignment(0f, -lift)) {
        Column(Modifier.padding(top = (IME_TOP * lift).su).width(860.su)) {
            LText("RomM server", type.screenTitle, maxLines = 1)
            Spacer(Modifier.height(LumenSpacing.S10.su))
            LText(ROMM_LOGIN_ABOUT, type.bodySmall, maxLines = 3, color = colors.ink82)
            Spacer(Modifier.height(LumenSpacing.S26.su))
            EntryField(controller, addressField, address, "Address, such as http://192.168.1.50:8080", RomMKeys.ADDRESS, onBottom = {}, secret = false, imeAction = ImeAction.Next, onDone = { userField.open() }) {
                address = it.filterNot(Char::isWhitespace).take(200)
                error = null
            }
            Spacer(Modifier.height(LumenSpacing.S14.su))
            EntryField(controller, userField, user, "Username (empty with a token)", RomMKeys.USER, onBottom = {}, secret = false, imeAction = ImeAction.Next, onDone = { secretField.open() }) {
                user = it.take(128)
                error = null
            }
            Spacer(Modifier.height(LumenSpacing.S14.su))
            EntryField(controller, secretField, secret, "Password or token", RomMKeys.SECRET, onBottom = {}, secret = true, imeAction = ImeAction.Done, onDone = ::connect) {
                secret = it.take(256)
                error = null
            }
            val status = error ?: ROMM_OFF.takeIf { connected && !enabled } ?: state.error?.takeIf { connected }
                ?: ROMM_PLAY_OLD.takeIf { connected && enabled && playTime == RomMPlayTime.NEEDS_NEWER_SERVER }
            if (status != null) {
                Spacer(Modifier.height(LumenSpacing.S10.su))
                LText(status, type.caption, Modifier.padding(start = LumenSpacing.S6.su), maxLines = 2, color = colors.warning)
            }
            Spacer(Modifier.height(LumenSpacing.S26.su))
            Row(horizontalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su)) {
                ActionPill(if (busy && !checking) "Connecting" else "Connect", focus, RomMKeys.CONNECT, ::connect)
                if (connected) {
                    ActionPill(if (checking) "Checking" else if (enabled) "Turn off" else "Turn on", focus, RomMKeys.ENABLE, ::toggle)
                    ActionPill("Forget", focus, RomMKeys.DISCONNECT, ::disconnect)
                }
            }
            if (biosShown) {
                // each emulator's saves, a check while they sync: RetroArch beside Get BIOS, the rest below (one row is too wide)
                @Composable
                fun SavesPill(emulator: SaveEmulator) = ActionPill(
                    "${emulator.label} saves",
                    focus,
                    RomMKeys.saves(emulator),
                    { controller.toggleSaveSync(emulator) },
                    leading = if (emulator in saveFolders) { ink -> LumenIconImage(LumenIcon.DONE, ink, Modifier.size(24.su)) } else null,
                    paddingSu = 28f,
                )
                for (row in rows.drop(1)) {
                    Spacer(Modifier.height(LumenSpacing.S14.su))
                    Row(horizontalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su)) {
                        for (key in row) {
                            if (key == RomMKeys.BIOS) ActionPill("Get BIOS", focus, RomMKeys.BIOS, controller::getBiosFromRomM)
                            else SaveEmulator.entries.firstOrNull { RomMKeys.saves(it) == key }?.let { SavesPill(it) }
                        }
                    }
                }
            }
        }
    }
}
