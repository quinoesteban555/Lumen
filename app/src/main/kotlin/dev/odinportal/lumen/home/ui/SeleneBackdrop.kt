package dev.odinportal.lumen.home.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.SeleneWallpapers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Selene's backdrop (`LoginScene` backdrop layers): behind the menus, the full screens and the home when no game's art is
 * up. Selene's own theme plays its looping video (muted, fading in over 700 ms on its first frame, over its still);
 * every other theme shows its wallpaper ([wallpaper], crossfading over 520 ms). A veil in the scrim colour sits over it,
 * deeper over a bright picture (`VeilFor`). The video is there only while [ambient], and plays only while [visible],
 * [moving] (false once the home is calm: it then holds its frame, so nothing is drawn) and Lumen is in front.
 */
@Composable
fun SeleneBackdrop(wallpaper: String?, visible: Boolean, ambient: Boolean, modifier: Modifier = Modifier, moving: Boolean = true) {
    val scrim = Lumen.colors.scrim
    // under the home's game art none of it shows: once that art has faded in, it isn't drawn (a full-screen picture and
    // veil less for the GPU on every frame of the row's glides)
    val drawn by produceState(visible, visible) {
        if (visible) value = true else { delay(HIDDEN_AFTER_MILLIS); value = false }
    }
    Box(modifier.fillMaxSize().drawWithContent { if (drawn) drawContent() }) {
        Crossfade(wallpaper, animationSpec = tween(520, easing = LumenEasing.CubicOut), label = "backdrop") { shown ->
            // Settings > Parallax: the wallpaper moves with the tilt too, under every layout
            Box(Modifier.fillMaxSize().backdropParallax()) {
                if (SeleneWallpapers.isSystem(shown)) {
                    // Android's wallpaper shows through the window: nothing is drawn here
                } else if (shown == null) {
                    ArtImage(BACKDROP_STILL_MODEL, Modifier.fillMaxSize(), decodeWidth = 1920, decodeHeight = 1080)
                    if (ambient) BackdropVideo(playing = visible && moving, modifier = Modifier.fillMaxSize())
                } else {
                    ArtImage(SeleneWallpapers.model(shown), Modifier.fillMaxSize(), decodeWidth = 1920, decodeHeight = 1080)
                }
            }
        }
        val context = LocalContext.current
        val need by produceState(0f, wallpaper) {
            value = if (wallpaper == null || SeleneWallpapers.isSystem(wallpaper)) 0f else withContext(Dispatchers.IO) { contrastNeed(context, wallpaper) }
        }
        val veil by animateFloatAsState(veilFor(need), tween(300, easing = LumenEasing.CubicOut), label = "backdropVeil")
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(scrim))
    }
}

/** Selene's `VeilFor`: 0.45 over a dark picture (or none), up to 0.72 over a bright one. */
internal fun veilFor(need: Float): Float = (0.45f + (need - 0.35f) * 0.8f).coerceIn(0.45f, 0.72f)

/**
 * Selene's `Contrast.Need` for light text: how bright the picture is where words go. The picture at 192 × 108, each
 * pixel's luminance weighted 1 in the left 60 % (0.35 to the right), plus 0.6 in the top 12 % and the bottom 30 %; the
 * result is the weighted mean, raised toward 0.3 + 1.6 × the share of bright (> 0.55) pixels, capped at 0.9.
 */
internal fun contrastNeed(context: Context, path: String): Float {
    val bitmap = runCatching {
        val input = if (SeleneWallpapers.isOwn(path)) context.contentResolver.openInputStream(android.net.Uri.parse(path)) else context.assets.open("${SeleneWallpapers.ASSET_DIR}/$path")
        input?.use { stream ->
            val options = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeStream(stream, null, options)
        }
    }.getOrNull() ?: return 0f
    val small = Bitmap.createScaledBitmap(bitmap, NEED_W, NEED_H, true)
    if (small !== bitmap) bitmap.recycle()
    val pixels = IntArray(NEED_W * NEED_H)
    small.getPixels(pixels, 0, NEED_W, 0, 0, NEED_W, NEED_H)
    small.recycle()
    return contrastNeed(pixels, NEED_W, NEED_H)
}

internal fun contrastNeed(pixels: IntArray, width: Int, height: Int): Float {
    var weighted = 0.0
    var bright = 0.0
    var total = 0.0
    for (y in 0 until height) {
        val edge = y < height * 0.12 || y >= height * 0.70
        for (x in 0 until width) {
            val c = pixels[y * width + x]
            val luminance = (0.2126 * ((c shr 16) and 0xFF) + 0.7152 * ((c shr 8) and 0xFF) + 0.0722 * (c and 0xFF)) / 255.0
            val weight = (if (x < width * 0.6) 1.0 else 0.35) + (if (edge) 0.6 else 0.0)
            weighted += weight * luminance
            if (luminance > 0.55) bright += weight
            total += weight
        }
    }
    if (total == 0.0) return 0f
    val mean = weighted / total
    return maxOf(mean, minOf(0.9, 0.3 + bright / total * 1.6)).toFloat()
}

/**
 * The looping video on Selene's own theme: muted (its sound track off), paused whenever it can't be seen. While Lumen is
 * stopped (a game in front) the player is stopped too, which lets its decoder and buffers go so the game gets that
 * memory; the surface keeps the last frame, and back in front it carries on from there. This runs from the lifecycle
 * itself, not from composition: Compose doesn't recompose while the activity is stopped.
 */
@OptIn(UnstableApi::class)
@Composable
private fun BackdropVideo(playing: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val shown = remember { Animatable(0f) }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            setMediaItem(MediaItem.fromUri(VIDEO_URI))
            prepare()
        }
    }
    var firstFrame by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrame = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    player.stop()
                    backdropVideoLoaded = false
                }
                Lifecycle.Event.ON_START -> {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    backdropVideoLoaded = true
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            backdropVideoLoaded = null
        }
    }
    val lifecycle by lifecycleOwner.lifecycle.currentStateAsState()
    val play = playing && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(play) {
        player.playWhenReady = play
        backdropVideoPlaying = play
    }
    DisposableEffect(Unit) { onDispose { backdropVideoPlaying = null } }
    LaunchedEffect(firstFrame) { if (firstFrame) shown.animateTo(1f, tween(700, easing = LumenEasing.CubicOut)) }
    PlayerSurface(player = player, modifier = modifier.graphicsLayer { alpha = shown.value }, surfaceType = SURFACE_TYPE_TEXTURE_VIEW)
}

/** Whether the backdrop video's player is prepared (false: stopped, holding no decoder); null while there is no video. For tests. */
@VisibleForTesting
internal var backdropVideoLoaded: Boolean? = null
    private set

/** What the backdrop video was last told: play (true) or hold its frame (false); null while there is no video. For tests. */
@VisibleForTesting
internal var backdropVideoPlaying: Boolean? = null
    private set

// the home art's crossfade (380 ms) with room to spare
private const val HIDDEN_AFTER_MILLIS = 600L
private const val NEED_W = 192
private const val NEED_H = 108
private const val VIDEO_URI = "asset:///third_party/backdrop/selene-background.mp4"
/** Selene's backdrop still, under the video until its first frame (and in previews). */
const val BACKDROP_STILL_MODEL = "file:///android_asset/third_party/backdrop/selene-default-background.jpg"
