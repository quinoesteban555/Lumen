package dev.odinportal.lumen.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which emulator a ROM plays in: its own choice, then its system's, then the first installed. */
class EmulatorChoiceTest {
    private val psx = Emulation.system("psx")!!
    private val duck = "com.github.stenzek.duckstation"
    private val retro = "com.retroarch.aarch64"
    private val retro32 = "com.retroarch.ra32"

    private fun installed(vararg packages: String): (String) -> Boolean = { it in packages }

    @Test
    fun theGamesChoiceComesBeforeTheSystemsAndTheSystemsBeforeTheFirstInstalled() {
        val all = installed(duck, retro, retro32)
        assertEquals(duck, Emulation.resolveEmulator(psx, all)?.packageName)
        assertEquals(retro, Emulation.resolveEmulator(psx, all, systemChoice = retro)?.packageName)
        assertEquals(retro32, Emulation.resolveEmulator(psx, all, gameChoice = retro32, systemChoice = retro)?.packageName)
    }

    @Test
    fun aChoiceThatIsNotInstalledOrNotForTheSystemFallsBack() {
        // the game's pick is gone: the system's
        assertEquals(retro, Emulation.resolveEmulator(psx, installed(duck, retro), gameChoice = retro32, systemChoice = retro)?.packageName)
        // both gone: the first installed
        assertEquals(duck, Emulation.resolveEmulator(psx, installed(duck), gameChoice = retro32, systemChoice = retro)?.packageName)
        // PPSSPP doesn't play PlayStation games
        assertEquals(duck, Emulation.resolveEmulator(psx, installed(duck, "org.ppsspp.ppsspp"), gameChoice = "org.ppsspp.ppsspp")?.packageName)
        assertNull(Emulation.resolveEmulator(psx, installed(), gameChoice = duck))
    }

    @Test
    fun discoveryGivesEachRomItsResolvedEmulator() {
        val docId = "primary:ROMs/psx/Crash Bandicoot (USA).chd"
        val uri = "content://com.android.externalstorage.documents/tree/primary%3AROMs/document/x"
        val id = GameIds.rom("psx", docId)
        val all = installed(duck, retro)

        val plain = EmulationSource.entry(psx, docId, "Crash Bandicoot (USA).chd", uri, EmulatorChoices(), all)
        assertEquals(id, plain.id)
        assertEquals("Crash Bandicoot", plain.title)
        assertEquals(duck, plain.packageName)
        assertEquals(duck, plain.launchExtras[Emulation.EXTRA_EMULATOR])
        assertEquals(InstallState.INSTALLED, plain.installState)

        val bySystem = EmulationSource.entry(psx, docId, "x.chd", uri, EmulatorChoices(systems = mapOf("psx" to retro)), all)
        assertEquals(retro, bySystem.packageName)
        assertEquals(retro, bySystem.launchExtras[Emulation.EXTRA_EMULATOR])

        val byGame = EmulationSource.entry(
            psx, docId, "x.chd", uri, EmulatorChoices(systems = mapOf("psx" to retro), games = mapOf(id to duck)), all,
        )
        assertEquals(duck, byGame.packageName)

        // another game's choice doesn't count
        val other = EmulationSource.entry(psx, docId, "x.chd", uri, EmulatorChoices(games = mapOf("rom:psx:other" to retro)), all)
        assertEquals(duck, other.packageName)

        val none = EmulationSource.entry(psx, docId, "x.chd", uri, EmulatorChoices(), installed())
        assertEquals("", none.packageName)
        assertFalse(Emulation.EXTRA_EMULATOR in none.launchExtras)
        assertEquals(InstallState.UNKNOWN, none.installState)
    }

    @Test
    fun aGamesPickMadeTheSystemsDefaultLeavesTheGameFollowingIt() {
        val id = GameIds.rom("psx", "primary:ROMs/psx/a.chd")
        val choices = EmulatorChoices(systems = mapOf("psx" to duck), games = mapOf(id to retro, "other" to duck))
            .withSystemFromGame(id, "psx", retro)
        assertEquals(mapOf("psx" to retro), choices.systems)
        assertEquals(mapOf("other" to duck), choices.games)
        assertEquals(retro, EmulationSource.entry(psx, "primary:ROMs/psx/a.chd", "a.chd", "content://x", choices, installed(duck, retro)).packageName)
    }

