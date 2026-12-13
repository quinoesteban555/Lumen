package dev.odinportal.lumen.home.shell

import android.app.Application
import android.os.Looper
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.core.romm.SaveState
import dev.odinportal.lumen.core.romm.SavesSent
import dev.odinportal.lumen.core.session.EndedSession
import dev.odinportal.lumen.home.fakes.FakeShell
import dev.odinportal.lumen.home.fakes.fakeGame
import dev.odinportal.lumen.home.screens.detailsStats
import dev.odinportal.lumen.home.screens.saveStatValue
import dev.odinportal.lumen.home.ui.GameView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** After play the player hears whether the save reached the RomM server; the game's page says it too (user, 2026-12-13). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SaveNoticeTest {
    private var scope: CoroutineScope? = null
    private lateinit var shell: FakeShell
    private lateinit var controller: ShellController
    private val botw = fakeGame(1, GameSource.EMULATION).copy(packageName = "dev.nxnative.android.peanuts", title = "Breath of the Wild")
    private var result = SavesSent()
    private var waiting = emptySet<String>()
    private val retried = ArrayList<GameEntry>()

    private val romm = object : RomMPort by NoRomM {
        override fun syncsSave(game: GameEntry) = true
        override suspend fun savesAfterPlay(games: List<GameEntry>) = result
        override fun unsentSaves() = waiting
        override suspend fun retrySaves(games: List<GameEntry>): SavesSent {
            retried += games
            return SavesSent(sent = games)
        }
    }

    @After
    fun tearDown() {
        scope?.cancel()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun playThenItEnds(): List<Notice> {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(botw), scope = scope!!, romm = romm)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.processes.running[botw.packageName] = true
        controller.launch(botw)
        idle()
        controller.onLumenPaused()
        controller.onLumenStopped()
        shell.processes.clock += 60_000
        shell.sessionTracker.endedOnResume = listOf(EndedSession(botw.id, 60_000))
        controller.onLumenResumed()
        idle()
        return listOfNotNull(controller.notice) + controller.queuedNotices
    }

    @Test
    fun aSaveThatWentUpSaysSo() {
        result = SavesSent(sent = listOf(botw))
        val notices = playThenItEnds().filter { it.title == botw.title }
        assertEquals(listOf(ShellController.SAVE_SYNCED), notices.map { it.body })
        assertEquals(NoticeKind.DONE, notices.single().kind)
    }

    @Test
    fun aSaveThatWaitedGoesWhenLumenIsBackAtMostOnceAMinute() {
        waiting = setOf(botw.id)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(botw), scope = scope!!, romm = romm)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        fun comeBack() {
            controller.onLumenPaused()
            controller.onLumenStopped()
            controller.onLumenResumed()
            idle()
        }
        comeBack()
        assertEquals(listOf(botw), retried)
        assertEquals(listOf(ShellController.SAVE_SYNCED), (listOfNotNull(controller.notice) + controller.queuedNotices).filter { it.title == botw.title }.map { it.body })
        comeBack()
        assertEquals("not again within the minute", 1, retried.size)
        shell.processes.clock += ShellController.SAVE_RETRY_MILLIS
        comeBack()
        assertEquals(2, retried.size)
    }

    @Test
    fun aWaitingSaveOfTheGameStillRunningWaits() {
        waiting = setOf(botw.id)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        shell = FakeShell(games = listOf(botw), scope = scope!!, romm = romm)
        controller = ShellController(shell.deps, startWithOnboarding = false)
        shell.processes.running[botw.packageName] = true
        controller.launch(botw)
        controller.onLumenPaused()
        shell.processes.clock += 60_000
        controller.onLumenIntent()
        controller.onLumenResumed()
        idle()
        assertEquals("still running", botw.id, controller.runningGameId)
        assertTrue(retried.isEmpty())
    }

    @Test
    fun aSaveThatDidntGoUpSaysWhenItWill() {
        result = SavesSent(failed = listOf(botw))
        assertEquals(listOf(ShellController.SAVE_NOT_SENT), playThenItEnds().filter { it.title == botw.title }.map { it.body })
    }

    @Test
    fun anUnchangedSaveSaysNothing() {
        assertTrue(playThenItEnds().none { it.title == botw.title })
    }

    @Test
    fun theGamesPageShowsTheSave() {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.of(2026, 12, 13, 12, 0).atZone(zone).toInstant().toEpochMilli()
        val earlier = LocalDateTime.of(2026, 12, 13, 0, 46).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Latest", saveStatValue(SaveState(0, 0, earlier), now))
        assertEquals("2 ahead of RomM", saveStatValue(SaveState(2, 0, earlier), now))
        assertEquals("3 behind RomM", saveStatValue(SaveState(0, 3, earlier), now))
        assertEquals("1 ahead, 2 behind", saveStatValue(SaveState(1, 2, earlier), now))
        // the server not answering: what's known
        assertEquals("1 ahead of RomM", saveStatValue(SaveState(1, null, earlier), now))
        assertTrue(saveStatValue(SaveState(0, null, earlier), now).let { it.startsWith("Synced ") && it.contains("46") })
        assertEquals("Synced yesterday", saveStatValue(SaveState(0, null, now - 86_400_000L), now))
        assertEquals("Not synced", saveStatValue(SaveState(0, null, null), now))
        val stats = detailsStats(GameView(botw, null), null, onRomM = true, save = SaveState(0, 0, earlier))
        assertEquals(listOf("RomM", "Save"), stats.takeLast(2).map { it.caption })
        assertEquals("no line while saves don't sync", "RomM", detailsStats(GameView(botw, null), null, onRomM = true).last().caption)
    }
}
