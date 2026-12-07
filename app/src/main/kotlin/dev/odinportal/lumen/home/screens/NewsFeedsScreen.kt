package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.home.shell.LocalInputDispatch
import dev.odinportal.lumen.home.shell.swipeSteps
import dev.odinportal.lumen.home.shell.tapToFocus
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.news.NewsArticle
import dev.odinportal.lumen.core.news.NewsFeed
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.ArtImage
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.ui.SeleneTile
import java.net.URI
import kotlin.math.roundToInt

/** Selene's feed cards (`NewsFeedsScreen`), in its 1080 units. */
private const val FEED_TILE_W = 300f
private const val FEED_TILE_H = 176f
private const val FEED_GAP = 22f

/** A row slides once the card picked is past the fifth (`ShowFocus`). */
private const val FEED_ROW_LEAD = 4

fun newsFeedTag(row: Int, feed: NewsFeed) = "feeds:$row:${feed.name}"

/** Selene's `AboutOf`: what the Steam feed is, else the site's bare host. */
internal fun newsFeedAbout(feed: NewsFeed): String {
    val url = feed.url ?: return "Patch notes and news of the games you play"
    val host = runCatching { URI(url).host }.getOrNull() ?: return url
    return host.removePrefix("www.")
}

/** Selene's `PictureFor`: the newest article of that feed with a picture (a game's for the Steam feed). */
internal fun newsFeedPicture(feed: NewsFeed, articles: List<NewsArticle>): String? = articles.firstOrNull { article ->
    article.image != null && if (feed.url == null) article.game else !article.game && article.source == feed.label
}?.image

/**
 * Selene's "YOURS" row: the feeds you follow, in Selene's order, plus any switched off while this screen is open (they
 * stay, dimmed and Off, until you leave, so A turns one back on in place).
 */
internal fun yourFeeds(followed: Set<NewsFeed>, switchedOff: List<NewsFeed>): List<NewsFeed> =
    NewsFeed.entries.filter { it in followed || it in switchedOff }

/**
 * Selene's News feeds screen (`NewsFeedsScreen`): over News' own background, "NEWS" / "Your feeds", then the feeds as
 * cards with a picture from their newest article: a row of yours ("YOURS · N", On or Off) and the suggestions under it
 * (Follow or Following). A turns the picked feed on or off, X removes one of yours, B goes back to News. Lumen's feeds
 * are its fixed list, so there's no "Add a feed" card.
 */
