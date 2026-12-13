package dev.odinportal.lumen.core.library

/**
 * The player's emulator choices: a default per system ([systems], system id to package) and an override per game
 * ([games], game id to package). Neither is there by default: the first installed emulator plays it. [custom] are the
 * emulator apps the player added to a system (an Eden nightly, a fork) beside the ones Lumen knows. [runners] is a PC
 * game's runner (game id to runner package, [PcRunners]): Play starts its shortcut in that runner without asking.
 */
data class EmulatorChoices(
    val systems: Map<String, String> = emptyMap(),
    val games: Map<String, String> = emptyMap(),
    val custom: List<CustomEmulator> = emptyList(),
    val runners: Map<String, String> = emptyMap(),
) {
    /** [packageName] null: Play asks where again. */
    fun withRunner(gameId: String, packageName: String?): EmulatorChoices =
        copy(runners = if (packageName == null) runners - gameId else runners + (gameId to packageName))

    /** [packageName] null: back to the first installed. */
    fun withSystem(systemId: String, packageName: String?): EmulatorChoices =
        copy(systems = if (packageName == null) systems - systemId else systems + (systemId to packageName))

    /** [packageName] null: back to the system's default. */
    fun withGame(gameId: String, packageName: String?): EmulatorChoices =
        copy(games = if (packageName == null) games - gameId else games + (gameId to packageName))

    /** [packageName] the default for every game of [systemId], [gameId]'s own pick dropped so it follows the default. */
    fun withSystemFromGame(gameId: String, systemId: String, packageName: String): EmulatorChoices =
        withSystem(systemId, packageName).withGame(gameId, null)

    /** [emulator] added to its system; the same app on the same system is replaced (a changed launch style). */
    fun withCustom(emulator: CustomEmulator): EmulatorChoices =
        copy(custom = custom.filterNot { it.systemId == emulator.systemId && it.packageName == emulator.packageName } + emulator)

    /** [emulator] removed, and any choice that named it for that system's ROMs. */
    fun withoutCustom(emulator: CustomEmulator): EmulatorChoices {
        val stays = custom.filterNot { it.systemId == emulator.systemId && it.packageName == emulator.packageName }
        val stillThere = stays.any { it.packageName == emulator.packageName }
        val builtIn = Emulation.systems.any { s -> s.emulators.any { it.packageName == emulator.packageName } }
        return copy(
            custom = stays,
            systems = systems.filterNot { (system, pkg) -> system == emulator.systemId && pkg == emulator.packageName },
            // a game's own pick is dropped when nothing plays it any more: for the same app on another system it stays
            games = if (stillThere || builtIn) games else games.filterValues { it != emulator.packageName },
        )
    }

    companion object {
        /** A map as preference strings, `key=package` (a package name has no `=`; a key may). */
        fun encode(map: Map<String, String>): Set<String> = map.map { (key, pkg) -> "$key=$pkg" }.toSet()

        fun decode(entries: Set<String>?): Map<String, String> = entries.orEmpty().mapNotNull { entry ->
            val split = entry.lastIndexOf('=')
            if (split <= 0 || split == entry.lastIndex) null else entry.substring(0, split) to entry.substring(split + 1)
        }.toMap()

        fun encodeCustom(list: List<CustomEmulator>): Set<String> = list.map(CustomEmulator::encode).toSet()

        fun decodeCustom(entries: Set<String>?): List<CustomEmulator> = entries.orEmpty().mapNotNull(CustomEmulator::decode).sortedWith(compareBy({ it.systemId }, { it.label }))
    }
}
