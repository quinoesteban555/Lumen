package dev.odinportal.lumen.core.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Breath of the Wild filled the SD card at 31.4 of 31.9 GB, and Lumen said the server didn't answer. */
class RomMDownloadSpaceTest {
    @Test
    fun aDownloadThatDoesntFitSaysHowMuchToFreeUp() {
        assertEquals("There isn't room for it. Free up 502 MB more, then try again.", RomMLibrary.noRoom(needed = 31_943_819_264L - 31_442_599_936L, free = 0L))
        assertEquals("There isn't room for it. Free up 1.5 GB more, then try again.", RomMLibrary.noRoom(needed = 2_000_000_000L, free = 500_000_000L))
        assertEquals("There isn't room for it. Free up 3 MB more, then try again.", RomMLibrary.noRoom(needed = 5_000_000L, free = 2_500_000L))
        assertNull(RomMLibrary.noRoom(needed = 1_000L, free = 1_000L))
    }

    @Test
    fun aFullStorageIsToldApartFromOtherWriteErrors() {
        assertTrue(RomMLibrary.isNoSpace(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(RomMLibrary.isNoSpace(IOException("write", IOException("No space left on device"))))
        assertFalse(RomMLibrary.isNoSpace(IOException("Connection reset")))
    }
}
