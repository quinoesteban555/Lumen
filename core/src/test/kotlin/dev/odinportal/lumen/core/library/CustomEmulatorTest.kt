package dev.odinportal.lumen.core.library

import android.net.Uri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CustomEmulatorTest {
    private val nightly = CustomEmulator("switch", "dev.eden.eden_nightly", "Eden Nightly | test", CustomLaunchStyle.YUZU)
    private val gopher = CustomEmulator("n64", "io.github.gopher64", "Gopher64")

    @After
    fun reset() {
        Emulation.custom = emptyList()
    }

    @Test
    fun anEmulatorSurvivesEncodingWhateverItsName() {
        assertEquals(nightly, CustomEmulator.decode(nightly.encode()))
        assertEquals(gopher, CustomEmulator.decode(gopher.encode()))
        assertNull(CustomEmulator.decode("nope|x.y|OPEN|y"))
        assertNull(CustomEmulator.decode("n64|not a package|OPEN|y"))
        assertNull(CustomEmulator.decode("n64|a.b|ROCKET|y"))
    }

    @Test
    fun choicesKeepTheCustomEmulatorsApartFromTheKnownOnes() {
        val choices = EmulatorChoices().withCustom(nightly).withCustom(gopher).withCustom(gopher.copy(style = CustomLaunchStyle.YUZU))
        assertEquals(2, choices.custom.size)
        assertEquals(choices.custom.toSet(), EmulatorChoices.decodeCustom(EmulatorChoices.encodeCustom(choices.custom)).toSet())
    }

    @Test
    fun removingOneForgetsTheChoicesThatNamedIt() {
        val choices = EmulatorChoices().withCustom(gopher).withSystem("n64", gopher.packageName).withGame("rom:n64:a", gopher.packageName).withoutCustom(gopher)
        assertTrue(choices.custom.isEmpty())
        assertFalse("n64" in choices.systems)
        assertTrue(choices.games.isEmpty())
    }

    @Test
    fun theSystemsEmulatorsAreTheKnownOnesThenTheCustomOnes() {
        val n64 = Emulation.system("n64")!!
        assertEquals(n64.emulators, Emulation.emulatorsOf(n64))
        Emulation.custom = listOf(gopher)
        assertEquals(n64.emulators.map { it.packageName } + gopher.packageName, Emulation.emulatorsOf(n64).map { it.packageName })
        assertTrue(Emulation.emulatorPackages.contains(gopher.packageName))
        assertEquals("Gopher64", Emulation.emulatorName(gopher.packageName))
        // another system doesn't get it
        val snes = Emulation.system("snes")!!
        assertEquals(snes.emulators, Emulation.emulatorsOf(snes))
    }

    @Test
    fun aCustomEmulatorPlaysARomWhenItsTheChoiceAndInstalled() {
        Emulation.custom = listOf(gopher)
        val n64 = Emulation.system("n64")!!
        val installed = { pkg: String -> pkg == gopher.packageName }
        assertEquals(gopher.packageName, Emulation.resolveEmulator(n64, installed, gameChoice = gopher.packageName)?.packageName)
        // with only it installed it plays without being the choice
        assertEquals(gopher.packageName, Emulation.resolveEmulator(n64, installed)?.packageName)
        // not installed: nothing
        assertNull(Emulation.resolveEmulator(n64, { false }, gameChoice = gopher.packageName))
    }

    @Test
    fun theOpenStyleViewsTheDocumentInTheAppAndGrantsRead() {
        val uri = Uri.parse("content://docs/document/primary%3AROMs%2Fn64%2Fgame.z64")
        val intent = Emulation.intent(gopher.launch(), uri, "primary:ROMs/n64/game.z64", "Game")
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals(gopher.packageName, intent.`package`)
        assertNull(intent.component)
        assertEquals(uri, intent.data)
        assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun theYuzuStyleStartsTheYuzuActivityLikeEden() {
        val uri = Uri.parse("content://docs/document/primary%3AROMs%2Fswitch%2Fg.nsp")
        val intent = Emulation.intent(nightly.launch(), uri, "primary:ROMs/switch/g.nsp", "G")
        assertEquals("android.nfc.action.TECH_DISCOVERED", intent.action)
        assertEquals(nightly.packageName, intent.component?.packageName)
        assertEquals(CustomEmulator.YUZU_ACTIVITY, intent.component?.className)
    }
}