    @Test
    fun choicesSurviveTheirPreferenceForm() {
        val map = mapOf("rom:psx:primary:ROMs/psx/A = B.chd" to duck, "psx" to retro)
        assertEquals(map, EmulatorChoices.decode(EmulatorChoices.encode(map)))
        assertEquals(emptyMap<String, String>(), EmulatorChoices.decode(setOf("broken", "=x", "y=")))
        assertEquals(emptyMap<String, String>(), EmulatorChoices.decode(null))
    }

    @Test
    fun xbox360DiscImagesPlayInXenDroidPlusThenXenDroid() {
        val x360 = Emulation.systemForFolder("xbox360")!!
        assertEquals("xbox360", x360.id)
        assertTrue(Emulation.isGameFile(x360, "Forza Horizon (USA) (En,Ja,Fr).iso"))
        assertTrue(Emulation.isGameFile(x360, "Game.zar"))
        // an unpacked game's executables aren't listed: SvR's default.xex, defaultSVR07.xex... would each be a "game"
        assertFalse(Emulation.isGameFile(x360, "default.xex"))
        assertFalse(Emulation.isGameFile(x360, "defaultSVR07.xex"))
        assertEquals(setOf("xbox360"), Emulation.igdbPlatformsFor(GameSource.EMULATION.name, mapOf(Emulation.EXTRA_SYSTEM to "xbox360")))

        val fork = "xendroid.compose.fork"
        val plain = "xendroid.compose"
        assertEquals(fork, Emulation.resolveEmulator(x360, installed(plain, fork))?.packageName)
        assertEquals(plain, Emulation.resolveEmulator(x360, installed(plain))?.packageName)
        // both are launched like ES-DE does: the disc image as the intent's data, on XenDroid's own activity name
        x360.emulators.filter { it.packageName.startsWith("xendroid") }.forEach {
            it as EmulatorLaunch.Saf
            assertEquals("xendroid.compose.EmulatorHostActivity", it.activity)
            assertNull(it.extra)
        }
        assertEquals("XenDroid+", Emulation.emulatorName(fork))
        assertEquals("XenDroid", Emulation.emulatorName(plain))
        // then aX360e (the document in game_uri) and Xenra, as ES-DE lists them
        val ax360e = Emulation.resolveEmulator(x360, installed("aenu.ax360e")) as EmulatorLaunch.Saf
        assertEquals("aenu.intent.action.AX360E", ax360e.action)
        assertEquals("game_uri", ax360e.extra)
        assertEquals("Xenra", Emulation.emulatorName(Emulation.resolveEmulator(x360, installed("Ali.Xanite"))!!.packageName))
    }

    @Test
    fun originalXboxDiscsPlayInHakuXAndVita3kIsAnEmulatorNotAGame() {
        val xbox = Emulation.systemForFolder("xbox")!!
        assertTrue(Emulation.isGameFile(xbox, "Halo (USA).iso"))
        assertTrue(Emulation.isGameFile(xbox, "Halo 2.xiso"))
        val haku = Emulation.resolveEmulator(xbox, installed("com.rfandango.haku_x", "Ali.Xanite")) as EmulatorLaunch.Saf
        assertEquals("com.rfandango.haku_x", haku.packageName)
        assertEquals("com.rfandango.haku_x.LauncherActivity", haku.activity)
        assertNull(haku.extra)
        assertEquals("hakuX", Emulation.emulatorName(haku.packageName))
        // a 360 disc stays a 360 game: the folders are apart
        assertEquals("xbox360", Emulation.systemForFolder("xbox360")!!.id)

        // Vita3K+ can't start a game from Lumen yet, but it's an emulator: kept out of the Android tab
        assertTrue("org.vita3kplus.emulator" in Emulation.emulatorPackages)
        assertTrue(Emulation.systems.none { s -> s.emulators.any { it.packageName == "org.vita3kplus.emulator" } })
        assertEquals("Vita3K+", Emulation.emulatorName("org.vita3kplus.emulator"))
    }

