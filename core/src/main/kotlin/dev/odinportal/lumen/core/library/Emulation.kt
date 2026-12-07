package dev.odinportal.lumen.core.library

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * How Lumen starts a game in an emulator: launch shapes from ES-DE's MIT-licensed `es_find_rules.xml` /
 * `es_systems.xml` (docs/INTEGRATIONS.md 3.8). [SAF] emulators get the ROM's document URI with a read grant; RetroArch
 * needs the file's path on storage and the core to use.
 */
sealed interface EmulatorLaunch {
    val packageName: String

    /** The file types it opens, lower case without the dot; null: every type its system lists. */
    val extensions: Set<String>? get() = null

    /** Whether it opens [fileName] (null: a file not known, any). */
    fun opens(fileName: String?): Boolean {
        val types = extensions ?: return true
        val type = fileName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
        return type in types
    }

    /** RetroArch's `RetroActivityFuture` with `ROM`, `LIBRETRO` (the core) and `CONFIGFILE`. */
    data class RetroArch(override val packageName: String, val core: String) : EmulatorLaunch

    /** An activity given the ROM as a SAF document URI: as the intent's data ([extra] null) or in a string extra. */
    data class Saf(
        override val packageName: String,
        val activity: String,
        val action: String = Intent.ACTION_VIEW,
        val extra: String? = null,
        val categories: List<String> = emptyList(),
        val clearTask: Boolean = false,
        override val extensions: Set<String>? = null,
    ) : EmulatorLaunch

    /**
     * An activity given the ROM's path on storage in a string extra (Banana Native's frontend launch: `-e game <path>`;
     * ES-DE's `%ROM%`), in a fresh task with [clearTask] (Winlator, as ES-DE starts it).
     */
    data class Path(
        override val packageName: String,
        val activity: String,
        val extra: String,
        override val extensions: Set<String>? = null,
        val clearTask: Boolean = false,
    ) : EmulatorLaunch
}

/** A console the ROMs folder can hold: its ES-DE folder names, file types and the emulators that play it, best first. */
data class EmuSystem(
    val id: String,
    val name: String,
    val folders: Set<String>,
    val extensions: Set<String>,
    val emulators: List<EmulatorLaunch>,
    /** IGDB's platform slugs for it (`igdb.com/platforms/<slug>`): art is looked up only among games on them. */
    val igdbPlatforms: Set<String> = emptySet(),
)

object Emulation {
    private val RETROARCH_PACKAGES = listOf("com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32")
    private const val RETROARCH_ACTIVITY = "com.retroarch.browser.retroactivity.RetroActivityFuture"

    private fun retroArch(core: String) = RETROARCH_PACKAGES.map { EmulatorLaunch.RetroArch(it, core) }

