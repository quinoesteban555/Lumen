package dev.odinportal.lumen.core.pchost

/** One entry of a folder on the PC, as the host's file browser lists it. */
data class PcFile(val name: String, val path: String, val isDirectory: Boolean)

/** The PC's file browser (Vibepollo's `GET /api/browse`). Null when the folder can't be listed. */
fun interface PcFiles {
    suspend fun list(path: String): List<PcFile>?
}

/** A game found in the PC's folders, ready to become a host app: [command] starts it from [workingDir]. */
data class FolderGame(val name: String, val path: String, val command: String, val workingDir: String)

/**
 * Finds the PC's games that no store knows (user, 2026-12-07): a game that is only a folder with its executable, and the
 * games of the emulators installed on the PC (Cemu, Switch emulators, Dolphin, PCSX2, PPSSPP, DuckStation, Xenia, RPCS3).
 * Nothing about one PC is assumed: it lists the drives and looks in their game folders (`Games`, `Emulation`, `Emulators`,
 * `ROMs`...) and each user's own `Games` folder, a few levels deep, within [maxListings] folder listings. Store libraries
 * (Steam, Epic, Xbox...) are left to their stores, and so is anything whose name an app on the host already has.
 */
class PcFolderScan(private val files: PcFiles, private val maxListings: Int = 1500) {
    private var listings = 0

    private suspend fun list(path: String): List<PcFile>? {
        if (listings >= maxListings) return null
        listings++
        return files.list(path)
    }

    /** The games found; [knownNames]: the host's apps already there (by name, case and punctuation aside). */
    suspend fun scan(knownNames: Collection<String>): List<FolderGame> {
        val known = knownNames.map(::key).filter { it.isNotEmpty() }.toSet()
        val roots = gameRoots()
        val emulators = mutableListOf<FoundEmulator>()
        val standalone = mutableListOf<FolderGame>()
        val romFolders = mutableListOf<PcFile>()
        for (root in roots) {
            val entries = list(root.path) ?: continue
            // a store's library folder (Steam's libraryfolder.vdf, steamapps): its games are the store's
            if (entries.any { (!it.isDirectory && it.name.lowercase() in STORE_LIBRARY_FILES) || (it.isDirectory && it.name.equals("steamapps", ignoreCase = true)) }) continue
            for (folder in entries.filter { it.isDirectory && !skipFolder(it.name) && key(it.name) !in NOT_GAMES }) {
                if (ROM_FOLDER_NAMES.contains(folder.name.lowercase())) {
                    romFolders += folder
                    continue
                }
                examine(folder, emulators, standalone, romFolders)
            }
            // a root that is itself a ROM folder ("ROMs", "Emulation")
            if (root.name.lowercase() in ROM_ROOT_NAMES) romFolders += root
        }
        val roms = mutableListOf<FolderGame>()
        if (emulators.isNotEmpty()) {
            val seen = mutableSetOf<String>()
            for (folder in romFolders + emulators.mapNotNull { it.gamesFolder }) {
                if (seen.add(folder.path.lowercase())) collectRoms(folder, emulators, roms, depth = 0, system = null)
            }
        }
        return (standalone + roms)
            .filter { key(it.name).let { name -> name.isNotEmpty() && name !in known && known.none { k -> k.length >= 6 && (k in name || name in k) } } }
            .distinctBy { key(it.name) }
    }

    /** Each drive's game folders and each user's own Games folder. */
    private suspend fun gameRoots(): List<PcFile> {
        val drives = list("")?.filter { it.isDirectory }.orEmpty()
        val roots = mutableListOf<PcFile>()
        for (drive in drives) {
            val top = list(drive.path) ?: continue
            roots += top.filter { it.isDirectory && it.name.lowercase() in ROOT_NAMES }
            top.firstOrNull { it.isDirectory && it.name.equals("Users", ignoreCase = true) }?.let { users ->
                for (user in list(users.path).orEmpty().filter { it.isDirectory && it.name.lowercase() !in NOT_USERS }) {
                    roots += list(user.path).orEmpty().filter { it.isDirectory && it.name.lowercase() in USER_ROOT_NAMES }
                }
            }
        }
        return roots.distinctBy { it.path.lowercase() }
    }

