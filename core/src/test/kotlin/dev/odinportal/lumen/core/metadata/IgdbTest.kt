package dev.odinportal.lumen.core.metadata

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IgdbTest {
    private fun fixture(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResource("igdb/$name")) { "missing fixture $name" }.readText()

    private val images = "https://images.igdb.com/igdb/image/upload/"

    private companion object {
        const val RELAY = "https://lumen-game-info.example.workers.dev"
    }

    @Test
    fun searchKeepsOnlyTheExactlyNamedGame() {
        assertEquals(119277L, Igdb.parseSearchExact(fixture("gi_search.json"), "Genshin Impact"))
        assertEquals(119277L, Igdb.parseSearchExact(fixture("gi_search.json"), "GENSHIN IMPACT™"))
        assertEquals(178282L, Igdb.parseSearchExact(fixture("hsr_search.json"), "Honkai Star Rail"))
        assertEquals(178282L, Igdb.parseSearchExact(fixture("hsr_search.json"), "Honkai: Star Rail"))
        assertNull("a prefix is another game", Igdb.parseSearchExact(fixture("gi_search.json"), "Genshin"))
        assertNull(Igdb.parseSearchExact(fixture("hsr_search.json"), "Honkai Impact 3rd"))
    }

    @Test
    fun selenesNormalisationIgnoresPunctuationSpacesAndMarks() {
        assertEquals(TitleMatcher.compact("Honkai: Star Rail"), TitleMatcher.compact("Honkai Star Rail"))
        assertEquals("control", TitleMatcher.compact("Control™"))
        assertEquals("nierautomata", TitleMatcher.compact("NieR:Automata®"))
        assertFalse(TitleMatcher.compact("Genshin Impact") == TitleMatcher.compact("Genshin Impact 2"))
    }

    @Test
    fun genshinImpactGameIsParsed() {
        val game = Igdb.parseGame(fixture("gi_game.json"))!!

        assertEquals(119277L, game.id)
        assertEquals("Genshin Impact", game.name)
        assertTrue(game.summary!!.startsWith("Genshin Impact is an open-world action RPG"))
        assertEquals("HoYoverse, Cognosphere, miHoYo", game.developer)
        assertEquals("HoYoverse, Cognosphere, miHoYo", game.publisher)
        assertEquals("Sep 28, 2020", game.releaseDate)
        assertEquals(listOf("Role-playing (RPG)", "Adventure"), game.genres)
        assertEquals("${images}t_cover_big_2x/coa9dy.jpg", game.coverUrl)
        assertEquals(listOf("${images}t_original/ar4lxl.png"), game.logoUrls)
        assertEquals(4, game.screenshotUrls.size)
        assertTrue(game.screenshotUrls.all { it.startsWith("${images}t_1080p/sco") })
        assertEquals("${images}t_1080p/ar4lln.jpg", game.heroUrls.first())
        val heroIds = game.heroUrls.map { it.substringAfterLast('/').substringBefore('.') }
        assertFalse("see-through key art", "ar4lmj" in heroIds)
        // narrower key art only after the full-size ones (2026-12-07: BotW's own is 1260 px)
        assertTrue("1241 px only after the full-size art", heroIds.indexOf("ar71kh").let { it == -1 || it > heroIds.indexOf("ar4lln") })
        assertFalse("portrait", "ar4lmf" in heroIds)
        assertFalse("type 8 is no background", "ar4lmg" in heroIds)
        assertFalse("the logo", "ar4lxl" in heroIds)
    }

    /**
     * Regression (user, 2026-12-05: "why doesn't Honkai: Star Rail have the logo?"): its only logo artwork is a
     * transparent palette PNG that IGDB doesn't flag `alpha_channel`, and Lumen used to accept flagged logos only.
     */
    @Test
    fun honkaiStarRailsUnflaggedLogoIsACandidate() {
        val game = Igdb.parseGame(fixture("hsr_game.json"))!!

        assertEquals(178282L, game.id)
        assertEquals("Honkai: Star Rail", game.name)
        assertEquals("Apr 26, 2023", game.releaseDate)
        assertEquals("its type-7 artwork has no alpha flag", listOf("${images}t_original/ar4lxm.png"), game.logoUrls)
        assertEquals(setOf("com.HoYoverse.hkrpgoversea"), game.androidPackages)
        assertNull("not on Steam", game.steamAppId)
        assertEquals("${images}t_1080p/ar1e8k.jpg", game.heroUrls.first())
        assertTrue("1200 px key art only after the full-size art", game.heroUrls.indexOfFirst { "ar4l26" in it }.let { it == -1 || it > 0 })
        assertEquals("${images}t_cover_big_2x/cod0ux.jpg", game.coverUrl)
    }

    @Test
    fun heroesFollowTypeOrderThenWidthAndSkipSeeThroughOrNarrowArt() {
        // (the full-size ones fill the four places; narrower key art comes only after them)
        val artworks = listOf(
            art("three", type = 3, width = 3840, height = 2160),
            art("one-small", type = 1, width = 1920, height = 1080),
            art("one-big", type = 1, width = 2560, height = 1440),
            art("two", type = 2, width = 1920, height = 1080),
            art("two-alpha", type = 2, width = 3840, height = 2160, alpha = true),
            art("too-narrow", type = 2, width = 1279, height = 700),
            art("too-square", type = 2, width = 1600, height = 1100),
            art("emblem", type = 6, width = 3840, height = 2160),
            art("logo", type = 7, width = 2000, height = 800, alpha = true),
        )
        val ids = Igdb.heroes(artworks, isArtwork = true).map { it.substringAfterLast('/').substringBefore('.') }
        assertEquals(listOf("two", "one-big", "one-small", "three"), ids)
        assertEquals(listOf("${images}t_original/logo.png"), Igdb.logos(artworks))
    }

    @Test
    fun logosFlaggedSeeThroughComeFirstAndUnflaggedOnesStillCount() {
        val artworks = listOf(
            art("unflagged", type = 7, width = 1290, height = 625),
            art("key-art", type = 1, width = 3840, height = 2160, alpha = true),
            art("flagged", type = 7, width = 2000, height = 800, alpha = true),
        )
        val ids = Igdb.logos(artworks).map { it.substringAfterLast('/') }
        assertEquals(listOf("flagged.png", "unflagged.png"), ids)
        assertEquals(emptyList<String>(), Igdb.logos(listOf(art("key-art", type = 1, width = 3840, height = 2160, alpha = true))))
    }

    @Test
    fun storeLinksGiveTheSteamAppAndGooglePlayPackages() {
        val game = Igdb.parseGame(
            """{"data":{"id":26855,"name":"Dead Cells","websites_expanded":[
                {"url":"https://www.facebook.com/dead.cells.game","type":4},
                {"url":"https://store.steampowered.com/app/588650","type":13},
                {"url":"https://play.google.com/store/apps/details?id=com.playdigious.deadcells.mobile","type":12},
                {"url":"https://play.google.com/store/apps/details?hl=en&id=com.playdigious.deadcells.netflix","type":12}]}}""",
        )!!
        assertEquals(588650, game.steamAppId)
        assertEquals(setOf("com.playdigious.deadcells.mobile", "com.playdigious.deadcells.netflix"), game.androidPackages)
    }

    @Test
    fun androidCandidatesSkipEditionsDlcAndOtherPlatforms() {
        val json = """{"data":[
            {"id":1,"name":"Asphalt 9: Legends","platforms_expanded":[{"url":"https://www.igdb.com/platforms/android"}]},
            {"id":2,"name":"Asphalt 9: Legends - Deluxe","version_parent":1,"platforms_expanded":[{"url":"https://www.igdb.com/platforms/android"}]},
            {"id":3,"name":"Asphalt 9: Legends - Season Pass","parent_game":1,"platforms_expanded":[{"url":"https://www.igdb.com/platforms/android"}]},
            {"id":4,"name":"Asphalt 9: Legends","platforms_expanded":[{"url":"https://www.igdb.com/platforms/switch"}]}]}"""
        assertEquals(listOf(1L), Igdb.androidCandidates(json))
    }

    /** A launcher label that isn't IGDB's name finds the game only through its Google Play link. */
    @Test
    fun findByPackageMatchesOnlyTheGameThatLinksToThePackage() = runBlocking {
        val search = """{"data":[
            {"id":10,"name":"Asphalt 8: Airborne","platforms_expanded":[{"url":"https://www.igdb.com/platforms/android"}]},
            {"id":11,"name":"Asphalt 9: Legends","platforms_expanded":[{"url":"https://www.igdb.com/platforms/android"}]}]}"""
        fun game(id: Int, pkg: String) =
            """{"data":{"id":$id,"name":"x","websites_expanded":[{"url":"https://play.google.com/store/apps/details?id=$pkg","type":12}]}}"""
        val http = RecordingHttp(
            onPost = { search },
            onGet = { url ->
                when {
                    url.endsWith("/game/10") -> game(10, "com.gameloft.android.ANMP.GloftA8HM")
                    url.endsWith("/game/11") -> game(11, "com.gameloft.android.ANMP.GloftA9HM")
                    else -> throw HttpNotFoundException(url, 404)
                }
            },
        )
        val backend = GameInfoRelay(http, RELAY)

        assertNull("no exact name", backend.findExact("Asphalt 9"))
        assertEquals(11L, backend.findByPackage("Asphalt 9", "com.gameloft.android.ANMP.GloftA9HM"))
        assertNull(backend.findByPackage("Asphalt 9", "com.example.other"))
    }

    /** Lumen lives for weeks as the home app: a miss must not hide a game IGDB adds later. */
    @Test
    fun cachedAnswersExpireAfterAnHour() = runBlocking {
        var now = 0L
        var answer = """{"data":[]}"""
        val http = RecordingHttp(onPost = { answer }, onGet = { throw HttpNotFoundException(it, 404) })
        val backend = GameInfoRelay(http, RELAY, clock = { now })

        assertNull(backend.findExact("Honkai: Star Rail"))
        answer = fixture("hsr_search.json")
        now += GameInfoRelay.CACHE_TTL_MS - 1
        assertNull("still cached", backend.findExact("Honkai: Star Rail"))
        assertEquals(1, http.posts.size)
        now += 1
        assertEquals(178282L, backend.findExact("Honkai: Star Rail"))
        assertEquals(2, http.posts.size)
    }

    @Test
    fun relayPostsTheSearchAndCachesBothAnswers() = runBlocking {
        val http = RecordingHttp(
            onPost = { fixture("gi_search.json") },
            onGet = { url -> if (url.endsWith("/game/119277")) fixture("gi_game.json") else throw HttpNotFoundException(url, 404) },
        )
        val backend = GameInfoRelay(http, RELAY)

        assertEquals(119277L, backend.findExact("Genshin Impact"))
        assertEquals(119277L, backend.findExact("genshin impact"))
        assertEquals(1, http.posts.size)
        val (url, body, headers) = http.posts.single()
        assertEquals("$RELAY/api/igdb/search", url)
        assertEquals("Genshin Impact", JSONObject(body).getString("SearchTerm"))
        assertEquals("1", headers["X-Lumen-Client"])

        assertNull(backend.findExact("Genshin"))
        assertNull(backend.findExact("Genshin"))
        assertEquals(2, http.posts.size)

        assertEquals("Genshin Impact", backend.game(119277)!!.name)
        backend.game(119277)
        assertEquals(listOf("$RELAY/api/igdb/game/119277"), http.gets.map { it.first })
        assertEquals("1", http.gets.single().second["X-Lumen-Client"])
        assertNull(backend.game(5))
    }

    /** Past its monthly RAWG budget the relay answers "nothing found": a plain miss, no error. */
    @Test
    fun relayOutOfBudgetIsAPlainMiss() = runBlocking {
        val http = RecordingHttp(onPost = { """{"data":[]}""" }, onGet = { """{"data":null}""" })
        val backend = GameInfoRelay(http, RELAY)

        assertNull(backend.findExact("Genshin Impact"))
        assertNull(backend.findByPackage("Genshin Impact", "com.miHoYo.GenshinImpact"))
        assertNull(backend.game(119277))
    }

    /** A relay that fails is left alone for a growing while, not asked once per game. */
    @Test
    fun relayErrorsPauseItWithAGrowingBackoff() = runBlocking {
        var now = 0L
        var failing = true
        val http = RecordingHttp(
            onPost = { url -> if (failing) throw HttpStatusException(url, 502) else fixture("gi_search.json") },
            onGet = { url -> throw HttpStatusException(url, 502) },
        )
        val backend = GameInfoRelay(http, RELAY, clock = { now })

        assertThrows(HttpStatusException::class.java) { runBlocking { backend.findExact("Genshin Impact") } }
        assertEquals(1, http.posts.size)
        // paused: other games fail at once without asking
        assertThrows(HttpStatusException::class.java) { runBlocking { backend.findExact("Honkai: Star Rail") } }
        assertThrows(HttpStatusException::class.java) { runBlocking { backend.game(5) } }
        assertEquals(1, http.posts.size)
        assertTrue(http.gets.isEmpty())

        now += GameInfoRelay.pauseMillis(1)
        assertThrows(HttpStatusException::class.java) { runBlocking { backend.findExact("Genshin Impact") } }
        assertEquals(2, http.posts.size)
        now += GameInfoRelay.pauseMillis(1)
        assertThrows("the second pause is longer", HttpStatusException::class.java) { runBlocking { backend.findExact("Genshin Impact") } }
        assertEquals(2, http.posts.size)

        now += GameInfoRelay.pauseMillis(2)
        failing = false
        assertEquals(119277L, backend.findExact("Genshin Impact"))
        assertEquals(3, http.posts.size)
        assertNull("a success resets the backoff", backend.findExact("Genshin"))
        assertEquals(4, http.posts.size)
    }

    @Test
    fun relayPauseDoublesAndIsCapped() {
        assertEquals(60_000L, GameInfoRelay.pauseMillis(1))
        assertEquals(120_000L, GameInfoRelay.pauseMillis(2))
        assertEquals(GameInfoRelay.PAUSE_MAX_MS, GameInfoRelay.pauseMillis(50))
    }

    /** A miss (404) is not a failure: the relay is not paused. */
    @Test
    fun relayMissesDoNotPauseIt() = runBlocking {
        val http = RecordingHttp(onPost = { url -> throw HttpNotFoundException(url, 404) }, onGet = { url -> throw HttpNotFoundException(url, 404) })
        val backend = GameInfoRelay(http, RELAY)

        assertNull(backend.findExact("Genshin Impact"))
        assertNull(backend.game(1))
        assertNull(backend.findExact("Honkai: Star Rail"))
        assertEquals(2, http.posts.size)
        assertEquals(1, http.gets.size)
    }

    @Test
    fun withoutARelayNothingIsAskedOrFound() = runBlocking {
        val http = RecordingHttp(onPost = { fixture("gi_search.json") }, onGet = { fixture("gi_game.json") })
        val backend = GameInfoRelay(http, baseUrl = null)

        assertNull(backend.findExact("Genshin Impact"))
        assertNull(backend.findByPackage("Genshin Impact", "com.miHoYo.GenshinImpact"))
        assertNull(backend.game(119277))
        assertTrue(http.posts.isEmpty() && http.gets.isEmpty())
    }

    /** The relay's answer for Genshin Impact, as `server/game-info` builds it from RAWG (see its relay.test.mjs). */
    @Test
    fun relayRawgGameParsesWithFullPictureUrlsAndNoCoverOrLogo() {
        val game = Igdb.parseGame(fixture("rawg_relay_game.json"))!!
        assertEquals("RAWG ids come negated", -326243L, game.id)
        assertEquals("Genshin Impact", game.name)
        assertEquals("Step into Teyvat.\nA vast world.", game.summary)
        assertEquals("miHoYo", game.developer)
        assertEquals("miHoYo, HoYoverse", game.publisher)
        assertEquals("Sep 28, 2020", game.releaseDate)
        assertEquals(listOf("Action", "RPG"), game.genres)
        assertNull("RAWG has no covers: SteamGridDB gives one", game.coverUrl)
        assertTrue("RAWG has no logos: SteamGridDB gives one", game.logoUrls.isEmpty())
        val rawg = "https://media.rawg.io/media/resize/1920/-/"
        assertEquals(
            listOf("${rawg}games/a1c/a1c4d2b4b8c1f2e1b0a4c1d2e3f4a5b6.jpg", "${rawg}screenshots/b2d/b2d3e4f5.jpg", "${rawg}screenshots/aaa/aaa1.jpg"),
            game.heroUrls,
        )
        assertEquals(listOf("${rawg}screenshots/aaa/aaa1.jpg"), game.screenshotUrls)
        assertEquals(84, game.criticScore)
        assertEquals(78, game.communityScore)
        assertEquals(setOf("com.miHoYo.GenshinImpact"), game.androidPackages)
        assertNull(game.steamAppId)
        assertTrue(game.heroUrls.all { java.net.URI(it).host == Igdb.RAWG_IMAGE_HOST })
        assertTrue(UrlConnectionHttp.isAllowedHost(Igdb.RAWG_IMAGE_HOST))
    }

    @Test
    fun relayPictureUrlsMustBeHttpsAndSizedScreenshotsStillNeedToBeWide() {
        val game = Igdb.parseGame(
            """{"data":{"id":1,"name":"x",
            "artworks_expanded":[{"url":"http://media.rawg.io/a.jpg","artwork_type":2},{"url":"//images.igdb.com/b.jpg","artwork_type":2}],
            "screenshots_expanded":[{"url":"https://media.rawg.io/narrow.jpg","width":800,"height":600},
              {"url":"https://media.rawg.io/wide.jpg","width":1920,"height":1080}]}}""",
        )!!
        assertEquals(listOf("https://media.rawg.io/wide.jpg"), game.heroUrls)
        assertEquals(listOf("https://media.rawg.io/narrow.jpg", "https://media.rawg.io/wide.jpg"), game.screenshotUrls)
    }

    @Test
    fun relaySearchPlatformSlugsFilterRomMatches() {
        val search = """{"data":[{"id":7,"name":"Super Mario 64","platforms_expanded":[{"slug":"n64"},{"slug":"nds"}]}]}"""
        assertEquals(7L, Igdb.parseSearchExact(search, "Super Mario 64", setOf("n64")))
        assertNull(Igdb.parseSearchExact(search, "Super Mario 64", setOf("snes")))
        assertEquals(listOf(7L), Igdb.androidCandidates("""{"data":[{"id":7,"name":"x","platforms_expanded":[{"slug":"android"}]}]}"""))
    }

    /** RAWG's results come with negative ids next to IGDB's positive ones; 0 is no id at all. */
    @Test
    fun negativeRawgIdsAreFoundAndOpenedThroughTheRelay() = runBlocking {
        val search = """{"data":[{"id":256967,"name":"Genshin Impact: All That Glitters"},
            {"id":-401805,"name":"Indie Gem","platforms_expanded":[{"slug":"android"}]},{"id":0,"name":"Nothing"}]}"""
        assertEquals(-401805L, Igdb.parseSearchExact(search, "Indie Gem"))
        assertNull(Igdb.parseSearchExact(search, "Nothing"))
        assertEquals(listOf(-401805L), Igdb.androidCandidates(search))
        assertNull(Igdb.parseGame("""{"data":{"id":0,"name":"x"}}"""))

        val http = RecordingHttp(
            onPost = { search },
            onGet = { """{"data":{"id":-401805,"name":"Indie Gem","websites_expanded":[{"url":"https://play.google.com/store/apps/details?id=indie.gem"}]}}""" },
        )
        val relay = GameInfoRelay(http, RELAY)
        assertEquals(-401805L, relay.findExact("Indie Gem"))
        assertEquals("cached, misses and finds alike", -401805L, relay.findExact("Indie Gem"))
        assertEquals(1, http.posts.size)
        assertEquals(-401805L, relay.findByPackage("Indie", "indie.gem"))
        assertEquals("$RELAY/api/igdb/game/-401805", http.gets.single().first)
        assertEquals(-401805L, relay.game(-401805)!!.id)
        assertEquals(1, http.gets.size)
    }

    private fun art(id: String, type: Int, width: Int, height: Int, alpha: Boolean = false): JSONObject =
        JSONObject().put("image_id", id).put("artwork_type", type).put("width", width).put("height", height)
            .apply { if (alpha) put("alpha_channel", true) }

    private class RecordingHttp(val onPost: (String) -> String, val onGet: (String) -> String) : MetadataHttp {
        val posts = mutableListOf<Triple<String, String, Map<String, String>>>()
        val gets = mutableListOf<Pair<String, Map<String, String>>>()

        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ByteArray {
            gets += url to headers
            return onGet(url).toByteArray()
        }

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, maxBytes: Int): ByteArray {
            assertEquals("application/json", contentType)
            posts += Triple(url, String(body), headers)
            return onPost(url).toByteArray()
        }
    }
}