    @Test
    fun ps2PlaysInArmsx2WhenNetherSx2IsMissingAndDsInMelonDsDualDs() {
        val ps2 = Emulation.system("ps2")!!
        val nether = "xyz.aethersx2.android"
        val armsx2 = "com.armsx2"
        assertEquals(armsx2, Emulation.resolveEmulator(ps2, installed(armsx2))?.packageName)
        // both installed: NetherSX2 stays the default, ARMSX2 is a choice (the PS2 row in Settings > Emulators)
        assertEquals(nether, Emulation.resolveEmulator(ps2, installed(nether, armsx2))?.packageName)
        assertEquals(armsx2, Emulation.resolveEmulator(ps2, installed(nether, armsx2), systemChoice = armsx2)?.packageName)
        // ES-DE's launch: ARMSX2's MainActivity with the disc image as the intent's data
        val armsx2Launch = ps2.emulators.single { it.packageName == armsx2 } as EmulatorLaunch.Saf
        assertEquals("com.armsx2.MainActivity", armsx2Launch.activity)
        assertNull(armsx2Launch.extra)
        assertEquals("ARMSX2", Emulation.emulatorName(armsx2))

        val nds = Emulation.system("nds")!!
        val dualds = "me.magnum.melondualds"
        assertEquals(dualds, Emulation.resolveEmulator(nds, installed(dualds))?.packageName)
        val dualdsLaunch = nds.emulators.single { it.packageName == dualds } as EmulatorLaunch.Saf
        assertEquals("me.magnum.melonds.ui.emulator.EmulatorActivity", dualdsLaunch.activity)
        assertEquals("me.magnum.melondualds.LAUNCH_ROM", dualdsLaunch.action)
        assertEquals("uri", dualdsLaunch.extra)
        assertEquals("melonDS DualDS", Emulation.emulatorName(dualds))
    }

    @Test
    fun switchWiiUAndPs3PlayInTheirEmulatorsAsEsDeLaunchesThem() {
        val switch = Emulation.systemForFolder("switch")!!
        assertTrue(Emulation.isGameFile(switch, "Cuphead__0100A5C00D162000(axekin.fr).nsp"))
        assertTrue(Emulation.isGameFile(switch, "Super Smash Bros. Ultimate (World) (Rev 1).xci"))
        assertFalse(Emulation.isGameFile(switch, "systeminfo.txt"))
        assertEquals("Cuphead", Emulation.titleOf("Cuphead__0100A5C00D162000(axekin.fr).nsp"))
        assertEquals("Batman Arkham Asylum", Emulation.titleOf("Batman Arkham Asylum [0100E870163CA000][USA][v0](axekin.fr).nsp"))
        // DLC and updates sit beside the games but aren't games
        assertTrue(EmulationSource.isAddOnFolder("DLC"))
        assertTrue(EmulationSource.isAddOnFolder("updates"))
        assertFalse(EmulationSource.isAddOnFolder("Zelda"))

        val nightly = "dev.eden.eden_emulator.nightly"
        assertEquals(nightly, Emulation.resolveEmulator(switch, installed(nightly))?.packageName)
        assertEquals("dev.eden.eden_emulator", Emulation.resolveEmulator(switch, installed(nightly, "dev.eden.eden_emulator"))?.packageName)
        val eden = switch.emulators.single { it.packageName == nightly } as EmulatorLaunch.Saf
        assertEquals("org.yuzu.yuzu_emu.activities.EmulationActivity", eden.activity)
        assertEquals("android.nfc.action.TECH_DISCOVERED", eden.action)
        assertNull(eden.extra)
        assertEquals("Eden Nightly", Emulation.emulatorName(nightly))
        assertEquals("Eden", Emulation.emulatorName("dev.eden.eden_emulator"))
        // an Eden build under Genshin Impact's package isn't listed: the real game would turn into an emulator
        assertFalse("com.miHoYo.Yuanshen" in Emulation.emulatorPackages)

        val wiiu = Emulation.systemForFolder("wiiu")!!
        assertTrue(Emulation.isGameFile(wiiu, "Mario Kart 8.wua"))
        val cemu = Emulation.resolveEmulator(wiiu, installed("info.cemu.cemu")) as EmulatorLaunch.Saf
        assertEquals("info.cemu.cemu.emulation.EmulationActivity", cemu.activity)
        assertNull(cemu.extra)
        assertEquals("Cemu", Emulation.emulatorName("info.cemu.cemu"))

        val ps3 = Emulation.systemForFolder("ps3")!!
        assertTrue(Emulation.isGameFile(ps3, "Demon's Souls.iso"))
        val aps3e = Emulation.resolveEmulator(ps3, installed("aenu.aps3e", "com.armsx3")) as EmulatorLaunch.Saf
        assertEquals("aenu.intent.action.APS3E", aps3e.action)
        assertEquals("iso_uri", aps3e.extra)
        val armsx3 = Emulation.resolveEmulator(ps3, installed("aenu.aps3e", "com.armsx3"), systemChoice = "com.armsx3") as EmulatorLaunch.Path
        assertEquals("path", armsx3.extra)
        assertEquals("ARMSX3", Emulation.emulatorName("com.armsx3"))
    }

