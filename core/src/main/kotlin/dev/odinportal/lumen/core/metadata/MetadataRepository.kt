package dev.odinportal.lumen.core.metadata

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Trailer(
    val title: String,
    val posterUri: String?,
    val dashUrl: String?,
    val hlsUrl: String?,
    val mp4Url: String?,
    /** A YouTube video played through the official IFrame embed; Steam trailers use the stream URLs instead. */
    val youtubeId: String? = null,
)

data class GameMetadata(
    val gameId: String,
    val description: String? = null,
    val developer: String? = null,
    val publisher: String? = null,
    val releaseDate: String? = null,
    val genres: List<String> = emptyList(),
    val coverUri: String? = null,
    val squareUri: String? = null,
    val heroUri: String? = null,
    val heroBlurUri: String? = null,
    val logoUri: String? = null,
    val screenshotUris: List<String> = emptyList(),
    val screenshotFullUris: List<String> = emptyList(),
    val trailers: List<Trailer> = emptyList(),
    val dominantColor: Int? = null,
    val heroBrightness: Float? = null,
    val source: String? = null,
    val fetchedAtMillis: Long = 0,
    /** 0-100: the critics' score and the players' (Playnite's CriticScore and CommunityScore). */
    val criticScore: Int? = null,
    val communityScore: Int? = null,
    /** The Steam app the game was matched to (a PC or Android game that is also on Steam): its achievements are Steam's. */
    val steamAppId: Int? = null,
)

sealed interface IngestState {
    data object Idle : IngestState
    data class Running(val done: Int, val total: Int, val currentTitle: String?) : IngestState
    /** Waiting for [reason]; a pause the player chose ([IngestPolicy.PAUSE_USER]) keeps the pass's [done] of [total]. */
    data class Paused(val reason: String, val done: Int = 0, val total: Int = 0) : IngestState
}

interface MetadataRepository {
    fun metadata(gameId: String): Flow<GameMetadata?>
    val all: StateFlow<Map<String, GameMetadata>>
    val ingestState: StateFlow<IngestState>
    fun requestIngest(gameIds: Collection<String>, force: Boolean = false)

    /** Game options > Next square art: the next of SteamGridDB's squares for [gameId]. */
    fun nextSquareArt(gameId: String) = Unit
    fun setPaused(paused: Boolean, reason: String = "")

    /**
     * Games whose media is queued or being fetched right now (in memory only, no database reads): the UI shows their
     * generated cover as "art on its way" until the art lands. Empty while downloads are off.
     */
    val artPending: StateFlow<Set<String>> get() = NoArtPending

    /** Looks for games that are due again (a failure past its backoff, art waiting after a clear) and fetches them. */
    fun retryDue() = Unit

    /** The embed refused to play [youtubeId] (removed, or embedding disabled): drop it from the game's trailers. */
    fun markTrailerUnplayable(gameId: String, youtubeId: String)

    /** Forgets art whose local files are gone and fetches it again; returns the affected games. */
    suspend fun recoverMissingArt(): List<String> = emptyList()
}

private val NoArtPending: StateFlow<Set<String>> = MutableStateFlow(emptySet())
