package dev.odinportal.lumen.core.romm

import android.content.Context
import dev.odinportal.lumen.core.db.GameEntity
import dev.odinportal.lumen.core.db.LumenDatabase
import dev.odinportal.lumen.core.db.SessionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/** Play time with a RomM server: what is sent, what comes back, and that Lumen's own history never changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomMPlaySyncTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = LumenDatabase.createInMemory(context)
    private val prefs = context.getSharedPreferences("romm_play_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    private val server = FakeServer()
    private var now = 10_000_000_000L
    private var serverOn = true

    /** The ROM in the ROMs folder RomM has as game 7; the other game isn't on the server. */
    private val romIds = mutableMapOf("emu:zelda" to 7)

    private val sync = RomMPlaySync(
        games = db.gameDao(),
        sessions = db.sessionDao(),
        romm = db.rommDao(),
        prefs = prefs,
        server = { if (serverOn) "k" to server else null },
        romIdFor = { _, extras -> extras["id"]?.let(romIds::get) },
        deviceName = "Odin",
        clientVersion = "2.1.1",
        clock = { now },
    )

    @After
    fun tearDown() = db.close()

    private fun addGames() = runBlocking {
        for (id in listOf("emu:zelda", "emu:mario")) {
            db.gameDao().insert(GameEntity(id, "EMULATION", id, "", null, null, null, null, null, mapOf("id" to id), updatedAt = 1))
        }
    }

    private fun session(gameId: String, start: Long, minutes: Long) =
        SessionEntity(gameId = gameId, packageName = "emu", startedAt = start, endedAt = start + minutes * 60_000, source = "EMULATION", endReason = "LUMEN_RESUMED")

    @Test
    fun sessionsOfTheServersGamesAreSentOnceAndShortOrOtherOnesStayHome() = runBlocking {
        addGames()
        db.sessionDao().insertAll(
            listOf(
                session("emu:zelda", 1_000_000L, 30),
                session("emu:mario", 2_000_000L, 30),
                // a quick look: not sent
                SessionEntity(gameId = "emu:zelda", packageName = "emu", startedAt = 3_000_000L, endedAt = 3_010_000L, source = "EMULATION", endReason = null),
            ),
        )
        sync.sync()
        assertEquals(1, server.registered)
        assertEquals(listOf(RomMPlayUpload(7, 1_000_000L, 1_000_000L + 30 * 60_000)), server.uploads.flatten())
        assertEquals(RomMPlayTime.SYNCED, sync.state.value)

        // nothing new: nothing sent again, and the device is registered only once
        now += RomMPlaySync.MIN_GAP_MS
        sync.sync()
        assertEquals(1, server.uploads.size)
        assertEquals(1, server.registered)
    }

    @Test
    fun manySessionsGoInBatchesTheServerTakes() = runBlocking {
        addGames()
        db.sessionDao().insertAll((0 until 150).map { session("emu:zelda", 1_000_000L + it * 3_600_000L, 40) })
        sync.sync()
        assertEquals(listOf(100, 50), server.uploads.map { it.size })
    }

    @Test
    fun otherDevicesTimeAddsToPlayTimeAndLumensHistoryStaysAsItWas() = runBlocking {
        addGames()
        val mine = session("emu:zelda", 1_000_000L, 30)
        db.sessionDao().insertAll(listOf(mine))
        server.onServer += listOf(
            RomMPlaySession(1, 7, "phone", 5_000_000L, 20 * 60_000L),
            // this device's own, and Lumen's session sent under an older registration: not counted twice
            RomMPlaySession(2, 7, FakeServer.DEVICE, 1_000_000L, 30 * 60_000L),
            RomMPlaySession(3, 7, "old-lumen", 1_000_400L, 30 * 60_000L),
            // a game Lumen doesn't have
            RomMPlaySession(4, 99, "phone", 6_000_000L, 60_000L),
        )
        sync.sync()

        val zelda = db.gameDao().observeLibrary().first().single { it.game.id == "emu:zelda" }
        assertEquals((30 + 20) * 60_000L, zelda.totalPlayMillis)
        assertEquals("Lumen's own history is untouched", 1, db.sessionDao().sessionsFor("emu:zelda").size)
        assertEquals(30 * 60_000L, db.sessionDao().playStats("emu:zelda")!!.totalPlayMillis)
        assertEquals(1_000_000L, zelda.lastPlayedAt)

        // read again later: the same sessions aren't counted twice
        now += RomMPlaySync.MIN_GAP_MS
        sync.sync()
        assertEquals((30 + 20) * 60_000L, db.gameDao().observeLibrary().first().single { it.game.id == "emu:zelda" }.totalPlayMillis)
    }

    @Test
    fun linksStayWhileTheServerIsOffAndForgettingItTakesItsTimeAway() = runBlocking {
        addGames()
        server.onServer += RomMPlaySession(1, 7, "phone", 5_000_000L, 20 * 60_000L)
        sync.sync()
        serverOn = false
        now += RomMPlaySync.MIN_GAP_MS
        sync.sync()
        assertEquals(20 * 60_000L, db.gameDao().observeLibrary().first().single { it.game.id == "emu:zelda" }.totalPlayMillis)

        sync.forget("k")
        assertEquals(0L, db.gameDao().observeLibrary().first().single { it.game.id == "emu:zelda" }.totalPlayMillis)
        assertNull(sync.state.value)
    }

    @Test
    fun anOlderServerOrOneThatDoesNotAnswerIsLeftAlone() = runBlocking {
        addGames()
        db.sessionDao().insertAll(listOf(session("emu:zelda", 1_000_000L, 30)))
        server.version = "4.8.0"
        sync.sync()
        assertEquals(RomMPlayTime.NEEDS_NEWER_SERVER, sync.state.value)
        assertTrue(server.uploads.isEmpty())

        server.version = "4.9.0"
        server.down = true
        now += RomMPlaySync.MIN_GAP_MS
        sync.sync()
        assertTrue(server.uploads.isEmpty())

        // back up: the session waiting goes now, without the wait between runs
        server.down = false
        sync.sync(now = true)
        assertEquals(1, server.uploads.size)
    }

    @Test
    fun aGameLinkedLaterGetsOtherDevicesOlderSessionsToo() = runBlocking {
        addGames()
        server.onServer += listOf(
            RomMPlaySession(1, 8, "phone", 1_000_000L, 10 * 60_000L),
            RomMPlaySession(2, 7, "phone", 9_000_000_000L, 60_000L),
        )
        sync.sync()
        assertEquals(0L, db.gameDao().observeLibrary().first().single { it.game.id == "emu:mario" }.totalPlayMillis)

        // the server's list now has Mario too (downloaded, say): its old session from the phone counts
        romIds["emu:mario"] = 8
        now += RomMPlaySync.MIN_GAP_MS
        sync.sync()
        assertEquals(10 * 60_000L, db.gameDao().observeLibrary().first().single { it.game.id == "emu:mario" }.totalPlayMillis)
    }

    private class FakeServer : RomMPlayServer {
        var version: String? = "4.9.0"
        var down = false
        var registered = 0
        val uploads = mutableListOf<List<RomMPlayUpload>>()
        val onServer = mutableListOf<RomMPlaySession>()

        override fun version(): String? {
            if (down) throw IOException("down")
            return version
        }

        override fun registerDevice(name: String, clientVersion: String, hostname: String): String {
            registered++
            return DEVICE
        }

        override fun uploadPlay(deviceId: String, sessions: List<RomMPlayUpload>): Map<Int, RomMUploadResult> {
            uploads += sessions
            return sessions.indices.associateWith { RomMUploadResult("created", it.toLong()) }
        }

        override fun playSessions(startAfter: Long): List<RomMPlaySession> = onServer.filter { it.startedAt >= startAfter }

        companion object {
            const val DEVICE = "lumen-device"
        }
    }
}