    @Test
    fun newerEmulatorsAreChoicesAfterTheOnesAlreadyThereAndLaunchTheirOwnWay() {
        val retroN64 = Emulation.system("n64")!!
        // Joey64: Android's VIEW of the ROM; RetroArch stays the default beside it
        assertEquals(EmulatorLaunch.Open("com.joeysretro.joey64"), Emulation.resolveEmulator(retroN64, installed("com.joeysretro.joey64")))
        assertEquals(retro, Emulation.resolveEmulator(retroN64, installed(retro, "com.joeysretro.joey64"))?.packageName)
        assertEquals("Joey64", Emulation.emulatorName("com.joeysretro.joey64"))

        // PokeDaisy plays Game Boy to 3DS by the ROM's path in `rom`
        for (id in listOf("gb", "gbc", "gba", "nds", "n3ds")) {
            val daisy = Emulation.resolveEmulator(Emulation.system(id)!!, installed("com.pokedaisy.app")) as EmulatorLaunch.Path
            assertEquals("com.pokedaisy.app.LaunchActivity", daisy.activity)
            assertEquals("rom", daisy.extra)
        }
        assertEquals("PokeDaisy", Emulation.emulatorName("com.pokedaisy.app"))

        // Pizza Boy DS: the ROM's document in `rom_uri`; melonDS stays first
        val nds = Emulation.system("nds")!!
        val pbds = Emulation.resolveEmulator(nds, installed("com.pizzaemulators.pbds")) as EmulatorLaunch.Saf
        assertEquals("com.pizzaemulators.pbds.MainActivity", pbds.activity)
        assertEquals("rom_uri", pbds.extra)
        assertEquals("me.magnum.melonds", Emulation.resolveEmulator(nds, installed("com.pizzaemulators.pbds", "me.magnum.melonds"))?.packageName)
        assertEquals("Pizza Boy DS", Emulation.emulatorName("com.pizzaemulators.pbds"))

        // ARMSX1 opens PlayStation discs by path, after DuckStation
        val armsx1 = Emulation.resolveEmulator(psx, installed("com.nanodata.armsx")) as EmulatorLaunch.Path
        assertEquals("com.armsx2.BootSplashActivity", armsx1.activity)
        assertEquals("path", armsx1.extra)
        assertEquals(duck, Emulation.resolveEmulator(psx, installed("com.nanodata.armsx", duck))?.packageName)
        assertEquals("ARMSX1", Emulation.emulatorName("com.nanodata.armsx"))

        // azahar-rf: Azahar's activity under the fork's package
        val fork = Emulation.resolveEmulator(Emulation.system("n3ds")!!, installed("io.github.rfandango.azahar")) as EmulatorLaunch.Saf
        assertEquals("org.citra.citra_emu.activities.EmulationActivity", fork.activity)
        assertEquals("azahar-rf", Emulation.emulatorName("io.github.rfandango.azahar"))
        for (pkg in listOf("com.joeysretro.joey64", "com.pokedaisy.app", "com.pizzaemulators.pbds", "com.nanodata.armsx", "io.github.rfandango.azahar", "dev.eden.nx2")) {
            assertTrue("$pkg is an emulator, not an Android game", pkg in Emulation.emulatorPackages)
        }
    }

