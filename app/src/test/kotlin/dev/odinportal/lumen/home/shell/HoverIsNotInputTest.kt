package dev.odinportal.lumen.home.shell

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * User, 2026-12-07: "hide the button guide after 2.5 seconds is still not working". A cursor resting over the screen
 * (scrcpy's mouse) sent hover moves that counted as input, so the guide never went. Hovering is not input; touching is.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HoverIsNotInputTest {
    @get:Rule
    val compose = createComposeRule()

    private val counted = mutableListOf<Boolean>()

    private fun setUp() {
        compose.setContent {
            Box(
                Modifier.size(200.dp).testTag("area").pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) counted += isTouchInput(awaitPointerEvent(PointerEventPass.Initial))
                    }
                },
            )
        }
    }

    @Test
    fun aHoveringCursorIsNotInput() {
        setUp()
        compose.onNodeWithTag("area").performMouseInput {
            moveTo(center)
            moveBy(androidx.compose.ui.geometry.Offset(10f, 10f))
            moveBy(androidx.compose.ui.geometry.Offset(10f, 0f))
        }
        compose.waitForIdle()
        assertTrue("some hover events arrived", counted.isNotEmpty())
        assertEquals("none counted as input", emptyList<Boolean>(), counted.filter { it })
    }

    @Test
    fun aTouchIsInput() {
        setUp()
        compose.onNodeWithTag("area").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(20f, 0f))
            up()
        }
        compose.waitForIdle()
        assertTrue(counted.isNotEmpty())
        assertTrue("every touch event counts", counted.all { it })
    }
}
