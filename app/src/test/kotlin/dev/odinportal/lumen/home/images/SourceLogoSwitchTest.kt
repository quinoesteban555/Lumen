package dev.odinportal.lumen.home.images

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The source logo follows the package asked for: a game from another source never shows the last game's logo. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SourceLogoSwitchTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun movingToAnotherSourcesGameDropsTheLastLogo() {
        val first = "test.logo.first"
        val second = "test.logo.second.${System.nanoTime()}"
        // the first source's logo is known (no such app here: Unavailable); the second's isn't yet
        SourceLogos.load(RuntimeEnvironment.getApplication(), first)
        var pkg by mutableStateOf(first)
        val seen = mutableListOf<Pair<String, SourceLogo>>()
        compose.setContent {
            val logo = rememberSourceLogo(pkg).value
            val asked = pkg
            SideEffect { seen += asked to logo }
        }
        compose.waitForIdle()
        assertEquals(first to SourceLogo.Unavailable, seen.last())

        compose.runOnUiThread { pkg = second }
        compose.waitForIdle()

        val forSecond = seen.filter { it.first == second }.map { it.second }
        assertEquals("the second source starts from its own (unknown) logo", SourceLogo.Loading, forSecond.first())
        assertEquals(SourceLogo.Unavailable, forSecond.last())
    }
}
