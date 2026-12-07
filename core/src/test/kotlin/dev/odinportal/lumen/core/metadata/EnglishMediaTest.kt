package dev.odinportal.lumen.core.metadata

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lumen shows English trailers and art (user, 2026-12-07). */
@RunWith(RobolectricTestRunner::class)
class EnglishMediaTest {
    @Test
    fun titlesInAnotherLanguageAreRecognised() {
        assertTrue(EnglishMedia.looksForeign("真・女神転生V Vengeance PV"))
        assertTrue(EnglishMedia.looksForeign("黑神话：悟空 预告片"))
        assertTrue(EnglishMedia.looksForeign("Launch Trailer (Japanese)"))
        assertTrue(EnglishMedia.looksForeign("Story Trailer [JP]"))
        assertTrue(EnglishMedia.looksForeign("Трейлер"))
        assertFalse(EnglishMedia.looksForeign("Detroit: Become Human - Steam Launch Trailer"))
        assertFalse(EnglishMedia.looksForeign("Pokémon-style Monster Tamer Trailer"))
        assertFalse(EnglishMedia.looksForeign("Ōkami HD Trailer"))
    }

    @Test
    fun steamMoviesInAnotherLanguageAreLeftOut() {
        fun movie(name: String, highlight: Boolean) = JSONObject()
            .put("name", name)
            .put("highlight", highlight)
            .put("mp4", JSONObject().put("max", "https://video.example/$name.mp4"))
        val movies = JSONArray()
            .put(movie("中文预告", true))
            .put(movie("Japanese Trailer", true))
            .put(movie("Launch Trailer", false))

        assertEquals(listOf("Launch Trailer"), SteamStore.parseMovies(movies).map { it.title })
    }

    @Test
    fun aStoredTrailerInAnotherLanguageIsDroppedWhenRead() {
        val stored = JSONArray()
            .put(JSONObject().put("title", "PV【日本語】").put("mp4", "https://video.example/a.mp4"))
            .put(JSONObject().put("title", "Announcement Trailer").put("mp4", "https://video.example/b.mp4"))

        assertEquals(listOf("Announcement Trailer"), MetadataMapping.decodeTrailers(stored.toString()).map { it.title })
    }

    @Test
    fun steamGridDbArtInEnglishComesFirstAndAloneWhenThere() {
        fun image(url: String, up: Int, language: String?) = JSONObject()
            .put("url", url).put("width", 600).put("height", 900).put("mime", "image/png").put("upvotes", up).put("downvotes", 0)
            .apply { if (language != null) put("language", language) }
        val withEnglish = JSONObject().put("data", JSONArray().put(image("ja", 30, "ja")).put(image("en", 5, "en")).put(image("none", 2, null)))
        val onlyJapanese = JSONObject().put("data", JSONArray().put(image("ja", 30, "ja")))

        assertEquals(listOf("en", "none"), SteamGridDb.parseImages(withEnglish.toString()).map { it.url })
        assertEquals(listOf("ja"), SteamGridDb.parseImages(onlyJapanese.toString()).map { it.url })
    }
}