    @Test
    fun switch2DumpsHaveTheirOwnSystemInEdenNx2AndALooseDumpStaysSwitch() {
        val switch2 = Emulation.systemForFolder("switch2")!!
        assertEquals(Emulation.SWITCH_2, switch2.id)
        assertEquals(switch2, Emulation.systemForFolder("Nintendo Switch 2"))
        val nx2 = Emulation.resolveEmulator(switch2, installed("dev.eden.nx2", "dev.eden.eden_emulator")) as EmulatorLaunch.Saf
        assertEquals("dev.eden.nx2", nx2.packageName)
        assertEquals("org.yuzu.yuzu_emu.activities.EmulationActivity", nx2.activity)
        assertEquals("Eden NX2", Emulation.emulatorName("dev.eden.nx2"))
        // Eden plays Switch games, not Switch 2 ones
        assertNull(Emulation.resolveEmulator(switch2, installed("dev.eden.eden_emulator")))
        assertEquals("switch", Emulation.systemForFile("Zelda.nsp")?.id)
        assertEquals("switch", Emulation.systemForFile("Zelda.xcz")?.id)
    }

    @Test
    fun aCompressedSwitchDumpStaysCompressedAndPlaysOnlyWhereItOpens() {
        // Lumen keeps .nsz/.xcz as they are: Kenji-NX and Skyline can't open them, so Eden plays them
        val switch = Emulation.system("switch")!!
        val kenji = "org.kenjinx.android"
        assertNull(Emulation.resolveEmulator(switch, installed(kenji, "skyline.emu"), fileName = "Zelda.nsz"))
        assertEquals("dev.eden.eden_emulator", Emulation.resolveEmulator(switch, installed(kenji, "dev.eden.eden_emulator"), gameChoice = kenji, fileName = "Zelda.xcz")?.packageName)
        assertEquals(kenji, Emulation.resolveEmulator(switch, installed(kenji, "dev.eden.eden_emulator"), gameChoice = kenji, fileName = "Zelda.nsp")?.packageName)
    }

    @Test
    fun windowsShortcutsPlayInWinlatorAndEachBuildIsAChoice() {
        val windows = Emulation.systemForFolder("windows")!!
        assertTrue(Emulation.isGameFile(windows, "MCC Launcher.desktop"))
        assertFalse(Emulation.isGameFile(windows, "systeminfo.txt"))
        assertEquals("MCC Launcher", Emulation.titleOf("MCC Launcher.desktop"))

        val vanilla = "com.winlator.vanilla"
        val ludashi = "com.ludashi.benchmark"
        assertEquals(vanilla, Emulation.resolveEmulator(windows, installed(vanilla, ludashi))?.packageName)
        assertEquals(ludashi, Emulation.resolveEmulator(windows, installed(vanilla, ludashi), gameChoice = ludashi)?.packageName)
        windows.emulators.forEach {
            it as EmulatorLaunch.Path
            assertEquals("com.winlator.cmod.XServerDisplayActivity", it.activity)
            assertEquals("shortcut_path", it.extra)
        }
        assertEquals("Winlator", Emulation.emulatorName(vanilla))
        assertEquals("Winlator Ludashi", Emulation.emulatorName(ludashi))
        // Winlator is an emulator, not an Android game
        assertTrue(vanilla in Emulation.emulatorPackages)
    }

    @Test
    fun emulatorsHaveTheirNamesAndTwoOfOneNameSayTheirPackage() {
        assertEquals("DuckStation", Emulation.emulatorName(duck))
        assertEquals("RetroArch", Emulation.emulatorName(retro))
        assertEquals("RetroArch", Emulation.emulatorLabel(retro, listOf(duck, retro)))
        assertEquals("RetroArch ($retro32)", Emulation.emulatorLabel(retro32, listOf(duck, retro, retro32)))
        assertEquals("com.example.emu", Emulation.emulatorLabel("com.example.emu", listOf("com.example.emu")))
    }

    @Test
    fun aGamesRunnerIsSetAndCleared() {
        val choices = EmulatorChoices().withRunner("gamenative:STEAM:1", "com.winlator.cmod")
        assertEquals(mapOf("gamenative:STEAM:1" to "com.winlator.cmod"), choices.runners)
        assertEquals(emptyMap<String, String>(), choices.withRunner("gamenative:STEAM:1", null).runners)
    }
}
