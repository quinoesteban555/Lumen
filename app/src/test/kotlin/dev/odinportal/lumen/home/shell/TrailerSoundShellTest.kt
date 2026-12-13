package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import dev.odinportal.lumen.home.fakes.FakeAudioFocus
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.FakeTrailerPlayers
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.media.AmbientPlayer
import dev.odinportal.lumen.home.media.SongGame
import dev.odinportal.lumen.home.media.SongPlayer
import dev.odinportal.lumen.home.media.SongSource
import dev.odinportal.lumen.home.media.TrailerFormat
import dev.odinportal.lumen.home.media.TrailerRequest
import dev.odinportal.lumen.home.media.TrailerSlot
import dev.odinportal.lumen.home.media.TrailerSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Lumen#6: the trailer, the game's song and the background music each take Android's audio focus when they are heard,
 * and a trailer that loses it pauses for good. With Trailer sound on, nothing else may start over the trailer; with it
 * off, the song plays with the muted trailer and R3 swaps them without stopping the trailer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TrailerSoundShellTest {
    private val focus = FakeAudioFocus()

    private inner class FocusSongPlayer : SongPlayer {
        override var listener: SongPlayer.Listener? = null
        var playing: String? = null
        val plays = mutableListOf<String>()
        private val holder = FakeAudioFocus.Holder { playing = null }

        override fun play(videoId: String, volume: Int) {
            plays += videoId
            playing = videoId
            // a song starts unmuted at volume 0 while it waits for its trailer's picture: it takes the focus at once
            focus.request(holder)
            listener?.onPlaying(videoId)
        }

        override fun setVolume(volume: Int) = Unit
        override fun stop() {
            playing = null
            focus.abandon(holder)
        }

        override fun release() = stop()

        @Composable
        override fun Host() = Unit
    }

    private val ambientCalls = mutableListOf<String>()
    private val ambientHolder = FakeAudioFocus.Holder { ambientCalls += "lost" }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val songPlayers = mutableListOf<FocusSongPlayer>()

    /** A song found after [searchMillis], as a first YouTube search can take longer than the trailer's delay. */
    private var searchMillis = 0L
    private val songs = object : SongSource {
        override suspend fun songsFor(game: SongGame): List<String> {
            delay(searchMillis)
            return listOf("songAAAAAAA")
        }

        override fun skip(game: SongGame, videoId: String) = Unit
    }
    private val shell = FakeShell(
        games = listOf(fakeGame(1)),
        scope = scope,
        trailerPlayers = FakeTrailerPlayers(audioFocus = focus),
        songs = songs,
        songPlayers = { FocusSongPlayer().also { songPlayers += it } },
        ambientPlayers = {
            object : AmbientPlayer {
                override fun play(volume: Int) {
                    ambientCalls += "play"
                    focus.request(ambientHolder)
                }

                override fun setVolume(volume: Int) = Unit
                override fun pause() {
                    ambientCalls += "pause"
                    focus.abandon(ambientHolder)
                }

                override fun release() = pause()
            }
        },
    )
    private val controller by lazy { ShellController(shell.deps, startWithOnboarding = false) }
    private val owner = Any()

    @After
    fun tearDown() = scope.cancel()

    private fun settle(millis: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Spotlight's card on game "g", played past the trailer delay; its picture is not up yet. */
    private fun startCardTrailer() {
        controller.onLumenResumed()
        controller.music.select(SongGame("g", "G"))
        controller.trailers.request(
            owner,
            TrailerRequest(TrailerSlot.SPOTLIGHT_CARD, "g", TrailerSource("https://example.test/g.mpd", TrailerFormat.DASH)),
        )
        settle(2_600)
    }

    @Test
    fun withTrailerSoundOnNoSongStartsAndTheTrailerKeepsPlaying() {
        shell.preferences.setTrailerSound(true)
        shell.preferences.setGameSongs(true)
        searchMillis = 3_000L
        startCardTrailer()
        val trailer = shell.trailerPlayers.created.single()
        assertEquals(false, trailer.muted)
        trailer.listener!!.onFirstFrame()
        settle(5_000)

        assertTrue(songPlayers.flatMap { it.plays }.isEmpty())
        assertTrue("the trailer plays on", trailer.isPlaying)
        assertEquals(0, trailer.focusLosses)
        assertSame(trailer.focusHolder, focus.holder)
    }

    @Test
    fun withTrailerSoundOffTheSongPlaysAndR3SwapsItForTheTrailerWithoutStoppingIt() {
        shell.preferences.setTrailerSound(false)
        shell.preferences.setGameSongs(true)
        startCardTrailer()
        val trailer = shell.trailerPlayers.created.single()
        trailer.listener!!.onFirstFrame()
        settle(100)
        assertEquals(true, trailer.muted)
        assertEquals("songAAAAAAA", songPlayers.single().playing)

        controller.onAction(InputAction.STICK_PRESS, isRepeat = false)
        settle(100)
        assertEquals(false, trailer.muted)
        assertTrue(controller.trailers.soundOn)
        assertEquals("the song stops under the trailer's sound", null, songPlayers.single().playing)
        assertTrue(trailer.isPlaying)
        assertSame(trailer.focusHolder, focus.holder)

        controller.onAction(InputAction.STICK_PRESS, isRepeat = false)
        settle(2_000)
        assertEquals(true, trailer.muted)
        assertTrue("muting never stops the trailer", trailer.isPlaying)
        assertEquals("the song comes back with the muted trailer", "songAAAAAAA", songPlayers.single().playing)
        assertEquals(0, trailer.focusLosses)
    }

    @Test
    fun withTrailerSoundOffAndSongsOffNothingPlaysOverTheMutedTrailer() {
        shell.preferences.setTrailerSound(false)
        shell.preferences.setGameSongs(false)
        shell.preferences.setBackgroundMusic(false)
        startCardTrailer()
        shell.trailerPlayers.created.single().listener!!.onFirstFrame()
        settle(5_000)

        assertTrue(songPlayers.isEmpty())
        assertEquals(null, focus.holder)
    }

    @Test
    fun theBackgroundMusicNeverStartsUnderATrailerWithSoundBeforeItsPictureShows() {
        shell.preferences.setTrailerSound(true)
        shell.preferences.setGameSongs(false)
        shell.preferences.setBackgroundMusic(false)
        startCardTrailer()
        val trailer = shell.trailerPlayers.created.single()
        assertTrue(trailer.isPlaying)

        // the music switched on while the trailer is heard but its first frame hasn't come
        shell.preferences.setBackgroundMusic(true)
        settle(3_000)
        assertFalse("play" in ambientCalls)
        assertTrue(trailer.isPlaying)
        assertEquals(0, trailer.focusLosses)

        // the trailer gone, the music comes back
        controller.trailers.clear(owner)
        settle(3_000)
        assertEquals("play", ambientCalls.last())
    }
}
