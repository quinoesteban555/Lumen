package dev.odinportal.lumen.core.romm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where RetroArch, melonDS and PPSSPP keep saves, and that writing one never removes another. */
class SaveFoldersTest {
    @Test
    fun aFileSaveIsFoundInTheFolderOrOneDownAndTheNewestWins() {
        val tree = MemoryTree()
        tree.put("Zelda.sav", byteArrayOf(1), at = 5)
        tree.put("nds/Zelda.sav", byteArrayOf(2), at = 9)
        tree.put("nds/Zelda.nds", byteArrayOf(0))
        tree.put("$SAVE_BACKUPS/Zelda.sav", byteArrayOf(3), at = 99)
        val save = FileSaveFolder(tree, "sav").find("Zelda")!!
        assertEquals("nds", save.folder)
        assertArrayEquals(byteArrayOf(2), save.bytes)
        assertNull(FileSaveFolder(tree, "srm").find("Zelda"))
    }

    @Test
    fun aBackupGoesBesideTheSavesWithTheTimeInItsName() {
        val tree = MemoryTree()
        val folder = FileSaveFolder(tree, "srm")
        tree.put("mGBA/Zelda.srm", byteArrayOf(1))
        folder.backUp(folder.find("Zelda")!!, 0)
        assertEquals(1, tree.files.keys.count { it.startsWith("$SAVE_BACKUPS/Zelda (") && it.endsWith(").srm") })
        assertArrayEquals("the save itself stays", byteArrayOf(1), tree.files["mGBA/Zelda.srm"])
    }

    @Test
    fun aPspSaveIsTheSameZipForTheSameFiles() {
        val tree = MemoryTree()
        tree.put("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN", byteArrayOf(1))
        tree.put("PSP/SAVEDATA/ULUS10041SYS/SYS.BIN", byteArrayOf(2), at = 40)
        val folder = PspSaveFolder(tree)
        val first = folder.find("ULUS10041")!!
        assertEquals("ULUS10041.zip", first.name)
        assertEquals(40L, first.modifiedAt)
        assertEquals(first.md5, folder.find("ULUS10041")!!.md5)
        tree.put("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN", byteArrayOf(5))
        assertTrue(first.md5 != folder.find("ULUS10041")!!.md5)
        assertNull(folder.find("ULES00001"))
    }

    @Test
    fun thePickedFolderMayBeTheMemoryStickPspOrSavedata() {
        for (prefix in listOf("PSP/SAVEDATA/", "SAVEDATA/", "")) {
            val tree = MemoryTree()
            tree.put("${prefix}ULUS10041DATA00/DATA.BIN", byteArrayOf(1))
            assertArrayEquals(prefix, byteArrayOf(1), unzipSave(PspSaveFolder(tree).find("ULUS10041")!!.bytes).single().second)
        }
    }

    @Test
    fun writingAPspZipAddsAndReplacesButNeverRemovesOrStraysOutside() {
        val tree = MemoryTree()
        tree.put("PSP/SAVEDATA/ULUS10041DATA00/OLD.BIN", byteArrayOf(7))
        tree.put("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN", byteArrayOf(0))
        val zip = zipSave(
            listOf(
                "ULUS10041DATA00/DATA.BIN" to byteArrayOf(1),
                "ULUS10041DATA01/DATA.BIN" to byteArrayOf(2),
                "ULES00001SAVE/DATA.BIN" to byteArrayOf(3),
                "../evil.bin" to byteArrayOf(4),
                "ULUS10041DATA00/deep/x.bin" to byteArrayOf(5),
            ),
        )
        PspSaveFolder(tree).write(null, "ULUS10041.zip", zip)
        assertArrayEquals(byteArrayOf(1), tree.files["PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN"])
        assertArrayEquals(byteArrayOf(2), tree.files["PSP/SAVEDATA/ULUS10041DATA01/DATA.BIN"])
        assertArrayEquals("not in the zip: kept", byteArrayOf(7), tree.files["PSP/SAVEDATA/ULUS10041DATA00/OLD.BIN"])
        assertEquals(setOf("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN", "PSP/SAVEDATA/ULUS10041DATA00/OLD.BIN", "PSP/SAVEDATA/ULUS10041DATA01/DATA.BIN"), tree.files.keys)
    }

    @Test(expected = java.io.IOException::class)
    fun somethingThatIsNotAPspSaveIsRefused() {
        PspSaveFolder(MemoryTree()).write(null, "ULUS10041.zip", byteArrayOf(1, 2, 3))
    }
}