    /** A game folder: an emulator's home, a game's own folder (its executable), or a folder of ROMs. */
    private suspend fun examine(folder: PcFile, emulators: MutableList<FoundEmulator>, standalone: MutableList<FolderGame>, romFolders: MutableList<PcFile>) {
        val exes = mutableListOf<PcFile>()
        var hasRoms = false
        var budget = LISTINGS_PER_GAME
        val queue = ArrayDeque(listOf(folder to 0))
        while (queue.isNotEmpty() && budget-- > 0) {
            val (dir, depth) = queue.removeFirst()
            val entries = list(dir.path) ?: continue
            // an Xbox app (Game Pass) game: sandboxed, its executable can't be started on its own
            if (entries.any { !it.isDirectory && (it.name.equals("MicrosoftGame.config", ignoreCase = true) || it.name.equals("appxmanifest.xml", ignoreCase = true)) }) return
            for (entry in entries) {
                if (entry.isDirectory) {
                    if (depth < GAME_DEPTH && !skipFolder(entry.name)) queue += entry to depth + 1
                } else {
                    val lower = entry.name.lowercase()
                    if (lower.endsWith(".exe")) exes += entry
                    if (Emulators.forFile(lower) != null) hasRoms = true
                }
            }
            // an emulator: its games are found with the ROMs, never as a game of its own
            val emulator = exes.firstNotNullOfOrNull { exe -> Emulators.byExe(exe.name)?.let { exe to it } }
            if (emulator != null) {
                val home = emulator.first.path.substringBeforeLast('\\')
                val gamesFolder = list(home)?.firstOrNull { it.isDirectory && it.name.lowercase() in EMULATOR_GAME_FOLDERS }
                emulators += FoundEmulator(emulator.second, emulator.first.path, gamesFolder)
                return
            }
        }
        if (hasRoms && exes.isEmpty()) {
            romFolders += folder
            return
        }
        mainExe(folder.name, exes)?.let { exe ->
            standalone += FolderGame(
                name = cleanName(folder.name),
                path = exe.path,
                command = quote(exe.path),
                workingDir = exe.path.substringBeforeLast('\\'),
            )
        }
    }

    /** ROMs under [folder]; a folder named for a system ("ps2", "GameCube") says which emulator an ambiguous file is for. */
    private suspend fun collectRoms(folder: PcFile, emulators: List<FoundEmulator>, out: MutableList<FolderGame>, depth: Int, system: Emulators.Kind?) {
        // a Wii U game's update and DLC sit beside it in folders of their own: not games
        if (folder.name.lowercase() in WII_U_EXTRAS) return
        val entries = list(folder.path) ?: return
        val here = Emulators.forFolder(folder.name) ?: system
        // a Wii U game kept as a folder: its code/*.rpx
        if (entries.any { it.isDirectory && it.name.equals("code", ignoreCase = true) }) {
            val code = entries.first { it.isDirectory && it.name.equals("code", ignoreCase = true) }
            val rpx = list(code.path)?.firstOrNull { !it.isDirectory && it.name.lowercase().endsWith(".rpx") }
            val cemu = emulators.firstOrNull { it.kind == Emulators.Kind.WII_U }
            if (rpx != null && cemu != null) {
                // "<title>\Base Game\code": the title is the folder above "Base Game"
                val title = if (folder.name.equals("Base Game", ignoreCase = true)) parentName(folder.path) else folder.name
                out += gameFor(cemu, title, rpx.path)
                return
            }
        }
        for (entry in entries) {
            if (entry.isDirectory) {
                if (depth < ROM_DEPTH) collectRoms(entry, emulators, out, depth + 1, here)
                continue
            }
            val lower = entry.name.lowercase()
            val kind = Emulators.forFile(lower) ?: here?.takeIf { lower.substringAfterLast('.') in it.sharedExtensions } ?: continue
            if (Emulators.isUpdateOrDlc(entry.name)) continue
            // a Switch game goes to whichever Switch emulator the PC has
            val emulator = emulators.firstOrNull { it.kind == kind }
                ?: emulators.firstOrNull { it.kind.ownExtensions.isNotEmpty() && it.kind.ownExtensions == kind.ownExtensions }
                ?: continue
            out += gameFor(emulator, entry.name.substringBeforeLast('.'), entry.path)
        }
    }

