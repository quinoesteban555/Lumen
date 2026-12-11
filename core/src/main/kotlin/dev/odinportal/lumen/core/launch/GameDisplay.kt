package dev.odinportal.lumen.core.launch

import android.view.Display

/**
 * Which display a game opens on. Android opens it on the display Lumen is on. On a handheld with a second built-in
 * screen (the AYN Thor's lower panel) a game started from Lumen there belongs on the main screen, where the launch
 * cover, the Guide fade and double Home also work (they act on the main display). A presentation display (an external
 * screen showing Lumen) keeps Android's choice. While Lumen shows a game on the second screen ([secondScreenShown]),
 * Android's choice could be that screen (the display of Lumen's newest window), so a game from the main display is
 * named the main display.
 */
object GameDisplay {
    /** The display id to launch on, or null for Android's choice. */
    fun launchDisplay(lumenDisplayId: Int, lumenOnPresentationDisplay: Boolean, secondScreenShown: Boolean = false): Int? = when {
        lumenDisplayId == Display.DEFAULT_DISPLAY -> if (secondScreenShown) Display.DEFAULT_DISPLAY else null
        lumenOnPresentationDisplay -> null
        else -> Display.DEFAULT_DISPLAY
    }

    /** Whether the game will be on the main display, where Lumen's accessibility overlays are drawn. */
    fun gameOnMainDisplay(lumenDisplayId: Int, lumenOnPresentationDisplay: Boolean): Boolean =
        lumenDisplayId == Display.DEFAULT_DISPLAY || launchDisplay(lumenDisplayId, lumenOnPresentationDisplay) == Display.DEFAULT_DISPLAY
}
