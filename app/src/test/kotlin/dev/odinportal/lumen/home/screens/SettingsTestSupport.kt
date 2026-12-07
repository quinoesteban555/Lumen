package dev.odinportal.lumen.home.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey

/** Shows the Settings group that holds [key] (a tap on the group) and scrolls its rows to [key] if it is off screen. */
fun ComposeContentTestRule.showSettingsRow(key: String) {
    val group = settingsGroupOf(key)
    val focused = onAllNodes(isFocused()).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) }
    // already in the group's rows (its page covers the groups: a tap there would land on a row)
    val inRows = focused != null && SettingsGroup.fromKey(focused) == null
    when {
        inRows && settingsGroupOf(focused!!) == group -> Unit
        // another group's rows cover the groups: open it as A on it does
        inRows -> onNodeWithTag(group.key).performSemanticsAction(SemanticsActions.OnClick)
        // the lower groups sit below the fold of the groups' column
        else -> onNodeWithTag(group.key).performScrollTo().performClick()
    }
    waitForIdle()
    if (onAllNodesWithTag(key).fetchSemanticsNodes().isNotEmpty()) return
    onNode(hasScrollToKeyAction()).performScrollToKey(key)
    waitForIdle()
}

/** Focuses the settings row [key] without activating it: its caption shows only while it is focused. */
fun ComposeContentTestRule.focusSettingsRow(key: String) {
    onNodeWithTag(key).performSemanticsAction(SemanticsActions.RequestFocus)
    waitForIdle()
}
