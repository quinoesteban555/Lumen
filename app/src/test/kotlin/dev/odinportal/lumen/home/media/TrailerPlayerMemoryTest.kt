package dev.odinportal.lumen.home.media

import android.app.Application
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The trailer and song players stay light: one ExoPlayer (capped at 720p) and one trailer WebView serve every trailer
 * while Lumen is in sight, and releasing them frees everything (listeners removed, WebViews off their parent and
 * destroyed). A soak test saw the native heap climb while each pause rebuilt them.
 */
@OptIn(ExperimentalCoroutinesApi::class, UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TrailerPlayerMemoryTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val owner = Any()

    /** An ExoPlayer that counts its listeners. */
    private class WatchedExo(private val real: ExoPlayer) : ExoPlayer by real {
        val listeners = mutableSetOf<Player.Listener>()
        var released = false

        override fun addListener(listener: Player.Listener) {
            listeners += listener
            real.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            real.removeListener(listener)
        }

        override fun release() {
            released = true
            real.release()
        }
    }

    private val exos = mutableListOf<WatchedExo>()

    /** One per process, as in the app (SimpleCache locks its folder). */
    private val trailerCache = TrailerCache(app, 0L)

    @After
    fun releaseCache() = (trailerCache.cache as SimpleCache).release()

    private fun exoPlayer() = ExoTrailerPlayer(app, trailerCache) { WatchedExo(it).also { w -> exos += w } }

    private fun mp4(name: String) = TrailerSource("file:///nonexistent/$name.mp4", TrailerFormat.PROGRESSIVE)

    private fun youtube(id: String) = TrailerSource(id, TrailerFormat.YOUTUBE)

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun exoPlayerCapsVideoAt720p() {
        val player = exoPlayer()
        assertEquals(1280 to 720, player.maxVideoSize)
        assertEquals(1280, ExoTrailerPlayer.MAX_VIDEO_WIDTH)
        assertEquals(720, ExoTrailerPlayer.MAX_VIDEO_HEIGHT)
        player.release()
    }

    @Test
    fun oneExoPlayerSwapsMediaForEveryTrailer() {
        val player = exoPlayer()
        for (name in listOf("a", "b", "c", "d")) {
            player.play(mp4(name), muted = true, loop = true)
            assertEquals(1, exos.single().mediaItemCount)
            assertEquals("file:///nonexistent/$name.mp4", exos.single().currentMediaItem!!.localConfiguration!!.uri.toString())
            player.stop()
        }
        assertEquals(1, exos.size)
        assertFalse(exos.single().released)
        player.release()
    }

    /**
     * Lumen#6: R3 changes only the volume and the audio focus (re-selecting tracks mid-play froze the picture while the
     * audio buffered), and unmuting plays a trailer on that a lost audio focus paused.
     */
    @Test
    fun muteKeepsTheAudioTrackAndUnmutingPlaysOn() {
        val player = exoPlayer()
        player.play(mp4("a"), muted = true, loop = true)
        val exo = exos.single()
        val tracks = exo.trackSelectionParameters
        assertFalse(C.TRACK_TYPE_AUDIO in tracks.disabledTrackTypes)
        assertEquals(0f, exo.volume)

        exo.playWhenReady = false
        player.setMuted(false)
        assertEquals(tracks, exo.trackSelectionParameters)
        assertEquals(1f, exo.volume)
        assertTrue(exo.playWhenReady)

        player.setMuted(true)
        assertEquals(tracks, exo.trackSelectionParameters)
        assertEquals(0f, exo.volume)
        assertTrue(exo.playWhenReady)
        player.release()
    }

    @Test
    fun releasingTheExoPlayerRemovesItsListener() {
        val player = exoPlayer()
        player.listener = object : TrailerPlayer.Listener {
            override fun onFirstFrame() = Unit
            override fun onEnded() = Unit
            override fun onError(message: String) = Unit
            override fun onUnplayable(message: String) = Unit
        }
        assertEquals(1, exos.single().listeners.size)

        player.release()
        assertTrue(exos.single().listeners.isEmpty())
        assertTrue(exos.single().released)
        assertNull(player.listener)
        player.release()
        player.stop()
        player.setMuted(false)
    }

    @Test
    fun pauseDimAndReleaseCyclesKeepAtMostOneExoPlayer() = runTest {
        val trailers = TrailerController(backgroundScope, { RoutingTrailerPlayer(exoPlayer = ::exoPlayer, webView = { error("no WebView") }) })
        repeat(6) { i ->
            trailers.request(owner, TrailerRequest(TrailerSlot.LIBRARY_BOX, "g$i", mp4("g$i")))
            advance(2_500)
            trailers.setSuppressed(true)
            trailers.setSuppressed(false)
            advance(2_500)
            trailers.setResumed(false)
            trailers.setResumed(true)
            advance(2_500)
        }
        assertEquals("pause, dim and idle reuse the player", 1, exos.size)

        repeat(3) { i ->
            trailers.setResumed(false)
            trailers.releasePlayer()
            trailers.setResumed(true)
            trailers.request(owner, TrailerRequest(TrailerSlot.LIBRARY_BOX, "h$i", mp4("h$i")))
            advance(2_500)
        }
        assertEquals(4, exos.size)
        assertEquals("one ExoPlayer alive at a time", 1, exos.count { !it.released })
        assertTrue(exos.filter { it.released }.all { it.listeners.isEmpty() })
        trailers.releasePlayer()
    }

    @Test
    fun oneWebViewPlaysEveryYouTubeTrailerAndIsDestroyedOnRelease() = runTest {
        val webs = mutableListOf<YouTubeTrailerPlayer>()
        val trailers = TrailerController(backgroundScope, {
            RoutingTrailerPlayer(exoPlayer = { error("no ExoPlayer") }, webView = { YouTubeTrailerPlayer(app).also { webs += it } })
        })
        val ids = listOf("HLUY1nICQRY", "aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc")
        for (id in ids) {
            trailers.request(owner, TrailerRequest(TrailerSlot.SPOTLIGHT_CARD, id, youtube(id)))
            advance(2_500)
            trailers.setSuppressed(true)
            trailers.setSuppressed(false)
            trailers.setResumed(false)
            trailers.setResumed(true)
            advance(2_500)
        }
        val webView = webs.single().webView
        assertTrue("videoId: 'ccccccccccc'" in shadowOf(webView).lastLoadDataWithBaseURL.data)
        assertFalse(shadowOf(webView).wasDestroyCalled())

        val parent = FrameLayout(app).apply { addView(webView) }
        trailers.setResumed(false)
        trailers.releasePlayer()
        assertNull(webView.parent)
        assertEquals(0, parent.childCount)
        assertTrue(shadowOf(webView).wasDestroyCalled())

        trailers.setResumed(true)
        advance(2_500)
        assertEquals("the next trailer makes a new WebView", 2, webs.size)
        assertFalse(shadowOf(webs.last().webView).wasDestroyCalled())
        trailers.releasePlayer()
    }

    @Test
    fun theSongWebViewIsDestroyedWhenReleasedAndRemadeOnDemand() = runTest {
        val songs = mutableListOf<YouTubeSongPlayer>()
        val source = object : SongSource {
            override suspend fun songsFor(game: SongGame): List<String> = listOf("songAAAAAAA")
            override fun skip(game: SongGame, videoId: String) = Unit
        }
        val music = GameMusic(this, source) { YouTubeSongPlayer(app).also { songs += it } }
        music.setPreferences(songs = true, withoutTrailers = true, volume = 50)
        music.setActive(true)
        music.select(SongGame("a", "A"))
        advance(GameMusic.SETTLE_MS + 100)
        val first = songs.single().webView
        val parent = FrameLayout(app).apply { addView(first) }

        music.setActive(false)
        music.release()
        assertNull(music.player)
        assertNull(first.parent)
        assertEquals(0, parent.childCount)
        assertTrue(shadowOf(first).wasDestroyCalled())

        music.setActive(true)
        advance(GameMusic.SETTLE_MS + 100)
        assertEquals(2, songs.size)
        assertFalse(shadowOf(songs.last().webView).wasDestroyCalled())
        assertTrue("songAAAAAAA" in shadowOf(songs.last().webView).lastLoadDataWithBaseURL.data)
        music.release()
        assertTrue(shadowOf(songs.last().webView).wasDestroyCalled())
    }
}
