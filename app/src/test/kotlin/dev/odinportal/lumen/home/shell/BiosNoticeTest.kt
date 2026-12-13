package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.romm.BiosCopy
import org.junit.Assert.assertEquals
import org.junit.Test

/** What Get BIOS says once the server's BIOS files are copied. */
class BiosNoticeTest {
    @Test
    fun eachOutcomeSaysWhatHappenedAndOnlyFailuresAreAlerts() {
        assertEquals("Copied 3 BIOS files." to false, biosNotice(BiosCopy(copied = 3, kept = 1, failed = 0)))
        assertEquals("Copied 1 BIOS file. 2 BIOS files couldn't be saved." to true, biosNotice(BiosCopy(1, 0, 2)))
        assertEquals("1 BIOS file couldn't be saved." to true, biosNotice(BiosCopy(0, 0, 1)))
        assertEquals("The BIOS files are already there." to false, biosNotice(BiosCopy(0, 4, 0)))
        assertEquals("Your RomM server has no BIOS files for the consoles Lumen plays." to false, biosNotice(BiosCopy(0, 0, 0)))
    }
}
