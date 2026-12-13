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
        assertEquals("Peanuts reads a dump it built", "dev.nxnative.android.peanuts", Emulation.resolveEmulator(switch, { it == "dev.nxnative.android.peanuts" }, fileName = "Game.xci")?.packageName)
        assertEquals(null, Emulation.resolveEmulator(switch, { it == "dev.bananative.android" }, fileName = "Game.xci"))
        assertEquals("Eden", Emulation.emulatorName("dev.eden.eden_emulator"))
    }

    /** Reddit, 2.0.0: Eden Nightly installed, yet Play said no Switch emulator was installed. */
    @Test
    fun edenNightlyAndOtherEdenBuildsPlaySwitchDumps() {
        val builds = mapOf(
            "dev.eden.eden_emulator.nightly" to "Eden Nightly",
            "dev.legacy.eden_emulator" to "Eden Legacy",
            "dev.legacy.eden_emulator.nightly" to "Eden Legacy Nightly",
        )
        for ((pkg, name) in builds) {
            val eden = Emulation.resolveEmulator(switch, { it == pkg }, fileName = "Game.xci")
            assertEquals(pkg, eden?.packageName)
            assertEquals(name, Emulation.emulatorName(pkg))
            assertTrue("kept out of the Android tab", pkg in Emulation.emulatorPackages)
            val intent = Emulation.intent(eden!!, Uri.parse("content://x/document/primary%3AROMs%2Fswitch%2FGame.xci"), "primary:ROMs/switch/Game.xci", "Game")
            assertEquals("$pkg/org.yuzu.yuzu_emu.activities.EmulationActivity", intent.component!!.flattenToString())
            assertEquals("android.nfc.action.TECH_DISCOVERED", intent.action)
        }
        assertEquals("dev.eden.eden_emulator.nightly", Emulation.resolveEmulator(switch, { it == "dev.eden.eden_emulator.nightly" }, fileName = "Game.nsz")?.packageName)
    }

    @Test
    fun kenjiNxGetsTheGameInItsBootPath() {
        val kenji = Emulation.resolveEmulator(switch, { it == "org.kenjinx.android" }, fileName = "Game.nsp")!!
        val uri = Uri.parse("content://x/document/primary%3AROMs%2Fswitch%2FGame.nsp")
        val intent = Emulation.intent(kenji, uri, "primary:ROMs/switch/Game.nsp", "Game")
        assertEquals("org.kenjinx.android/org.kenjinx.android.MainActivity", intent.component!!.flattenToString())
        assertEquals("org.kenjinx.android.LAUNCH_GAME", intent.action)
        assertEquals(uri.toString(), intent.getStringExtra("bootPath"))
        assertEquals("Kenji-NX", Emulation.emulatorName("org.kenjinx.android"))
    }

    @Test
    fun noEmulatorNamesOnlyTheAppsThatOpenTheFile() {
        assertEquals("No emulator for Nintendo Switch is installed. Install Eden, Eden Duo, Kenji-NX, Skyline or Peanuts Native.", Emulation.missingEmulatorMessage(switch, "Game.xci"))
        assertEquals("No emulator for Nintendo Switch is installed. Install Peanuts Native or Banana Native.", Emulation.missingEmulatorMessage(switch, "Game.nup"))
    }

    @Test
    fun aPeanutsEntryAlsoCarriesItsTitleId() {
        assertEquals("01007EF00011E000", Emulation.nutshellTitleId("/storage/emulated/0/ROMs/switch/Zelda [01007ef00011e000].nutshell"))
        assertEquals(null, Emulation.nutshellTitleId("/storage/emulated/0/ROMs/switch/Zelda [01007EF00011E000].nup"))
    }

    @Test
    fun aDumpPeanutsBuiltStartsWithItsTitleId() {
        val peanuts = Emulation.resolveEmulator(switch, { it == "dev.nxnative.android.peanuts" }, fileName = "Batman [0100E870163CA000].xci")!!
        val doc = "A60D-BCE9:ROMs/switch/Batman Arkham Asylum [0100E870163CA000][USA][v0].nsp"
        val intent = Emulation.intent(peanuts, Uri.parse("content://x/document/" + Uri.encode(doc)), doc, "Batman")
        assertEquals("/storage/A60D-BCE9/ROMs/switch/Batman Arkham Asylum [0100E870163CA000][USA][v0].nsp", intent.getStringExtra("game"))
        assertEquals("from the path alone Peanuts refuses it", "0100E870163CA000", intent.getStringExtra("title_id"))

        assertEquals("not for a port", null, Emulation.peanutsDumpTitleId("dev.nxnative.android.peanuts", "/x/Batman [0100E870163CA000].nup"))
        assertEquals("not for Banana", null, Emulation.peanutsDumpTitleId("dev.bananative.android", "/x/Batman [0100E870163CA000].nsp"))
        assertEquals("no ID in the name", null, Emulation.peanutsDumpTitleId("dev.nxnative.android.peanuts", "/x/Luigi's Mansion 3 (World).xci"))
    }

    @Test
    fun aGameStartsThroughTheAppsLaunchAliasWithItsPath() {
        val banana = Emulation.resolveEmulator(switch, { it == "dev.bananative.android" })!!
        val intent = Emulation.intent(banana, Uri.parse("content://x/document/primary%3AROMs%2Fswitch%2Fgame.nup"), "primary:ROMs/switch/game.nup", "Game")

        assertEquals("dev.bananative.android/dev.bananative.android.Launch", intent.component!!.flattenToString())
        assertEquals("/storage/emulated/0/ROMs/switch/game.nup", intent.getStringExtra("game"))
    }
}
