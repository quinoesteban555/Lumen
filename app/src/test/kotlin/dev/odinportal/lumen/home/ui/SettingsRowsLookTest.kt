package dev.odinportal.lumen.home.ui

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The PS5-style settings rows: captions on the focused row only (Settings' own rows), dropdown values, a centred list. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SettingsRowsLookTest {
    @get:Rule
    val compose = createComposeRule()

    private val rows = listOf(
        SettingsItem.Toggle("first", "First", about = "About the first", checked = true, onToggle = {}),
        SettingsItem.Toggle("second", "Second", about = "About the second", checked = false, onToggle = {}),
    )

    @Test
    fun aCaptionShowsOnTheFocusedRowOnly() {
        val focus = ScreenFocus(BackStackEntry(1L, Destination.Settings))
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                SettingsPanes(
                    title = "Settings",
                    groups = listOf(SettingsPaneGroup("g", "System", LumenIcon.SETTINGS)),
                    chosenKey = "g",
                    inRows = true,
                    focus = focus,
                    onGroupFocused = {},
                    onGroupActivated = {},
                    rowsTitle = "System",
                    items = rows,
                    listState = rememberLazyListState(),
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("About the first").assertCountEquals(0)
        compose.onAllNodesWithText("About the second").assertCountEquals(0)

        compose.runOnIdle { focus.focus("first") }
        compose.waitForIdle()
        compose.onAllNodesWithText("About the first").assertCountEquals(1)
        compose.onAllNodesWithText("About the second").assertCountEquals(0)

        compose.runOnIdle { focus.focus("second") }
        compose.waitForIdle()
        compose.onAllNodesWithText("About the first").assertCountEquals(0)
        compose.onAllNodesWithText("About the second").assertCountEquals(1)
    }

    @Test
    fun aSubpageKeepsItsCaptionsShowing() {
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                SettingsScreenFrame(title = "System status", items = rows, focus = ScreenFocus(BackStackEntry(4L, Destination.About)))
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("About the first").assertCountEquals(1)
        compose.onAllNodesWithText("About the second").assertCountEquals(1)
    }

    @Test
    fun aDropdownRowShowsItsValueAndItsListChecksIt() {
        val focus = ScreenFocus(BackStackEntry(2L, Destination.Settings))
        val choice = SettingsItem.Choice("sleep", "Turn off after", options = listOf("10 minutes", "30 minutes", "Never"), selected = 2, onSelect = {})
        val picker = ChoicePickerState(choice.key, choice.options, choice.selected)
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                SettingsPanes(
                    title = "Settings",
                    groups = listOf(SettingsPaneGroup("g", "System", LumenIcon.SETTINGS)),
                    chosenKey = "g",
                    inRows = true,
                    focus = focus,
                    onGroupFocused = {},
                    onGroupActivated = {},
                    rowsTitle = "System",
                    items = listOf(choice),
                    listState = rememberLazyListState(),
                    picker = picker,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(CHOICE_VALUE_TAG, useUnmergedTree = true).assertTextEquals("Never")
        compose.onNodeWithTag(ChoiceListKeys.LIST).assertIsDisplayed()
        compose.onAllNodesWithTag(ChoiceListKeys.CHECK, useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag(ChoiceListKeys.CHECK) and hasAnyAncestor(hasTestTag(ChoiceListKeys.option(2))), useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun theCategoriesHaveTheSameMarginEachSide() {
        val focus = ScreenFocus(BackStackEntry(3L, Destination.Settings))
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                SettingsPanes(
                    title = "Settings",
                    groups = listOf(
                        SettingsPaneGroup("search", "Search", LumenIcon.SEARCH),
                        SettingsPaneGroup("changed", "Recently Changed", LumenIcon.HISTORY),
                        SettingsPaneGroup("a11y", "Accessibility", LumenIcon.ACCESSIBILITY),
                    ),
                    chosenKey = "search",
                    inRows = false,
                    focus = focus,
                    onGroupFocused = {},
                    onGroupActivated = {},
                    rowsTitle = "Search",
                    items = emptyList(),
                    listState = rememberLazyListState(),
                )
            }
        }
        compose.waitForIdle()
        val width = compose.onRoot().fetchSemanticsNode().size.width
        val rowsBounds = listOf("search", "changed", "a11y").map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        val row = rowsBounds.first()
        assertEquals("left margin ${row.left}, right margin ${width - row.right}", row.left, width - row.right, 1.5f)
        // no extra gap after Recently Changed: the rows follow on evenly
        val gapAfterSearch = rowsBounds[1].top - rowsBounds[0].bottom
        val gapAfterChanged = rowsBounds[2].top - rowsBounds[1].bottom
        assertTrue("gaps $gapAfterSearch / $gapAfterChanged", kotlin.math.abs(gapAfterSearch - gapAfterChanged) < 1.5f)
    }
}
