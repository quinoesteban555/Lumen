package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.library.Integrations

/** What the runner's top window has in it, read from its accessibility tree (see [GameScreenWatch]). */
data class WindowScan(
    /** The window covers (nearly) the whole screen; a dialog doesn't. */
    val fullScreen: Boolean,
    val progressBar: Boolean,
    /** A SurfaceView or TextureView fills the screen (a stream, a video). */
    val fullSurface: Boolean,
    /** Visible nodes with text. */
    val texts: Int,
    /** Visible nodes that take clicks (buttons, list items). */
    val clickables: Int,
)

/** What the launch cover should do about the window it sees. */
enum class Look {
    /** The runner is still on its way to the game: the cover stays. */
    LOADING,

    /** The runner waits for the player (a dialog, a choice): the cover goes now. */
    NEEDS_PLAYER,

    /** The game's window is up: once it shows a picture, not a black screen, the cover fades into it. */
    READY,
}

/**
 * How Lumen tells, for one runner, that the game itself is on screen under the launch cover. One rule per launch: rules
 * may remember what they saw. [atMillis] is the uptime of the look.
 */
fun interface RevealRule {
    fun look(scan: WindowScan, atMillis: Long): Look

    /**
     * The share of a frame's samples that must be lit for it to count as a picture once the window is [Look.READY]: high
     * enough that a logo or spinner on black (a runner's splash) is not the game.
     */
    val litShare: Float get() = LIT_SHARE

    /**
     * How long the game's window may stay [Look.READY] without a picture before the cover goes anyway (Selene reveals a
     * silent game about 3 s after its window settles): a game's intro on black, a dark loading screen. Null: never.
     */
    val readyCapMs: Long? get() = READY_CAP_MS

    /** Whether sound starting while the game's window is [Look.READY] reveals it at once. */
    val revealsOnSound: Boolean get() = true

    /**
     * Whether the picture must also move before it counts: a still picture is the runner waiting, not the game (a PC's
     * desktop while Steam starts the game). A still one reveals after [RevealGate.STILL_PICTURES_CAP] looks anyway.
     */
    val needsMotion: Boolean get() = false

    companion object {
        const val LIT_SHARE = 0.08f
        const val READY_CAP_MS = 6_000L
    }
}

object RevealRules {
    /** The rule for the runner that opens [packageName] for a game from [source]. */
    fun forRunner(source: GameSource, packageName: String): RevealRule = when {
        source == GameSource.GAMENATIVE || packageName == Integrations.GAMENATIVE_PACKAGE -> GameNativeReveal()
        source == GameSource.MOONLIGHT -> MoonlightReveal
        else -> WindowUpReveal
    }
}

/** Android games, emulators and DroidDeck: the game's own window on top is the game. */
object WindowUpReveal : RevealRule {
    override fun look(scan: WindowScan, atMillis: Long): Look = Look.READY
}

/**
 * Moonlight: the stream's surface fills the screen. Its StreamView reports itself as a plain View to accessibility (seen
 * on the device, Moonlight 12.2), so a full-screen window with no text and nothing to press is the stream too; until the
 * first picture it is black, which the frame check waits out. A dialog with buttons (pairing, an error) needs the player.
 */
object MoonlightReveal : RevealRule {
    /**
     * Moonlight draws nothing before the stream's first frame and has no splash on its stream view, so any light is the
     * picture: a dark desktop or a night scene would otherwise hold the cover until it gives up (seen on the device: a
     * dark-themed Windows desktop had 6 % of its samples lit).
     */
    override val litShare: Float get() = 0.01f

    /** A stream still black is still connecting: only its picture ends the cover. */
    override val readyCapMs: Long? get() = null

    /**
     * The stream shows the PC's desktop for a few seconds while Steam starts the game (seen on the device with Apollo:
     * about 4 s of the Windows desktop before Detroit's window, Apollo's "App launched" toast sliding in): only a moving
     * picture without a taskbar is the game.
     */
    override val needsMotion: Boolean get() = true

    /**
     * Moonlight opens its audio as the stream connects, before any picture (seen on the device: the cover went while the
     * stream still showed the PC's desktop): sound says nothing about the game here.
     */
    override val revealsOnSound: Boolean get() = false

    override fun look(scan: WindowScan, atMillis: Long): Look = when {
        !scan.fullScreen -> if (scan.clickables > 0 && !scan.progressBar) Look.NEEDS_PLAYER else Look.LOADING
        scan.progressBar -> Look.LOADING
        scan.fullSurface || (scan.texts == 0 && scan.clickables == 0) -> Look.READY
        else -> Look.LOADING
    }
}

