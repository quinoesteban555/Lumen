package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.Emulation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A RomM server's answers (RomM 4's shapes, backend/endpoints) as Lumen reads them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomMTest {
    @Test
    fun platformsMapToLumensSystemsAndOthersAreLeftOut() {
        val platforms = RomMApi.parsePlatforms(
            """[{"id":1,"slug":"gbc","fs_slug":"gbc","name":"Game Boy Color","igdb_slug":"gbc","rom_count":3,"custom_name":null},
               {"id":2,"slug":"ngc","fs_slug":"gamecube","name":"GameCube","igdb_slug":"ngc","rom_count":1},
               {"id":3,"slug":"win","fs_slug":"win","name":"PC","igdb_slug":"win","rom_count":9}]""",
        )
        assertEquals(listOf("gbc", "gc", null), platforms.map { RomMApi.systemFor(it)?.id })
        assertEquals("Game Boy Color", platforms[0].name)
    }

    @Test
    fun aPageOfRomsAndAnOlderServersPlainListBothRead() {
        val (page, total) = RomMApi.parseRoms(
            """{"items":[{"id":11,"name":"uCity","fs_name":"uCity.gbc","fs_size_bytes":131072,"platform_id":1,"has_multiple_files":false},
                         {"id":12,"name":null,"fs_name":"Some Game (USA).gbc","fs_size_bytes":5,"platform_id":1}],"total":2,"limit":500,"offset":0}""",
        )
        assertEquals(2, total)
        assertEquals(listOf("uCity", "Some Game"), page.map { it.name })
        val (list, none) = RomMApi.parseRoms("""[{"id":1,"fs_name":"a.nes","platform_id":2}]""")
        assertNull(none)
        assertEquals("a.nes", list.single().fileName)
    }

    @Test
    fun aRomIsANotInstalledEmulatorGameOfItsSystem() {
        val rom = RomMRom(11, "uCity", "uCity.gbc", 131072, 1, false, null)
        val game = RomMApi.entry("abcd", rom, Emulation.system("gbc")!!, "http://192.168.1.50:8080")
        assertEquals("romm:abcd:11", game.id)
        assertEquals("gbc", game.launchExtras[Emulation.EXTRA_SYSTEM])
        assertTrue(RomMApi.isRomM(game.launchExtras))
        assertEquals(dev.odinportal.lumen.core.library.InstallState.NOT_INSTALLED, game.installState)
    }

    @Test
    fun plainHttpOnlyReachesTheHomeNetwork() {
        for (host in listOf("192.168.1.50", "10.0.0.2", "172.20.1.1", "localhost", "romm.local", "nas", "100.80.1.2")) assertTrue(host, RomMClient.isLocal(host))
        for (host in listOf("romm.example.com", "8.8.8.8", "172.32.0.1")) assertFalse(host, RomMClient.isLocal(host))
        assertEquals("http://192.168.1.50:8080", RomMClient.parseAddress("192.168.1.50:8080/").toString())
        assertNull(RomMClient.parseAddress("  "))
    }
}
