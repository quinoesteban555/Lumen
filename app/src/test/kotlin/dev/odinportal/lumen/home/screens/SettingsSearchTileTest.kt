package dev.odinportal.lumen.home.screens

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.ui.WholeWordsAutoSize
import dev.odinportal.lumen.home.ui.rememberTextEntry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A settings search tile's name (QA 2026-12-05: "RetroAchieveme / nts"): it wraps between words, or steps its size down,
 * but never splits a word over two lines. Real text layout (native graphics), at the device's 1920 x 1080.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w840dp-h480dp-land-369dpi")
class SettingsSearchTileTest {
    @get:Rule
    val compose = createComposeRule()

    private val hits = listOf(
        SettingHit("ra", "RetroAchievements", "Games · Your library"),
        SettingHit("long", "Notifications for achievements", "System · Notifications"),
        SettingHit("short", "Clock", "System · Time"),
    )

    private fun layout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        return results.single()
    }

    @Test
    fun aTileNameNeverSplitsAWord() {
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                SettingsSearchView(
                    query = "retro",
                    onQueryChange = {},
                    settled = "retro",
                    hits = hits,
                    hit = 0,
                    field = rememberTextEntry(),
                    hitsRequester = remember { FocusRequester() },
                    onSearch = {},
                    onTapHit = {},
                )
            }
        }
        compose.waitForIdle()
        hits.forEach { hit ->
            val result = layout(SettingsSearchKeys.hitLabel(hit.key))
            val lines = (0 until result.lineCount).map { hit.label.substring(result.getLineStart(it), result.getLineEnd(it)) }
            assertTrue("\"${hit.label}\" shows whole words: $lines", WholeWordsAutoSize.wholeWords(result, hit.label))
        }
    }
}
