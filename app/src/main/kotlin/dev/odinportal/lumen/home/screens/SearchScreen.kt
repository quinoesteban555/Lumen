package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.home.shell.LocalInputDispatch
import dev.odinportal.lumen.home.shell.swipeSteps
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.FieldFrame
import dev.odinportal.lumen.home.ui.GameView
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.SeleneTile
import dev.odinportal.lumen.home.ui.TextEntryField
import dev.odinportal.lumen.home.ui.decodePx
import dev.odinportal.lumen.home.ui.rememberTextEntry
import java.text.Normalizer
import kotlin.math.roundToInt

private const val MAX_LENGTH = 30
private const val MAX_RESULTS = 24

/** A name folded for matching: lower case, accents and punctuation gone (Selene's StoreData.Key). */
internal fun searchKey(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "")

/** Selene's game search order: names starting with the query first, then installed, then by name. */
internal fun findGames(games: List<GameView>, query: String): List<GameView> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    val key = searchKey(q)
    return games
        .filter { it.title.contains(q, ignoreCase = true) || (key.isNotEmpty() && searchKey(it.title).contains(key)) }
        .sortedWith(
            compareBy<GameView> { if (it.title.startsWith(q, ignoreCase = true)) 0 else 1 }
                .thenBy { if (it.entry.installState == dev.odinportal.lumen.core.library.InstallState.INSTALLED) 0 else 1 }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
        )
        .take(MAX_RESULTS)
}

object SearchKeys {
    const val FIELD = "search:field"
    const val RESULTS = "search:results"
    const val TITLE = "search:title"
    fun result(id: String) = "search:result:$id"
}

/** The system keyboard's settings for a search: plain text, no autocorrect, its action key searches. */
internal val SEARCH_KEYBOARD = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Text,
    imeAction = ImeAction.Search,
)

/**
 * Selene's search (`SearchScreen`, hold View): "Find a game", the field on the system keyboard, the matching games in one
 * row under it as you type. The keyboard comes up with the screen; A on the field brings it back. Down (or the keyboard's
 * search key) puts it away and goes into the matches; Up comes back to the field. A on a match shows it in the home row,
 * Start opens the first match. B hides the keyboard, then closes.
 */
