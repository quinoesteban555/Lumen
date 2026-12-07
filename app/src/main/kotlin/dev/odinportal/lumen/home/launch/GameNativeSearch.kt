package dev.odinportal.lumen.home.launch

/**
 * Lumen sent the player to GameNative to install a game: once GameNative's library is up, press its Search button and
 * type the game's title into the search field, so the player lands on the game without pasting it, then the keyboard's
 * search key, on which GameNative puts its keyboard away so the result shows. One [step] per look
 * (every [LOOK_EVERY_MS]). A game's page left open is stepped Back from at most [MAX_BACKS] times. The Search button is
 * the only thing pressed, once; nothing is pressed on a dialog (the search gives up). The title stays on the clipboard
 * either way. Pure: the service runs the look and the Back.
 */
class GameNativeSearch(title: String, private val labels: GameNativeLabels, private val startedAt: Long) {
    sealed interface Step {
        data object Wait : Step
        data object Back : Step
        data class Done(val typed: Boolean, val reason: String) : Step
    }

    /** What is typed: the title without trademark signs, which GameNative's names often leave out. */
    val query: String = title.replace(MARKS, "").replace(Regex("\\s+"), " ").trim()

    private var sawFront = false
    private var pressed = false
    private var backs = 0
    private var settleUntil = 0L
    private var finished: Step? = null

    fun step(look: GameNativeScan.Look): Step {
        finished?.let { return it }
        if (query.isEmpty()) return finish(Step.Done(false, "no title"))
        if (look.at - startedAt > TIMEOUT_MS) return finish(Step.Done(false, "timed out"))
        if (look.at < settleUntil) return Step.Wait
        if (!look.gameNativeInFront) return if (sawFront) finish(Step.Done(false, "GameNative left the front")) else Step.Wait
        sawFront = true
        val main = look.windows.lastOrNull { it.fullScreen } ?: return Step.Wait
        val others = look.windows.filter { it !== main }
        if (others.any { window -> window.nodes.any { it.node.isClickable } }) return finish(Step.Done(false, "a dialog is open"))
        if (others.isNotEmpty()) return Step.Wait

        main.nodes.firstOrNull { it.node.isEditable }?.let { field ->
            val typed = field.node.setText(query)
            if (typed) field.node.imeEnter()
            return finish(Step.Done(typed, "typed"))
        }
        if (GameNativeScreens.isGamePage(main.nodes, labels)) {
            if (backs >= MAX_BACKS) return finish(Step.Done(false, "stayed on a game's page"))
            backs++
            settleUntil = look.at + SETTLE_MS
            return Step.Back
        }
        if (!pressed) {
            val button = searchButton(main.nodes)
            if (button != null && button.click()) {
                pressed = true
                settleUntil = look.at + SETTLE_MS
            }
        }
        return Step.Wait
    }

    /** The clickable node carrying GameNative's "Search" label, on itself or on its icon. */
    private fun searchButton(nodes: List<GnFlat>): GnNode? {
        val labelled = nodes.firstOrNull { GameNativeLabels.label(it.node.description) in labels.search } ?: return null
        var at: GnFlat? = labelled
        while (at != null && !at.node.isClickable) at = at.parent
        return at?.node
    }

    private fun finish(step: Step): Step {
        finished = step
        return step
    }

    companion object {
        const val LOOK_EVERY_MS = 250L
        const val SETTLE_MS = 600L
        const val TIMEOUT_MS = 10_000L
        const val MAX_BACKS = 2
        private val MARKS = Regex("[™®©]")
    }
}
