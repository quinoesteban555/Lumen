package dev.odinportal.lumen.core.pchost

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding a PC's games no store knows, on a made-up PC: nothing is assumed about where a player keeps games. */
class PcFolderScanTest {
    /** A PC's files: each path is a file, its folders are made up from it. */
    private class FakePc(vararg files: String) : PcFiles {
        val listed = mutableListOf<String>()
        private val all: Set<String> = files.toSet()

        override suspend fun list(path: String): List<PcFile>? {
            listed += path
            if (path.isEmpty()) return all.map { it.substringBefore('\\') + "\\" }.distinct().map { PcFile(it, it, true) }
            val prefix = if (path.endsWith("\\")) path else "$path\\"
            val under = all.filter { it.startsWith(prefix, ignoreCase = true) }
            if (under.isEmpty()) return null
            return under.map { it.substring(prefix.length) }.map { rest ->
                val name = rest.substringBefore('\\')
                PcFile(name, prefix + name, rest.contains('\\'))
            }.distinctBy { it.path }
        }
    }

    private fun scan(pc: FakePc, known: List<String> = emptyList()) = runBlocking { PcFolderScan(pc).scan(known) }

    @Test
    fun aGameThatIsOnlyItsExecutableIsFound() {
        val pc = FakePc(
            "C:\\Users\\alice\\Games\\Hollow Tale\\HollowTale.exe",
            "C:\\Users\\alice\\Games\\Hollow Tale\\UnityCrashHandler64.exe",
            "C:\\Users\\alice\\Games\\Hollow Tale\\HollowTale_Data\\level0",
            "E:\\Games\\Night Drive v1.2\\bin\\NightDrive.exe",
            "E:\\Games\\Night Drive v1.2\\bin\\uninstall.exe",
        )

        val games = scan(pc).associateBy { it.name }

        assertEquals("\"C:\\Users\\alice\\Games\\Hollow Tale\\HollowTale.exe\"", games.getValue("Hollow Tale").command)
        assertEquals("C:\\Users\\alice\\Games\\Hollow Tale", games.getValue("Hollow Tale").workingDir)
        assertEquals("E:\\Games\\Night Drive v1.2\\bin\\NightDrive.exe", games.getValue("Night Drive v1.2").path)
    }

    @Test
    fun emulatorsGamesAreFoundAndStartedWithTheirEmulator() {
        val pc = FakePc(
            "D:\\Emulation\\Ryujinx\\Ryujinx.exe",
            "D:\\Emulation\\Dolphin-x64\\Dolphin.exe",
            "D:\\Emulation\\roms\\switch\\Metroid Dread [010093801237C000][v0].nsp",
            "D:\\Emulation\\roms\\switch\\Metroid Dread Update [v131072].nsp",
            "D:\\Emulation\\roms\\gamecube\\Wind Waker (USA).iso",
            "D:\\Emulation\\roms\\ps2\\Okami.iso",
        )

        val games = scan(pc).associateBy { it.name }

        assertEquals(
            "\"D:\\Emulation\\Ryujinx\\Ryujinx.exe\" --fullscreen \"D:\\Emulation\\roms\\switch\\Metroid Dread [010093801237C000][v0].nsp\"",
            games.getValue("Metroid Dread").command,
        )
        assertEquals("\"D:\\Emulation\\Dolphin-x64\\Dolphin.exe\" -b -e \"D:\\Emulation\\roms\\gamecube\\Wind Waker (USA).iso\"", games.getValue("Wind Waker").command)
        // no PS2 emulator on this PC, and the update isn't a game
        assertNull(games["Okami"])
        assertEquals(setOf("Metroid Dread", "Wind Waker"), games.keys)
    }

    @Test
    fun aWiiUGameKeptAsAFolderIsFoundBesideItsEmulator() {
        val pc = FakePc(
            "C:\\Users\\bob\\Games\\Wii U Pack\\Cemu\\Cemu.exe",
            "C:\\Users\\bob\\Games\\Wii U Pack\\Cemu\\Games\\Mario Kart 8 [EUR]\\Base Game\\code\\Turbo.rpx",
            "C:\\Users\\bob\\Games\\Wii U Pack\\Cemu\\Games\\Mario Kart 8 [EUR]\\Update\\code\\Turbo.rpx",
            "C:\\Users\\bob\\Games\\Wii U Pack\\VC_redist.x64.exe",
        )

        val games = scan(pc)

        assertEquals(listOf("Mario Kart 8"), games.map { it.name })
        assertTrue(games.single().command.endsWith("-f -g \"C:\\Users\\bob\\Games\\Wii U Pack\\Cemu\\Games\\Mario Kart 8 [EUR]\\Base Game\\code\\Turbo.rpx\""))
    }

    @Test
    fun storeLibrariesXboxAppGamesAndKnownAppsAreLeftAlone() {
        val pc = FakePc(
            "D:\\Games\\SteamLibrary\\steamapps\\common\\Portal\\portal.exe",
            "D:\\Games\\Split Fiction\\SplitFiction.exe",
            "D:\\Games\\Genshin Impact game\\GenshinImpact.exe",
            "D:\\Games\\Forza\\Content\\ForzaHorizon.exe",
            "D:\\Games\\Forza\\Content\\MicrosoftGame.config",
            "D:\\Games\\Tools Only\\setup.exe",
        )

        assertTrue(scan(pc, known = listOf("Split Fiction", "Genshin Impact")).isEmpty())
    }

    /** A Steam library kept as a drive's Games folder, with a messenger installed beside it (seen on a real PC). */
    @Test
    fun aStoreLibraryFolderAndAppsThatArentGamesAreLeftAlone() {
        val pc = FakePc(
            "G:\\Games\\libraryfolder.vdf",
            "G:\\Games\\steamapps\\common\\Portal\\portal.exe",
            "G:\\Games\\Some Game\\SomeGame.exe",
            "F:\\Games\\Viber\\Viber.exe",
            "F:\\Games\\Tiny Rogue\\TinyRogue.exe",
        )

        assertEquals(listOf("Tiny Rogue"), scan(pc).map { it.name })
    }

    @Test
    fun aPcWithoutGameFoldersCostsFewListings() {
        val pc = FakePc("C:\\Windows\\explorer.exe", "C:\\Users\\carol\\Documents\\notes.txt")

        assertTrue(scan(pc).isEmpty())
        assertTrue("listed ${pc.listed.size} folders", pc.listed.size <= 6)
    }

    @Test
    fun theMainExecutableIsTheOneNamedLikeItsFolder() {
        val exes = listOf("Launcher.exe", "CrashReporter.exe", "MyGame.exe").map { PcFile(it, "X:\\MyGame\\$it", false) }
        assertEquals("MyGame.exe", PcFolderScan.mainExe("My Game", exes)?.name)
        assertNull(PcFolderScan.mainExe("Thing", listOf(PcFile("a.exe", "X:\\a.exe", false), PcFile("b.exe", "X:\\b.exe", false))))
    }
}
