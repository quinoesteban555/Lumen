package dev.odinportal.lumen.home.media

import dev.odinportal.lumen.core.metadata.Trailer
import dev.odinportal.lumen.home.fakes.FakeTrailerPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerBackendTest {
    private val steamMp4 = Trailer("Launch", null, dashUrl = null, hlsUrl = null, mp4Url = "https://cdn/x.mp4")
    private val steamDash = Trailer("Launch", null, dashUrl = "https://cdn/x.mpd", hlsUrl = null, mp4Url = null)
    private val youtube = Trailer("Official Trailer", null, null, null, null, youtubeId = "HLUY1nICQRY")

    @Test
    fun steamStreamsPlayOnExoPlayerAndYouTubeVideosInTheWebView() {
        assertEquals(TrailerBackend.EXOPLAYER, trailerBackend(steamMp4))
        assertEquals(TrailerBackend.EXOPLAYER, trailerBackend(steamDash))
        assertEquals(TrailerBackend.WEBVIEW, trailerBackend(youtube))
        assertEquals(TrailerSource("HLUY1nICQRY", TrailerFormat.YOUTUBE), pickTrailerSource(youtube))
        assertEquals("a Steam stream wins", TrailerFormat.DASH, pickTrailerSource(steamDash.copy(youtubeId = "HLUY1nICQRY"))!!.format)
        assertNull(trailerBackend(youtube.copy(youtubeId = " ")))
    }

    @Test
    fun routingPlayerUsesOneBackendAtATime() {
        val exo = FakeTrailerPlayer()
        val web = FakeTrailerPlayer()
        val events = mutableListOf<String>()
        val router = RoutingTrailerPlayer(exoPlayer = { exo }, webView = { web })
        router.listener = object : TrailerPlayer.Listener {
            override fun onFirstFrame() { events += "frame" }
            override fun onEnded() { events += "ended" }
            override fun onError(message: String) { events += "error" }
            override fun onUnplayable(message: String) { events += "unplayable" }
        }

        router.play(pickTrailerSource(steamMp4)!!, muted = true, loop = true)
        assertEquals(TrailerBackend.EXOPLAYER, router.activeBackend)
        assertTrue(exo.isPlaying)

        router.play(pickTrailerSource(youtube)!!, muted = true, loop = true)
        assertEquals(TrailerBackend.WEBVIEW, router.activeBackend)
        assertFalse("starting the WebView stops ExoPlayer", exo.isPlaying)
        assertTrue(web.isPlaying)
        assertEquals("HLUY1nICQRY", web.played.single().uri)

        exo.listener!!.onFirstFrame()
        assertTrue("the stopped backend's late events are dropped", events.isEmpty())
        web.listener!!.onFirstFrame()
        web.listener!!.onUnplayable("YouTube error 150")
        assertEquals(listOf("frame", "unplayable"), events)

        router.setMuted(false)
        assertEquals(false, web.muted)
        router.release()
        assertTrue(exo.released && web.released)
        assertNull(router.activeBackend)
    }

    @Test
    fun embedPageUsesTheIframeApiWithSelenesPlayerSettings() {
        val html = YouTubeTrailerPlayer.embedHtml("HLUY1nICQRY", muted = true, loop = true, generation = 3)

        assertTrue("https://www.youtube.com/iframe_api" in html)
        assertTrue("videoId: 'HLUY1nICQRY'" in html)
        assertTrue("autoplay: 1, mute: 1, controls: 0, modestbranding: 1, rel: 0, playsinline: 1" in html)
        assertTrue("iv_load_policy: 3, disablekb: 1, fs: 0, loop: 1, playlist: 'HLUY1nICQRY'" in html)
        assertTrue("LumenTrailer.onState(3, event.data)" in html)
        // Lumen#6: R3's unmute plays on a trailer a lost audio focus paused
        assertTrue("player.getPlayerState() === 2) { player.playVideo(); }" in html)
        assertTrue("loop: 0" in YouTubeTrailerPlayer.embedHtml("HLUY1nICQRY", muted = false, loop = false, generation = 1))
        assertEquals(setOf(100, 101, 150), YouTubeTrailerPlayer.UNPLAYABLE_ERRORS)
    }
}
