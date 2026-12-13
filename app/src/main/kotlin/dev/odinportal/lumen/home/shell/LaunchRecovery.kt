package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource

/** What a failed launch can offer instead of a dead end. */
sealed interface LaunchRecovery {
    /** Another installed emulator can play it: Game options > Play with. */
    data object PlayWith : LaunchRecovery

    /** The app (or the emulator) isn't installed: its store page. */
    data class GetApp(val packageName: String, val name: String) : LaunchRecovery {
        val storeUrl: String get() = "https://play.google.com/store/apps/details?id=$packageName"
    }

    /** Peanuts hasn't added the Switch dump: Peanuts, to add it. */
    data object OpenPeanuts : LaunchRecovery

    /** Lumen can't read Peanuts' folder for the dump's title ID: the folder picker, then the game again. */
    data object ChoosePeanutsFolder : LaunchRecovery

    companion object {
        /** What [fix] offers for a Peanuts launch ([LaunchResult.Failed.peanuts]). */
        fun of(fix: dev.odinportal.lumen.core.launch.PeanutsFix): LaunchRecovery = when (fix) {
            dev.odinportal.lumen.core.launch.PeanutsFix.ADD_GAME -> OpenPeanuts
            dev.odinportal.lumen.core.launch.PeanutsFix.CHOOSE_FOLDER -> ChoosePeanutsFolder
        }

        /**
         * The way out of [game]'s failed launch, or null when there's none: a ROM with no emulator installed gets the
         * system's first emulator's page, one with others installed gets Play with, a missing Android app its page. An
         * unreadable ROM ([romUnreadable]) gets nothing (no emulator would open it).
         */
        fun of(
            game: GameEntry,
            romUnreadable: Boolean,
            installedEmulators: (systemId: String, fileName: String?) -> List<String>,
            hasApp: (String) -> Boolean,
        ): LaunchRecovery? = when (game.source) {
            GameSource.EMULATION -> {
                val system = game.launchExtras[Emulation.EXTRA_SYSTEM]?.let(Emulation::system)
                val fileName = Emulation.fileNameOf(game.launchExtras[Emulation.EXTRA_DOCUMENT_ID])
                val installed = system?.let { installedEmulators(it.id, fileName) }.orEmpty()
                when {
                    romUnreadable || system == null -> null
                    installed.size > 1 -> PlayWith
                    installed.isEmpty() -> system.emulators.firstOrNull { it.opens(fileName) }?.packageName
                        ?.let { GetApp(it, Emulation.emulatorName(it)) }
                    else -> null
                }
            }
            GameSource.ANDROID_NATIVE -> if (game.packageName.isNotEmpty() && !hasApp(game.packageName)) GetApp(game.packageName, game.title) else null
            else -> null
        }
    }
}