@Composable
fun SearchScreen(controller: ShellController, entry: BackStackEntry) {
    val deps = controller.deps
    val allGames by deps.library.games.collectAsStateWithLifecycle()
    val kids = controller.profiles.activeKids
    val library = androidx.compose.runtime.remember(allGames, kids) { dev.odinportal.lumen.home.shell.KidsRules.visible(allGames, kids) }
    val metadata by deps.metadata.all.collectAsStateWithLifecycle()
    // One copy of an owned Steam game (GameNative's and DroidDeck's), as All shows it.
    val views = remember(library, metadata) { oneCopyPerGame(library.map { GameView(it, metadata[it.id]) }) }
    var query by remember { mutableStateOf("") }
    var settled by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        kotlinx.coroutines.delay(120)
        settled = query
    }
    val results = remember(views, settled) { findGames(views, settled) }
    var result by remember { mutableIntStateOf(-1) }
    if (result >= results.size) result = if (results.isEmpty()) -1 else results.lastIndex
    val field = rememberTextEntry(controller.onKeyboardToggled)
    val resultsRequester = remember { FocusRequester() }

    LaunchedEffect(field) {
        withFrameNanos { }
        field.open()
    }
    // a tap on the field takes it back from the matches
    LaunchedEffect(field.focused) { if (field.focused) result = -1 }

    fun open(index: Int) {
        val game = results.getOrNull(index) ?: return
        controller.sounds.play(UiSound.CONFIRM)
        controller.showGameOnHome(game.id)
    }

    /** Start: the first match for what is typed now, even before the results have caught up. */
    fun openFirst() {
        val game = (if (settled == query) results else findGames(views, query)).firstOrNull() ?: return
        controller.sounds.play(UiSound.CONFIRM)
        controller.showGameOnHome(game.id)
    }

    /** Down or the keyboard's search key: the keyboard goes away and the first match takes the focus. */
    fun enterResults() {
        field.hideKeyboard()
        if ((if (settled == query) results else findGames(views, query)).isEmpty()) return
        settled = query
        result = 0
        resultsRequester.requestFocus()
        controller.sounds.play(UiSound.MOVE)
    }

    fun backToField() {
        result = -1
        field.open()
        controller.sounds.play(UiSound.MOVE)
    }

    ScreenInput(controller, entry) { action, _ ->
        val inResults = result >= 0
        when (action) {
            InputAction.BACK -> return@ScreenInput !inResults && field.putKeyboardAway()
            InputAction.MENU -> if (inResults) open(result) else openFirst()
            InputAction.CONFIRM -> if (inResults) open(result) else field.open()
            InputAction.DOWN -> if (!inResults) enterResults()
            InputAction.UP -> if (inResults) backToField()
            InputAction.LEFT, InputAction.RIGHT -> if (inResults) {
                val next = result + if (action == InputAction.RIGHT) 1 else -1
                if (next in results.indices) {
                    result = next
                    controller.sounds.play(UiSound.MOVE)
                }
            }
            else -> Unit
        }
        true
    }
    val keyboardUp = field.keyboardUp
    // nothing to open with no matches (QA 2026-12-05: "Open first" showed over "No game called that.")
    val openFirstHint = if (results.isNotEmpty()) listOf(Hint(InputAction.MENU, "Open first")) else emptyList()
    ScreenHints(
        controller,
        entry,
        when {
            result >= 0 -> HintSet(left = listOf(Hint(InputAction.BACK, "Close")), right = listOf(Hint(InputAction.CONFIRM, "Select")))
            keyboardUp -> HintSet(left = listOf(Hint(InputAction.BACK, "Hide keyboard")), right = openFirstHint)
            else -> HintSet(
                left = listOf(Hint(InputAction.BACK, "Close")),
                right = openFirstHint + Hint(InputAction.CONFIRM, "Keyboard"),
            )
        },
    )

    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    // Selene's layout is 1080 tall; on the handheld's shorter canvas it shrinks evenly to stay clear of the hints.
    val k = minOf(1f, (scale.viewHeightSu - 104f) / (1080f - 140f))
    // the system keyboard covers the lower half: the field and the matches move up clear of it
    val top by animateFloatAsState(if (keyboardUp) IME_TOP else 90f, Lumen.motion.tween(220), label = "searchTop")
    Box(Modifier.fillMaxSize().background(colors.scrimAt(0.96f))) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = (top * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
            LText("Find a game", type.screenTitle.copy(fontSize = scale.sp(40f * k)), Modifier.padding(bottom = (24f * k).su))
            TextEntryField(
                value = query,
                onValueChange = { typed ->
                    query = typed.take(MAX_LENGTH)
                    // typing on the system keyboard reaches Lumen only here: it counts as input
                    deps.idle.onInput()
                },
                entry = field,
                k = k,
                placeholder = "Type a game's name",
                keyboardOptions = SEARCH_KEYBOARD,
                keyboardActions = KeyboardActions(onSearch = { enterResults() }),
                tag = SearchKeys.FIELD,
            )
            Box(
                Modifier
                    .padding(top = (26f * k).su)
                    .width((scale.viewWidthSu - 160f).su)
                    .height((220f * k).su)
                    .testTag(SearchKeys.RESULTS)
                    .focusRequester(resultsRequester)
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                if (results.isEmpty()) {
                    if (settled.isNotBlank()) LText("No game called that.", type.label, color = colors.inkAt(0.55f))
                } else {
                    ResultsRow(results, result, k, scale.viewWidthSu - 160f, onTap = ::open)
                }
            }
        }
    }
}

/** The search's top margin (Selene's 90) while the system keyboard is up. */
internal const val IME_TOP = 36f

/** Lumen's field at rest (the Settings search group shows it): the placeholder, no focus edge. */
@Composable
internal fun SearchField(placeholder: String, modifier: Modifier = Modifier) {
    FieldFrame(1f, active = false, modifier = modifier) {
        LText(placeholder, Lumen.typography.bodyLarge.copy(fontSize = Lumen.scale.sp(24f)), color = Lumen.colors.inkAt(0.4f))
    }
}

/**
 * Selene's results row (`PlaceResults`): centred while it fits; wider, it glides (220 ms, ease out) only as far as keeps
 * the focused match whole with 70 of the next peeking in, and a cut-off edge fades to show there's more.
 */
