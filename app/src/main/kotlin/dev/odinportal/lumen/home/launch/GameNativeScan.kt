package dev.odinportal.lumen.home.launch

/**
 * The read of GameNative's library, one [step] per look at its windows (every [LOOK_EVERY_MS]):
 * 1. wait for the library's game cards (stepping Back from a game's page at most [MAX_BACKS] times);
 * 2. read every card on screen, its title and whether it carries GameNative's Installed check, scrolling the list forward
 *    until it ends (GameNative has no Installed tab: the check on each card is what says it), or until the installed
 *    games, listed first by GameNative's default sort, are [PAST_INSTALLED_SCREENS] screens behind;
 * 3. scroll the list back to its top, where the player left it, and finish.
 * Scrolling is the only thing Lumen does in GameNative: it never presses a tab, a card or a button. It gives up at once on
 * a dialog with buttons (sign-in, save conflict, anything: none is ever pressed), when the library goes away mid-read, or
 * after [TIMEOUT_MS]. Pure: the service runs the look and the actions.
 */
class GameNativeScan(private val labels: GameNativeLabels, private val startedAt: Long) {
    /** One look: GameNative is the app in front, and its application windows, top first (the lowest full-screen one is its screen). */
    class Look(val gameNativeInFront: Boolean, val windows: List<Window>, val at: Long)

    class Window(val nodes: List<GnFlat>, val fullScreen: Boolean)

    sealed interface Step {
        data object Wait : Step
        data object Back : Step

        /**
         * [installed]: the titles GameNative marks installed; [notInstalled]: the titles it showed without the mark. Only
         * games seen say anything: a filtered tab leaves the others as they were.
         */
        data class Done(val installed: Set<String>, val notInstalled: Set<String>) : Step
        data class Abort(val reason: String) : Step
    }

    private enum class Phase { OPENING, READING, RESTORING }

    private var phase = Phase.OPENING
    private var backs = 0
    private val installed = LinkedHashSet<String>()
    private val seen = LinkedHashSet<String>()
    private var settleUntil = 0L
    private var lastCount = 0
    private var quietScrolls = 0
    private var listEnded = false
    private var emptySince: Long? = null
    private var backScrolls = 0

    // GameNative lists installed games first unless the player picked another sort: once the installed ones are behind,
    // the rest needn't be read (games not seen keep what Lumen knew)
    private var sawNotInstalled = false
    private var installedAfterNot = false
    private var screensWithoutInstalled = 0
    private var finished: Step? = null

    fun step(look: Look): Step {
        finished?.let { return it }
        if (look.at - startedAt > TIMEOUT_MS) {
            // the read stands when the list was read and only putting it back ran out of time
            return finish(if (phase == Phase.RESTORING) done() else Step.Abort("timed out in ${phase.name.lowercase()}"))
        }
        if (look.at < settleUntil) return Step.Wait
        if (!look.gameNativeInFront) {
            return if (phase == Phase.OPENING) Step.Wait else finish(Step.Abort("GameNative left the front"))
        }
        val main = look.windows.lastOrNull { it.fullScreen } ?: return Step.Wait
        val others = look.windows.filter { it !== main }
        if (others.any { window -> window.nodes.any { it.isClickable } }) return finish(Step.Abort("a dialog is open"))
        // a dialog with nothing to press (GameNative's loading dialog) is waited out
        if (others.isNotEmpty()) return Step.Wait
        return when (phase) {
            Phase.OPENING -> open(main, look.at)
            Phase.READING -> read(main, look.at)
            Phase.RESTORING -> restore(main)
        }
    }

    private fun open(main: Window, at: Long): Step {
        if (GameNativeScreens.libraryCards(main.nodes, labels).isEmpty()) {
            if (GameNativeScreens.isGamePage(main.nodes, labels) && backs < MAX_BACKS) {
                backs++
                settleUntil = at + SETTLE_MS
                return Step.Back
            }
            return Step.Wait
        }
        phase = Phase.READING
        return read(main, at)
    }

    private fun read(main: Window, at: Long): Step {
        val cards = GameNativeScreens.libraryCards(main.nodes, labels)
        if (cards.isEmpty()) {
            // a moment between frames; gone for longer and the library went away (a game's page, a sign-in)
            val since = emptySince ?: at.also { emptySince = it }
            return if (at - since >= EMPTY_WAIT_MS) finish(Step.Abort("the library went away")) else Step.Wait
        }
        emptySince = null
        for (card in cards) {
            if (!seen.add(card.title)) continue
            if (card.installed) {
                installed += card.title
                if (sawNotInstalled) installedAfterNot = true
            } else {
                sawNotInstalled = true
            }
        }
        if (sawNotInstalled) {
            if (cards.none { it.installed }) screensWithoutInstalled++ else screensWithoutInstalled = 0
        }
        if (!installedAfterNot && screensWithoutInstalled >= PAST_INSTALLED_SCREENS) return startRestoring()
        if (seen.size > lastCount) quietScrolls = 0 else quietScrolls++
        lastCount = seen.size
        if (listEnded || quietScrolls >= MAX_QUIET_SCROLLS) return startRestoring()
        val list = GameNativeScreens.cardContainer(main.nodes, labels) ?: return startRestoring()
        if (!list.scrollForward()) listEnded = true
        settleUntil = at + SCROLL_SETTLE_MS
        return Step.Wait
    }

    private fun startRestoring(): Step {
        phase = Phase.RESTORING
        return Step.Wait
    }

    /** Back up the list, a screen per look, until it is at its top. */
    private fun restore(main: Window): Step {
        val list = GameNativeScreens.cardContainer(main.nodes, labels) ?: return finish(done())
        if (backScrolls >= MAX_BACK_SCROLLS || !list.scrollBackward()) return finish(done())
        backScrolls++
        return Step.Wait
    }

    private fun done(): Step = Step.Done(installed.toSet(), (seen - installed).toSet())

    private fun finish(step: Step): Step {
        finished = step
        return step
    }

    companion object {
        const val LOOK_EVERY_MS = 300L
        const val TIMEOUT_MS = 90_000L
        const val SETTLE_MS = 700L
        const val SCROLL_SETTLE_MS = 450L
        const val EMPTY_WAIT_MS = 3_000L
        const val MAX_BACKS = 2
        const val MAX_QUIET_SCROLLS = 3
        const val MAX_BACK_SCROLLS = 200

        /** Screens of only not-installed games, with every installed one before them, that end the read. */
        const val PAST_INSTALLED_SCREENS = 2
    }
}
