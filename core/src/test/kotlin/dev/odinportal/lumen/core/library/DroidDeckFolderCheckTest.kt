package dev.odinportal.lumen.core.library

import org.junit.Assert.assertEquals
import org.junit.Test

/** Reddit, 2026-12-08: players chose the folder above DroidDeck's sync folder (Documents) and saw no games. */
class DroidDeckFolderCheckTest {
    private fun file(name: String) = SafTree.Document("id:$name", name, isDirectory = false)
    private fun dir(name: String) = SafTree.Document("dir:$name", name, isDirectory = true)

    @Test
    fun theFolderInsideThatHoldsTheGameFilesIsNamed() {
        val root = listOf(dir("Lumen"), dir("Notes"), file("readme.txt"))
        val inside = mapOf("dir:Lumen" to emptyList(), "dir:Notes" to listOf(file("Portal 2.steam")))

        assertEquals("Notes", DroidDeckFrontendFiles.folderWithFiles(root) { inside.getValue(it) })
    }

    @Test
    fun aFolderWithGameFilesOrWithoutAnyAnywhereIsFine() {
        val withFiles = listOf(file("Portal 2.steam"), dir("droiddeck"))
        assertEquals(null, DroidDeckFrontendFiles.folderWithFiles(withFiles) { error("not looked in") })

        val empty = listOf(dir("Music"))
        assertEquals(null, DroidDeckFrontendFiles.folderWithFiles(empty) { emptyList() })
    }

    @Test
    fun lumensOwnLibraryFolderPointsToDroidDeckNotGameNative() {
        // the Lumen folder chosen for DroidDeck: GameNative's sync files look the same and are never offered
        val root = listOf(dir("gamenative"), dir("droiddeck"), dir("roms"))
        val inside = mapOf(
            "dir:gamenative" to listOf(file("Hades.steam")),
            "dir:droiddeck" to listOf(file("Portal 2.steam")),
            "dir:roms" to emptyList(),
        )
        assertEquals("droiddeck", DroidDeckFrontendFiles.folderWithFiles(root) { inside.getValue(it) })
        assertEquals(null, DroidDeckFrontendFiles.folderWithFiles(listOf(dir("gamenative"))) { listOf(file("Hades.steam")) })
    }
}
