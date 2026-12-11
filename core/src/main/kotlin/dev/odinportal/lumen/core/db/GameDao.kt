package dev.odinportal.lumen.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val MAX_IDS_PER_QUERY = 500

@Dao
interface GameDao {
    @Query(
        """
        SELECT g.*, s.lastPlayedAt AS lastPlayedAt,
               COALESCE(s.totalPlayMillis, 0) + COALESCE((
                   SELECT SUM(r.durationMs) FROM remote_play r
                   JOIN romm_links l ON l.serverKey = r.serverKey AND l.romId = r.romId
                   WHERE l.gameId = g.id
               ), 0) AS totalPlayMillis
        FROM games g LEFT JOIN play_stats s ON s.gameId = g.id
        WHERE g.installed = 1
        ORDER BY s.lastPlayedAt IS NULL, s.lastPlayedAt DESC,
                 COALESCE(g.customTitle, g.title) COLLATE NOCASE, g.id
        """,
    )
    /** The library, recently played first; a game's play time adds what other devices played of it on RomM ([RomMDao]). */
    fun observeLibrary(): Flow<List<GameWithStats>>

    @Query("SELECT * FROM games WHERE id = :id")
    suspend fun get(id: String): GameEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(game: GameEntity)

    @Upsert(entity = GameEntity::class)
    suspend fun upsertDiscoveredRows(rows: List<DiscoveredGameRow>)

    @Query("SELECT id FROM games WHERE manual = 1 AND id IN (:ids)")
    suspend fun manualIds(ids: List<String>): List<String>

    /** Upserts discovered rows but never touches a row the user added by hand with the same id. */
    @Transaction
    suspend fun upsertDiscovered(rows: List<DiscoveredGameRow>) {
        for (chunk in rows.chunked(MAX_IDS_PER_QUERY)) {
            val manual = manualIds(chunk.map { it.id }).toSet()
            upsertDiscoveredRows(chunk.filterNot { it.id in manual })
        }
        stampAdded()
    }

    /** Rows inserted without a first-seen time (new games) take the time they were written. Older rows keep theirs. */
    @Query("UPDATE games SET addedAt = updatedAt WHERE addedAt IS NULL")
    suspend fun stampAdded()

    /** Inserts or replaces a manual row, keeping the user overrides of any existing row with its id. */
    @Transaction
    suspend fun upsertManual(game: GameEntity) {
        val existing = get(game.id)
        insert(
            game.copy(
                manual = true,
                hidden = existing?.hidden ?: game.hidden,
                favourite = existing?.favourite ?: game.favourite,
                customTitle = existing?.customTitle ?: game.customTitle,
                addedAt = existing?.addedAt ?: game.addedAt ?: game.updatedAt,
                // added again by hand: back in the library
                removed = false,
            ),
        )
    }

    @Query("UPDATE games SET installed = 0 WHERE source = :source AND manual = 0")
    suspend fun markDiscoveredUninstalled(source: String)

    @Query("UPDATE games SET installed = :installed WHERE source = :source AND manual = 1")
    suspend fun setManualInstalled(source: String, installed: Boolean)

    /**
     * Replaces what one source discovered: rows the source no longer reports become uninstalled
     * (kept for their overrides and sessions), manual rows follow the provider's install state.
     */
    @Transaction
    suspend fun replaceDiscovered(source: String, rows: List<DiscoveredGameRow>, providerInstalled: Boolean) {
        markDiscoveredUninstalled(source)
        setManualInstalled(source, providerInstalled)
        upsertDiscovered(rows)
    }

    @Query("UPDATE games SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: String, hidden: Boolean): Int

    @Query("UPDATE games SET favourite = :favourite WHERE id = :id")
    suspend fun setFavourite(id: String, favourite: Boolean): Int

    @Query("UPDATE games SET customTitle = :customTitle WHERE id = :id")
    suspend fun setCustomTitle(id: String, customTitle: String?): Int

    @Query("UPDATE games SET removed = :removed WHERE id = :id")
    suspend fun setRemoved(id: String, removed: Boolean): Int

    /** Deletes a hand-added row (an app unpinned from Home); a found row is never deleted. How many went (0 or 1). */
    @Query("DELETE FROM games WHERE id = :id AND manual = 1")
    suspend fun deleteManual(id: String): Int

    /** Discovered Moonlight rows in the library whose id starts with [idPrefix] (a host's: `moonlight:<uuid>:`). */
    @Query("SELECT * FROM games WHERE source = 'MOONLIGHT' AND manual = 0 AND installed = 1 AND substr(id, 1, length(:idPrefix)) = :idPrefix")
    suspend fun installedMoonlightRows(idPrefix: String): List<GameEntity>

    /** Every discovered Moonlight row whose id starts with [idPrefix], installed or not (a host's games seen before). */
    @Query("SELECT * FROM games WHERE source = 'MOONLIGHT' AND manual = 0 AND substr(id, 1, length(:idPrefix)) = :idPrefix")
    suspend fun moonlightRows(idPrefix: String): List<GameEntity>

    /** Discovered Moonlight rows in the library. */
    @Query("SELECT * FROM games WHERE source = 'MOONLIGHT' AND manual = 0 AND installed = 1")
    suspend fun installedMoonlightRows(): List<GameEntity>

    /** Every game from the ROMs folders and the RomM server, in the library or not. */
    @Query("SELECT * FROM games WHERE source = 'EMULATION'")
    suspend fun emulationGames(): List<GameEntity>

    @Query("SELECT id FROM games WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("UPDATE games SET installed = 0 WHERE manual = 0 AND id IN (:ids)")
    suspend fun markUninstalled(ids: List<String>)

    /**
     * A PC host's apps now ([rows]): new ones come in ([hideIfNew] ones hidden, a row seen before keeps the player's
     * choice), [gone] ones leave the library and keep their history and overrides. Hand-added rows are never touched.
     */
    @Transaction
    suspend fun replaceHostRows(rows: List<DiscoveredGameRow>, gone: List<String>, hideIfNew: Set<String>, hideNow: Set<String> = emptySet()) {
        val known = rows.map { it.id }.chunked(MAX_IDS_PER_QUERY).flatMap { existingIds(it) }.toSet()
        upsertDiscovered(rows)
        hideIfNew.filter { it !in known && rows.any { row -> row.id == it } }.forEach { setHidden(it, true) }
        hideNow.filter { id -> rows.any { row -> row.id == id } }.forEach { setHidden(it, true) }
        gone.chunked(MAX_IDS_PER_QUERY).forEach { markUninstalled(it) }
    }
}
