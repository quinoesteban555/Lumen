package dev.odinportal.lumen.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSongSearchTest {
    private fun fixture(): String = checkNotNull(javaClass.classLoader).getResource("youtube_search_cyberpunk.html").readText()

    @Test
    fun readsResultsFromYouTubesSearchPage() {
        val results = GameSongSearch.parseResults(fixture())

        assertTrue(results.size >= 3)
        assertEquals("tAxrYT06PSM", results.first().videoId)
        assertEquals("Cyberpunk 2077 - Main Menu Music | Best Quality | HQ 💽 🎼", results.first().title)
        assertEquals(616, results.first().seconds)
    }

    @Test
    fun picksTheGamesOwnMusicFirst() {
        val candidates = listOf(
            SongCandidate("aaaaaaaaaaa", "Cyberpunk 2077 Review - Is It Worth It?", 900),
            SongCandidate("bbbbbbbbbbb", "Hyper - Spoiler", 210),
            SongCandidate("ccccccccccc", "Cyberpunk 2077 music", 240),
            SongCandidate("ddddddddddd", "Cyberpunk 2077 - Main Menu Theme (OST)", 300),
            SongCandidate("eeeeeeeeeee", "Cyberpunk 2077 main theme #shorts", 20),
            SongCandidate("fffffffffff", "Cyberpunk 2077 on Snapdragon 8 Gen 2 | 60 fps", 600),
            SongCandidate("ggggggggggg", "Cyberpunk 2077 - Night City at dawn", 300),
        )

        assertEquals(listOf("ddddddddddd", "ccccccccccc"), GameSongSearch.pick("Cyberpunk 2077™", candidates))
    }

    /** What YouTube gave for Hades (2026-12-07): the official menu track wins over the album, a namesake and covers. */
    @Test
    fun theMakersOwnUploadWinsWithoutSayingItIsMusic() {
        val candidates = listOf(
            SongCandidate("aaaaaaaaaaa", "Hades: Original Soundtrack - Full Album", 8984, "Supergiant Games"),
            SongCandidate("bbbbbbbbbbb", "Hades - No Escape", 146, "Supergiant Games"),
            SongCandidate("ccccccccccc", "Hades", 633, "Ludwig Goransson"),
            SongCandidate("ddddddddddd", "Hades: Original Soundtrack but it's only metal", 3141, "Shiv"),
            SongCandidate("eeeeeeeeeee", "Hades - God of the Dead", 542, "Supergiant Games"),
        )

        assertEquals(listOf("bbbbbbbbbbb", "eeeeeeeeeee"), GameSongSearch.pick("Hades", candidates, listOf("Supergiant Games")))
    }

    @Test
    fun loopsCoversAndLiveVersionsAreLeftOut() {
        val candidates = listOf(
            SongCandidate("aaaaaaaaaaa", "Breath of the Wild: Main Theme (Extended)", 1871, "Patrick Bennett"),
            SongCandidate("bbbbbbbbbbb", "Main Theme | The Legend of Zelda: Breath of the Wild | Piano Cover", 126, "NintenMusic"),
            SongCandidate("ccccccccccc", "The Legend of Zelda: Breath of the Wild Main Theme (Live Concert)", 751, "NikMan"),
            SongCandidate("ddddddddddd", "The Legend of Zelda: Breath of the Wild OST - Main Theme", 120, "Zelda Switch"),
            SongCandidate("eeeeeeeeeee", "Detroit Become Human Soundtrack - Intro Theme, 1 HOUR", 3691, "Mariana Vance"),
        )

        assertEquals(listOf("ddddddddddd"), GameSongSearch.pick("The Legend of Zelda: Breath of the Wild", candidates))
    }

    @Test
    fun aTopicChannelCountsAsOfficial() {
        val candidates = listOf(
            SongCandidate("aaaaaaaaaaa", "Brotato Original Soundtrack - Phase Break", 181, "Some Fan"),
            SongCandidate("bbbbbbbbbbb", "Brotato", 200, "Blobfish - Topic"),
        )

        assertEquals("bbbbbbbbbbb", GameSongSearch.pick("Brotato", candidates).first())
    }

    @Test
    fun lengthsAndQuery() {
        assertEquals(245, GameSongSearch.parseLength("4:05"))
        assertEquals(3723, GameSongSearch.parseLength("1:02:03"))
        assertEquals("Hades II main theme OST", GameSongSearch.query("Hades II™"))
    }
}