    private fun gameFor(emulator: FoundEmulator, title: String, game: String) = FolderGame(
        name = cleanName(title),
        path = game,
        command = quote(emulator.exe) + " " + emulator.kind.args.replace("{game}", quote(game)),
        workingDir = emulator.exe.substringBeforeLast('\\'),
    )

    private class FoundEmulator(val kind: Emulators.Kind, val exe: String, val gamesFolder: PcFile?)

    companion object {
        private const val GAME_DEPTH = 2
        private const val LISTINGS_PER_GAME = 20
        private val WII_U_EXTRAS = setOf("update", "dlc", "aoc", "patch")
        private val STORE_LIBRARY_FILES = setOf("libraryfolder.vdf", "steam.dll", ".egstore")

        /** Apps people keep beside their games that aren't games (by name, case and punctuation aside). */
        private val NOT_GAMES = setOf(
            "viber", "discord", "telegram", "whatsapp", "signal", "slack", "zoom", "teams", "skype", "spotify", "chrome",
            "firefox", "brave", "opera", "obs", "obsstudio", "vlc", "steam", "epicgameslauncher", "battlenet", "origin",
            "eaapp", "ubisoftconnect", "goggalaxy", "playnite", "launchbox", "retroarch", "desktop", "content", "downloads",
            "msiafterburner", "rivatuner", "losslessscaling", "wallpaperengine", "7zip", "winrar", "notepad",
        )
        private const val ROM_DEPTH = 4

        private val ROOT_NAMES = setOf("games", "emulation", "emulators", "roms", "portable games", "pc games", "gaming")
        private val USER_ROOT_NAMES = setOf("games", "emulation", "emulators", "roms")
        private val ROM_ROOT_NAMES = setOf("roms", "emulation")
        private val ROM_FOLDER_NAMES = setOf("roms", "isos", "games roms")
        private val EMULATOR_GAME_FOLDERS = setOf("games", "roms", "isos")
        private val NOT_USERS = setOf("public", "default", "default user", "all users", "defaultapppool")

        /** Store libraries and system folders: their games come from their stores, or aren't games. */
        private val SKIP = setOf(
            "steamlibrary", "steamapps", "steam", "epic games", "epicgames", "xboxgames", "windowsapps", "gog galaxy",
            "gog games", "ea games", "ea", "origin games", "ubisoft", "ubisoft game launcher", "battle.net", "riot games",
            "rockstar games", "amazon games", "itch", "program files", "program files (x86)", "windows", "\$recycle.bin",
            "system volume information", "redistributables", "redist", "_commonredist", "directx", "dotnet", "vcredist",
            "support", "tools", "launcher", "saves", "save", "screenshots", "mods", "shadercache", "shader cache", "cache",
        )

        private val NOT_MAIN = Regex(
            """unins|setup|install|redist|dxsetup|crash|report|patch|helper|service|update|config|settings|prereq|dotnet|""" +
                """easyanticheat|eac|battleye|be_service|benchmark|server|cefprocess|subprocess|7z|unitycrashhandler|""" +
                """launcherpatcher|uploader|notification|overlay|editor|dedicated|vc_redist|touchup|cleanup""",
            RegexOption.IGNORE_CASE,
        )

        private fun skipFolder(name: String) = name.lowercase() in SKIP || name.startsWith(".") || name.startsWith("$")

        /** The game's own executable: the one named like its folder, else the only one that isn't a helper. */
        internal fun mainExe(folderName: String, exes: List<PcFile>): PcFile? {
            val candidates = exes.filter { !NOT_MAIN.containsMatchIn(it.name.substringBeforeLast('.')) }
            if (candidates.isEmpty()) return null
            val folder = key(folderName)
            candidates.firstOrNull { key(it.name.substringBeforeLast('.')) == folder }?.let { return it }
            candidates.filter { exe -> key(exe.name.substringBeforeLast('.')).let { it.length >= 3 && (it in folder || folder in it) } }
                .minByOrNull { it.path.length }?.let { return it }
            // Unreal games keep the real one in Binaries\Win64 as "<Name>-Win64-Shipping.exe"
            candidates.firstOrNull { it.name.contains("-Win64-Shipping", ignoreCase = true) }?.let { return it }
            return candidates.singleOrNull()
        }

        /** "The Legend of Zelda Breath of the Wild [01007EF00011E000][v0] (USA)" as "The Legend of Zelda Breath of the Wild". */
        internal fun cleanName(name: String): String = name
            .replace(Regex("""\[[^\]]*]|\([^)]*\)"""), " ")
            .replace('_', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifEmpty { name.trim() }

        private fun parentName(path: String): String = path.substringBeforeLast('\\').substringAfterLast('\\')

        private fun quote(path: String) = "\"$path\""

        internal fun key(name: String): String = cleanName(name).lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), "")
    }
}

