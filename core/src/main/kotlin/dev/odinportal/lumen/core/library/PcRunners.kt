package dev.odinportal.lumen.core.library

/**
 * Apps that run Windows games (issue 18): a game's "Add to Desktop" shortcut from one of them ([PinnedShortcuts]) is a PC
 * copy of the game, so it joins the game's GameNative, DroidDeck or Moonlight copies ([GameCopies]) and Play with picks
 * the runner. None of them can start one game from another app by a launch intent Lumen could fill in (Winlator wants a
 * .desktop file path, GameHub its own game id), so the shortcut is the only way in. Research: .agent/PC_RUNNERS.md.
 * Performance-spoofing builds that take another app's package name (BannerHub as `com.tencent.ig`) are left out.
 */
object PcRunners {
    private val NAMES = mapOf(
        "com.winlator" to "Winlator",
        "com.winlator.cmod" to "Winlator",
        "com.winlator.vanilla" to "Winlator",
        "banner.hub" to "BannerHub",
        "gamehub.lite" to "GameHub Lite",
        "com.xiaoji.egggame" to "GameHub",
    )

    /** The runner's name for [packageName]; null when it isn't one. */
    fun name(packageName: String): String? = NAMES[packageName]

    /** The runner package [game] is a shortcut of; null for anything else. */
    fun runnerOf(game: GameEntry): String? =
        game.packageName.takeIf { PinnedShortcuts.shortcutId(game.launchExtras) != null && it in NAMES }
}
