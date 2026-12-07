package dev.odinportal.lumen.home.launch

import android.view.KeyEvent

/**
 * What Home, Guide and the quick panel do with the controller's keys while a game Lumen started is open (D-1, ADR-0020).
 * [GameScreenService] hands it every Home and Guide key, and every key while the panel is open; true means the key is
 * taken (the game never sees it).
 *
 * - Game in front: Home twice or Guide once opens Lumen over the game and pauses it; Home held opens the quick panel
 *   over the running game; one short Home is the system's, sent once the double-press window has passed.
 * - A PC stream (Moonlight) in front: Home twice or Guide opens the quick panel over the stream instead. Moonlight drops
 *   the stream as soon as it leaves the front, so leaving it would end the game (user, 2026-12-07); the panel keeps the
 *   stream up, and in it Guide only closes it.
 * - Lumen over the paused game: the next Home or Guide goes back to the game.
 * - Panel open: it takes every key but the system's own (volume, power, recents). B closes it, Home closes it, Guide
 *   goes to Lumen. A key that was already down when the panel opened keeps going to the game, its up included, so the
 *   game never sees a button stuck down.
 *
 * Main thread. Key codes, not [KeyEvent]s, so it runs in plain unit tests.
 */
internal class GameKeys(private val clock: () -> Long, private val host: Host) {
    enum class Front { GAME, LUMEN, OTHER }

    interface Host {
        /** A game Lumen started is open. */
        fun hasGame(): Boolean
        fun isPaused(): Boolean
        fun front(): Front

        /** Selene's GoHomeFromGuide: Lumen comes forward over the game, which pauses. */
        fun enterLumen()

        /** Back to the paused game (the shell's Resume). */
        fun requestResume()

        /** The player's single Home, for the system. */
        fun sendSystemHome()

        /** Shows the quick panel; false when it can't be shown now (a loading screen is up, say). */
        fun openPanel(): Boolean

        /** The game is a stream that ends when it leaves the front (Moonlight): it stays in front, under the panel. */
        fun isStream(): Boolean = false

        /** Calls [tick] after [delayMillis], replacing any earlier call still waiting. */
        fun schedule(delayMillis: Long)
        fun cancelSchedule()
    }

    /** The open quick panel. */
    interface Panel {
        /** A controller key for the panel ([KeyEvent.ACTION_DOWN] or [KeyEvent.ACTION_UP]). */
        fun onKey(keyCode: Int, action: Int, repeatCount: Int)

        /** Volume went to the system: the panel reads it again. */
        fun systemKeyPassed()

        /**
         * Removes the panel: a short fade, or at once when [immediately] (Lumen's guide fade pictures the screen next).
         * It calls [panelClosed] as soon as it no longer takes keys.
         */
        fun close(immediately: Boolean = false)
    }

    private val home = DoubleHomeDetector(clock)

    /** Key codes whose down was taken: their repeats and up are taken too. */
    private val takenKeys = mutableSetOf<Int>()
    private var enteredLumenAt = 0L

    /** The open quick panel; it gets keys first. */
    var panel: Panel? = null
        private set

    val panelOpen: Boolean get() = panel != null

    fun onKey(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        panel?.let { return panelKey(it, keyCode, action, repeatCount) }
        if (keyCode == KeyEvent.KEYCODE_HOME || keyCode == KeyEvent.KEYCODE_BUTTON_MODE) return pauseKey(keyCode, action, repeatCount)
        // the rest of a press the panel took before it closed: the game never gets half of it
        if (keyCode in takenKeys) {
            if (action == KeyEvent.ACTION_UP) takenKeys.remove(keyCode)
            return true
        }
        return false
    }

    /** Called back after [Host.schedule]: a lone Home goes to the system, a held one opens the panel. */
    fun tick() {
        if (home.expire()) {
            host.sendSystemHome()
            return
        }
        val toHold = home.millisToHold() ?: return
        if (toHold > 0L) {
            host.schedule(toHold)
            return
        }
        if (!home.holdExpired()) return
        val canOpen = host.hasGame() && !host.isPaused() && host.front() == Front.GAME
        if (!canOpen || !host.openPanel()) host.sendSystemHome()
    }