    private val PPSSPP = listOf("org.ppsspp.ppsspp", "org.ppsspp.ppssppgold").map { EmulatorLaunch.Saf(it, "org.ppsspp.ppsspp.PpssppActivity") }
    private val DOLPHIN = listOf("org.dolphinemu.dolphinemu", "org.mm.jr").map {
        EmulatorLaunch.Saf(it, "org.dolphinemu.dolphinemu.ui.main.TvMainActivity", Intent.ACTION_MAIN, "AutoStartFile", listOf("android.intent.category.LEANBACK_LAUNCHER"))
    }
    private val DUCKSTATION = EmulatorLaunch.Saf("com.github.stenzek.duckstation", "com.github.stenzek.duckstation.EmulationActivity", Intent.ACTION_MAIN, "bootPath", clearTask = true)
    private val NETHERSX2 = EmulatorLaunch.Saf("xyz.aethersx2.android", "xyz.aethersx2.android.EmulationActivity", Intent.ACTION_MAIN, "bootPath", clearTask = true)
    // ARMSX2 takes the disc image as the intent's data, as ES-DE launches it
    private val ARMSX2 = EmulatorLaunch.Saf("com.armsx2", "com.armsx2.MainActivity")
    private val MELONDS = EmulatorLaunch.Saf("me.magnum.melonds", "me.magnum.melonds.ui.emulator.EmulatorActivity", "me.magnum.melonds.LAUNCH_ROM", "uri")
    // melonDS DualDS (a melonDS fork under its own package): melonDS's activity, with the action the fork declares
    private val MELONDS_DUALDS = EmulatorLaunch.Saf("me.magnum.melondualds", "me.magnum.melonds.ui.emulator.EmulatorActivity", "me.magnum.melondualds.LAUNCH_ROM", "uri")
    private val FLYCAST = EmulatorLaunch.Saf("com.flycast.emulator", "com.flycast.emulator.MainActivity")
    private val AZAHAR = EmulatorLaunch.Saf("org.azahar_emu.azahar", "org.citra.citra_emu.activities.EmulationActivity")
    // XenDroid+ (the fork) first, as ES-DE lists it; both take the disc image as the intent's data
    private val XENDROID = listOf("xendroid.compose.fork", "xendroid.compose").map { EmulatorLaunch.Saf(it, "xendroid.compose.EmulatorHostActivity") }
    // Xenra plays both Xboxes: the disc image as the intent's data, on its launcher
    private val XENRA = listOf("Ali.Xanite.green", "Ali.Xanite").map { EmulatorLaunch.Saf(it, "Ali.Xanite.LauncherActivity") }
    // aX360e takes the disc image's document in the extra game_uri, with its own action
    private val AX360E = listOf("aenu.ax360e", "aenu.ax360e.free").map {
        EmulatorLaunch.Saf(it, "aenu.ax360e.EmulatorActivity", "aenu.intent.action.AX360E", "game_uri")
    }
    // the original Xbox: hakuX and X1 BOX take the disc image as the intent's data, on their launchers
    private val XBOX = listOf(
        EmulatorLaunch.Saf("com.rfandango.haku_x", "com.rfandango.haku_x.LauncherActivity"),
        EmulatorLaunch.Saf("com.izzy2lost.x1box", "com.izzy2lost.x1box.LauncherActivity"),
    ) + XENRA
    // Winlator Cmod and its builds: a .desktop shortcut Winlator made (it names the container) opens by its file path
    private val WINLATOR = listOf("com.winlator.cmod", "com.winlator.vanilla", "com.ludashi.benchmark").map {
        EmulatorLaunch.Path(it, "com.winlator.cmod.XServerDisplayActivity", "shortcut_path", clearTask = true)
    }
    private val CEMU = listOf("info.cemu.cemu", "info.cemu.Cemu").map { EmulatorLaunch.Saf(it, "$it.emulation.EmulationActivity") }
    // aPS3e opens an ISO by its document; ARMSX3 and EmuCoreC by its path
    private val PS3 = listOf("aenu.aps3e.premium", "aenu.aps3e").map {
        EmulatorLaunch.Saf(it, "aenu.aps3e.EmulatorActivity", "aenu.intent.action.APS3E", "iso_uri")
    } + listOf(
        EmulatorLaunch.Path("com.armsx3", "com.armsx2.Main", "path"),
        EmulatorLaunch.Path("com.sbro.emucorec", "com.sbro.emucorec.core.ps3.Emulator", "gamePath"),
    )

    // Switch games as native ports (android/FRONTENDS.md, peanuts/docs/LAUNCHERS.md): the exported `<package>.Launch` alias
    // takes the `.nup` (or Peanuts' `.nutshell` entry) by its path in the extra `game`; Peanuts reads both, Banana only `.nup`
    private const val PEANUTS_NATIVE = "dev.nxnative.android.peanuts"
    private const val BANANA_NATIVE = "dev.bananative.android"
    private val NATIVE_SWITCH = listOf(
        EmulatorLaunch.Path(PEANUTS_NATIVE, "$PEANUTS_NATIVE.Launch", "game", setOf("nup", "nutshell", "nsp")),
        EmulatorLaunch.Path(BANANA_NATIVE, "$BANANA_NATIVE.Launch", "game", setOf("nup", "nsp")),
    )

