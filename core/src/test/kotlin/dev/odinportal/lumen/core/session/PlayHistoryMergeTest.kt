package dev.odinportal.lumen.core.session

import dev.odinportal.lumen.core.db.SessionEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayHistoryMergeTest {
    private fun kept(game: String, start: Long, end: Long?, played: Long = 0) =
        SessionEntity(gameId = game, packageName = "p", startedAt = start, endedAt = end, source = "S", endReason = null, playedMillis = played)

    private fun backed(game: String, start: Long, end: Long) = BackedUpSession(game, "p", "S", start, end)

    @Test
    fun restoringTheSameHistoryTwiceAddsNothing() {
        val existing = listOf(kept("a", 1_000, 2_000), kept("b", 5_000, 9_000))
        assertEquals(emptyList<BackedUpSession>(), PlayHistoryMerge.toAdd(existing, listOf(backed("a", 1_000, 2_000), backed("b", 5_000, 9_000))))
    }

    @Test
    fun onlySessionsTheDeviceLacksAreAdded() {
        val existing = listOf(kept("a", 1_000, 2_000))
        val incoming = listOf(
            backed("a", 1_500, 2_500), // overlaps the kept one: the same play
            backed("a", 3_000, 4_000), // new
            backed("b", 1_000, 2_000), // another game at the same time: new
            backed("a", 3_000, 3_500), // a duplicate inside the file
        )
        assertEquals(listOf(backed("b", 1_000, 2_000), backed("a", 3_000, 4_000)), PlayHistoryMerge.toAdd(existing, incoming))
    }

    @Test
    fun anOpenSessionBlocksItsOwnTimeOnly() {
        val existing = listOf(kept("a", 1_000, null, played = 500))
        assertEquals(
            listOf(backed("a", 2_000, 3_000)),
            PlayHistoryMerge.toAdd(existing, listOf(backed("a", 1_200, 1_400), backed("a", 2_000, 3_000))),
        )
    }

    @Test
    fun invalidSessionsAreDroppedAndOverlongOnesCapped() {
        val cap = RoomSessionTracker.MAX_SESSION_MILLIS
        val incoming = listOf(backed("", 1, 2), backed("a", 10, 5), backed("a", 0, 5), backed("a", 100, 100 + cap * 3), backed("b", 50_000, 60_000))
        assertEquals(listOf(backed("a", 100, 100 + cap)), PlayHistoryMerge.toAdd(emptyList(), incoming, nowMillis = 10_000))
    }
}
