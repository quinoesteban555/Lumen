package dev.odinportal.lumen.home.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.home.images.LumenImages
import dev.odinportal.lumen.home.media.Capture
import dev.odinportal.lumen.home.screens.formatLastPlayed
import dev.odinportal.lumen.home.screens.formatPlaytime
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** One picture of Selene's idle screen (`IdleScreen.Slide`): the art, its logo or name, a status and its figures. */
@Immutable
internal data class IdleSlide(
    val key: String,
    /** A full picture (the game's hero, or your screenshot), else [blurred] behind a blur. */
    val picture: String?,
    val blurred: String?,
    val logo: String?,
    val title: String,
    val status: String,
    /** Label (small caps) over value. */
    val figures: List<Pair<String, String>>,
)

/** Selene goes through at most 40 of your games, shuffled, and up to 8 of your newest screenshots. */
private const val IDLE_GAMES = 40
private const val IDLE_SHOTS = 8

/** Selene puts one of your screenshots in every fourth turn: at 3, 7, 11 and so on. */
private const val SHOT_FIRST = 3
private const val SHOT_EVERY = 4

/**
 * Selene's `IdleScreen.Gather`: the games with art in a random order (40 at most), each with "Installed" or "Not
 * installed" and its play time and last played (or "Not played yet"); then one of your own screenshots (not clips),
 * newest first, every fourth turn, "Your screenshot" and when it was TAKEN, with its game's logo when Lumen knows it.
 */
internal fun idleSlides(
    games: List<GameEntry>,
    captures: List<Capture>,
    random: Random,
    now: Long = System.currentTimeMillis(),
    iconModel: (GameEntry) -> String? = { null },
): List<IdleSlide> {
    val withArt = games.filter { it.artwork.heroUri != null || it.artwork.coverUri != null || iconModel(it) != null }
    val list = withArt.shuffled(random).take(IDLE_GAMES).mapTo(ArrayList()) { game ->
        val figures = buildList {
            if (game.totalPlayMillis > 0) add("PLAYTIME" to formatPlaytime(game.totalPlayMillis))
            game.lastPlayedAtMillis?.let { add("LAST PLAYED" to formatLastPlayed(it, now)) }
            if (isEmpty()) add("PLAYTIME" to "Not played yet")
        }
        IdleSlide(
            key = game.id,
            picture = game.artwork.heroUri,
            blurred = game.artwork.coverUri ?: iconModel(game),
            logo = game.artwork.logoUri,
            title = game.title,
            status = if (game.installState == InstallState.NOT_INSTALLED) "Not installed" else "Installed",
            figures = figures,
        )
    }
    val logos = games.associate { it.id to it.artwork.logoUri }
    val shots = captures.filter { !it.isVideo }.sortedByDescending { it.takenAt }.take(IDLE_SHOTS)
    var at = SHOT_FIRST
    for (shot in shots) {
        if (at > list.size) break
        list.add(
            at,
            IdleSlide(
                key = shot.uri,
                picture = shot.uri,
                blurred = null,
                logo = shot.gameId?.let { logos[it] },
                title = shot.game,
                status = "Your screenshot",
                figures = listOf("TAKEN" to SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(shot.takenAt))),
            ),
        )
        at += SHOT_EVERY
    }
    return list
}

/** Selene's timings (`IdleScreen.Show` / `Next`). */
private const val IDLE_FADE_IN_MILLIS = 1_600
private const val SLIDE_MILLIS = 12_000
private const val SLIDE_CROSSFADE_MILLIS = 1_800
private const val KEN_BURNS_MILLIS = 14_000
private const val KEN_BURNS_SCALE = 1.08f
private const val CAPTION_DELAY_MILLIS = 500
private const val CAPTION_FADE_MILLIS = 900
private const val CAPTION_RISE_MILLIS = 1_100
private const val CAPTION_RISE_SU = 14f
private const val CAPTION_OUT_MILLIS = 600

const val IDLE_SCREEN_TAG = "idle:screen"

/**
 * Selene's idle screen: it fades in, then your games' art crossfades every 12 s, each picture slowly zooming in, under a
 * dim that deepens toward the bottom; its logo (or name), a status pill and its figures rise in at the bottom. Lumen
 * keeps its OLED rules (DESIGN_SYSTEM §10): no clock, and the words move to another place with each picture. After its
 * cap it draws plain black (no frames).
 */
