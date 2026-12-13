package dev.odinportal.lumen.home.media

import dev.odinportal.lumen.core.metadata.Trailer
import dev.odinportal.lumen.core.settings.TrailerDelay
import dev.odinportal.lumen.home.fakes.FakeTrailerPlayers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailerControllerTest {
    private val players = FakeTrailerPlayers()
    private val owner = Any()
    private val policy = TrailerPolicy(delayMillis = 2_500L)

    private fun TestScope.controller() = TrailerController(backgroundScope, players, policy)

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun request(gameId: String, slot: TrailerSlot = TrailerSlot.LIBRARY_BOX, autoplay: Boolean = true) =
        TrailerRequest(slot, gameId, TrailerSource("https://example.test/$gameId.mpd", TrailerFormat.DASH), autoplay)

    @Test
    fun playsOnlyAfterTheFocusRestsForTheTrailerDelay() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a"))
        advance(2_499)
        assertTrue(trailers.state is TrailerState.Waiting)
        assertTrue(players.created.isEmpty())

        advance(1)
        val playing = trailers.state as TrailerState.Playing
        assertEquals("a", playing.request.gameId)
        assertFalse("no frames before the first one renders", playing.showingFrames)
        assertEquals(1, players.created.single().played.size)

        players.created.single().listener!!.onFirstFrame()
        assertTrue((trailers.state as TrailerState.Playing).showingFrames)
    }

    @Test
    fun theTrailerDelaySettingSetsHowLongTheFocusRests() = runTest {
        val trailers = controller()
        trailers.setAutoplayDelay(TrailerDelay.S5)
        trailers.request(owner, request("a", TrailerSlot.SPOTLIGHT_CARD))
        advance(4_999)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(1)
        assertTrue(trailers.state is TrailerState.Playing)

        // changed while one waits: it waits the new delay from then
        trailers.request(owner, request("b", TrailerSlot.SPOTLIGHT_CARD))
        advance(500)
        trailers.setAutoplayDelay(TrailerDelay.S1)
        advance(999)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(1)
        assertEquals("b", (trailers.state as TrailerState.Playing).request.gameId)
    }

    @Test
    fun theShippedTrailerDelayIsThePolicys() = runTest {
        val trailers = TrailerController(backgroundScope, players, TrailerPolicy(delayMillis = 400L))
        trailers.setAutoplayDelay(TrailerDelay.S5)
        trailers.setAutoplayDelay(TrailerDelay.S2_5)
        trailers.request(owner, request("a"))
        advance(400)
        assertTrue(trailers.state is TrailerState.Playing)
    }

    @Test
    fun neverStopsTrailersStartingByThemselvesButNotOpenedOrStoreOnes() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a", TrailerSlot.SPOTLIGHT_CARD))
        advance(2_500)
        val player = players.created.single()
        assertTrue(player.isPlaying)

        trailers.setAutoplayDelay(TrailerDelay.NEVER)
        assertFalse(player.isPlaying)
        assertEquals(TrailerState.Idle, trailers.state)
        trailers.request(owner, request("b"))
        advance(60_000)
        assertEquals(TrailerState.Idle, trailers.state)

        // the viewer plays at once, and a request with its own delay (the Store page) keeps it
        trailers.request(owner, request("c", TrailerSlot.VIEWER, autoplay = false))
        advance(0)
        assertTrue(trailers.state is TrailerState.Playing)
        trailers.request(owner, request("d").copy(delayMillis = 0L))
        advance(0)
        assertEquals("d", (trailers.state as TrailerState.Playing).request.gameId)

        // back to a delay, the next game's trailer plays again
        trailers.setAutoplayDelay(TrailerDelay.S1)
        trailers.request(owner, request("e"))
        advance(1_000)
        assertEquals("e", (trailers.state as TrailerState.Playing).request.gameId)
    }

    @Test
    fun focusMovingStopsPlaybackAndRestartsTheDelay() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a"))
        advance(2_500)
        val player = players.created.single()
        assertTrue(player.isPlaying)

        trailers.request(owner, request("b"))
        assertFalse(player.isPlaying)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(1_000)
        trailers.request(owner, request("c"))
        advance(2_499)
        assertEquals(1, player.played.size)
        advance(1)
        assertEquals(listOf("a", "c"), player.played.map { it.uri.substringAfterLast('/').substringBefore('.') })
    }

    @Test
    fun oneInstanceIsReusedForEveryTrailer() = runTest {
        val trailers = controller()
        listOf("a", "b", "c").forEach { id ->
            trailers.request(owner, request(id))
            advance(2_500)
        }
        assertEquals(1, players.created.size)
        assertEquals(3, players.created.single().played.size)
    }

    @Test
    fun pausingLumenStopsThePlayerAndResumingReusesIt() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a"))
        advance(2_500)
        val first = players.created.single()

        trailers.setResumed(false)
        assertFalse(first.isPlaying)
        assertFalse("pausing only stops the player", first.released)
        assertTrue(trailers.player === first)
        assertEquals(TrailerState.Idle, trailers.state)
        advance(10_000)
        assertEquals(1, players.created.size)

        trailers.setResumed(true)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(2_500)
        assertEquals(1, players.created.size)
        assertTrue(first.isPlaying)
        assertEquals(2, first.played.size)
    }

    @Test
    fun nothingPlaysWhileDimmedOrIdle() = runTest {
        val trailers = controller()
        trailers.setSuppressed(true)
        trailers.request(owner, request("a"))
        advance(10_000)
        assertEquals(TrailerState.Idle, trailers.state)
        assertTrue(players.created.isEmpty())

        trailers.setSuppressed(false)
        advance(2_500)
        assertTrue(players.created.single().isPlaying)
        trailers.setSuppressed(true)
        assertFalse(players.created.single().isPlaying)
        assertFalse(players.created.single().released)
    }

    @Test
    fun repeatedPauseDimAndIdleCyclesKeepOnePlayer() = runTest {
        val trailers = controller()
        repeat(20) { i ->
            trailers.request(owner, request("game$i"))
            advance(2_500)
            trailers.setSuppressed(true)
            trailers.setSuppressed(false)
            advance(2_500)
            trailers.setResumed(false)
            trailers.setResumed(true)
            advance(2_500)
        }
        assertEquals(1, players.created.size)
        assertFalse(players.created.single().released)
        assertTrue(players.created.single().isPlaying)
    }

    @Test
    fun releasingFreesThePlayerAndTheNextTrailerMakesOneLive() = runTest {
        val trailers = controller()
        repeat(5) { i ->
            trailers.request(owner, request("game$i"))
            advance(2_500)
            trailers.setResumed(false)
            trailers.releasePlayer()
            assertNull(trailers.player)
            assertNull("its listener is dropped", players.created.last().listener)
            trailers.setResumed(true)
            advance(2_500)
        }
        assertEquals(6, players.created.size)
        assertEquals("only one player is alive at a time", 1, players.created.count { !it.released })
        assertTrue(players.created.last().isPlaying)
    }

    @Test
    fun releasingWhilePlayingStartsTheTrailerAgainOnANewPlayer() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a"))
        advance(2_500)
        trailers.releasePlayer()
        assertTrue(players.created.single().released)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(2_500)
        assertEquals(2, players.created.size)
        assertTrue(players.created.last().isPlaying)
    }

    @Test
    fun reducedMotionTurnsAutoplayOffButTheViewerStillPlays() = runTest {
        val trailers = controller()
        trailers.setReducedMotion(true)
        trailers.request(owner, request("a"))
        advance(10_000)
        assertEquals(TrailerState.Idle, trailers.state)

        trailers.request(owner, request("a", TrailerSlot.VIEWER, autoplay = false))
        runCurrent()
        assertTrue(trailers.state is TrailerState.Playing)
    }

    @Test
    fun aRequestsOwnDelayReplacesThePolicysButReducedMotionStillHoldsIt() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a").copy(delayMillis = 0L))
        runCurrent()
        assertTrue("the store page's trailer starts on its own schedule", trailers.state is TrailerState.Playing)

        trailers.request(owner, request("b").copy(delayMillis = 1_200L))
        advance(1_199)
        assertTrue(trailers.state is TrailerState.Waiting)
        advance(1)
        assertTrue(trailers.state is TrailerState.Playing)

        trailers.setReducedMotion(true)
        assertEquals(TrailerState.Idle, trailers.state)
    }

    @Test
    fun spotlightCardLoopsForAsLongAsItsTileStaysSelected() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a", TrailerSlot.SPOTLIGHT_CARD))
        advance(2_500 + 120_000)
        assertTrue(trailers.state is TrailerState.Playing)
        val player = players.created.single()
        assertEquals(1, player.played.size)
        assertEquals(true, player.looping)
    }

    @Test
    fun clearingFromAnotherOwnerKeepsTheCurrentRequest() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a"))
        trailers.clear(Any())
        advance(2_500)
        assertTrue(trailers.state is TrailerState.Playing)
        trailers.clear(owner)
        assertEquals(TrailerState.Idle, trailers.state)
    }

    @Test
    fun spotlightFollowsTheSettingAndR3FlipsIt() = runTest {
        val trailers = controller()
        trailers.request(owner, request("a", TrailerSlot.SPOTLIGHT_CARD))
        advance(2_500)
        val player = players.created.single()
        assertEquals(true, player.muted)
        trailers.setPreviewSound(true)
        assertEquals(false, player.muted)
        assertTrue(trailers.toggleSound())
        assertEquals(true, player.muted)
        trailers.request(owner, request("b", TrailerSlot.SPOTLIGHT_CARD))
        advance(2_500)
        assertEquals(true, player.muted)
    }

    @Test
    fun libraryTrailersStartMutedEvenWithTheSettingOn() = runTest {
        val trailers = controller()
        trailers.setPreviewSound(true)
        trailers.request(owner, request("a"))
        advance(2_500)
        val player = players.created.single()
        assertEquals(true, player.muted)
        assertTrue(trailers.toggleSound())
        assertEquals(false, player.muted)
        assertTrue(trailers.soundOn)
        trailers.request(owner, request("b"))
        advance(2_500)
        assertEquals(true, player.muted)
        assertFalse(trailers.soundOn)
    }

    /** Lumen#6: the song and the background music read it to stay off a trailer with sound from its wait on. */
    @Test
    fun withSoundIsKnownWhileTheTrailerWaitsAndFollowsR3() = runTest {
        val trailers = controller()
        trailers.setPreviewSound(true)
        assertFalse("no trailer", trailers.withSound)
        trailers.request(owner, request("a", TrailerSlot.SPOTLIGHT_CARD))
        assertTrue(trailers.state is TrailerState.Waiting)
        assertTrue(trailers.withSound)
        assertFalse("not heard yet", trailers.soundOn)

        advance(2_500)
        assertTrue(trailers.withSound)
        assertTrue(trailers.toggleSound())
        assertFalse(trailers.withSound)
        assertEquals(true, players.created.single().muted)

        trailers.request(owner, request("b"))
        assertFalse("a Library trailer starts muted", trailers.withSound)
        trailers.clear(owner)
        assertFalse(trailers.withSound)
    }

    @Test
    fun r3DoesNothingWithoutATrailer() = runTest {
        assertFalse(controller().toggleSound())
    }

    @Test
    fun picksDashThenHlsThenMp4() {
        val all = Trailer("t", null, dashUrl = "d.mpd", hlsUrl = "h.m3u8", mp4Url = "m.mp4")
        assertEquals(TrailerSource("d.mpd", TrailerFormat.DASH), pickTrailerSource(all))
        assertEquals(TrailerSource("h.m3u8", TrailerFormat.HLS), pickTrailerSource(all.copy(dashUrl = null)))
        assertEquals(TrailerSource("m.mp4", TrailerFormat.PROGRESSIVE), pickTrailerSource(all.copy(dashUrl = " ", hlsUrl = null)))
        assertNull(pickTrailerSource(all.copy(dashUrl = null, hlsUrl = null, mp4Url = null)))
    }

    @Test
    fun anUnplayableSourceIsReportedAndNeverTriedAgain() = runTest {
        val reported = mutableListOf<TrailerRequest>()
        val trailers = TrailerController(backgroundScope, players, policy) { reported += it }
        val youtube = TrailerRequest(TrailerSlot.LIBRARY_BOX, "g", TrailerSource("HLUY1nICQRY", TrailerFormat.YOUTUBE))
        trailers.request(owner, youtube)
        advance(2_500)
        val player = players.created.single()

        player.listener!!.onUnplayable("YouTube error 150")

        assertEquals(TrailerState.Idle, trailers.state)
        assertEquals(listOf(youtube), reported)
        trailers.request(owner, request("other"))
        trailers.request(owner, youtube)
        advance(5_000)
        assertEquals(TrailerState.Idle, trailers.state)
        assertEquals(1, player.played.size)
    }
}