    // Eden and its Eden Duo fork (Eden's docs/user/ThirdParty.md, ES-DE's rule): the yuzu activity, given the game's
    // document with the action ES-DE uses; they play dumps, not the native ports' .nup
    private const val EDEN = "dev.eden.eden_emulator"
    private const val EDEN_DUO = "dev.igawa6.edenduo"
    // then Eden's other builds ES-DE knows (legacy, nightly: not the ones under Genshin Impact's package name, which would
    // make the real game an emulator), Kenji-NX and Skyline, all for dumps
    private val EDEN_FAMILY = listOf(EDEN, EDEN_DUO, "dev.legacy.eden_emulator", "$EDEN.nightly", "dev.legacy.eden_emulator.nightly").map {
        EmulatorLaunch.Saf(it, "org.yuzu.yuzu_emu.activities.EmulationActivity", "android.nfc.action.TECH_DISCOVERED", extensions = setOf("nsp", "xci"))
    } + listOf(
        EmulatorLaunch.Saf("org.kenjinx.android", "org.kenjinx.android.MainActivity", "org.kenjinx.android.LAUNCH_GAME", "bootPath", extensions = setOf("nsp", "xci")),
        EmulatorLaunch.Saf("skyline.emu", "emu.skyline.EmulationActivity", extensions = setOf("nsp", "xci")),
    )

    val systems: List<EmuSystem> = listOf(
        EmuSystem("nes", "NES", setOf("nes", "famicom"), setOf("nes", "fds", "unf", "unif"), retroArch("fceumm"), setOf("nes")),
        EmuSystem("snes", "SNES", setOf("snes", "sfc", "superfamicom"), setOf("sfc", "smc", "swc", "fig", "bs"), retroArch("snes9x"), setOf("snes")),
        EmuSystem("n64", "Nintendo 64", setOf("n64"), setOf("n64", "z64", "v64"), retroArch("mupen64plus_next_gles3"), setOf("n64")),
        EmuSystem("gb", "Game Boy", setOf("gb"), setOf("gb"), retroArch("gambatte"), setOf("gb")),
        EmuSystem("gbc", "Game Boy Color", setOf("gbc"), setOf("gbc"), retroArch("gambatte"), setOf("gbc")),
        EmuSystem("gba", "Game Boy Advance", setOf("gba"), setOf("gba"), retroArch("mgba"), setOf("gba")),
        EmuSystem("nds", "Nintendo DS", setOf("nds"), setOf("nds"), listOf(MELONDS, MELONDS_DUALDS) + retroArch("melondsds"), setOf("nds")),
        // a dump plays in Eden first, a native port's .nup only in Peanuts or Banana ([EmulatorLaunch.extensions])
        EmuSystem("switch", "Nintendo Switch", setOf("switch", "nx", "banananative", "peanutsnative"), setOf("nup", "nutshell", "nsp", "xci"), EDEN_FAMILY + NATIVE_SWITCH, setOf("switch", "switch-2")),
        EmuSystem("n3ds", "Nintendo 3DS", setOf("n3ds", "3ds"), setOf("3ds", "cci", "cxi", "3dsx", "app"), listOf(AZAHAR), setOf("3ds")),
        EmuSystem("gc", "GameCube", setOf("gc", "gamecube"), setOf("iso", "gcm", "gcz", "rvz", "ciso"), DOLPHIN, setOf("ngc")),
        EmuSystem("wii", "Wii", setOf("wii"), setOf("iso", "wbfs", "wad", "rvz"), DOLPHIN, setOf("wii")),
        EmuSystem("psx", "PlayStation", setOf("psx", "ps1", "playstation"), setOf("chd", "cue", "pbp", "m3u", "ccd", "iso", "img"), listOf(DUCKSTATION) + retroArch("swanstation"), setOf("ps")),
        EmuSystem("ps2", "PlayStation 2", setOf("ps2"), setOf("chd", "iso", "cso", "gz"), listOf(NETHERSX2, ARMSX2), setOf("ps2")),
        // disc images only: an unpacked game's folder isn't one file to list
        EmuSystem("ps3", "PlayStation 3", setOf("ps3"), setOf("iso"), PS3, setOf("ps3")),
        EmuSystem("wiiu", "Wii U", setOf("wiiu"), setOf("wua", "wud", "wux", "wuhb", "rpx"), CEMU, setOf("wiiu")),
        // disc images only: an unpacked game's .xex files (one per mode or mod) would each show as a game
        EmuSystem("xbox360", "Xbox 360", setOf("xbox360"), setOf("iso", "zar"), XENDROID + AX360E + XENRA, setOf("xbox360")),
        EmuSystem("xbox", "Xbox", setOf("xbox"), setOf("iso", "xiso"), XBOX, setOf("xbox")),
        EmuSystem("psp", "PSP", setOf("psp"), setOf("iso", "cso", "pbp", "chd"), PPSSPP + retroArch("ppsspp"), setOf("psp")),
        EmuSystem("megadrive", "Mega Drive", setOf("megadrive", "genesis"), setOf("md", "gen", "smd", "bin"), retroArch("genesis_plus_gx"), setOf("genesis-slash-megadrive")),
        EmuSystem("mastersystem", "Master System", setOf("mastersystem", "sms"), setOf("sms"), retroArch("genesis_plus_gx"), setOf("sms")),
        EmuSystem("gamegear", "Game Gear", setOf("gamegear", "gg"), setOf("gg"), retroArch("genesis_plus_gx"), setOf("gamegear")),
        EmuSystem("segacd", "Sega CD", setOf("segacd", "megacd"), setOf("chd", "cue"), retroArch("genesis_plus_gx"), setOf("sega-cd")),
        EmuSystem("dreamcast", "Dreamcast", setOf("dreamcast", "dc"), setOf("chd", "cdi", "gdi"), listOf(FLYCAST) + retroArch("flycast"), setOf("dc")),
        EmuSystem("pcengine", "PC Engine", setOf("pcengine", "tg16", "turbografx16"), setOf("pce", "chd", "cue"), retroArch("mednafen_pce_fast"), setOf("turbografx16--1")),
        EmuSystem("atari2600", "Atari 2600", setOf("atari2600"), setOf("a26", "bin"), retroArch("stella"), setOf("atari2600")),
        EmuSystem("arcade", "Arcade", setOf("arcade", "fbneo", "mame"), setOf("zip", "7z"), retroArch("fbneo"), setOf("arcade")),
        EmuSystem("ngp", "Neo Geo Pocket", setOf("ngp", "ngpc"), setOf("ngp", "ngc"), retroArch("mednafen_ngp"), setOf("neo-geo-pocket", "neo-geo-pocket-color")),
        EmuSystem("wonderswan", "WonderSwan", setOf("wonderswan", "wonderswancolor", "ws", "wsc"), setOf("ws", "wsc"), retroArch("mednafen_wswan"), setOf("wonderswan", "wonderswan-color")),
        EmuSystem("windows", "Windows", setOf("windows"), setOf("desktop"), WINLATOR, setOf("win")),
    )

