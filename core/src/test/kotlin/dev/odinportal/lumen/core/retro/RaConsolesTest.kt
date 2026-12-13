package dev.odinportal.lumen.core.retro

import dev.odinportal.lumen.core.library.Emulation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaConsolesTest {
    @Test
    fun cartridgeSystemsHashWithTheirRules() {
        assertEquals(RaSystem(listOf(7, 81), RaHashMethod.NES), RaConsoles.forSystem("nes", "Game.nes"))
        assertEquals(RaSystem(listOf(3), RaHashMethod.SNES), RaConsoles.forSystem("snes", "Game.sfc"))
        assertEquals(RaSystem(listOf(2), RaHashMethod.N64), RaConsoles.forSystem("n64", "Game.v64"))
        assertEquals(RaSystem(listOf(4), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("gb", "Game.gb"))
        assertEquals(RaSystem(listOf(6), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("gbc", "Game.gbc"))
        assertEquals(RaSystem(listOf(5), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("gba", "Game.gba"))
        assertEquals(RaSystem(listOf(1), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("megadrive", "Game.md"))
        assertEquals(RaSystem(listOf(11), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("mastersystem", "Game.sms"))
        assertEquals(RaSystem(listOf(15), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("gamegear", "Game.gg"))
        assertEquals(RaSystem(listOf(25), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("atari2600", "Game.a26"))
        assertEquals(RaSystem(listOf(14), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("ngp", "Game.ngc"))
        assertEquals(RaSystem(listOf(53), RaHashMethod.WHOLE_FILE), RaConsoles.forSystem("wonderswan", "Game.wsc"))
        assertEquals(RaSystem(listOf(8), RaHashMethod.PC_ENGINE), RaConsoles.forSystem("pcengine", "Game.PCE"))
        assertEquals(RaSystem(listOf(27), RaHashMethod.ARCADE), RaConsoles.forSystem("arcade", "galaga.zip"))
    }

    @Test
    fun discSystemsMatchByTitle() {
        mapOf("psx" to 12, "ps2" to 21, "psp" to 41, "nds" to 18, "n3ds" to 62, "gc" to 16, "wii" to 19, "segacd" to 9, "dreamcast" to 40)
            .forEach { (system, console) -> assertEquals(system, RaSystem(listOf(console), RaHashMethod.TITLE), RaConsoles.forSystem(system, "Game.chd")) }
        assertEquals(RaSystem(listOf(76), RaHashMethod.TITLE), RaConsoles.forSystem("pcengine", "Game.cue"))
        assertEquals(RaSystem(listOf(1), RaHashMethod.TITLE), RaConsoles.forSystem("megadrive", "Game.m3u"))
    }

    @Test
    fun everyLumenSystemHasAConsole() {
        // RetroAchievements has none of these: their games simply have no achievements
        val notOnRa = setOf("xbox360", "xbox", "windows", "ps3", "switch", "switch2", "wiiu")
        Emulation.systems.filter { it.id !in notOnRa }.forEach { assertTrue(it.id, RaConsoles.forSystem(it.id, "x.bin") != null) }
        notOnRa.forEach { assertNull(it, RaConsoles.forSystem(it, "Game.iso")) }
        assertNull(RaConsoles.forSystem("unknown", "x.bin"))
    }

    @Test
    fun theParentFolderComesFromAPathLikeDocumentId() {
        assertEquals("nes", RetroAchievementsManager.parentFolder("primary:ROMs/arcade/nes/smb.zip"))
        assertNull(RetroAchievementsManager.parentFolder("msf:1234"))
    }
}

class RaTitlesTest {
    @Test
    fun tagsArticlesPunctuationAndAccentsAreIgnored() {
        val wanted = RaTitles.normalize("The Legend of Zelda: A Link to the Past")
        assertEquals("legendofzeldaalinktothepast", wanted)
        assertEquals(wanted, RaTitles.normalize("Legend of Zelda, The - A Link to the Past (USA) [!]"))
        assertEquals(RaTitles.normalize("Pokemon Red Version"), RaTitles.normalize("Pokémon Red Version (USA, Europe)"))
        assertEquals(RaTitles.normalize("Ratchet and Clank"), RaTitles.normalize("Ratchet & Clank"))
        assertEquals("finalfantasyvii", RaTitles.normalize("Final Fantasy VII (Disc 1)"))
    }

    @Test
    fun raNamesSplitAlternativesAndSkipHacksAndSubsets() {
        assertEquals(listOf("pokemonredversion", "pokemonblueversion"), RaTitles.raNames("Pokemon Red Version | Pokemon Blue Version"))
        assertEquals(listOf("supergame"), RaTitles.raNames("~Homebrew~ Super Game"))
        assertEquals(emptyList<String>(), RaTitles.raNames("~Hack~ Super Mario World: Hard"))
        assertEquals(emptyList<String>(), RaTitles.raNames("Super Mario World [Subset - Bonus]"))
    }
}
