package dev.odinportal.lumen.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("SELECT * FROM sessions WHERE endedAt IS NULL ORDER BY startedAt DESC")
    suspend fun openSessions(): List<SessionEntity>

    @Query("UPDATE sessions SET endedAt = :endedAt, endReason = :endReason WHERE id = :id AND endedAt IS NULL")
    suspend fun close(id: Long, endedAt: Long, endReason: String): Int

    /** An open session's time in front so far and when its current stretch in front began (null: not in front). */
    @Query("UPDATE sessions SET playedMillis = :playedMillis, segmentStartedAt = :segmentStartedAt WHERE id = :id AND endedAt IS NULL")
    suspend fun updateOpen(id: Long, playedMillis: Long, segmentStartedAt: Long?): Int

    /** [gameId]'s sessions started at [sinceMillis] or later (a launch that never got going). */
    @Query("DELETE FROM sessions WHERE gameId = :gameId AND startedAt >= :sinceMillis")
    suspend fun deleteSince(gameId: String, sinceMillis: Long): Int

    @Query("SELECT * FROM sessions WHERE gameId = :gameId ORDER BY startedAt DESC")
    suspend fun sessionsFor(gameId: String): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE endedAt IS NOT NULL ORDER BY startedAt")
    suspend fun closedSessions(): List<SessionEntity>

    @Query("SELECT * FROM sessions ORDER BY startedAt")
    suspend fun allSessions(): List<SessionEntity>

    @Insert
    suspend fun insertAll(sessions: List<SessionEntity>)

    @Query("SELECT * FROM play_stats WHERE gameId = :gameId")
    suspend fun playStats(gameId: String): PlayStats?
}