/** The PC emulators Lumen knows: how to tell one by its executable, which files are its games, and how to start one. */
object Emulators {
    enum class Kind(
        val exeNames: List<Regex>,
        /** Extensions that are only this system's. */
        val ownExtensions: Set<String>,
        /** Extensions other systems use too (.iso): this system's only in a folder named for it. */
        val sharedExtensions: Set<String>,
        val folderNames: Set<String>,
        /** The command line after the executable; {game} is the game's quoted path. */
        val args: String,
    ) {
        WII_U(listOf(Regex("^cemu\\.exe$", RegexOption.IGNORE_CASE)), setOf("wua", "wud", "wux"), setOf("rpx"), setOf("wiiu", "wii u", "cemu"), "-f -g {game}"),
        SWITCH_RYUJINX(listOf(Regex("^ryujinx\\.exe$", RegexOption.IGNORE_CASE)), setOf("nsp", "xci"), emptySet(), setOf("switch", "nintendo switch"), "--fullscreen {game}"),
        SWITCH_YUZU(
            listOf(Regex("^(yuzu|suyu|citron|sudachi|eden|torzu)\\.exe$", RegexOption.IGNORE_CASE)),
            setOf("nsp", "xci"), emptySet(), setOf("switch", "nintendo switch"), "-f -g {game}",
        ),
        GAMECUBE_WII(listOf(Regex("^dolphin\\.exe$", RegexOption.IGNORE_CASE)), setOf("rvz", "gcm", "wbfs", "gcz", "ciso"), setOf("iso"), setOf("gc", "gamecube", "wii", "ngc"), "-b -e {game}"),
        PS2(listOf(Regex("^pcsx2.*\\.exe$", RegexOption.IGNORE_CASE)), emptySet(), setOf("iso", "chd", "bin", "cso"), setOf("ps2", "playstation 2"), "-fullscreen -nogui {game}"),
        PSP(listOf(Regex("^ppsspp.*\\.exe$", RegexOption.IGNORE_CASE)), emptySet(), setOf("iso", "cso", "pbp"), setOf("psp"), "--fullscreen {game}"),
        PS1(listOf(Regex("^duckstation.*\\.exe$", RegexOption.IGNORE_CASE)), emptySet(), setOf("cue", "chd", "pbp", "bin", "iso"), setOf("ps1", "psx", "playstation", "playstation 1"), "-fullscreen -batch {game}"),
        XBOX_360(listOf(Regex("^xenia.*\\.exe$", RegexOption.IGNORE_CASE)), setOf("xex"), setOf("iso"), setOf("xbox360", "xbox 360", "x360"), "--fullscreen {game}"),
        PS3(listOf(Regex("^rpcs3\\.exe$", RegexOption.IGNORE_CASE)), emptySet(), setOf("iso"), setOf("ps3", "playstation 3"), "--no-gui {game}"),
    }

    fun byExe(name: String): Kind? = Kind.entries.firstOrNull { kind -> kind.exeNames.any { it.matches(name) } }

    /** The system a file is unmistakably for (its extension is only that system's), or null. */
    fun forFile(name: String): Kind? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        // Switch files are claimed by whichever Switch emulator the PC has: the first kind here, swapped later if needed
        return Kind.entries.firstOrNull { ext in it.ownExtensions }
    }

    fun forFolder(name: String): Kind? = Kind.entries.firstOrNull { name.lowercase() in it.folderNames }

    /** Switch updates and DLC sit beside the game ("[v65536]", "Update", "DLC"): not games of their own. */
    fun isUpdateOrDlc(name: String): Boolean =
        Regex("""\[v[1-9]\d*]|\bupdate\b|\bdlc\b""", RegexOption.IGNORE_CASE).containsMatchIn(name)
}
