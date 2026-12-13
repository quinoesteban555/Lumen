package dev.odinportal.lumen.home.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.library.CustomEmulator
import dev.odinportal.lumen.core.library.CustomLaunchStyle
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.EmuSystem
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.InstalledApp
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.SettingsScreenFrame
import dev.odinportal.lumen.home.ui.rememberSettingsRowSteps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object CustomEmulatorKeys {
    const val ADD = "customemu:add"
    fun existing(emulator: CustomEmulator) = "customemu:${emulator.systemId}:${emulator.packageName}"
    fun system(system: EmuSystem) = "customemu:system:${system.id}"
    fun app(app: InstalledApp) = "customemu:app:${app.packageName}"
    fun style(style: CustomLaunchStyle) = "customemu:style:${style.name}"
}

/** Where the add flow is: the list, then a system, an app, and how the app takes a ROM. */
internal enum class CustomEmulatorStep(val title: String) {
    LIST("Custom emulators"),
    SYSTEM("Which system?"),
    APP("Which app?"),
    STYLE("How does it open games?"),
}

/**
 * Settings > Games > Custom emulators: an emulator app Lumen doesn't list (an Eden nightly, a fork) assigned to a system
 * it already has ROMs for. Add: the system, then the app from the installed ones, then how it takes a ROM. It then shows
 * beside the known emulators in Play with and Emulators. Remove takes it out again; the ROMs stay.
 */
@Composable
fun CustomEmulatorsScreen(controller: ShellController, entry: BackStackEntry) {
    val deps = controller.deps
    val choices by deps.libraryActions.emulatorChoices.collectAsStateWithLifecycle()
    val focus = rememberScreenFocus(entry)
    var step by remember { mutableStateOf(CustomEmulatorStep.LIST) }
    var system by remember { mutableStateOf<EmuSystem?>(null) }
    var app by remember { mutableStateOf<InstalledApp?>(null) }
    val colors = Lumen.colors
    val apps by produceState<List<InstalledApp>>(emptyList()) {
        value = withContext(Dispatchers.IO) {
            deps.systemActions.installedApps()
                .filterNot { it.packageName.startsWith(dev.odinportal.lumen.core.library.Integrations.LUMEN_PACKAGE_PREFIX) }
                .sortedBy { it.label.lowercase() }
        }
    }

    val items: List<SettingsItem> = when (step) {
        CustomEmulatorStep.LIST -> buildList {
            choices.custom.forEach { emulator ->
                add(
                    SettingsItem.Action(
                        key = CustomEmulatorKeys.existing(emulator),
                        label = emulator.label,
                        about = (Emulation.system(emulator.systemId)?.name ?: emulator.systemId) + ", " + emulator.style.label.lowercase(),
                        onActivate = { controller.removeCustomEmulator(emulator) },
                        trailingText = "Remove",
                        trailingColor = colors.accentInk,
                        chevron = false,
                    ),
                )
            }
            add(SettingsItem.Action(CustomEmulatorKeys.ADD, "Add emulator", onActivate = { step = CustomEmulatorStep.SYSTEM }))
        }
        CustomEmulatorStep.SYSTEM -> Emulation.systems.map { s ->
            SettingsItem.Action(CustomEmulatorKeys.system(s), s.name, onActivate = {
                system = s
                step = CustomEmulatorStep.APP
            })
        }
        CustomEmulatorStep.APP -> apps.map { a ->
            SettingsItem.Action(CustomEmulatorKeys.app(a), a.label, about = a.packageName, onActivate = {
                app = a
                step = CustomEmulatorStep.STYLE
            })
        }
        CustomEmulatorStep.STYLE -> CustomLaunchStyle.entries.map { style ->
            SettingsItem.Action(CustomEmulatorKeys.style(style), style.label, onActivate = {
                val s = system
                val a = app
                if (s != null && a != null) controller.addCustomEmulator(CustomEmulator(s.id, a.packageName, a.label, style))
                step = CustomEmulatorStep.LIST
            })
        }
    }
    val keys = items.map { it.key }
    LaunchedEffect(step, keys.size) {
        withFrameNanos { }
        withFrameNanos { }
        keys.firstOrNull()?.let(focus::focus)
    }

    val listState = rememberLazyListState()
    val rowSteps = rememberSettingsRowSteps(items, focus, listState)
    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.UP, InputAction.DOWN -> rowSteps.move(action, keys.take(1))
            InputAction.CONFIRM -> focus.activateFocused()
            InputAction.BACK -> if (step != CustomEmulatorStep.LIST) {
                step = when (step) {
                    CustomEmulatorStep.STYLE -> CustomEmulatorStep.APP
                    CustomEmulatorStep.APP -> CustomEmulatorStep.SYSTEM
                    else -> CustomEmulatorStep.LIST
                }
                true
            } else {
                false
            }
            InputAction.LEFT, InputAction.RIGHT -> true
            else -> false
        }
    }
    ScreenHints(controller, entry, HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Select"))))

    SettingsScreenFrame(title = step.title, items = items, focus = focus, listState = listState)
}