@Composable
fun NewsFeedsScreen(controller: ShellController, entry: BackStackEntry) {
    val news = controller.deps.news ?: return
    val state by news.state.collectAsStateWithLifecycle()
    val switchedOff = remember { mutableStateListOf<NewsFeed>() }
    val rows = listOf(yourFeeds(state.feeds, switchedOff), NewsFeed.entries)
    var picked by remember { mutableIntStateOf(0) }
    val cols = remember { mutableStateListOf(0, 0) }
    // with none of yours left, the suggestions are picked
    val row = if (rows[picked].isEmpty()) 1 else picked
    val col = cols[row].coerceIn(0, (rows[row].size - 1).coerceAtLeast(0))

    // switched off from either row, a feed stays among yours (Off) while this screen is open, as Selene keeps it
    fun toggle(feed: NewsFeed) {
        val on = feed in state.feeds
        controller.sounds.play(UiSound.CONFIRM)
        if (on) switchedOff.add(feed) else switchedOff.remove(feed)
        news.setFollowed(feed, !on)
    }

    // touch: a tap picks a card (the next tap is A: follow or not), a drag along a row steps it
    val dispatch = LocalInputDispatch.current
    fun focusAt(r: Int, i: Int) {
        if (r !in rows.indices || i !in rows[r].indices) return
        picked = r
        cols[r] = i
    }

    ScreenInput(controller, entry) { action, _ ->
        // the row shown is the row picked from now on (a follow that refills yours doesn't pull the focus up)
        picked = row
        val feed = rows[row].getOrNull(col)
        when (action) {
            InputAction.LEFT, InputAction.RIGHT -> {
                val next = (col + if (action == InputAction.RIGHT) 1 else -1).coerceIn(0, rows[row].lastIndex)
                if (next != col) {
                    cols[row] = next
                    controller.sounds.play(UiSound.MOVE)
                }
                true
            }
            InputAction.UP, InputAction.DOWN -> {
                val to = row + if (action == InputAction.DOWN) 1 else -1
                if (to in rows.indices && rows[to].isNotEmpty()) {
                    picked = to
                    controller.sounds.play(UiSound.MOVE)
                }
                true
            }
            InputAction.CONFIRM -> {
                feed?.let { toggle(it) }
                true
            }
            // Selene's Remove: one of yours goes from the row (for Lumen's fixed feeds: no longer followed)
            InputAction.INFO -> {
                if (row == 0 && feed != null) {
                    controller.sounds.play(UiSound.BACK)
                    switchedOff.remove(feed)
                    if (feed in state.feeds) news.setFollowed(feed, false)
                    cols[0] = col.coerceAtMost((rows[0].size - 2).coerceAtLeast(0))
                }
                true
            }
            else -> action.isMove
        }
    }
    ScreenHints(
        controller,
        entry,
        HintSet(
            left = listOf(Hint(InputAction.BACK, "Back")) + if (row == 0) listOf(Hint(InputAction.INFO, "Remove")) else emptyList(),
            right = listOf(Hint(InputAction.CONFIRM, "Turn on or off")),
        ),
    )

    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val k = scale.seleneFit
    Box(Modifier.fillMaxSize().background(colors.scrim)) {
        // News' own background: the newest article's picture melting in at the top right, a shade for the words
        NewsHero(state.articles.firstOrNull { it.image != null }, k)
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to colors.scrimAt(0.85f), 0.45f to colors.scrimAt(0.35f), 0.7f to colors.scrimAt(0f)),
            ),
        )
        Rising(delayMillis = 0, fromSu = 10f * k, millis = 240) {
            Column(Modifier.padding(start = (96f * k).su, top = (110f * k).su)) {
                LText("NEWS", type.captionStrong.copy(fontSize = scale.sp(15f * k), color = colors.accent))
                LText("Your feeds", type.display.copy(fontSize = scale.sp(54f * k)), Modifier.padding(top = (6f * k).su))
            }
        }
        FeedRowLabel("YOURS  ·  ${rows[0].size}", 380f, k)
        FeedRowLabel("SUGGESTED", 660f, k)
        rows.forEachIndexed { r, feeds ->
            FeedRow(
                row = r,
                feeds = feeds,
                focused = if (r == row) col else -1,
                lead = cols[r].coerceIn(0, (feeds.size - 1).coerceAtLeast(0)),
                followed = state.feeds,
                articles = state.articles,
                top = if (r == 0) 414f else 694f,
                k = k,
                onTap = { focusAt(r, it) },
                onStep = { step -> if (r != row) focusAt(r, cols[r].coerceIn(0, (feeds.size - 1).coerceAtLeast(0))) else dispatch(if (step > 0) InputAction.RIGHT else InputAction.LEFT) },
            )
        }
    }
}

@Composable
private fun FeedRowLabel(text: String, top: Float, k: Float) {
    val type = Lumen.typography
    LText(
        text,
        type.captionStrong.copy(fontSize = Lumen.scale.sp(15f * k), color = Lumen.colors.ink60),
        Modifier.padding(start = (100f * k).su, top = (top * k).su),
    )
}

