package dev.odinportal.lumen.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which files of a ROMs folder are games, and whose (Reddit, 2.0.0: Switch games not showing with Peanuts Native). */
class RomScanTest {
    private fun dir(id: String) = SafTree.Document(id, id.substringAfterLast('/').substringAfterLast(':'), isDirectory = true)
    private fun file(id: String) = SafTree.Document(id, id.substringAfterLast('/'), isDirectory = false)

    private fun scan(rootId: String, tree: Map<String, List<SafTree.Document>>): List<Pair<String, String>> =
        EmulationSource.scan(rootId) { tree[it].orEmpty() }.map { (system, doc) -> system.id to doc.name }.sortedBy { it.second }

    @Test
    fun switchFolderNamesInAnyCommonSpellingAreFound() {
        for (name in listOf("switch", "Switch", "nsw", "Nintendo Switch", "nintendo-switch", "Peanuts Native", "peanuts_native")) {
            assertEquals(name, "switch", Emulation.systemForFolder(name)?.id)
        }
        assertEquals("gba", Emulation.systemForFolder("GBA")?.id)
        assertNull(Emulation.systemForFolder("Downloads"))
    }

    @Test
    fun everySwitchDumpAndNativePortTypeIsAGame() {
        val switch = Emulation.system("switch")!!
        for (type in listOf("nsp", "xci", "nsz", "xcz", "nup", "nutshell", "NSP")) {
            assertTrue(type, Emulation.isGameFile(switch, "Game.$type"))
        }
    }

    @Test
    fun aSwitchFolderPickedOnItsOwnIsScannedAsSwitch() {
        val tree = mapOf(
            "primary:Games/Switch" to listOf(
                file("primary:Games/Switch/Zelda.nsp"), file("primary:Games/Switch/Mario.nup"), dir("primary:Games/Switch/More"), dir("primary:Games/Switch/DLC"),
            ),
            "primary:Games/Switch/More" to listOf(file("primary:Games/Switch/More/Pack.nsz")),
            // DLC and updates add to games; they aren't games of their own
            "primary:Games/Switch/DLC" to listOf(file("primary:Games/Switch/DLC/Zelda DLC.nsp")),
        )
        assertEquals(listOf("switch" to "Mario.nup", "switch" to "Pack.nsz", "switch" to "Zelda.nsp"), scan("primary:Games/Switch", tree))
    }

    @Test
    fun looseFilesOfATypeOnlyOneSystemHasAreFoundBesideTheSystemFolders() {
        val tree = mapOf(
            "primary:ROMs" to listOf(
                file("primary:ROMs/Zelda.xcz"),
                file("primary:ROMs/Metroid.gba"),
                file("primary:ROMs/backup.zip"),
                file("primary:ROMs/disc.iso"),
                file("primary:ROMs/readme.txt"),
                dir("primary:ROMs/Nintendo Switch"),
                dir("primary:ROMs/psx"),
                dir("primary:ROMs/Other"),
            ),
            "primary:ROMs/Nintendo Switch" to listOf(file("primary:ROMs/Nintendo Switch/Kirby.xci")),
            "primary:ROMs/psx" to listOf(file("primary:ROMs/psx/Crash.chd")),
            "primary:ROMs/Other" to listOf(file("primary:ROMs/Other/Hidden.nsp")),
        )
        assertEquals(
            listOf("psx" to "Crash.chd", "switch" to "Kirby.xci", "gba" to "Metroid.gba", "switch" to "Zelda.xcz"),
            scan("primary:ROMs", tree),
        )
    }
}