/**
 * GameNative opens its library, may show dialogs (signing in to Steam, syncing cloud saves), then its booting splash
 * ("Launching game", a back arrow and little else), then the game in its X server view: one full-screen view with no
 * text. Dialogs with only a progress indicator are on the way; a dialog with buttons and no progress (a save conflict,
 * an error) waits for the player. Its library staying up for [libraryGraceMs] means the launch went nowhere, and the
 * player is left to it.
 */
class GameNativeReveal(private val libraryGraceMs: Long = LIBRARY_GRACE_MS) : RevealRule {
    private var libraryShownAt: Long? = null

    /**
     * GameNative's own screens never reach [Look.READY], so whatever its X server view shows is the game's: a studio logo
     * on black (Cult of the Lamb's intro) is already the game, where the default share kept the cover up through it.
     */
    override val litShare: Float get() = 0.02f

    override fun look(scan: WindowScan, atMillis: Long): Look {
        if (!scan.fullScreen) {
            libraryShownAt = null
            return if (scan.clickables > 0 && !scan.progressBar) Look.NEEDS_PLAYER else Look.LOADING
        }
        if (scan.progressBar) {
            libraryShownAt = null
            return Look.LOADING
        }
        if (scan.texts == 0 && scan.clickables == 0) return Look.READY
        // its booting splash: a title, a line of status and a back arrow, its progress line drawn by hand
        if (scan.clickables <= SPLASH_CLICKABLES) {
            libraryShownAt = null
            return Look.LOADING
        }
        val since = libraryShownAt ?: atMillis.also { libraryShownAt = it }
        return if (atMillis - since >= libraryGraceMs) Look.NEEDS_PLAYER else Look.LOADING
    }

    private companion object {
        const val SPLASH_CLICKABLES = 2

        /** GameNative passes through its library for a moment on the way to a game; this long means it stopped there. */
        const val LIBRARY_GRACE_MS = 8_000L
    }
}

/**
 * Turns one launch's looks, frames and sound into the cover's reveal (Selene's rule: the game's window is up and it is
 * making sound; a silent game once its window shows a picture, or a few seconds after its window settled). Pure: the
 * service feeds it, so it is tested with made-up signals. Main thread only.
 */
class RevealGate(private val rule: RevealRule) {
    enum class Next {
        /** Keep the cover; nothing to look at yet. */
        WAIT,

        /** The game's window is up: a frame decides whether it shows a picture yet. */
        LOOK_AT_FRAME,

        /** The game is on screen (or audible): reveal it. */
        GAME,

        /** The runner waits for the player: reveal it now. */
        PLAYER_NEEDED,
    }

    private var readySince: Long? = null
    private var picturesInARow = 0
    private var stillPictures = 0
    private var quietSeen = false
    private var playing = false

    /**
     * Whether media audio plays on the device now. Android names no app here, so only sound that starts after a quiet
     * moment in this launch counts: the player's own music already playing, or Lumen's launch sound still ringing,
     * never reveals anything.
     */
    fun sound(playing: Boolean) {
        if (!playing) quietSeen = true
        this.playing = playing
    }

    fun look(look: Look, atMillis: Long): Next = when (look) {
        Look.NEEDS_PLAYER -> Next.PLAYER_NEEDED
        Look.LOADING -> {
            readySince = null
            picturesInARow = 0
            Next.WAIT
        }
        Look.READY -> {
            val since = readySince ?: atMillis.also { readySince = it }
            val cap = rule.readyCapMs
            when {
                rule.revealsOnSound && playing && quietSeen -> Next.GAME
                cap != null && atMillis - since >= cap -> Next.GAME
                else -> Next.LOOK_AT_FRAME
            }
        }
    }

    /**
     * [picture] is null when the frame couldn't be looked at; the window being ready then has to do. [moved]: the frame
     * differs from the one before (null: no frame before), for a rule that [RevealRule.needsMotion].
     */
    fun frame(picture: Boolean?, moved: Boolean? = null): Next {
        if (picture == true && rule.needsMotion && moved != true) {
            picturesInARow = 0
            stillPictures++
            return if (stillPictures >= STILL_PICTURES_CAP) Next.GAME else Next.WAIT
        }
        picturesInARow = when (picture) {
            null -> PICTURES_NEEDED
            true -> picturesInARow + 1
            false -> 0
        }
        return if (picturesInARow >= PICTURES_NEEDED) Next.GAME else Next.WAIT
    }

    companion object {
        private const val PICTURES_NEEDED = 2

        /** About 12 s of a still picture (a look every 400 ms): a game's still title screen, shown after all. */
        const val STILL_PICTURES_CAP = 30
    }
}
