package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations
import dev.odinportal.lumen.privileged.PackageRunState

/**
 * How Lumen tells that the game it started has ended when the game quit by itself (its own Quit, RetroArch closing the
 * content, GameNative finishing back to Lumen). Android tells an app nothing when another app finishes its activity, so:
 * - with a privileged backend, what the shell uid sees of the game's task and processes decides ([privileged]);
 * - without one, Lumen coming to the front on its own straight from the game, with no Home, Guide or launcher press
 *   behind it, means the game closed ([selfExit]).
 */
object GameExit {
    /**
     * Runners whose games run inside the runner's own app: GameNative keeps its process (a foreground service) and its
     * task (its library) after a game ends, so only the game's own processes (Wine, Box64) tell that the game runs.
     */
    fun isHosted(source: GameSource, packageName: String): Boolean =
        source == GameSource.GAMENATIVE || packageName == Integrations.GAMENATIVE_PACKAGE

    /**
     * Whether the game is open by what the shell uid sees; null when that can't tell.
     * - No task with a live activity: it ended (quit, crashed, swiped from recents, force-stopped). An app's process may
     *   stay cached after it quits, so a process alone doesn't count.
     * - An ordinary game: open while a process of it runs (a task whose process was killed in the background is gone).
     * - A hosted game (GameNative): open while a process other than GameNative's own runs under its uid. Without one,
     *   GameNative is back on its library, which counts as ended only once the game was [seenPlaying]. Before that it is
     *   on its way to the game (signing in, syncing saves, its boot screen) and open: GameNative finishes its activity
     *   when a game it was sent ends, so its task still being there means the launch is still going, whatever brought
     *   Lumen forward meanwhile. (The caller confirms "back on its library" over a few seconds:
     *   GameNative's processes can all be gone for a moment between its steps.)
     */
    fun privileged(state: PackageRunState, hosted: Boolean, seenPlaying: Boolean): Boolean = when {
        !state.hasTask -> false
        !hosted -> state.hasAppProcess || state.hasChildProcess
        state.hasChildProcess -> true
        else -> !seenPlaying
    }

    /**
     * Whether a game found ended right after its launch failed to start ("Couldn't start"), rather than ended: only on
     * proof that the app itself went away. That is a privileged look seeing no task of it ([state]), or Android's
     * evidence ([evidence] false: a force stop, its activity dying on screen). A runner still open (GameNative on its
     * library, a game's process gone behind a task that stays) is a game that ended, never a launch that failed; and
     * Lumen's own inference (it came to the front) proves nothing about the app.
     */
    fun failedToStart(state: PackageRunState?, evidence: Boolean?): Boolean = state?.hasTask == false || evidence == false

    /**
     * Whether a launch that ended (with proof the app went, [failedToStart]) ended before the game really started: within
     * [QUICK_EXIT_MILLIS] of the launch, or with Lumen back by itself while the loading screen still hid it
     * ([beforeShown]: GameNative failing to set up its runtime 12 s in, user 2026-12-06, was missed by the time alone).
     */
    fun endedBeforeStart(elapsedMillis: Long, beforeShown: Boolean): Boolean =
        beforeShown || elapsedMillis in 0 until QUICK_EXIT_MILLIS

    /** The notice for a launch that ended before the game started: who closed it and what to try, where Lumen knows. */
    fun closedEarlyHint(source: GameSource, packageName: String): String = when {
        isHosted(source, packageName) -> "GameNative closed it"
        source == GameSource.MOONLIGHT -> "Moonlight closed it"
        source == GameSource.EMULATION -> "The emulator closed it"
        else -> "Closed before it started"
    }

    /** A game gone this soon after its launch didn't start properly (a crash, a failed core). */
    const val QUICK_EXIT_MILLIS = 8_000L

    /**
     * Lumen is in front again and nothing the player did brought it there, so the game closed itself:
     * - [paused]: double-Home or Guide opened Lumen over the game;
     * - [awayInGame]: Lumen left the front for this game (a launch or Resume), not for Settings or another app;
     * - [broughtBack]: an intent brought Lumen forward (Home with Lumen as the home app, Lumen's icon, the Guide fade);
     * - [departure]: what the accessibility service saw (null when it is off). A single Home it sent to the system, or
     *   another app in front after the game (recents, the system launcher, a notification's app), means the player left.
     * Without the service, recents straight back to Lumen looks the same as the game quitting; Resume then uses the
     * resume intent, which only brings the game's task back if it was still open.
     */
    fun selfExit(paused: Boolean, awayInGame: Boolean, broughtBack: Boolean, departure: GameDeparture?): Boolean = when {
        paused || !awayInGame || broughtBack -> false
        departure == null -> true
        departure.homeSent -> false
        else -> departure.leftTo != LeftTo.OTHER
    }

    /**
     * Whether the game is still open on Lumen's return: a privileged look first, then a self-exit, then Android's own
     * evidence (a force stop, a death on screen; null without usage access, where only a paused game is known open).
     */
    fun stillOpen(privileged: Boolean?, selfExit: Boolean, evidence: Boolean?, paused: Boolean): Boolean = when {
        privileged != null -> privileged
        selfExit -> false
        else -> evidence ?: paused
    }
}
