package dev.odinportal.lumen.privileged

/**
 * The device's "Prevent pressing Home accidentally" (`Settings.System.prevent_press_home_accidentally`): while it is on the
 * the device's input layer hides the first Home press from every app, so Lumen never sees a single press or the start of a
 * hold. Lumen turns it off only while a game it started is in front (and does the same protection itself), then back on.
 *
 * Not a public setting, so an app can't write it; root (PServer) can. The commands are fixed text: no caller value reaches
 * them. Odin Settings broadcasts [CHANGED_ACTION] after it changes the setting, so Lumen does too. PServer captures only
 * the first line of output, so each command ends by echoing the value back.
 */
internal object HomeButtonProtection {
    const val SETTING = "prevent_press_home_accidentally"
    private const val CHANGED_ACTION = "settings.atcion.prevent.press.home.accidentally"

    fun setCommand(on: Boolean): String =
        "settings put system $SETTING ${if (on) 1 else 0}; am broadcast -a $CHANGED_ACTION >/dev/null 2>&1; settings get system $SETTING"

    fun readCommand(): String = "settings get system $SETTING"

    /** The value a reply reads as: true on, false off, null not set or unreadable. */
    fun parse(reply: String?): Boolean? = when (reply?.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }
}
