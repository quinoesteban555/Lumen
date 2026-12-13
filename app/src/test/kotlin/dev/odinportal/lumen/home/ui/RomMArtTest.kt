package dev.odinportal.lumen.home.ui

import dev.odinportal.lumen.core.library.GameArtwork
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.metadata.GameMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A RomM game not on the device shows the server's pictures; the internet's are still never drawn. */
class RomMArtTest {
    private val cover = "romm:/assets/romm/resources/roms/241/2075/cover/big.png?ts=2026-12-05 06:33:16"

    @Test
    fun theServersPicturesAreShownAndTheInternetsAreNot() {
        assertEquals(cover, localArt(cover))
        assertNull(localArt("https://images.igdb.com/igdb/image/upload/t_cover_big/co1.jpg"))
        val game = GameEntry(id = "romm:abcd:2075", title = "1001 Touch Games", packageName = "", component = null, source = GameSource.EMULATION, lastPlayedAtMillis = null, totalPlayMillis = 0, artwork = GameArtwork())
        val view = GameView(game, GameMetadata(gameId = game.id, coverUri = cover, squareUri = cover, heroUri = cover, screenshotUris = listOf(cover)))
        assertEquals(cover, view.tileArt)
        assertEquals(cover, view.heroArt)
        assertEquals(listOf(cover), view.screenshots)
    }
}
