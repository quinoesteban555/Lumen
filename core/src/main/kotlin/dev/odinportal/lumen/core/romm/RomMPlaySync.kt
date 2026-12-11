package dev.odinportal.lumen.core.romm

import android.content.SharedPreferences
import dev.odinportal.lumen.core.db.GameDao
import dev.odinportal.lumen.core.db.RemotePlayEntity
import dev.odinportal.lumen.core.db.RomMDao
import dev.odinportal.lumen.core.db.RomMLinkEntity
import dev.odinportal.lumen.core.db.RomMUploadEntity
import dev.odinportal.lumen.core.db.SessionDao
import dev.odinportal.lumen.core.diagnostics.LumenLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/** How play time with the RomM server went the last time: sent and read, or the server is too old for it. */
enum class RomMPlayTime { SYNCED, NEEDS_NEWER_SERVER }

/**
 * Play time with the player's RomM server (RomM 4.9 and later, `/api/play-sessions`), both ways:
 * - Lumen's sessions of games the server has go up once each, from this device (registered once as "Lumen").
 * - Other devices' sessions of those games come down into their own table, adding to each game's play time. Lumen's
 *   own history (`sessions`) is never changed.
 */
class RomMPlaySync(
    private val games: GameDao,
    private val sessions: SessionDao,
    private val romm: RomMDao,
    private val prefs: SharedPreferences,
    /** The server while it's on: its key and its calls ([RomMLibrary.playServer]). */
    private val server: suspend () -> Pair<String, RomMPlayServer>?,
    /** The RomM game a library game is, from the last look at the server ([RomMLibrary.romIdFor]). */
    private val romIdFor: (source: String, extras: Map<String, String>) -> Int?,
    private val deviceName: String,
    private val clientVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow<RomMPlayTime?>(null)
    val state: StateFlow<RomMPlayTime?> = mutable.asStateFlow()
    private var lastRun = Long.MIN_VALUE

    /**
     * Links the library's games to the server's, sends the sessions not sent yet and reads other devices'. Skipped when
     * it ran less than [MIN_GAP_MS] ago, unless [now] (after a game ended, say). Nothing happens without a server or
     * while it doesn't answer; the next run picks up from there.
     */
    suspend fun sync(now: Boolean = false): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            val at = clock()
            if (!now && lastRun != Long.MIN_VALUE && at - lastRun < MIN_GAP_MS) return@withLock
            lastRun = at
            val (key, api) = server() ?: return@withLock
            val newGames = link(key, at)
            try {
                if (!RomMApi.keepsPlaySessions(api.version())) {
                    mutable.value = RomMPlayTime.NEEDS_NEWER_SERVER
                    return@withLock
                }
                val device = deviceId(key, api)
                upload(key, api, device, at)
                download(key, api, device, fromStart = newGames)
                mutable.value = RomMPlayTime.SYNCED
            } catch (e: IOException) {
                LumenLog.w(TAG, "Play time not synced", e.message)
            }
        }
    }

    /** Forgets what Lumen keeps of the server [key] (its games and other devices' time), when the player forgets it. */
    suspend fun forget(key: String): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            romm.forgetLinks(key)
            romm.forgetRemotePlay(key)
            prefs.edit().remove(DEVICE + key).remove(SINCE + key).apply()
            mutable.value = null
        }
    }

    /**
     * Games the server has now; links found before stay (a game the last look missed keeps its link). True when a game
     * not linked before is now, so other devices' older sessions of it are read too.
     */
    private suspend fun link(key: String, at: Long): Boolean {
        val known = romm.links(key).associate { it.gameId to it.romId }
        val roms = known.values.toHashSet()
        // only what changed is written: a server's whole list is thousands of games
        val changed = games.emulationGames().mapNotNull { game ->
            romIdFor(game.source, game.launchExtras)?.takeIf { known[game.id] != it }?.let { RomMLinkEntity(game.id, key, it, at) }
        }
        if (changed.isNotEmpty()) romm.upsertLinks(changed)
        return changed.any { it.romId !in roms }
    }

    private fun deviceId(key: String, api: RomMPlayServer): String = deviceId(prefs, key, api, deviceName, clientVersion)

    private suspend fun upload(key: String, api: RomMPlayServer, device: String, at: Long) {
        val linked = romm.links(key).associate { it.gameId to it.romId }
        if (linked.isEmpty()) return
        val sent = romm.uploadedSessionIds(key).toHashSet()
        val pending = sessions.closedSessions().filter { it.id !in sent && it.gameId in linked }
        val (good, bad) = pending.partition { s ->
            val end = s.endedAt ?: return@partition false
            end - s.startedAt >= MIN_SESSION_MS && end / 1000 > s.startedAt / 1000 && end <= at + FUTURE_SLACK_MS
        }
        // too short to count, or a clock that was wrong: left out for good
        if (bad.isNotEmpty()) romm.markUploaded(bad.map { RomMUploadEntity(key, it.id, null, at) })
        for (batch in good.chunked(RomMApi.PLAY_BATCH)) {
            val results = api.uploadPlay(device, batch.map { RomMPlayUpload(linked.getValue(it.gameId), it.startedAt, it.endedAt!!) })
            romm.markUploaded(batch.mapIndexedNotNull { i, s -> results[i]?.let { RomMUploadEntity(key, s.id, it.id, at) } })
        }
    }

    private suspend fun download(key: String, api: RomMPlayServer, device: String, fromStart: Boolean) {
        val since = prefs.getLong(SINCE + key, 0L)
        // a little before the last one seen: a device that was offline sends its older sessions late; every one for a
        // game just linked
        val list = api.playSessions(if (fromStart) 0L else (since - LATE_MS).coerceAtLeast(0L)) ?: return
        val linked = romm.links(key)
        val roms = linked.mapTo(HashSet()) { it.romId }
        val romOf = linked.associate { it.gameId to it.romId }
        // Lumen's own sessions, should the server have them under another device (this one registered again)
        val mine = sessions.closedSessions().mapNotNullTo(HashSet()) { s -> romOf[s.gameId]?.let { "$it:${s.startedAt / 1000}" } }
        val others = list.filter { s ->
            val rom = s.romId ?: return@filter false
            rom in roms && s.deviceId != device && s.durationMs > 0 && "$rom:${s.startedAt / 1000}" !in mine
        }
        if (others.isNotEmpty()) {
            romm.upsertRemotePlay(others.map { RemotePlayEntity(key, it.id, it.romId!!, it.deviceId, it.startedAt, it.durationMs) })
        }
        list.maxOfOrNull { it.startedAt }?.let { newest -> if (newest > since) prefs.edit().putLong(SINCE + key, newest).apply() }
    }

    companion object {
        /**
         * This device's id on the server [key], kept in [prefs] ([PREFS]); registered as [deviceName] the first time,
         * under a name of its own for this install, so registering again finds the same device on the server.
         */
        @Synchronized
        fun deviceId(prefs: SharedPreferences, key: String, api: RomMPlayServer, deviceName: String, clientVersion: String): String {
            prefs.getString(DEVICE + key, null)?.let { return it }
            val install = prefs.getString(INSTALL, null) ?: "lumen-${UUID.randomUUID()}".also { prefs.edit().putString(INSTALL, it).commit() }
            return api.registerDevice(deviceName, clientVersion, install).also { prefs.edit().putString(DEVICE + key, it).commit() }
        }

        /** Play time with [library]'s server, kept in [database]; this device goes by [deviceName] there. */
        fun create(
            context: android.content.Context,
            database: dev.odinportal.lumen.core.db.LumenDatabase,
            library: RomMLibrary,
            deviceName: String,
            clientVersion: String,
        ) = RomMPlaySync(
            games = database.gameDao(),
            sessions = database.sessionDao(),
            romm = database.rommDao(),
            prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE),
            server = { library.playServer() },
            romIdFor = library::romIdFor,
            deviceName = deviceName,
            clientVersion = clientVersion,
        )

        private const val TAG = "LumenRomM"
        const val PREFS = "romm_play"
        private const val DEVICE = "device:"
        private const val SINCE = "since:"
        private const val INSTALL = "install"
        const val MIN_GAP_MS = 60_000L
        /** A session shorter than this (a quick look) isn't sent. */
        const val MIN_SESSION_MS = 30_000L
        private const val FUTURE_SLACK_MS = 5 * 60_000L
        private const val LATE_MS = 7 * 24 * 60 * 60_000L
    }
}
