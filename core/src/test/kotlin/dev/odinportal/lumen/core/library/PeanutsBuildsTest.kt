package dev.odinportal.lumen.core.library

import dev.odinportal.lumen.core.romm.MemoryTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Peanuts' build files give a Switch dump's title ID when its name doesn't (seen on the device: Peanuts 0.2.1). */
class PeanutsBuildsTest {
    private val batman = "/storage/A60D-BCE9/ROMs/switch/Batman Arkham Asylum [0100E870163CA000][USA][v0](axekin.fr).nsp"
    private val luigi = "/storage/A60D-BCE9/ROMs/switch/Luigi's Mansion 3 (World) (Rev 1).xci"

    private fun tsv(id: String, path: String) = "format\t1\ntitle_id\t$id\nversion\t0\nbase\t$path\n".toByteArray()

    @Test
    fun aBuildFileNamesTheDumpAndItsTitle() {
        assertEquals("0100E870163CA000" to batman, PeanutsBuilds.parse(String(tsv("0100e870163ca000", batman))))
        assertNull("no title", PeanutsBuilds.parse("format\t1\nbase\t$batman\n"))
        assertNull("not a title ID", PeanutsBuilds.parse("title_id\tzelda\nbase\t$batman\n"))
    }

    @Test
    fun buildsAreFoundInThePeanutsFolderAndAFolderInIt() {
        val tree = MemoryTree()
        tree.put("0100E870163CA000/direct/nsp-direct.tsv", tsv("0100E870163CA000", batman))
        tree.put("0100E870163CA000/pack/main.bin", byteArrayOf(1))
        tree.put("Luigi/0100DCA0064A6000/direct/nsp-direct.tsv", tsv("0100DCA0064A6000", luigi))
        tree.put("Botw/01007EF00011E000/Botw.nup", byteArrayOf(1))
        assertEquals(mapOf(batman to "0100E870163CA000", luigi to "0100DCA0064A6000"), PeanutsBuilds.index(tree))
        assertEquals("another mount path", "0100DCA0064A6000", PeanutsBuilds.titleOf(PeanutsBuilds.index(tree), "/mnt/media_rw/A60D-BCE9/ROMs/switch/Luigi's Mansion 3 (World) (Rev 1).xci"))
    }

    @Test
    fun aBuildFolderChosenInsteadOfPeanutsIsFound() {
        // Seen on the device: the picker was taken into Peanuts/01007EF00011E000 and that folder chosen.
        val botw = "/storage/A60D-BCE9/ROMs/switch/Legend of Zelda, The - Breath of the Wild (World) (Expansion Pass).xci"
        val tree = MemoryTree()
        tree.put("direct/nsp-direct.tsv", tsv("01007EF00011E000", botw))
        tree.put("pack/main.bin", byteArrayOf(1))
        assertEquals(PeanutsTitle.Found("01007EF00011E000"), PeanutsBuilds.decide(tree, botw, learnt = null))
    }

    @Test
    fun theChosenFolderSaysWhetherItIsPeanutsOrOneGames() {
        val peanuts = MemoryTree()
        peanuts.put("0100E870163CA000/direct/nsp-direct.tsv", tsv("0100E870163CA000", batman))
        peanuts.put("01007EF00011E000/direct/nsp-direct.tsv", tsv("01007EF00011E000", luigi))
        // .nup ports count too, as on the device: Totk and Mario Kart beside the direct imports
        peanuts.put("Totk/0100F2C0115B6000/Totk.nup", ByteArray(0))
        peanuts.put("Mariokart8/0100152000022000/pack/game.tsv", ByteArray(0))
        assertEquals(PeanutsFolder.Builds("content://peanuts", 4), PeanutsBuilds.folderOf(peanuts, "content://peanuts"))
        // seen on the device: Peanuts/01007EF00011E000 chosen, so Batman wasn't found
        val one = MemoryTree()
        one.put("direct/nsp-direct.tsv", tsv("01007EF00011E000", luigi))
        assertEquals(PeanutsFolder.OneGame("content://botw"), PeanutsBuilds.folderOf(one, "content://botw"))
        assertEquals(PeanutsFolder.AccessLost, PeanutsBuilds.folderOf(null, "content://gone"))
    }

    @Test
    fun withoutABuildTheLearntTitleElseWhatsMissing() {
        val tree = MemoryTree()
        tree.put("0100E870163CA000/direct/nsp-direct.tsv", tsv("0100E870163CA000", batman))
        assertEquals(PeanutsTitle.Found("0100E870163CA000"), PeanutsBuilds.decide(tree, batman, learnt = null))
        assertEquals("from Eden", PeanutsTitle.Found("0100DCA0064A6000"), PeanutsBuilds.decide(tree, luigi, learnt = "0100DCA0064A6000"))
        assertEquals(PeanutsTitle.NotAdded, PeanutsBuilds.decide(tree, luigi, learnt = null))
        assertEquals(PeanutsTitle.NoFolder, PeanutsBuilds.decide(null, luigi, learnt = null))
        val gone = object : dev.odinportal.lumen.core.romm.FileTree by MemoryTree() {
            override fun children(id: String): List<dev.odinportal.lumen.core.romm.FileTree.Entry> = throw IllegalArgumentException("moved")
        }
        assertEquals("moved or deleted", PeanutsTitle.NoFolder, PeanutsBuilds.decide(gone, luigi, learnt = null))
    }
}
