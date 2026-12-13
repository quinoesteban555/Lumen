package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.Emulation
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.StandardOpenOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Packed games from RomM (user, 2026-12-11: a DS game came as .zip, a PS2 one as .7z) are unpacked into playable files. */
class RomArchivesTest {
    private val nds = Emulation.system("nds")!!
    private val ps2 = Emulation.system("ps2")!!
    private val psx = Emulation.system("psx")!!
    private val arcade = Emulation.system("arcade")!!

    @Test
    fun onlyArchivesTheSystemsEmulatorsCantOpenAreUnpacked() {
        assertTrue(RomArchives.unpacks(nds, "007 - Ein Quantum Trost (Germany).zip"))
        assertTrue(RomArchives.unpacks(ps2, "Dot Hack G.U. Vol. 1 - Rebirth (USA) (Demo).7z"))
        // an arcade game is its zip
        assertFalse(RomArchives.unpacks(arcade, "sf2.zip"))
        assertFalse(RomArchives.unpacks(nds, "Tetris DS.nds"))
    }

    @Test
    fun oneFileKeepsTheArchivesNameAndSeveralGoInAFolderOfIt() {
        val one = RomArchives.layout("007 - Ein Quantum Trost (Germany).zip", listOf("roms/007 Quantum.nds"))
        assertNull(one.folder)
        assertEquals(mapOf("roms/007 Quantum.nds" to "007 - Ein Quantum Trost (Germany).nds"), one.names)

        val disc = RomArchives.layout(
            "Crash (USA).7z",
            listOf("Crash (USA)/Crash (USA).cue", "Crash (USA)/Crash (USA) (Track 1).bin", "__MACOSX/._Crash (USA).cue", "Crash (USA)/"),
        )
        assertEquals("Crash (USA)", disc.folder)
        assertEquals(listOf("Crash (USA).cue", "Crash (USA) (Track 1).bin"), disc.names.values.toList())
        // a path that tries to climb out keeps only its name
        assertEquals("evil.nds", RomArchives.entryName("../../evil.nds"))
    }

    @Test
    fun anUnpackedGameCountsAsOnTheDevice() {
        assertTrue(RomArchives.isOnDevice(nds, "007 (Germany).zip", setOf("007 (germany).nds")))
        assertTrue(RomArchives.isOnDevice(psx, "Crash (USA).7z", setOf("crash (usa).cue", "crash (usa)")))
        assertFalse(RomArchives.isOnDevice(nds, "007 (Germany).zip", setOf("tetris.nds")))
        // a file kept as it is: by its own name only
        assertTrue(RomArchives.isOnDevice(arcade, "sf2.zip", setOf("sf2.zip")))
        assertFalse(RomArchives.isOnDevice(arcade, "sf2.zip", setOf("sf2")))
    }

    @Test
    fun aZipsFilesAreRead() {
        val file = File.createTempFile("game", ".zip").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("Game/"))
            zip.putNextEntry(ZipEntry("Game/Game.nds"))
            zip.write("NDS-ROM".toByteArray())
            zip.closeEntry()
        }
        assertEquals(mapOf("Game/Game.nds" to "NDS-ROM"), unpack("zip", file))
    }

    @Test
    fun aSevenZipsFilesAreReadInOrder() {
        val file = File.createTempFile("game", ".7z").apply { deleteOnExit() }
        SevenZOutputFile(file).use { seven ->
            for ((name, text) in listOf("Game.cue" to "FILE \"Game.bin\" BINARY", "Game.bin" to "DISC-DATA")) {
                val entry = seven.createArchiveEntry(File(name), name)
                seven.putArchiveEntry(entry)
                seven.write(text.toByteArray())
                seven.closeArchiveEntry()
            }
        }
        assertEquals(mapOf("Game.cue" to "FILE \"Game.bin\" BINARY", "Game.bin" to "DISC-DATA"), unpack("7z", file))
    }

    private fun unpack(type: String, file: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        java.nio.channels.FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
            RomArchives.open(type, channel).use { archive ->
                assertEquals(archive.files.map { it.first }, archive.files.map { it.first }.filter { !it.endsWith("/") })
                archive.read { path, stream -> out[path] = String(stream.readBytes()) }
            }
        }
        return out
    }
}