@Composable
private fun ResultsRow(results: List<GameView>, focused: Int, k: Float, viewSu: Float, onTap: (Int) -> Unit) {
    val scale = Lumen.scale
    val tileW = 140f * k
    val pitch = tileW + RESULT_GAP
    val total = results.size * pitch - RESULT_GAP
    val fits = total <= viewSu
    val shift = remember { Animatable(if (fits) (viewSu - total) / 2f else 0f) }
    var rowFits by remember { mutableStateOf(fits) }
    LaunchedEffect(focused, total, viewSu) {
        val x = if (fits) {
            (viewSu - total) / 2f
        } else {
            var x = if (rowFits) 0f else shift.targetValue
            if (focused >= 0) {
                val at = focused * pitch
                if (at + x < RESULT_ROOM) x = RESULT_ROOM - at
                if (at + tileW + x > viewSu - RESULT_ROOM) x = viewSu - RESULT_ROOM - at - tileW
            }
            x.coerceIn(viewSu - total, 0f)
        }
        // a search re-centring the row doesn't glide
        val jump = fits || rowFits
        rowFits = fits
        if (jump) shift.snapTo(x) else if (kotlin.math.abs(x - shift.targetValue) > 0.5f) shift.animateTo(x, tween(220, easing = LumenEasing.CubicOut))
    }
    val edgePx = scale.px(minOf(0.2f * viewSu, RESULT_ROOM))
    val dispatch = LocalInputDispatch.current
    Box {
    Box(
        Modifier
            .width(viewSu.su)
            .height((220f * k).su)
            // touch: a drag steps along the results (into them first, as Down)
            .swipeSteps(horizontal = true, stepPx = scale.px(pitch)) { step ->
                dispatch(if (focused < 0) InputAction.DOWN else if (step > 0) InputAction.RIGHT else InputAction.LEFT)
            }
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val left = shift.value < -1f
                val right = shift.value + total > viewSu + 1f
                if (!left && !right) return@drawWithContent
                val edge = (edgePx / size.width).coerceIn(0f, 0.5f)
                drawRect(
                    Brush.horizontalGradient(
                        0f to (if (left) Color.Transparent else Color.Black),
                        edge to Color.Black,
                        1f - edge to Color.Black,
                        1f to (if (right) Color.Transparent else Color.Black),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        results.forEachIndexed { i, game ->
            key(game.id) {
                val rise = remember { Animatable(0f) }
                LaunchedEffect(Unit) { rise.animateTo(1f, tween(220, delayMillis = minOf(i, 6) * 30, easing = LumenEasing.CubicOut)) }
                val on = i == focused
                val colors = Lumen.colors
                Box(
                    Modifier
                        .graphicsLayer {
                            translationX = (shift.value + i * pitch) * scale.pxPerSu
                            alpha = rise.value
                            translationY = scale.px(10f) * (1f - rise.value)
                        }
                        .testTag(SearchKeys.result(game.id))
                        .pointerInput(i) { detectTapGestures { onTap(i) } },
                ) {
                    // Selene's search result: Ui.Tile(140, 186, 12, 4), its ring outside the face as on every other tile
                    SeleneTile(tileW, 186f * k, 12f, on, gapSu = 4f, focusScale = TILE_GROW) {
                        dev.odinportal.lumen.home.ui.ArtOrGeneratedCover(
                            game,
                            game.coverArt ?: game.tileArt,
                            Modifier.fillMaxSize(),
                            decodePx(scale, tileW, TILE_GROW),
                            decodePx(scale, 186f * k, TILE_GROW),
                        )
                    }
                }
            }
        }
    }
    // under the row, outside its box: the matches' place (kept clear of the keyboard) is unchanged
    FocusedResultTitle(
        results.getOrNull(focused)?.title,
        focused,
        viewSu,
        k,
        Modifier.offset { IntOffset(0, scale.px(220f * k).roundToInt()) },
    ) { (shift.value + focused * pitch + tileW / 2f) * scale.pxPerSu }
    }
}

/**
 * The focused match's name under it, as Spotlight shows its focused tile's (QA 2026-12-05: covers alone left look-alike
 * editions apart only by their small print). Gone on a move, back 230 ms later over 200 ms.
 */
@Composable
private fun FocusedResultTitle(title: String?, focused: Int, viewSu: Float, k: Float, modifier: Modifier, centreXPx: () -> Float) {
    val scale = Lumen.scale
    val reduced = Lumen.motion.reduced
    val fade = remember { Animatable(0f) }
    LaunchedEffect(focused, title) {
        fade.snapTo(0f)
        if (title == null) return@LaunchedEffect
        if (reduced) return@LaunchedEffect fade.snapTo(1f)
        kotlinx.coroutines.delay(RESULT_TITLE_DELAY_MILLIS)
        fade.animateTo(1f, tween(RESULT_TITLE_FADE_MILLIS, easing = androidx.compose.animation.core.LinearEasing))
    }
    Box(modifier.width(viewSu.su).height((RESULT_TITLE_ROOM * k).su).clipToBounds()) {
        if (title == null) return@Box
        val widthPx = scale.px(RESULT_TITLE_WIDTH)
        LText(
            title,
            Lumen.typography.bodyLarge,
            Modifier
                .align(Alignment.BottomStart)
                .width(RESULT_TITLE_WIDTH.su)
                .graphicsLayer {
                    translationX = centreXPx() - widthPx / 2f
                    alpha = fade.value
                }
                .testTag(SearchKeys.TITLE),
            maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

private const val RESULT_TITLE_ROOM = 48f
private const val RESULT_TITLE_WIDTH = 420f
private const val RESULT_TITLE_DELAY_MILLIS = 230L
private const val RESULT_TITLE_FADE_MILLIS = 200

private const val RESULT_GAP = 16f
private const val RESULT_ROOM = 70f

/** A focused result's zoom (and so the size its cover is decoded at). */
private const val TILE_GROW = 1.06f
