package dev.odinportal.lumen.core.launch

import dev.odinportal.lumen.core.library.GameEntry

sealed interface LaunchResult {
    data object Started : LaunchResult
    /**
     * [romUnreadable]: the ROM file is gone or its folder can't be read, so another emulator wouldn't help. [peanuts]: what
     * Peanuts needs first to start a Switch dump ([PeanutsFix]).
     */
    data class Failed(val reason: String, val romUnreadable: Boolean = false, val peanuts: PeanutsFix? = null) : LaunchResult
}

interface GameLauncher {
    fun launch(game: GameEntry): LaunchResult

    /** Brings the game's open task back to the front as it was left (Selene's ReturnToGame), without restarting it. */
    fun resume(game: GameEntry): LaunchResult = launch(game)

    /**
     * Like [resume], but brings task [taskId] (the game's open task) to the front without delivering an intent: a hosted
     * runner such as GameNative starts its launch again on a new launch intent. Falls back to [resume] when it can't.
     */
    fun resumeTask(game: GameEntry, taskId: Int): LaunchResult = resume(game)

    /** [resume] or, with [taskId], [resumeTask]; [quiet]: with no window animation (a picture of Lumen covers the switch). */
    fun resume(game: GameEntry, taskId: Int?, quiet: Boolean): LaunchResult =
        if (taskId != null) resumeTask(game, taskId) else resume(game)
}

/** What Peanuts needs before Lumen can start a Switch dump in it ([dev.odinportal.lumen.core.library.PeanutsTitle]). */
enum class PeanutsFix {
    /** Add the game in Peanuts (its build). */
    ADD_GAME,

    /** Choose Peanuts' folder, where Lumen finds the game's title ID. */
    CHOOSE_FOLDER,
}
