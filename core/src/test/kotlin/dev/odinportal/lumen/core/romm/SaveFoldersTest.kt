package dev.odinportal.lumen.core.romm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

/** Eden's Switch saves, Switch title IDs, and Android/data reached through Shizuku. */
class SwitchSavesTest {
    private val profile = "nand/user/save/0000000000000000/A5BF017C06C0648616731DD61EB00396"

    @Test
    fun anEdenSaveIsTheTitlesFolderInTheProfileThatPlayedLast() {
        val tree = MemoryTree()
        tree.put("$profile/01007EF00011E000/0/game_data.sav", byteArrayOf(1), at = 5)
        tree.put("nand/user/save/0000000000000000/F64B9479FE9A0A69D8962846C5866CCB/01007EF00011E000/0/game_data.sav", byteArrayOf(2), at = 9)
        tree.put("$profile/0100DCA0064A6000/LMnis.save", byteArrayOf(3))
        val save = SwitchSaveFolder(tree).find("01007EF00011E000")!!
        assertEquals("F64B9479FE9A0A69D8962846C5866CCB", save.folder)
        assertEquals(listOf("01007EF00011E000/0/game_data.sav"), unzipSave(save.bytes, depth = 8).map { it.first })
        assertNull(SwitchSaveFolder(tree).find("0100A5C00D162000"))
    }

    @Test
    fun thePickedFolderMayBeEdensUserOrSave() {
        for (prefix in listOf("nand/user/save/", "user/save/", "save/", "")) {
            val tree = MemoryTree()
            tree.put("${prefix}0000000000000000/A5BF017C06C0648616731DD61EB00396/01007EF00011E000/option.sav", byteArrayOf(4))
            assertEquals(prefix, "A5BF017C06C0648616731DD61EB00396", SwitchSaveFolder(tree).find("01007EF00011E000")!!.folder)
        }
    }

    @Test
    fun aSaveFromTheServerOnlyWritesItsOwnTitleAndNeedsAProfile() {
        val tree = MemoryTree()
        val zip = zipSave(listOf("01007EF00011E000/0/game_data.sav" to byteArrayOf(1), "0100DCA0064A6000/x.save" to byteArrayOf(2), "01007EF00011E000/../../x" to byteArrayOf(3)))
        try {
            SwitchSaveFolder(tree).write(null, "01007EF00011E000.zip", zip)
            fail("no profile yet")
        } catch (e: java.io.IOException) {
            assertEquals("Start Eden once, then try again.", e.message)
        }
        tree.folder(tree.folder(tree.folder(tree.folder("", "user"), "save"), "0000000000000000"), "A5BF017C06C0648616731DD61EB00396")
        SwitchSaveFolder(tree).write(null, "01007EF00011E000.zip", zip)
        assertEquals(setOf("user/save/0000000000000000/A5BF017C06C0648616731DD61EB00396/01007EF00011E000/0/game_data.sav"), tree.files.keys)
    }

    @Test
    fun aPeanutsSaveIsItsTitlesFolderZippedLikeEdens() {
        val tree = MemoryTree()
        tree.put("saves/0100DCA0064A6000/LM1Ahotel.save", byteArrayOf(1), at = 9)
        tree.put("saves/0100DCA0064A6000.work/LM1Ahotel.save", byteArrayOf(9))
        tree.put("saves/0100E870163CA000/BmGame/SaveData/Save0.sgd", byteArrayOf(2))
        val save = PeanutsSaveFolder(tree).find("0100DCA0064A6000")!!
        assertEquals("only the saved copy, not the one in play", listOf("0100DCA0064A6000/LM1Ahotel.save" to listOf<Byte>(1)), unzipSave(save.bytes, depth = 8).map { it.first to it.second.toList() })
        assertEquals(9L, save.modifiedAt)
        assertNull(PeanutsSaveFolder(tree).find("0100A5C00D162000"))
    }

    @Test
    fun aSaveFromTheServerGoesIntoPeanutsCopyAndItsWorkCopy() {
        val tree = MemoryTree()
        tree.put("saves/0100DCA0064A6000.work/LM1Ahotel.save", byteArrayOf(9))
        val zip = zipSave(listOf("0100DCA0064A6000/LM1Ahotel.save" to byteArrayOf(1), "0100E870163CA000/x" to byteArrayOf(2)))
        PeanutsSaveFolder(tree).write(null, "0100DCA0064A6000.zip", zip)
        assertArrayEquals(byteArrayOf(1), tree.files["saves/0100DCA0064A6000/LM1Ahotel.save"])
        assertArrayEquals(byteArrayOf(1), tree.files["saves/0100DCA0064A6000.work/LM1Ahotel.save"])
        assertEquals("only its own title", 2, tree.files.size)

        // a game Peanuts hasn't played: no work copy made
        val fresh = MemoryTree()
        PeanutsSaveFolder(fresh).write(null, "0100DCA0064A6000.zip", zip)
        assertEquals(setOf("saves/0100DCA0064A6000/LM1Ahotel.save"), fresh.files.keys)
        assertEquals(SaveEmulator.PEANUTS, SaveEmulator.of("dev.nxnative.android.peanuts"))
    }

    @Test
    fun aTitleIdComesFromTheNameElseFromTheNspsTicket() {
        assertEquals("0100A5C00D162000", SwitchTitleId.of("Cuphead__0100A5C00D162000(axekin.fr).nsp", null))
        assertEquals("the update's game", "0100E870163CA000", SwitchTitleId.of("Batman [0100E870163CA800][v65536].nsp", null))
        assertNull(SwitchTitleId.of("Super Smash Bros. Ultimate (World).xci", null))
        val names = listOf("a1b2.nca", "01007ef00011e0000000000000000005.tik")
        val table = names.joinToString("\u0000", postfix = "\u0000").toByteArray()
        val pfs0 = java.nio.ByteBuffer.allocate(16 + names.size * 24 + table.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("PFS0".toByteArray()); putInt(names.size); putInt(table.size); putInt(0)
            var at = 0
            for (name in names) {
                putLong(0); putLong(0); putInt(at); putInt(0)
                at += name.length + 1
            }
            put(table)
        }.array()
        val source = object : PspDiscId.Source {
            override val size = pfs0.size.toLong()
            override fun read(offset: Long, length: Int) = pfs0.copyOfRange(offset.toInt(), minOf(pfs0.size, offset.toInt() + length))
        }
        assertEquals("01007EF00011E000", SwitchTitleId.of("Zelda BotW.nsp", source))
        assertNull(SwitchTitleId.of("Zelda BotW.xci", source))
    }

    @Test(expected = java.io.IOException::class)
    fun anAppDataFolderShizukuCannotReachIsAnErrorNotAnEmptyFolder() {
        val unreachable = object : AppDataFiles {
            override fun list(path: String): List<FileTree.Entry>? = null
            override fun read(path: String): ByteArray? = null
            override fun write(path: String, bytes: ByteArray) = false
            override fun makeFolder(path: String) = false
        }
        PspSaveFolder(AppDataTree(unreachable, "/storage/emulated/0/Android/data/org.ppsspp.ppsspp/files")).find("ULUS10041")
    }
}