    private val byFolder: Map<String, EmuSystem> = systems.flatMap { s -> s.folders.map { it to s } }.toMap()

    /** Emulator apps: games run in them, they aren't games themselves (kept out of the Android tab). */
    val emulatorPackages: Set<String> = systems.flatMap { s -> s.emulators.map { it.packageName } }.toSet() + PENDING_EMULATORS

    /**
     * Emulators Lumen can't start a game in yet, kept out of the Android tab all the same: Vita3K's builds and EmuCoreV
     * (ES-DE boots an installed Vita game by the title id in a `.psvita` file, not by a ROM).
     */
    private val PENDING_EMULATORS: Set<String>
        get() = setOf("org.vita3k.emulator", "org.vita3k.emulator.ikhoeyZX", "org.vita3kplus.emulator", "com.sbro.emucorev")

    fun system(id: String): EmuSystem? = systems.firstOrNull { it.id == id }

    /** For a ROM ([source] EMULATION), the IGDB platforms its art must come from; null for any other game. */
    fun igdbPlatformsFor(source: String, launchExtras: Map<String, String>): Set<String>? {
        if (source != GameSource.EMULATION.name) return null
        return launchExtras[EXTRA_SYSTEM]?.let(::system)?.igdbPlatforms?.takeIf { it.isNotEmpty() }
    }

    /** The system an ES-DE style folder name (`nes`, `snes`, `psx`...) stands for. */
    fun systemForFolder(name: String): EmuSystem? = byFolder[name.lowercase()]

    /** Whether [fileName] is a game file for [system] (`.m3u` playlists over the discs they list are kept, the discs too). */
    fun isGameFile(system: EmuSystem, fileName: String): Boolean =
        !fileName.startsWith('.') && fileName.substringAfterLast('.', "").lowercase() in system.extensions

    /** A ROM's name without its tags and type: `Nova the Squirrel (USA) [!].nes` is `Nova the Squirrel`. */
    fun titleOf(fileName: String): String {
        val base = fileName.substringBeforeLast('.')
        val cleaned = base.replace(Regex("\\s*[\\[(][^\\])]*[\\])]"), "").replace('_', ' ')
            // a Switch title id outside brackets (`Cuphead__0100A5C00D162000`)
            .replace(Regex("\\b01[0-9A-Fa-f]{14}\\b"), "")
            .replace(Regex("\\s{2,}"), " ").trim()
        return cleaned.ifEmpty { base }
    }

