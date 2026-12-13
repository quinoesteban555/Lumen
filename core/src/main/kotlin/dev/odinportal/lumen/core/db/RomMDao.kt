package dev.odinportal.lumen.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert

/** Which games are a RomM server's, what was sent to it, and what other devices played ([dev.odinportal.lumen.core.romm.RomMPlaySync]). */
@Dao
interface RomMDao {
    @Upsert
    suspend fun upsertLinks(links: List<RomMLinkEntity>)

    @Query("SELECT * FROM romm_links WHERE serverKey = :serverKey")
    suspend fun links(serverKey: String): List<RomMLinkEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markUploaded(uploads: List<RomMUploadEntity>)

    @Query("SELECT sessionId FROM romm_uploads WHERE serverKey = :serverKey")
    suspend fun uploadedSessionIds(serverKey: String): List<Long>

    @Upsert
    suspend fun upsertRemotePlay(play: List<RemotePlayEntity>)

    @Query("SELECT * FROM remote_play WHERE serverKey = :serverKey")
    suspend fun remotePlay(serverKey: String): List<RemotePlayEntity>

    /** Other devices' time on [gameId]'s RomM game, from every server it's linked to. */
    @Query(
        """
        SELECT COALESCE(SUM(r.durationMs), 0) FROM remote_play r
        JOIN romm_links l ON l.serverKey = r.serverKey AND l.romId = r.romId
        WHERE l.gameId = :gameId
        """,
    )
    suspend fun remotePlayMillis(gameId: String): Long

    @Query("SELECT * FROM save_sync WHERE gameId = :gameId AND serverKey = :serverKey")
    suspend fun saveSync(gameId: String, serverKey: String): SaveSyncEntity?

    /** [gameId]'s latest sync with any server. */
    @Query("SELECT * FROM save_sync WHERE gameId = :gameId ORDER BY syncedAt DESC LIMIT 1")
    suspend fun lastSaveSync(gameId: String): SaveSyncEntity?

    @Upsert
    suspend fun upsertSaveSync(row: SaveSyncEntity)

    @Query("DELETE FROM save_sync WHERE serverKey = :serverKey")
    suspend fun forgetSaveSync(serverKey: String)

    @Query("DELETE FROM romm_links WHERE serverKey = :serverKey")
    suspend fun forgetLinks(serverKey: String)

    @Query("DELETE FROM remote_play WHERE serverKey = :serverKey")
    suspend fun forgetRemotePlay(serverKey: String)
}