@Composable
fun IdleScreen(games: List<GameEntry>, captures: List<Capture>, expired: Boolean) {
    val motion = Lumen.motion
    Box(Modifier.fillMaxSize().background(Color.Black).testTag(IDLE_SCREEN_TAG)) {
        val slides = remember(games, captures) { idleSlides(games, captures, Random.Default, iconModel = LumenImages::iconModel) }
        if (expired || slides.isEmpty()) return@Box
        val shown = remember { Animatable(if (motion.reduced) 1f else 0f) }
        LaunchedEffect(Unit) { shown.animateTo(1f, tween(IDLE_FADE_IN_MILLIS, easing = LumenEasing.CubicOut)) }
        var index by remember(slides) { mutableIntStateOf(0) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(slides, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(SLIDE_MILLIS.toLong())
                    index = (index + 1) % slides.size
                }
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) {
            Crossfade(targetState = index, animationSpec = tween(SLIDE_CROSSFADE_MILLIS, easing = LinearEasing), label = "idleSlides") { at ->
                IdlePicture(slides[at % slides.size], animate = !motion.reduced)
            }
            // `dim` and `bottomShade`: #5C black over all, then 420 su deepening to #B8 at the foot
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0x5C / 255f)))
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(420.su)
                    .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0xB8 / 255f))),
            )
            Crossfade(targetState = index, animationSpec = tween(CAPTION_OUT_MILLIS, easing = LinearEasing), label = "idleWords") { at ->
                IdleCaption(slides[at % slides.size], at, animate = !motion.reduced)
            }
        }
    }
}

@Composable
private fun IdlePicture(slide: IdleSlide, animate: Boolean) {
    val zoom = remember { Animatable(1f) }
    LaunchedEffect(animate) {
        if (animate) zoom.animateTo(KEN_BURNS_SCALE, tween(KEN_BURNS_MILLIS, easing = LinearEasing))
    }
    Box(Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }) {
        val picture = slide.picture
        val blurred = slide.blurred
        when {
            picture != null -> ArtImage(picture, Modifier.fillMaxSize())
            blurred != null -> BlurredBackdrop(blurred, Modifier.fillMaxSize(), darken = 0.3f)
        }
    }
}

/**
 * The words (`IdleScreen.Next`): the logo (520 × 170 at most) or the name at 46, then 18 under it a pill with the status
 * and the figures as small caps over their values; they come in after 500 ms, fading over 900 and rising 14 over 1100.
 * Where they sit changes with each picture (OLED).
 */
@Composable
private fun IdleCaption(slide: IdleSlide, at: Int, animate: Boolean) {
    val scale = Lumen.scale
    val type = Lumen.typography
    val fade = remember { Animatable(if (animate) 0f else 1f) }
    val rise = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!animate) return@LaunchedEffect
        launch { fade.animateTo(1f, tween(CAPTION_FADE_MILLIS, CAPTION_DELAY_MILLIS, LumenEasing.CubicOut)) }
        launch { rise.animateTo(1f, tween(CAPTION_RISE_MILLIS, CAPTION_DELAY_MILLIS, LumenEasing.CubicOut)) }
    }
    val end = at % 2 == 1
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(if (end) Alignment.BottomEnd else Alignment.BottomStart)
                .padding(horizontal = LumenSpacing.S80.su, vertical = (LumenSpacing.S64 + (at % 3) * LumenSpacing.S22).su)
                .graphicsLayer {
                    alpha = fade.value
                    translationY = scale.px(CAPTION_RISE_SU) * (1f - rise.value)
                },
            horizontalAlignment = if (end) Alignment.End else Alignment.Start,
        ) {
            val name = @Composable {
                LText(slide.title, type.headline.copy(fontSize = scale.sp(46f), fontWeight = FontWeight.SemiBold, color = Color.White), Modifier.widthIn(max = 900.su))
            }
            val logo = slide.logo
            if (logo != null) {
                GameLogo(
                    logo,
                    Modifier.width(520.su).height(170.su),
                    alignment = if (end) Alignment.BottomEnd else Alignment.BottomStart,
                    fallback = name,
                )
            } else if (slide.title.isNotEmpty()) {
                name()
            }
            IdleFacts(slide, Modifier.padding(start = 2.su, top = 18.su))
        }
    }
}

@Composable
private fun IdleFacts(slide: IdleSlide, modifier: Modifier) {
    val scale = Lumen.scale
    val type = Lumen.typography
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (slide.status.isNotEmpty()) {
            val pill = Lumen.shapes.chip
            LText(
                slide.status,
                type.chip.copy(fontSize = scale.sp(14f), color = Color.White.copy(alpha = 0xE6 / 255f)),
                Modifier
                    .padding(end = 26.su)
                    .background(Color.White.copy(alpha = 0x33 / 255f), pill)
                    .border(Lumen.strokes.hairline, Color.White.copy(alpha = 0x40 / 255f), pill)
                    .padding(start = 12.su, top = 3.su, end = 12.su, bottom = 4.su),
            )
        }
        slide.figures.forEachIndexed { i, (label, value) ->
            if (i > 0) {
                Box(
                    Modifier
                        .padding(top = 4.su, bottom = 4.su, end = 22.su)
                        .width(Lumen.strokes.hairline)
                        .height(36.su)
                        .background(Color.White.copy(alpha = 0x4D / 255f)),
                )
            }
            Column(Modifier.padding(end = 22.su)) {
                LText(label, type.microCaps.copy(fontSize = scale.sp(11f), color = Color.White.copy(alpha = 0x99 / 255f)))
                LText(value, type.bodyStrong.copy(fontSize = scale.sp(20f), color = Color.White), Modifier.padding(top = 1.su))
            }
        }
    }
}
