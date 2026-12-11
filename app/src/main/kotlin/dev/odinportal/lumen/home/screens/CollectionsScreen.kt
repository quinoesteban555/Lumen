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
import dev.odinportal.lumen.home.shell.GameCollection
import dev.odinportal.lumen.home.shell.GameCollections
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.byName
import dev.odinportal.lumen.home.shell.ShellDialog
import dev.odinportal.lumen.home.shell.rememberScreenFocus
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.SettingsScreenFrame

object CollectionsKeys {
    const val NEW = "collections:new"
    const val AUTO = "collections:auto"
    const val PREFIX = "collections:"
    fun row(collection: GameCollection) = PREFIX + collection.id
}

/**
 * "3 games", counting only the games in the library now (ids of games gone from it are ignored), and a Steam game once
 * however many copies of it the library has (GameNative's and DroidDeck's), as the home row and filter strip show it.
 */
internal fun collectionCount(collection: GameCollection, libraryIds: Collection<String>): String {
    val n = libraryIds.filter(collection::holds).distinctBy { id -> steamAppIdOf(id)?.let { "steam:$it" } ?: id }.size
    return if (n == 1) "1 game" else "$n games"
}

/**
 * Settings > Games > Collections: New collection, then each of the player's collections. A renames the focused one, X
 * removes it (asking first). With [platforms], the same for the player's platforms (Settings > Games > Platforms).
 */
@Composable
fun CollectionsScreen(controller: ShellController, entry: BackStackEntry, platforms: Boolean = false) {
    val store = if (platforms) controller.platforms else controller.collections
    val collections by store.all.collectAsStateWithLifecycle()
    val library by controller.deps.library.games.collectAsStateWithLifecycle()
    val hidden by controller.deps.libraryActions.hiddenGames.collectAsStateWithLifecycle()
    val focus = rememberScreenFocus(entry)
    var lastFocusedIndex by remember { mutableIntStateOf(0) }
    val libraryIds = remember(library, hidden) { (library + hidden).map { it.id } }

    val settings by controller.deps.uiSettings.collectAsStateWithLifecycle()
    val items = buildList {
        if (platforms) {
            add(
                SettingsItem.Toggle(
                    key = CollectionsKeys.AUTO,
                    label = "Sort automatically",
                    about = "Each console's ROMs, PC games and Android games get a tab of their own.",
                    checked = settings.autoPlatforms,
                    onToggle = { on -> controller.updateSettings { it.copy(autoPlatforms = on) } },
                ),
            )
        }
        add(
            SettingsItem.Action(
                CollectionsKeys.NEW,
                if (platforms) "New platform" else "New collection",
                onActivate = { controller.navigate(Destination.CollectionName(platform = platforms)) },
            ),
        )
        collections.byName().forEach { collection ->
            add(
                SettingsItem.Action(
                    key = CollectionsKeys.row(collection),
                    label = collection.name,
                    onActivate = { controller.navigate(Destination.CollectionName(collectionId = collection.id, platform = platforms)) },
                    trailingText = collectionCount(collection, libraryIds),
                    trailingColor = Lumen.colors.ink70,
                ),
            )
        }
    }
    val keys = items.map { it.key }
    val focused = collections.firstOrNull { CollectionsKeys.row(it) == focus.focusedKey }

    LaunchedEffect(focus.focusedKey) {
        val index = keys.indexOf(focus.focusedKey)
        if (index >= 0) lastFocusedIndex = index
    }
    InitialFocus(focus, collections.size) {
        listOfNotNull(keys.getOrNull(lastFocusedIndex), keys.getOrNull(lastFocusedIndex - 1)) + keys.take(1)
    }

    val listState = rememberLazyListState()
    val rowSteps = rememberSettingsRowSteps(items, focus, listState)
    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.UP, InputAction.DOWN -> rowSteps.move(action, keys.take(1))
            InputAction.CONFIRM -> focus.activateFocused()
            InputAction.INFO -> {
                focused?.let { askDelete(controller, it, store) }
                true
            }
            InputAction.LEFT, InputAction.RIGHT -> true
            else -> false
        }
    }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, "Back")),
            right = if (focused != null) {
                listOf(Hint(InputAction.INFO, "Delete"), Hint(InputAction.CONFIRM, "Rename"))
            } else {
                listOf(Hint(InputAction.CONFIRM, "Select"))
            },
        ),
    )

    SettingsScreenFrame(title = if (platforms) "Platforms" else "Collections", items = items, focus = focus, listState = listState)
}

/** Removing a collection (or a platform) asks first; its games stay in the library. */
internal fun askDelete(controller: ShellController, collection: GameCollection, store: GameCollections = controller.collections) {
    controller.openDialog(
        ShellDialog(
            icon = LumenIcon.DELETE,
            title = "Delete ${collection.name}?",
            body = "The games stay in your library.",
            yesLabel = "Delete",
            noLabel = "Keep it",
            warning = true,
            widthSu = ShellDialog.WIDTH,
            onYes = { store.delete(collection.id) },
            onNo = { controller.sounds.play(UiSound.BACK) },
        ),
    )
}
