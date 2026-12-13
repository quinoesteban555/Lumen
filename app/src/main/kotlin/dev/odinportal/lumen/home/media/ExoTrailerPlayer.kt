package dev.odinportal.lumen.home.media

import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import java.io.File
import java.util.TreeSet

/**
 * The trailer cache, one per process (SimpleCache locks its folder). Its cap follows Settings > Trailer cache and can
 * change at any time; a cap of 0 streams trailers without writing anything and empties the folder.
 */
@OptIn(UnstableApi::class)
class TrailerCache(private val context: Context, capBytes: Long) {
    private val evictor = AdjustableLruEvictor(capBytes)

    val cache: Cache by lazy { SimpleCache(File(context.cacheDir, DIRECTORY), evictor, StandaloneDatabaseProvider(context)) }

    /** Whether trailers are written to the cache at all. */
    val enabled: Boolean get() = evictor.maxBytes > 0

    /** Sets the cap and evicts down to it at once. Touches the disk: call it off the main thread. */
    fun setCap(bytes: Long) {
        if (evictor.maxBytes == bytes) return
        evictor.maxBytes = bytes
        val cache = cache
        synchronized(cache) { evictor.trim(cache) }
    }

    /** Bytes on disk. Call it off the main thread. */
    fun usedBytes(): Long = cache.cacheSpace

    /** Deletes every cached trailer. Call it off the main thread. */
    fun clear() {
        val cache = cache
        for (key in cache.keys.toList()) cache.removeResource(key)
    }

    private companion object {
        const val DIRECTORY = "trailers"
    }
}

/** Media3's least-recently-used eviction with a cap that can change while the cache is open. */
@OptIn(UnstableApi::class)
private class AdjustableLruEvictor(@Volatile var maxBytes: Long) : CacheEvictor {
    private val spans = TreeSet<CacheSpan> { a, b ->
        val byTouch = a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
        if (byTouch != 0) byTouch else a.compareTo(b)
    }
    private var size = 0L

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spans.add(span)
        size += span.length
        evict(cache, 0)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        spans.remove(span)
        size -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Evicts down to [maxBytes]; the caller holds the cache's lock. */
    fun trim(cache: Cache) = evict(cache, 0)

    private fun evict(cache: Cache, requiredSpace: Long) {
        while (size + requiredSpace > maxBytes && spans.isNotEmpty()) cache.removeSpan(spans.first())
    }
}

/** Hardware decoders first; software ones only when the device has no hardware decoder for the format. */
@OptIn(UnstableApi::class)
private fun hardwareFirstCodecSelector(): MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
    val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
    all.filter { it.hardwareAccelerated }.ifEmpty { all }
}

/**
 * Media3 ExoPlayer behind [TrailerPlayer]: streams through the shared [TrailerCache] (or straight from the network when
 * the cache is off), caps video at 720p (smaller decoder and surface buffers; a trailer card never shows more), decodes
 * in hardware, and drops the audio track entirely while muted (no audio focus taken). One ExoPlayer serves every
 * trailer: each one swaps the media item. [release] frees it with its listener; [wrap] lets tests watch the player.
 */
@OptIn(UnstableApi::class)
class ExoTrailerPlayer internal constructor(
    context: Context,
    trailerCache: TrailerCache,
    wrap: (ExoPlayer) -> ExoPlayer,
) : TrailerPlayer {
    constructor(context: Context, trailerCache: TrailerCache) : this(context, trailerCache, { it })

    override var listener: TrailerPlayer.Listener? = null

    private val trackSelector = DefaultTrackSelector(context).apply {
        // the best stream up to the screen's size from the first frame: Steam's DASH ladder starts at 360p, and a trailer
        // clip ends long before adaptive streaming would climb out of it (trailers are cached, so it costs once)
        setParameters(
            buildUponParameters()
                .setMaxVideoSize(MAX_VIDEO_WIDTH, MAX_VIDEO_HEIGHT)
                .setForceHighestSupportedBitrate(true),
        )
    }

    private val exo: ExoPlayer = wrap(run {
        val upstream = DefaultDataSource.Factory(context, DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true))
        val cached = CacheDataSource.Factory()
            .setCache(trailerCache.cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val source = DataSource.Factory { if (trailerCache.enabled) cached.createDataSource() else upstream.createDataSource() }
        val renderers = DefaultRenderersFactory(context)
            .setMediaCodecSelector(hardwareFirstCodecSelector())
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderers)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(DefaultMediaSourceFactory(source))
            .build()
    })

    private var released = false

    /** The track selector's video cap (tests). */
    internal val maxVideoSize: Pair<Int, Int> get() = trackSelector.parameters.let { it.maxVideoWidth to it.maxVideoHeight }

    private val playerListener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                listener?.onFirstFrame()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) listener?.onEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                LumenLog.w(TAG, "Trailer playback failed: ${error.errorCodeName}", error = error)
                listener?.onError(error.message ?: error.errorCodeName)
            }
        }

    init {
        exo.addListener(playerListener)
    }

    override fun play(source: TrailerSource, muted: Boolean, loop: Boolean) {
        check(!released) { "play() after release()" }
        val mimeType = when (source.format) {
            TrailerFormat.DASH -> MimeTypes.APPLICATION_MPD
            TrailerFormat.HLS -> MimeTypes.APPLICATION_M3U8
            TrailerFormat.PROGRESSIVE -> null
            TrailerFormat.YOUTUBE -> throw IllegalArgumentException("YouTube trailers play in the WebView, not ExoPlayer")
        }
        applyMuted(muted)
        exo.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exo.setMediaItem(MediaItem.Builder().setUri(source.uri).setMimeType(mimeType).build())
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun setMuted(muted: Boolean) {
        if (released) return
        applyMuted(muted)
        if (!muted) exo.playWhenReady = true
    }

    override fun stop() {
        if (released) return
        exo.stop()
        exo.clearMediaItems()
    }

    override fun release() {
        if (released) return
        released = true
        listener = null
        exo.removeListener(playerListener)
        exo.release()
    }

    @Composable
    override fun Surface(modifier: Modifier) {
        PlayerSurface(player = exo, modifier = modifier, surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
    }

    /**
     * A muted trailer keeps its audio track at volume 0 and leaves the audio focus alone. Turning the track off and on
     * instead made R3 re-select tracks mid-play, and the picture froze while the audio buffered (Lumen#6).
     */
    private fun applyMuted(muted: Boolean) {
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        exo.setAudioAttributes(attributes, !muted)
        exo.volume = if (muted) 0f else 1f
    }

    companion object {
        private const val TAG = "LumenTrailer"
        const val MAX_VIDEO_WIDTH = 1280
        const val MAX_VIDEO_HEIGHT = 720
    }
}