    /** The first emulator for [system] that's installed, or null. */
    fun installedEmulator(system: EmuSystem, packageManager: PackageManager): EmulatorLaunch? =
        system.emulators.firstOrNull { Integrations.isInstalled(packageManager, it.packageName) }

    /** Every installed emulator for [system] that opens [fileName] (null: any file), best first. */
    fun installedEmulators(system: EmuSystem, packageManager: PackageManager, fileName: String? = null): List<EmulatorLaunch> =
        system.emulators.filter { it.opens(fileName) && Integrations.isInstalled(packageManager, it.packageName) }

    /** A ROM's file name from its document id (`primary:ROMs/switch/Game.nsp` is `Game.nsp`). */
    fun fileNameOf(documentId: String?): String? = documentId?.substringAfterLast('/')?.substringAfterLast(':')?.takeIf { it.isNotBlank() }

    /**
     * The emulator a game plays in: its own choice ([gameChoice]), else its system's ([systemChoice]), else the first
     * installed. A choice that isn't installed (or doesn't play [system]) is passed over; null when none is installed.
     */
    fun resolveEmulator(
        system: EmuSystem,
        isInstalled: (String) -> Boolean,
        gameChoice: String? = null,
        systemChoice: String? = null,
        fileName: String? = null,
    ): EmulatorLaunch? {
        // only one that opens this file (Eden can't open a native port's .nup, Peanuts not an .xci)
        val able = system.emulators.filter { it.opens(fileName) }
        for (choice in listOfNotNull(gameChoice, systemChoice)) {
            able.firstOrNull { it.packageName == choice && isInstalled(it.packageName) }?.let { return it }
        }
        return able.firstOrNull { isInstalled(it.packageName) }
    }

    /** The emulator app's name for players: RetroArch, DuckStation... (its package when Lumen doesn't know it). */
    fun emulatorName(packageName: String): String = when {
        packageName.startsWith("com.retroarch") -> "RetroArch"
        packageName.startsWith("org.ppsspp") -> "PPSSPP"
        packageName == "org.dolphinemu.dolphinemu" || packageName == "org.mm.jr" -> "Dolphin"
        packageName == "com.github.stenzek.duckstation" -> "DuckStation"
        packageName == "xyz.aethersx2.android" -> "NetherSX2"
        packageName == "com.armsx2" -> "ARMSX2"
        packageName == "me.magnum.melonds" -> "melonDS"
        packageName == "me.magnum.melondualds" -> "melonDS DualDS"
        packageName == "com.flycast.emulator" -> "Flycast"
        packageName == "org.azahar_emu.azahar" -> "Azahar"
        packageName == PEANUTS_NATIVE -> "Peanuts Native"
        packageName == BANANA_NATIVE -> "Banana Native"
        packageName == EDEN_DUO -> "Eden Duo"
        packageName == "xendroid.compose.fork" -> "XenDroid+"
        packageName == "xendroid.compose" -> "XenDroid"
        packageName.startsWith("Ali.Xanite") -> "Xenra"
        packageName.startsWith("aenu.ax360e") -> "aX360e"
        packageName == "com.rfandango.haku_x" -> "hakuX"
        packageName == "com.izzy2lost.x1box" -> "X1 BOX"
        packageName == "org.vita3kplus.emulator" -> "Vita3K+"
        packageName.startsWith("org.vita3k.emulator") -> "Vita3K"
        packageName == "com.sbro.emucorev" -> "EmuCoreV"
        packageName.contains("eden_emulator") && packageName.endsWith(".nightly") -> "Eden Nightly"
        packageName.contains("eden_emulator") -> "Eden"
        packageName == "org.kenjinx.android" -> "Kenji-NX"
        packageName == "skyline.emu" -> "Skyline"
        packageName.startsWith("info.cemu.") -> "Cemu"
        packageName.startsWith("aenu.aps3e") -> "aPS3e"
        packageName == "com.armsx3" -> "ARMSX3"
        packageName == "com.sbro.emucorec" -> "EmuCoreC"
        packageName == "com.winlator.cmod" -> "Winlator Cmod"
        packageName == "com.winlator.vanilla" -> "Winlator"
        packageName == "com.ludashi.benchmark" -> "Winlator Ludashi"
        else -> packageName
    }

