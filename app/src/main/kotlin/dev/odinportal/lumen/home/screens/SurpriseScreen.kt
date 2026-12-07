package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.home.shell.tapAction
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LumenTabs
import dev.odinportal.lumen.home.ui.ArtImage
import dev.odinportal.lumen.home.ui.GameView
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.SeleneActionPill
import dev.odinportal.lumen.home.ui.SeleneTile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val POOLS = listOf("Installed", "Not played yet", "All games")

/** Selene's spin: each cover's time on screen, slower and slower until the pick. */
private val STEPS = listOf(55L, 55L, 60L, 65L, 70L, 80L, 90L, 105L, 125L, 150L, 185L, 230L, 290L)

/** The pools while Lumen runs, and the games already picked (no repeats until every game came up). */
private var rememberedPool = -1

/** A game the next spin lands on (a Surprise me picture on Spotlight: Selene's SurpriseScreen(game)). */
internal var surpriseLandOn: String? = null
private val seen = HashSet<String>()

/**
 * Selene's Surprise me (`SurpriseScreen`): not sure what to play? Covers flick past and slow down on one of your games,
 * its art glowing behind. A plays it (or installs it), X shows it on Spotlight, Y spins again, L1 / R1 pick where it draws
 * from (installed games, games you haven't played yet, all of them), B goes back.
 */
