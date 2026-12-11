package dev.odinportal.lumen.home.screens

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.SettingsScreenFrame
import dev.odinportal.lumen.home.ui.rememberSettingsRowSteps

object TabOrderKeys {
    fun row(name: String) = "taborder:$name"
}

/** [names] with [name] one place [step] (+1 down, -1 up) along, or the same list at either end. */
internal fun movedTab(names: List<String>, name: String, step: Int): List<String> {
    val from = names.indexOf(name)
    val to = from + step
    if (from < 0 || to !in names.indices) return names
    return names.toMutableList().apply {
        this[from] = this[to]
        this[to] = name
    }
}

/**
 * Settings > Home > Tab order: the home's tabs top to bottom as they run left to right. A picks one up, Up / Down move it, A puts it
 * down. The order is kept as it stands; Reset puts the tabs back as Lumen shows them.
 */
@Composable
fun TabOrderScreen(controller: ShellController, entry: BackStackEntry) {
    val deps = controller.deps
    val library by deps.library.games.collectAsStateWithLifecycle()
    val platforms by controller.platforms.all.collectAsStateWithLifecycle()
    val saved by deps.preferences.tabOrder.collectAsStateWithLifecycle()
    val installed = remember { deps.sourceApps.installedSources() }
    val auto = deps.uiSettings.collectAsStateWithLifecycle().value.autoPlatforms
    val pinnedApps by deps.preferences.pinnedApps.collectAsStateWithLifecycle()
    val shown = orderedTabs(homeTabs(library, installed, platforms, auto, pinnedApps), saved)
    val names = shown.map { it.name }
    val focus = rememberScreenFocus(entry)
    var moving by remember { mutableStateOf<String?>(null) }
    val colors = Lumen.colors

    val items = buildList {
        shown.forEach { tab ->
            val picked = moving == tab.name
            add(
                SettingsItem.Action(
                    key = TabOrderKeys.row(tab.name),
                    label = tab.label,
                    onActivate = { moving = if (picked) null else tab.name },
                    trailingText = if (picked) "Moving" else null,
                    trailingColor = colors.accentInk,
                    chevron = false,
                ),
            )
        }
        add(
            SettingsItem.Action(
                key = RESET,
                label = "Reset order",
                onActivate = {
                    moving = null
                    deps.preferences.setTabOrder(emptyList())
                },
                chevron = false,
            ),
        )
    }
    val keys = items.map { it.key }
    InitialFocus(focus, shown.size) { keys.take(1) }

    val listState = rememberLazyListState()
    val rowSteps = rememberSettingsRowSteps(items, focus, listState)
    ScreenInput(controller, entry) { action, _ ->
        val picked = moving
        when (action) {
            InputAction.UP, InputAction.DOWN -> if (picked != null) {
                val next = movedTab(names, picked, if (action == InputAction.DOWN) 1 else -1)
                if (next != names) deps.preferences.setTabOrder(next)
                focus.focus(TabOrderKeys.row(picked))
                true
            } else {
                rowSteps.move(action, keys.take(1))
            }
            InputAction.CONFIRM -> focus.activateFocused()
            InputAction.BACK -> if (picked != null) {
                moving = null
                true
            } else {
                false
            }
            InputAction.LEFT, InputAction.RIGHT -> true
            else -> false
        }
    }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, if (moving != null) "Done" else "Back")),
            right = listOf(Hint(InputAction.CONFIRM, if (moving != null) "Drop" else "Select")),
        ),
    )

    SettingsScreenFrame(title = "Tab order", items = items, focus = focus, listState = listState)
}

private const val RESET = "taborder:reset"
