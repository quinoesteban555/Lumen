package dev.odinportal.lumen.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Save sync reaches only known emulators' Android/data files folders, and nothing outside them. */
class AppDataPolicyTest {
    private val eden = AppDataPolicy.filesOf("dev.eden.eden_emulator.nightly")

    @Test
    fun anEmulatorsFilesFolderAndWhatIsInItAreAllowed() {
        assertTrue(AppDataPolicy.allowed(eden))
        assertTrue(AppDataPolicy.allowed("$eden/nand/user/save/0000000000000000"))
        assertTrue(AppDataPolicy.allowed(AppDataPolicy.filesOf("org.ppsspp.ppsspp") + "/PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN"))
        assertTrue(AppDataPolicy.allowed(AppDataPolicy.filesOf("dev.nxnative.android.peanuts") + "/saves/0100DCA0064A6000.work/LM1Ahotel.save"))
    }

    @Test
    fun otherAppsFoldersAndWaysOutAreRefused() {
        assertFalse(AppDataPolicy.allowed("/storage/emulated/0/Android/data/com.whatsapp/files"))
        assertFalse("the package folder itself", AppDataPolicy.allowed("/storage/emulated/0/Android/data/org.ppsspp.ppsspp"))
        assertFalse(AppDataPolicy.allowed("/storage/emulated/0/Android/data/org.ppsspp.ppsspp/cache/x"))
        assertFalse(AppDataPolicy.allowed("$eden/../../com.whatsapp/files"))
        assertFalse(AppDataPolicy.allowed("$eden/./nand"))
        assertFalse(AppDataPolicy.allowed("$eden//nand"))
        assertFalse(AppDataPolicy.allowed("$eden/"))
        assertFalse(AppDataPolicy.allowed("$eden/nand\u0000"))
        assertFalse(AppDataPolicy.allowed("$eden\\..\\x"))
        assertFalse(AppDataPolicy.allowed("/data/data/org.ppsspp.ppsspp/files"))
        assertFalse(AppDataPolicy.allowed("/sdcard/Android/data/org.ppsspp.ppsspp/files"))
    }

    @Test
    fun entriesGoBackAndForthAndBadOnesAreDropped() {
        val entry = AppDataEntry("game_data.sav", false, 1234)
        assertEquals(entry, AppDataPolicy.decode(AppDataPolicy.encode(entry)))
        assertEquals(AppDataEntry("0", true, 7), AppDataPolicy.decode("d/7/0"))
        assertNull(AppDataPolicy.decode("x/7/a"))
        assertNull(AppDataPolicy.decode("f/7/"))
        assertNull(AppDataPolicy.decode("f/x/a"))
        assertNull(AppDataPolicy.decode("f/7/a/b"))
    }
}