@Composable
fun SurpriseScreen(controller: ShellController, entry: BackStackEntry) {
    val deps = controller.deps
    val allGames by deps.library.games.collectAsStateWithLifecycle()
    val kids = controller.profiles.activeKids
    val library = androidx.compose.runtime.remember(allGames, kids) { dev.odinportal.lumen.home.shell.KidsRules.visible(allGames, kids) }
    val metadata by deps.metadata.all.collectAsStateWithLifecycle()
    val all = remember(library, metadata) { oneCopyPerSteamGame(library.map { GameView(it, metadata[it.id]) }) }
    var pool by remember {
        mutableIntStateOf(if (rememberedPool >= 0) rememberedPool else if (all.any { it.entry.installState == InstallState.INSTALLED }) 0 else 2)
    }
    val candidates = remember(all, pool) {
        val inPool = when (pool) {
            0 -> all.filter { it.entry.installState == InstallState.INSTALLED }
            1 -> all.filter { it.entry.totalPlayMillis == 0L && it.entry.lastPlayedAtMillis == null }
            else -> all
        }
        val fresh = inPool.filter { it.id !in seen }
        if (fresh.isEmpty() && inPool.size > 1) {
            seen.removeAll(inPool.map { it.id }.toSet())
            inPool
        } else {
            fresh.ifEmpty { inPool }
        }
    }
    var spin by remember { mutableIntStateOf(0) }
    var tabFlash by remember { mutableIntStateOf(0) }
    var step by remember { mutableIntStateOf(0) }
    var lastStep by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<GameView?>(null) }
    var pick by remember { mutableStateOf<GameView?>(null) }
    var landed by remember { mutableStateOf(false) }
    var lands by remember { mutableIntStateOf(0) }
    val pop = remember { Animatable(1f) }
    val words = remember { Animatable(1f) }

    LaunchedEffect(spin, pool) {
        landed = false
        // Selene's spin start: the name, facts and actions fade out (120 ms), the art behind goes (300 ms)
        val fadeOut = launch { words.animateTo(0f, tween(120, easing = LumenEasing.CubicOut)) }
        if (candidates.isEmpty()) {
            pick = null
            shown = null
            return@LaunchedEffect
        }
        val chosen = surpriseLandOn?.let { id -> all.firstOrNull { it.id == id } } ?: candidates.random()
        surpriseLandOn = null
        seen += chosen.id
        val pass = List(if (candidates.size > 1) STEPS.size - 1 else 0) { candidates.random() } + chosen
        pass.forEachIndexed { i, game ->
            lastStep = i == pass.lastIndex
            shown = game
            step++
            controller.sounds.play(UiSound.MOVE)
            if (i < pass.lastIndex) delay(STEPS[minOf(i, STEPS.lastIndex)])
        }
        // landed: the ring lights up, the card pops, the name and facts come in, the art behind
        pick = chosen
        landed = true
        lands++
        fadeOut.cancel()
        words.snapTo(1f)
        controller.sounds.play(UiSound.CONFIRM)
        pop.snapTo(0.86f)
        pop.animateTo(1f, tween(220, easing = LumenEasing.CubicOut))
    }

    fun switchPool(next: Int) {
        pool = Math.floorMod(next, POOLS.size)
        rememberedPool = pool
        tabFlash++
        controller.sounds.play(UiSound.MOVE)
    }

    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.PREV_TAB, InputAction.NEXT_TAB -> switchPool(pool + if (action == InputAction.NEXT_TAB) 1 else -1)
            InputAction.ALT -> if (landed || candidates.isEmpty()) spin++
            InputAction.CONFIRM -> pick?.takeIf { landed }?.let { game ->
                controller.navigator.back()
                controller.launch(game.entry)
            }
            InputAction.INFO -> pick?.takeIf { landed }?.let { controller.showGameOnHome(it.id) }
            else -> return@ScreenInput action != InputAction.BACK
        }
        true
    }
    // Play and Show on Spotlight are in the button guide once it lands; Play also keeps its button (user, 2026-12-07)
    val landedOn = pick?.takeIf { landed }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, "Back")),
            right = listOfNotNull(
                Hint(InputAction.ALT, "Spin again"),
                landedOn?.let { Hint(InputAction.INFO, "Show on Spotlight") },
                landedOn?.let { Hint(InputAction.CONFIRM, if (it.entry.installState == InstallState.NOT_INSTALLED) "Install" else "Play") },
            ),
        ),
    )

    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val k = minOf(1f, (scale.viewHeightSu - 60f) / (1080f - 60f))
    Box(Modifier.fillMaxSize().background(colors.scrim)) {
        Crossfade(if (landed) pick?.heroArt ?: pick?.coverArt else null, animationSpec = tween(if (landed) 600 else 300, easing = LumenEasing.CubicOut), label = "surpriseHero") { art ->
            if (art != null) ArtImage(art, Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f })
        }
        Box(Modifier.fillMaxSize().background(Brush.radialGradient(0f to colors.scrimAt(0.55f), 1f to colors.scrimAt(0.92f))))

        LumenTabs(POOLS, pool, Modifier.align(Alignment.TopCenter).padding(top = (30f * k).su), flash = tabFlash, onTap = { if (it != pool) switchPool(it) })

        Column(Modifier.align(Alignment.Center).padding(top = (40f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
            LText("Surprise me", type.title.copy(fontWeight = FontWeight.SemiBold, fontSize = scale.sp(44f * k)))
            if (candidates.isEmpty()) {
                LText(
                    "No games in this pool.",
                    type.bodyLarge.copy(fontSize = scale.sp(20f * k)),
                    Modifier.padding(top = 6.su, bottom = (30f * k).su),
                    color = colors.inkAt(0.65f),
                )
            } else {
                Spacer(Modifier.height((36f * k).su))
            }
            // Selene's Tile (300 × 400, radius 18, ring 8 outside, no focus growth), made bigger for the handheld
            SeleneTile(
                CARD_W * k,
                CARD_H * k,
                18f * k,
                focused = landed,
                // touch: a tap on the landed game is A (Play)
                modifier = Modifier.graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                }.then(if (landed) Modifier.tapAction(InputAction.CONFIRM) else Modifier),
                gapSu = 8f * k,
                focusScale = 1f,
            ) {
                val game = shown
                if (game == null) {
                    LText(
                        when (pool) {
                            0 -> "No installed games"
                            1 -> "You've played them all"
                            else -> "No games yet"
                        },
                        type.bodyLarge,
                        Modifier.align(Alignment.Center).padding(20.su),
                        maxLines = 3,
                        color = colors.ink70,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    key(step) { SpinCover(game, rises = !lastStep, k = k) }
                }
            }
            val told = pick.takeIf { landed }
            Column(Modifier.graphicsLayer { alpha = words.value }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (told != null) {
                    key(lands) {
                        Rising(delayMillis = 60, fromSu = 10f, millis = 300) {
                            LText(told.title, type.headline.copy(fontSize = scale.sp(36f * k)), Modifier.padding(top = (26f * k).su).widthIn(max = 1100.su), maxLines = 1)
                        }
                        Rising(delayMillis = 120, fromSu = 10f, millis = 300) {
                            val parts = buildList {
                                when (told.entry.installState) {
                                    InstallState.INSTALLED -> add("Installed")
                                    InstallState.NOT_INSTALLED -> add("Not installed")
                                    InstallState.UNKNOWN -> Unit
                                }
                                val millis = told.entry.totalPlayMillis
                                add(if (millis == 0L) "Never played" else "${playHours(millis)} played")
                            }
                            LText(parts.joinToString("  ·  "), type.label, Modifier.padding(top = 8.su), color = colors.ink70)
                        }
                        // the Play button stays, without the A inside it; Show on Spotlight is X in the guide (user, 2026-12-07)
                        Rising(delayMillis = 180, fromSu = 10f, millis = 300) {
                            SeleneActionPill(
                                InputAction.CONFIRM,
                                if (told.entry.installState == InstallState.NOT_INSTALLED) "Install" else "Play",
                                main = true,
                                modifier = Modifier.padding(top = (26f * k).su),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One cover in the spin: Selene's face (radius 17) rising 10 su as it fades in over 90 ms; the pick lands without the rise. */
@Composable
private fun SpinCover(game: GameView, rises: Boolean, k: Float) {
    val scale = Lumen.scale
    val shown = remember { Animatable(if (rises) 0f else 1f) }
    LaunchedEffect(Unit) { if (rises) shown.animateTo(1f, tween(90, easing = LumenEasing.CubicOut)) }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = shown.value
                translationY = scale.px(10f) * (1f - shown.value)
            }
            .clip(Lumen.shapes.tileClip),
        contentAlignment = Alignment.Center,
    ) {
        dev.odinportal.lumen.home.ui.ArtOrGeneratedCover(game, game.coverArt ?: game.tileArt, Modifier.fillMaxSize(), null, null)
    }
}

private const val CARD_W = 390f
private const val CARD_H = 520f
