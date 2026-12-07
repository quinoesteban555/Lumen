package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.core.pchost.PcHostState
import dev.odinportal.lumen.core.pchost.PcHostSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PC streaming's panel lists its facts (user, 2026-12-07: "it looks empty on the right"). */
class GameSourcesFactsTest {
    @Test
    fun aPairedPcListsItsFacts() {
        val pc = PcHostState(loaded = true, host = PcHostSummary("TONKY", "192.168.254.129", "u", autoAddSteam = true), reachable = true, games = 21)
        val facts = pcFacts(pc, moonlight = true).toMap()
        assertEquals("TONKY", facts["PC"])
        assertEquals("192.168.254.129", facts["Address"])
        assertEquals("Online", facts["Status"])
        assertEquals("21", facts["Games"])
        assertEquals("Moonlight", facts["Streams with"])
        assertEquals("Added automatically", facts["Steam games"])
    }

    @Test
    fun noPcNoFacts() {
        assertTrue(pcFacts(PcHostState(loaded = true), moonlight = false).isEmpty())
    }

    @Test
    fun anOfflinePcSaysSo() {
        val pc = PcHostState(loaded = true, host = PcHostSummary("TONKY", "10.0.0.2", "u", autoAddSteam = false), reachable = false)
        val facts = pcFacts(pc, moonlight = false).toMap()
        assertEquals("Offline", facts["Status"])
        assertEquals("Not synced", facts["Games"])
        assertEquals("Not installed", facts["Streams with"])
    }
}