/** A row of cards, sliding (240 ms) so the picked one stays within the first five. */
@Composable
private fun FeedRow(
    row: Int,
    feeds: List<NewsFeed>,
    focused: Int,
    lead: Int,
    followed: Set<NewsFeed>,
    articles: List<NewsArticle>,
    top: Float,
    k: Float,
    onTap: (Int) -> Unit,
    onStep: (Int) -> Unit,
) {
    val scale = Lumen.scale
    val pitch = FEED_TILE_W + FEED_GAP
    val target = -maxOf(0, lead - FEED_ROW_LEAD) * pitch
    val shift = remember { Animatable(target) }
    LaunchedEffect(target) { shift.animateTo(target, tween(240, easing = LumenEasing.CubicOut)) }
    Box(
        Modifier
            .padding(start = (96f * k).su, top = ((top + 12f) * k).su)
            .fillMaxWidth()
            .height(((FEED_TILE_H + 40f) * k).su)
            .swipeSteps(horizontal = true, stepPx = scale.px(pitch * k), onStep = onStep)
            .graphicsLayer { translationX = shift.value * k * scale.pxPerSu },
    ) {
        feeds.forEachIndexed { i, feed ->
            androidx.compose.runtime.key(feed) {
                Box(Modifier.offset(x = (i * pitch * k).su).tapToFocus(i == focused, onFocus = { onTap(i) })) {
                    // Selene's Ui.Rise: yours from 40 ms, the suggestions from 200, 45 apart
                    Rising(delayMillis = (if (row == 0) 40 else 200) + i * 45, fromSu = 12f * k, millis = 240) {
                        val on = feed in followed
                        FeedCard(
                            feed = feed,
                            picture = newsFeedPicture(feed, articles),
                            state = if (row == 0) (if (on) "On" else "Off") else (if (on) "Following" else "Follow"),
                            dim = row == 0 && !on,
                            focused = i == focused,
                            k = k,
                            modifier = Modifier.testTag(newsFeedTag(row, feed)).semantics { selected = i == focused },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Selene's card (`NewsFeedsScreen.Card`): the feed's latest picture under a darkening gradient (dimmer when off), or a
 * news glyph; the name, what it is, and a pill saying its state (the focus colour with a tick when on).
 */
@Composable
private fun FeedCard(feed: NewsFeed, picture: String?, state: String, dim: Boolean, focused: Boolean, k: Float, modifier: Modifier) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    SeleneTile(FEED_TILE_W * k, FEED_TILE_H * k, 14f * k, focused, modifier, gapSu = 5f * k, strokeSu = 3f * k, focusScale = 1.05f) {
        val shape = Lumen.shapes.tileClip
        if (picture != null) {
            ArtImage(
                picture,
                Modifier.fillMaxSize().graphicsLayer { alpha = if (dim) 0.35f else 0.7f },
                decodeWidth = scale.px(FEED_TILE_W * k).roundToInt(),
                decodeHeight = scale.px(FEED_TILE_H * k).roundToInt(),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x10000000), 1f to Color(0xE0000000)), shape))
        } else {
            LumenIconImage(
                LumenIcon.NEWS,
                colors.inkAt(0.4f),
                Modifier.align(Alignment.Center).padding(bottom = (36f * k).su).size((44f * k).su),
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = (16f * k).su, end = (16f * k).su, bottom = (14f * k).su)) {
            LText(
                feed.label,
                type.bodyStrong.copy(fontSize = scale.sp(21f * k), color = Color.White.copy(alpha = if (dim) 0.7f else 1f)),
            )
            LText(
                newsFeedAbout(feed),
                type.caption.copy(fontSize = scale.sp(13f * k), color = Color(0xCCFFFFFF)),
                Modifier.padding(top = (2f * k).su),
            )
            val on = state == "On" || state == "Following"
            LText(
                (if (on) "✓ " else "") + state,
                type.caption.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.Bold, color = if (on) colors.onFocus else Color.White),
                Modifier
                    .padding(top = (8f * k).su)
                    .background(if (on) colors.focus else Color(0x70FFFFFF), Lumen.shapes.chip)
                    .padding(start = (10f * k).su, top = (2f * k).su, end = (11f * k).su, bottom = (3f * k).su),
            )
        }
    }
}
