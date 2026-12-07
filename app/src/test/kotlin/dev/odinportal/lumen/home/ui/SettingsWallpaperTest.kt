package dev.odinportal.lumen.home.ui

import android.app.Application
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import dev.odinportal.lumen.core.settings.UiSettings
import dev.odinportal.lumen.home.screens.SettingsSearchView
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.theme.LumenTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings shows the theme's wallpaper behind it, never a black page (DECISIONS.md D-3). The shell draws the wallpaper
 * under every screen; here a white picture stands in for it, and each settings page must let a good part of it through
 * where nothing is drawn over it (it was 2 % through Selene's 0.98 settings shade; the PS5 redesign's shade lets 45 % through).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w832dp-h468dp-land-xhdpi")
class SettingsWallpaperTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun settingsGroupsAndRowsShowTheWallpaper() = assertWallpaperShows(atRight = true) {
        SettingsPanes(
            title = "Settings",
            groups = listOf(SettingsPaneGroup("g", "Look", LumenIcon.THEME)),
            chosenKey = "g",
            inRows = false,
            focus = ScreenFocus(BackStackEntry(1L, Destination.Settings)),
            onGroupFocused = {},
            onGroupActivated = {},
            rowsTitle = "Look",
            items = emptyList(),
            listState = rememberLazyListState(),
        )
    }

    @Test
    fun settingsSearchShowsTheWallpaper() = assertWallpaperShows(atRight = false) {
        SettingsSearchView(
            query = "",
            onQueryChange = {},
            settled = "",
            hits = emptyList(),
            hit = -1,
            field = rememberTextEntry(),
            hitsRequester = remember { FocusRequester() },
            onSearch = {},
            onTapHit = {},
        )
    }

    @Test
    fun settingsSubpagesShowTheWallpaper() = assertWallpaperShows(atRight = false) {
        SettingsScreenFrame(title = "About", items = emptyList(), focus = ScreenFocus(BackStackEntry(2L, Destination.About)))
    }

    private fun assertWallpaperShows(atRight: Boolean, page: @Composable () -> Unit) {
        compose.setContent {
            LumenTheme(settings = UiSettings(), reducedMotion = true) {
                Box(Modifier.fillMaxSize().background(Color.White).testTag(ROOT)) { page() }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag(ROOT).captureToImage().asAndroidBitmap()
        // an empty spot: the right pane's lower part, or the left margin halfway down
        val x = if (atRight) bitmap.width - 40 else 12
        val y = bitmap.height * 3 / 4
        val pixel = bitmap.getPixel(x, y)
        val brightness = (AndroidColor.red(pixel) + AndroidColor.green(pixel) + AndroidColor.blue(pixel)) / (3f * 255f)
        assertTrue("the wallpaper shows through at ($x, $y): brightness $brightness", brightness > 0.4f)
    }

    private companion object {
        const val ROOT = "root"
    }
}
