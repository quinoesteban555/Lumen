package dev.odinportal.lumen.home.display

import android.view.Display
import dev.odinportal.lumen.core.launch.GameDisplay

/**
 * The display Lumen's window is on, for the parts of Lumen that act outside its window: the game launcher and the
 * launch cover ([GameDisplay]). The activity writes it on the main thread; any thread reads it.
 */
class LumenDisplay {
    @Volatile
    var displayId: Int = Display.DEFAULT_DISPLAY
        private set

    @Volatile
    private var presentation = false

    fun update(display: Display) {
        displayId = display.displayId
        presentation = display.flags and Display.FLAG_PRESENTATION != 0
    }

    fun gameDisplayId(): Int? = GameDisplay.launchDisplay(displayId, presentation, MainDisplayLaunch.pinned)

    fun gameOnMainDisplay(): Boolean = GameDisplay.gameOnMainDisplay(displayId, presentation)
}