    /** The panel is up: it takes keys from now on. */
    fun panelOpened(open: Panel) {
        panel = open
    }

    /** The panel no longer takes keys (closed, or removed because the game left the front). */
    fun panelClosed(closed: Panel) {
        if (panel === closed) panel = null
    }

    /** The panel's Home, or Guide while it is open: Lumen over the paused game. */
    fun goToLumen() {
        panel?.close(immediately = true)
        enterLumen()
    }

    /** The game Lumen started is no longer open: a single Home still waiting is the player's and is never swallowed. */
    fun gameGone() {
        panel?.close()
        host.cancelSchedule()
        if (home.cancel()) host.sendSystemHome()
    }

    private fun panelKey(open: Panel, keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (action == KeyEvent.ACTION_UP) {
            if (!takenKeys.remove(keyCode)) return false
            if (keyCode != KeyEvent.KEYCODE_HOME && keyCode != KeyEvent.KEYCODE_BUTTON_MODE) open.onKey(keyCode, action, 0)
            return true
        }
        if (action != KeyEvent.ACTION_DOWN) return false
        if (keyCode in SYSTEM_KEYS) {
            if (keyCode == KeyEvent.KEYCODE_APP_SWITCH) open.close() else open.systemKeyPassed()
            return false
        }
        if (repeatCount > 0) {
            if (keyCode !in takenKeys) return false
            if (keyCode != KeyEvent.KEYCODE_HOME && keyCode != KeyEvent.KEYCODE_BUTTON_MODE) open.onKey(keyCode, action, repeatCount)
            return true
        }
        takenKeys += keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_HOME -> open.close()
            KeyEvent.KEYCODE_BUTTON_MODE -> if (host.isStream()) open.close() else goToLumen()
            else -> open.onKey(keyCode, action, 0)
        }
        return true
    }

    /**
     * Which app is in front when the key comes decides: the game Lumen started (Home twice or Guide pauses it, Home held
     * opens the panel), Lumen over the paused game (the next press goes back), or anything else (the key is the system's).
     */
    private fun pauseKey(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (action == KeyEvent.ACTION_UP) {
            val taken = takenKeys.remove(keyCode)
            if (keyCode == KeyEvent.KEYCODE_HOME && home.release()) {
                // held past the double-press window, not long enough to be a hold: the system's Home
                host.cancelSchedule()
                host.sendSystemHome()
            }
            return taken
        }
        if (action != KeyEvent.ACTION_DOWN) return false
        if (repeatCount > 0) return keyCode in takenKeys
        if (!host.hasGame()) return false
        val now = clock()
        val front = host.front()
        val taken = when {
            // the rest of the press that just opened Lumen (the Odin may send Home and Guide together)
            enteredLumenAt != 0L && now - enteredLumenAt < ENTER_GUARD_MS -> true
            host.isPaused() && (front == Front.LUMEN || front == Front.GAME) -> {
                host.requestResume()
                true
            }
            front != Front.GAME -> false
            keyCode == KeyEvent.KEYCODE_BUTTON_MODE -> {
                pauseOrPanel()
                true
            }
            home.press() == DoubleHomeDetector.Press.FIRST -> {
                host.schedule(DoubleHomeDetector.WINDOW_MILLIS)
                true
            }
            else -> {
                pauseOrPanel()
                true
            }
        }
        if (taken) takenKeys += keyCode
        return taken
    }

    /** Home twice or Guide: Lumen over the paused game, or for a stream the panel over it (Lumen only if it can't show). */
    private fun pauseOrPanel() {
        if (host.isStream()) {
            host.cancelSchedule()
            home.reset()
            enteredLumenAt = clock()
            if (host.openPanel()) return
        }
        enterLumen()
    }

    private fun enterLumen() {
        host.cancelSchedule()
        home.reset()
        enteredLumenAt = clock()
        host.enterLumen()
    }

    companion object {
        /** Presses this soon after Lumen was opened belong to the same press. */
        const val ENTER_GUARD_MS = 300L

        /** Keys the panel leaves to the system: volume and power work as always; recents closes the panel. */
        val SYSTEM_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_SLEEP,
            KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_APP_SWITCH,
        )
    }
}