    /** [packageName]'s name among [shown]: two of the same name (RetroArch 64 and 32-bit) also say their package. */
    fun emulatorLabel(packageName: String, shown: List<String>): String {
        val name = emulatorName(packageName)
        val clash = shown.any { it != packageName && emulatorName(it) == name }
        return if (clash && name != packageName) "$name ($packageName)" else name
    }

    /**
     * The ROM's path on shared storage from its SAF document id (`primary:ROMs/nes/x.nes` is
     * `/storage/emulated/0/ROMs/nes/x.nes`; a card's `1234-ABCD:...` is under `/storage/1234-ABCD`), for emulators that
     * open files by path; null for a document that isn't on local storage.
     */
    fun storagePath(documentId: String): String? {
        val volume = documentId.substringBefore(':', "")
        val path = documentId.substringAfter(':', "")
        if (volume.isEmpty() || path.isEmpty()) return null
        return if (volume == "primary") "/storage/emulated/0/$path" else "/storage/$volume/$path"
    }

    /** The launch intent for a ROM: its document [uri] (Lumen holds read access to the folder) and [documentId]. */
    fun intent(emulator: EmulatorLaunch, uri: Uri, documentId: String, title: String): Intent = when (emulator) {
        is EmulatorLaunch.RetroArch -> {
            val path = requireNotNull(storagePath(documentId)) { "$title isn't on this device's storage, so RetroArch can't open it" }
            Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(emulator.packageName, RETROARCH_ACTIVITY))
                .putExtra("ROM", path)
                .putExtra("LIBRETRO", "/data/data/${emulator.packageName}/cores/${emulator.core}_libretro_android.so")
                .putExtra("CONFIGFILE", "/storage/emulated/0/Android/data/${emulator.packageName}/files/retroarch.cfg")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        is EmulatorLaunch.Path -> {
            val path = requireNotNull(storagePath(documentId)) { "$title isn't on this device's storage, so ${emulatorName(emulator.packageName)} can't open it" }
            val intent = Intent(Intent.ACTION_VIEW)
                .setComponent(ComponentName(emulator.packageName, emulator.activity))
                .putExtra(emulator.extra, path)
            // a Peanuts frontend entry (`<name> [<title ID>].nutshell`) is a game already on its Home: its title ID too, which
            // every version reads (seen on the Odin: a Peanuts build without .nutshell support took the entry for a dump)
            nutshellTitleId(path)?.let { intent.putExtra("title_id", it) }
            if (emulator.clearTask) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent
        }
        is EmulatorLaunch.Saf -> {
            val intent = Intent(emulator.action).setComponent(ComponentName(emulator.packageName, emulator.activity))
            emulator.categories.forEach(intent::addCategory)
            if (emulator.extra == null) {
                intent.setDataAndType(uri, "application/octet-stream")
            } else {
                intent.putExtra(emulator.extra, uri.toString())
                intent.clipData = android.content.ClipData.newRawUri(title, uri)
            }
            if (emulator.clearTask) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** The title ID in a Peanuts frontend entry's name (`Game [0100F43008C44000].nutshell`), or null. */
    fun nutshellTitleId(path: String): String? {
        if (!path.endsWith(".nutshell", ignoreCase = true)) return null
        return Regex("""\[([0-9A-Fa-f]{16})]""").findAll(path.substringAfterLast('/')).lastOrNull()?.groupValues?.get(1)?.uppercase()
    }

    const val EXTRA_SYSTEM = "system"
    const val EXTRA_DOCUMENT_ID = "document_id"
    const val EXTRA_DOCUMENT_URI = "document_uri"

    /** The emulator package the game was given at discovery (its choice, the system's, or the first installed). */
    const val EXTRA_EMULATOR = "emulator"
}

/**
 * Games in the ROMs folder the user picked (ES-DE's layout: a folder per system, `nes/`, `snes/`, `psx/`...; files in
 * subfolders of a system folder count too, two levels down). Each plays in the emulator the player chose for it or its
 * system ([choicesProvider]), else the first installed one for its system.
 */
class EmulationSource(
    private val context: android.content.Context,
    private val choicesProvider: suspend () -> EmulatorChoices = { EmulatorChoices() },
    /** Games on a server (RomM, [dev.odinportal.lumen.core.romm.RomMLibrary]), given the ROMs folder's file names by system. */
    private val serverGames: suspend (Map<String, Set<String>>) -> List<DiscoveredGame> = { emptyList() },
    private val treeUriProvider: suspend () -> String?,
) : LibrarySource {
    override val source = GameSource.EMULATION
    override val providerPackage: String? = null

    override suspend fun discover(): List<DiscoveredGame> {
        val treeUriString = treeUriProvider() ?: return serverGames(emptyMap())
        val tree = SafTree(context, Uri.parse(treeUriString))
        check(tree.hasReadGrant()) { "Lumen lost access to the ROMs folder. Pick the folder again." }
        val pm = context.packageManager
        val installed = mutableMapOf<String, Boolean>()
        val isInstalled = { pkg: String -> installed.getOrPut(pkg) { Integrations.isInstalled(pm, pkg) } }
        val choices = choicesProvider()
        val games = mutableListOf<DiscoveredGame>()
        for (folder in tree.children(tree.rootId, LABEL).filter { it.isDirectory }) {
            val system = Emulation.systemForFolder(folder.name) ?: continue
            collect(tree, folder.id, system, depth = 0).forEach { doc ->
                games += entry(system, doc.id, doc.name, tree.documentUri(doc.id).toString(), choices, isInstalled)
            }
        }
        val local = games.groupBy({ it.launchExtras[Emulation.EXTRA_SYSTEM].orEmpty() }) {
            Emulation.fileNameOf(it.launchExtras[Emulation.EXTRA_DOCUMENT_ID]).orEmpty().lowercase()
        }.mapValues { it.value.toSet() }
        return games + serverGames(local)
    }

    private fun collect(tree: SafTree, folderId: String, system: EmuSystem, depth: Int): List<SafTree.Document> {
        val children = tree.children(folderId, LABEL)
        val files = children.filter { !it.isDirectory && Emulation.isGameFile(system, it.name) }
        // a multi-disc game's .m3u stands for its discs: `Game (Disc 1).chd` goes behind `Game.m3u` (same title once tags
        // are dropped); `Game - Other.chd` is another game and stays
        val playlists = files.filter { it.name.endsWith(".m3u", ignoreCase = true) }.map { Emulation.titleOf(it.name).lowercase() }.toSet()
        val kept = files.filter { file ->
            file.name.endsWith(".m3u", ignoreCase = true) || Emulation.titleOf(file.name).lowercase() !in playlists
        }
        if (depth >= MAX_DEPTH) return kept
        return kept + children.filter { it.isDirectory && !isAddOnFolder(it.name) }.flatMap { collect(tree, it.id, system, depth + 1) }
    }

    companion object {
        private const val LABEL = "ROMs"
        private val ADD_ON_FOLDERS = setOf("dlc", "update", "updates")

        /** A folder of DLC or updates (`switch/DLC/`): its files add to games, they aren't games to list. */
        fun isAddOnFolder(name: String): Boolean = name.lowercase() in ADD_ON_FOLDERS

        /** The library entry for one ROM: it plays in [Emulation.resolveEmulator]'s pick from [choices]. */
        fun entry(
            system: EmuSystem,
            documentId: String,
            fileName: String,
            documentUri: String,
            choices: EmulatorChoices,
            isInstalled: (String) -> Boolean,
        ): DiscoveredGame {
            val id = GameIds.rom(system.id, documentId)
            val emulator = Emulation.resolveEmulator(system, isInstalled, choices.games[id], choices.systems[system.id], fileName)
            return DiscoveredGame(
                id = id,
                title = Emulation.titleOf(fileName),
                packageName = emulator?.packageName.orEmpty(),
                componentClass = null,
                source = GameSource.EMULATION,
                launchExtras = buildMap {
                    put(Emulation.EXTRA_SYSTEM, system.id)
                    put(Emulation.EXTRA_DOCUMENT_ID, documentId)
                    put(Emulation.EXTRA_DOCUMENT_URI, documentUri)
                    emulator?.let { put(Emulation.EXTRA_EMULATOR, it.packageName) }
                },
                // no emulator for it yet: Play says which one to install
                installState = if (emulator != null) InstallState.INSTALLED else InstallState.UNKNOWN,
            )
        }
        private const val MAX_DEPTH = 2
    }
}
