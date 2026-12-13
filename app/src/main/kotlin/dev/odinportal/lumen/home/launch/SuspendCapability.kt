package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.privileged.PackageRunState

/** Why a game can't be kept suspended in the background (multi-slot Quick Resume). */
enum class NoSuspendReason {
    /** A live remote stream (Moonlight): freezing the client only stalls it; the PC keeps running and the stream times out. */
    STREAM,

    /** Its play runs in native child processes (GameNative's Wine/Box64): the shell freeze reaches only the one app process. */
    NATIVE_CHILDREN,
}

/** Whether a game can be kept frozen in the background. */
sealed interface Suspendable {
    data object Yes : Suspendable
    data class No(val reason: NoSuspendReason) : Suspendable

    val canSuspend: Boolean get() = this is Yes
}

/**
 * Whether a game can be kept suspended in the background so another can run in front (multi-slot Quick Resume, roadmap
 * step 1). The shell path (`am freeze --sticky <pid>`, ADR-0019) freezes a single Android app process: a game that plays
 * through native child processes or a live remote stream can't be truly suspended that way, so Lumen must not promise it.
 * [runState], when a privileged look has one, confirms the static source rule: a seen native child means no true suspend.
 */
object SuspendCapability {
    /**
     * [nativeChildFreeze] is true when the active privileged backend freezes a game's whole process subtree (the PServer
     * root cgroup freezer, ADR-0021), not just its one Android process: then GameNative's native children are stopped too
     * and such a game can be kept suspended. Without it, native children keep running and the game can't be truly suspended.
     */
    fun of(source: GameSource, runState: PackageRunState? = null, nativeChildFreeze: Boolean = false): Suspendable = when (source) {
        GameSource.MOONLIGHT -> Suspendable.No(NoSuspendReason.STREAM)
        GameSource.GAMENATIVE -> if (nativeChildFreeze) Suspendable.Yes else Suspendable.No(NoSuspendReason.NATIVE_CHILDREN)
        GameSource.ANDROID_NATIVE, GameSource.EMULATION, GameSource.DROIDDECK ->
            if (runState?.hasChildProcess == true && !nativeChildFreeze) Suspendable.No(NoSuspendReason.NATIVE_CHILDREN) else Suspendable.Yes
    }

    fun canSuspend(source: GameSource, runState: PackageRunState? = null, nativeChildFreeze: Boolean = false): Boolean =
        of(source, runState, nativeChildFreeze).canSuspend
}
