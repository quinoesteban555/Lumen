package dev.odinportal.lumen.core.library

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Switch games as native ports (user, 2026-12-07): Peanuts Native and Banana Native play the `switch` folder's games. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NativeSwitchTest {
    private val switch = Emulation.systemForFolder("switch")!!

    @Test
    fun theSwitchFolderHoldsNativePortsPlayedByPeanutsThenBanana() {
        assertTrue(Emulation.isGameFile(switch, "Pokémon Legends Z-A [0100F43008C44000].nutshell"))
        assertTrue(Emulation.isGameFile(switch, "Metroid Dread.nup"))
        assertEquals("Pokémon Legends Z-A", Emulation.titleOf("Pokémon Legends Z-A [0100F43008C44000].nutshell"))
        assertEquals("dev.nxnative.android.peanuts", Emulation.resolveEmulator(switch, { true }, fileName = "Game.nup")?.packageName)
        assertEquals("dev.bananative.android", Emulation.resolveEmulator(switch, { it == "dev.bananative.android" }, fileName = "Game.nup")?.packageName)
        assertEquals("Banana Native", Emulation.emulatorName("dev.bananative.android"))
        assertTrue("kept out of the Android tab", "dev.nxnative.android.peanuts" in Emulation.emulatorPackages)
    }

    /** Eden plays dumps (.nsp, .xci) first; a native port's .nup only Peanuts or Banana, which can't open an .xci. */
    @Test
    fun eachSwitchFileGoesToAnEmulatorThatOpensIt() {
        val all = { _: String -> true }
        assertEquals("dev.eden.eden_emulator", Emulation.resolveEmulator(switch, all, fileName = "Game.xci")?.packageName)
        assertEquals("dev.eden.eden_emulator", Emulation.resolveEmulator(switch, all, fileName = "Game.nsp")?.packageName)
        assertEquals("dev.nxnative.android.peanuts", Emulation.resolveEmulator(switch, all, fileName = "Game.nup")?.packageName)
        assertEquals("dev.nxnative.android.peanuts", Emulation.resolveEmulator(switch, all, gameChoice = "dev.eden.eden_emulator", fileName = "Game.nup")?.packageName)
        assertEquals(null, Emulation.resolveEmulator(switch, { it == "dev.nxnative.android.peanuts" }, fileName = "Game.xci"))
        assertEquals("Eden", Emulation.emulatorName("dev.eden.eden_emulator"))
    }

    @Test
    fun aPeanutsEntryAlsoCarriesItsTitleId() {
        assertEquals("01007EF00011E000", Emulation.nutshellTitleId("/storage/emulated/0/ROMs/switch/Zelda [01007ef00011e000].nutshell"))
        assertEquals(null, Emulation.nutshellTitleId("/storage/emulated/0/ROMs/switch/Zelda [01007EF00011E000].nup"))
    }

    @Test
    fun aGameStartsThroughTheAppsLaunchAliasWithItsPath() {
        val banana = Emulation.resolveEmulator(switch, { it == "dev.bananative.android" })!!
        val intent = Emulation.intent(banana, Uri.parse("content://x/document/primary%3AROMs%2Fswitch%2Fgame.nup"), "primary:ROMs/switch/game.nup", "Game")

        assertEquals("dev.bananative.android/dev.bananative.android.Launch", intent.component!!.flattenToString())
        assertEquals("/storage/emulated/0/ROMs/switch/game.nup", intent.getStringExtra("game"))
    }
}
