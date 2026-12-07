package dev.odinportal.lumen.core.session

import dev.odinportal.lumen.core.db.SessionEntity

/** A finished play session as a backup file keeps it: [endedAt] is [startedAt] plus the time the game was in front. */
data class BackedUpSession(
    val gameId: String,
    val packageName: String,
    val source: String,
    val startedAt: Long,
    val endedAt: Long,
    val endReason: String? = null,
)

/** The play history for Settings > Back up and Restore. A restore only adds sessions; it never changes or removes any. */
interface PlayHistoryStore {
    /** Every finished session, oldest first. */
    suspend fun backUp(): List<BackedUpSession>

    /** Adds the [sessions] this device doesn't have yet; returns how many were added. */
    suspend fun restore(sessions: List<BackedUpSession>): Int
}

object NoPlayHistory : PlayHistoryStore {
    override suspend fun backUp(): List<BackedUpSession> = emptyList()
    override suspend fun restore(sessions: List<BackedUpSession>): Int = 0
}

object PlayHistoryMerge {
    /**
     * The [incoming] sessions to add to [existing]: a session is left out when the same game already has one that starts at
     * the same time or overlaps it (the same play, backed up and restored twice, or kept on both devices). Invalid ones (no
     * game, ending before they start) are dropped and overlong ones capped, as Lumen caps its own.
     */
    fun toAdd(existing: List<SessionEntity>, incoming: List<BackedUpSession>, nowMillis: Long = Long.MAX_VALUE): List<BackedUpSession> {
        val taken = HashMap<String, MutableList<LongRange>>()
        existing.forEach { s ->
            val end = s.endedAt ?: (s.startedAt + s.playedMillis)
            taken.getOrPut(s.gameId) { mutableListOf() } += s.startedAt..end
        }
        val added = mutableListOf<BackedUpSession>()
        incoming
            .asSequence()
            .filter { it.gameId.isNotEmpty() && it.startedAt > 0 && it.endedAt >= it.startedAt && it.startedAt <= nowMillis }
            .map { it.copy(endedAt = minOf(it.endedAt, it.startedAt + RoomSessionTracker.MAX_SESSION_MILLIS)) }
            .sortedBy { it.startedAt }
            .forEach { s ->
                val ranges = taken.getOrPut(s.gameId) { mutableListOf() }
                val clash = ranges.any { r -> r.first == s.startedAt || (s.startedAt < r.last && r.first < s.endedAt) }
                if (!clash) {
                    ranges += s.startedAt..s.endedAt
                    added += s
                }
            }
        return added
    }
}
