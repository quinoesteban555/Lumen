package dev.odinportal.lumen.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameNativeInstallStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val hour = InstallEvidenceRules.DIRECT_BEATS_SCAN_MS

    private fun store() = GameNativeInstallStore(java.io.File(temp.root, "gamenative_installs.txt")) { 0L }

    @Test
    fun evidenceIsKeptAcrossRestartsAndOnlyVerdictChangesTick() {
        val first = store()
        assertTrue(first.record(620, true, InstallEvidenceSource.DOWNLOAD, at = 1_000))
        assertEquals(1, first.changes.value)
        // the same verdict again: no tick (the library isn't refreshed for nothing)
        assertFalse(first.record(620, true, InstallEvidenceSource.SCREEN, at = 2_000))
        assertEquals(1, first.changes.value)
        assertTrue(first.record(620, false, InstallEvidenceSource.SCREEN, at = 3_000))

        val again = store()
        assertEquals(InstallEvidence(false, InstallEvidenceSource.SCREEN, 3_000), again.evidence()[620])
    }

    @Test
    fun newerDirectEvidenceWinsAndOlderIsIgnored() {
        val s = store()
        s.record(1, true, InstallEvidenceSource.LAUNCH, at = 5_000)
        s.record(1, false, InstallEvidenceSource.SCREEN, at = 4_000)
        assertEquals(true, s.evidence()[1]?.installed)
        s.record(1, false, InstallEvidenceSource.SCREEN, at = 6_000)
        assertEquals(false, s.evidence()[1]?.installed)
    }

    @Test
    fun aScanDoesNotOverruleFreshDirectEvidenceButReplacesStaleEvidence() {
        val s = store()
        s.record(10, true, InstallEvidenceSource.DOWNLOAD, at = 1_000)
        s.record(20, true, InstallEvidenceSource.LAUNCH, at = 1_000)
        // a scan a moment later that missed game 10 (its list predates the download) and game 20 two hours on
        s.recordScan(installedIds = emptySet(), ownedIds = setOf(10), at = 1_000 + hour / 2)
        assertEquals(true, s.evidence()[10]?.installed)
        s.recordScan(installedIds = emptySet(), ownedIds = setOf(20), at = 1_000 + 2 * hour)
        assertEquals("deleted in GameNative long after its launch", false, s.evidence()[20]?.installed)
        assertEquals(InstallEvidenceSource.SCAN, s.evidence()[20]?.source)
    }

    @Test
    fun aScanMarksTheListedGamesInstalledAndTheOtherOwnedOnesNot() {
        val s = store()
        s.recordScan(installedIds = setOf(1, 2), ownedIds = setOf(1, 2, 3), at = 50)
        assertEquals(mapOf(1 to true, 2 to true, 3 to false), s.evidence().mapValues { it.value.installed })
        assertEquals(50L, s.scanState().lastScanAt)
        // newer direct evidence then beats the scan
        s.record(3, true, InstallEvidenceSource.DOWNLOAD, at = 60)
        assertEquals(true, s.evidence()[3]?.installed)
    }

    @Test
    fun scanAttemptsAreCountedAndKept() {
        val s = store()
        assertEquals(GameNativeScanState(null, 0, null), s.scanState())
        s.scanAttempted(at = 7)
        s.scanAttempted(at = 9)
        assertEquals(GameNativeScanState(null, 2, 9), store().scanState())
    }

    @Test
    fun installRequestsExpireAndGoOnceInstalled() {
        val s = store()
        s.requestInstall(5, at = 100)
        s.requestInstall(6, at = 200)
        assertEquals(listOf(6, 5), s.pendingInstalls(now = 300))
        assertEquals(emptyList<Int>(), s.pendingInstalls(now = 200 + InstallEvidenceRules.INSTALL_REQUEST_MS + 1))
        s.record(6, true, InstallEvidenceSource.DOWNLOAD, at = 400)
        assertEquals(listOf(5), store().pendingInstalls(now = 500))
    }

    @Test
    fun aDamagedFileIsIgnored() {
        java.io.File(temp.root, "gamenative_installs.txt").writeText("not ours\ne 1 1 DOWNLOAD 5\n")
        val s = store()
        assertNull(s.evidence()[1])
        s.record(2, true, InstallEvidenceSource.LAUNCH, at = 1)
        assertEquals(setOf(2), store().evidence().keys)
    }
}
