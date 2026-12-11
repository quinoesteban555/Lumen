package dev.odinportal.lumen.home.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.odinportal.lumen.home.ui.rememberSettingsRowSteps
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.KidsSettings
import dev.odinportal.lumen.home.shell.PlayLimit
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.SettingsScreenFrame
import dev.odinportal.lumen.home.ui.label

object KidsProfileKeys {
    const val KIDS = "kids:on"
    const val LIMIT = "kids:limit"
    const val CHANGE_PIN = "kids:pin"
    const val REMOVE_PIN = "kids:removePin"
    const val NO_GAMES = "kids:none"
    const val SWITCH = "kids:switch"
    fun game(id: String) = "kids:game:$id"
}

/** The games a kids' profile can be allowed, by title: a Steam game once (the copy All shows). */
internal fun kidsGameChoices(games: List<dev.odinportal.lumen.core.library.GameEntry>): List<dev.odinportal.lumen.core.library.GameEntry> =
    oneCopyPerGame(games.map { dev.odinportal.lumen.home.ui.GameView(it, null) }).map { it.entry }.sortedBy { it.title.lowercase() }

/**
 * A profile's kids' settings (Who's playing? > Menu, behind the parent's PIN once there is one): Kids' profile on or off
 * (turning it on the first time sets the PIN), the daily play time, a new PIN, and the games the profile may see. With no
 * kids' profile left, Remove PIN takes the PIN away (entered once more).
 */
@Composable
fun KidsProfileScreen(controller: ShellController, entry: BackStackEntry, profileId: String) {
    val manager = controller.profiles
    val profile = manager.book.profiles.firstOrNull { it.id == profileId }
    LaunchedEffect(profile == null) { if (profile == null) controller.navigator.back() }
    if (profile == null) return
    val allGames by controller.deps.library.games.collectAsStateWithLifecycle()
    // a Steam game once, as in All (allowing it allows both its copies)
    val games = remember(allGames) { kidsGameChoices(allGames) }
    val kids = profile.kids

    fun setKids(next: KidsSettings?) = manager.setKids(profileId, next)

    val items = buildList {
        add(
            SettingsItem.Toggle(
                key = KidsProfileKeys.KIDS,
                label = "Kids' profile",
                about = "Only the games you allow, a daily play time, and your PIN to leave.",
                checked = kids != null,
                onToggle = { on ->
                    when {
                        !on -> setKids(null)
                        controller.hasParentalPin -> setKids(KidsSettings())
                        else -> controller.chooseParentalPin { setKids(KidsSettings()) }
                    }
                },
            ),
        )
        // the PIN goes only once no profile needs it (turning kids' mode off everywhere first is the parent's choice)
        if (kids == null && controller.hasParentalPin && manager.book.profiles.none { it.kids != null }) {
            add(SettingsItem.Action(KidsProfileKeys.REMOVE_PIN, "Remove PIN", onActivate = { controller.removeParentalPin() }))
        }
        if (kids != null) {
            add(
                SettingsItem.Choice(
                    key = KidsProfileKeys.LIMIT,
                    label = "Daily play time",
                    options = PlayLimit.entries.map { it.label },
                    selected = kids.limit.ordinal,
                    onSelect = { i -> setKids(kids.copy(limit = PlayLimit.entries[i])) },
                    slider = true,
                ),
            )
            add(SettingsItem.Action(KidsProfileKeys.CHANGE_PIN, "Change PIN", onActivate = { controller.chooseParentalPin() }))
            add(SettingsItem.Header("Allowed games"))
            if (games.isEmpty()) add(SettingsItem.Action(KidsProfileKeys.NO_GAMES, "No games yet", onActivate = null))
            games.forEach { game ->
                add(
                    SettingsItem.Toggle(
                        key = KidsProfileKeys.game(game.id),
                        label = game.title,
                        about = game.source.label(),
                        checked = kids.allows(game.id),
                        onToggle = { on -> setKids(kids.allowing(game.id, on)) },
                    ),
                )
            }
        }
    }
    SettingsListScreen(controller, entry, title = profile.name, items = items)
}

/** Settings in a kids' profile: only the way out (Who's playing?, where signing someone else in needs the PIN). */
@Composable
fun KidsLockedSettings(controller: ShellController, entry: BackStackEntry) {
    val items = listOf(
        SettingsItem.Action(KidsProfileKeys.SWITCH, "Switch profile", onActivate = { controller.navigate(Destination.Who()) }),
    )
    SettingsListScreen(controller, entry, title = "Settings", items = items)
}

/** A plain list of settings rows: Up / Down move, A acts, Left / Right step a slider. */
@Composable
private fun SettingsListScreen(controller: ShellController, entry: BackStackEntry, title: String, items: List<SettingsItem>) {
    val focus = rememberScreenFocus(entry)
    var lastFocusedIndex by remember { mutableIntStateOf(0) }
    val keys = items.filter { it !is SettingsItem.Header }.map { it.key }

    LaunchedEffect(focus.focusedKey) {
        val index = keys.indexOf(focus.focusedKey)
        if (index >= 0) lastFocusedIndex = index
    }
    InitialFocus(focus, keys.size) {
        listOfNotNull(keys.getOrNull(lastFocusedIndex), keys.getOrNull(lastFocusedIndex - 1)) + keys.take(1)
    }

    val listState = rememberLazyListState()
    val rowSteps = rememberSettingsRowSteps(items, focus, listState)
    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.UP, InputAction.DOWN -> rowSteps.move(action, keys.take(1))
            InputAction.CONFIRM -> focus.activateFocused()
            InputAction.LEFT, InputAction.RIGHT -> {
                val slider = items.firstOrNull { it.key == focus.focusedKey } as? SettingsItem.Choice
                slider?.stepped(if (action == InputAction.RIGHT) 1 else -1)?.let { next ->
                    slider.onSelect(next)
                    controller.sounds.play(UiSound.MOVE)
                }
                true
            }
            else -> false
        }
    }
    ScreenHints(controller, entry, HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Select"))))

    SettingsScreenFrame(title = title, items = items, focus = focus, listState = listState)
}
