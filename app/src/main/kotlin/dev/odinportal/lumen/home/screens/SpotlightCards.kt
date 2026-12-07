package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.shell.lumenFocusable
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.ui.ArtImage
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.ui.SeleneTile
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import dev.odinportal.lumen.core.library.InstallState
import dev.odinportal.lumen.core.session.PlayActivity
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.media.CaptureState
import dev.odinportal.lumen.core.store.StoreItem
import dev.odinportal.lumen.core.store.StoreState
import dev.odinportal.lumen.home.media.captureAgo
import dev.odinportal.lumen.home.media.captureCounts
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.GameView
import dev.odinportal.lumen.home.ui.LText

/** Selene's section cards at the start of Spotlight's row (`DefaultCards`, in Selene's order), those Lumen has. */
enum class SpotlightCard(val key: String, val title: String, val icon: LumenIcon) {
    CAPTURES("captures", "Captures", LumenIcon.CAPTURES),
    ACTIVITY("activity", "Activity", LumenIcon.ACTIVITY),
    SURPRISE("surprise", "Surprise me", LumenIcon.SURPRISE),
    NEWS("news", "News", LumenIcon.NEWS),
    STORE("store", "Store", LumenIcon.STORE);
    companion object {
        fun ofKey(focusKey: String?): SpotlightCard? = entries.firstOrNull { focusKey == HomeKeys.card(it.key) }

        /** The card whose pictures ([HomeKeys.pic]) have the focus. */
        fun ofPictureKey(focusKey: String?): SpotlightCard? =
            if (focusKey == null || !focusKey.startsWith("pic:")) null else entries.firstOrNull { focusKey.startsWith("pic:${it.key}:") }
    }
}

/** What a card says when focused: Selene's headline, a line of news about it (or none) and a few numbers. */
class CardInfo(val headline: String, val about: String, val stats: List<Pair<String, String>>)

fun cardInfo(
    card: SpotlightCard,
    games: List<GameView>,
    activity: PlayActivity,
    captures: CaptureState = CaptureState.Loading,
    store: StoreState? = null,
    storeTurn: Int = 0,
    news: dev.odinportal.lumen.core.news.NewsState? = null,
): CardInfo {
    val totalMillis = games.sumOf { it.entry.totalPlayMillis }
    val weekStart = System.currentTimeMillis() - 7L * 86_400_000
    val week = games.count { (it.entry.lastPlayedAtMillis ?: 0L) > weekStart }
    return when (card) {
        SpotlightCard.CAPTURES -> capturesInfo(captures)
        SpotlightCard.STORE -> storeInfo(store, storeTurn)
        SpotlightCard.NEWS -> newsInfo(news)
        SpotlightCard.ACTIVITY -> {
            val headline = when (week) {
                0 -> "Nothing played this week"
                1 -> "1 game this week"
                else -> "$week games this week"
            }
            // the total is in the numbers below; the pictures are the games played last
            val most = games.filter { it.entry.totalPlayMillis > 0 }.maxByOrNull { it.entry.totalPlayMillis }
            val about = most?.let { "Most played: ${it.title} (${playHours(it.entry.totalPlayMillis)})" }.orEmpty()
            CardInfo(
                headline,
                about,
                listOf(
                    "PLAYED THIS WEEK" to playHours(activity.weekMillis.sum()),
                    "ALL PLAYTIME" to playHours(totalMillis),
                    "GAMES" to games.count { it.entry.totalPlayMillis > 0 }.toString(),
                ),
            )
        }
        SpotlightCard.SURPRISE -> {
            val installed = games.count { it.entry.installState == InstallState.INSTALLED }
            val fresh = games.count { it.entry.totalPlayMillis == 0L && it.entry.lastPlayedAtMillis == null }
            val about = if (games.isEmpty()) {
                "Add games and Lumen picks one for you."
            } else {
                "Lumen picks from your " + (if (installed > 0) "$installed installed " + (if (installed == 1) "game" else "games") else gamesLabel(games.size)) +
                    if (fresh > 0) ", or the $fresh you haven't played yet." else "."
            }
            CardInfo("Not sure what to play?", about, emptyList())
        }
    }
}

/** Selene's Captures card: what's newest and how many, from the same scan as the screen. */
private fun capturesInfo(state: CaptureState): CardInfo = when (state) {
    CaptureState.Loading -> CardInfo("Captures", "", emptyList())
    is CaptureState.NoAccess -> CardInfo("Captures", "Lumen needs access to your photos and videos.", emptyList())
    is CaptureState.Loaded -> {
        val all = state.captures
        val counts = captureCounts(all)
        if (all.isEmpty()) {
            CardInfo("No captures yet", "", listOf("CAPTURES" to counts))
        } else {
            val fromGame = all.firstOrNull { it.gameId != null }
            CardInfo(
                if (fromGame != null) "New from ${fromGame.game}" else "Captures",
                "",
                listOf("CAPTURES" to counts, "LATEST" to captureAgo(all.first().takenAt)),
            )
        }
    }
}

/** Selene's News card: what's new, from how many sources, and how much came today and this week. */
fun newsInfo(state: dev.odinportal.lumen.core.news.NewsState?, now: Long = System.currentTimeMillis()): CardInfo {
    val all = state?.articles.orEmpty()
    if (state == null || state.fetchedAt == 0L) {
        return CardInfo("News", "", emptyList())
    }
    val sources = all.map { it.source }.distinct().size
    fun articles(n: Int) = when (n) {
        0 -> "Nothing yet"
        1 -> "1 article"
        else -> "$n articles"
    }
    val today = all.count { it.publishedAt > 0 && now - it.publishedAt < 24 * 3_600_000L }
    val week = all.count { it.publishedAt > 0 && now - it.publishedAt < 7 * 24 * 3_600_000L }
    val newest = all.filter { it.publishedAt > 0 }.maxOfOrNull { it.publishedAt }
    return CardInfo(
        if (all.isEmpty()) "No news right now" else "What's new",
        if (all.isEmpty()) "" else "Latest from " + (if (sources == 1) "1 source" else "$sources sources") + ": ${all.first().title}",
        listOf(
            "NEW TODAY" to articles(today),
            "THIS WEEK" to articles(week),
            "SOURCES" to if (sources == 0) "None" else sources.toString(),
            "LATEST" to (newest?.let { newsAge(it, now) } ?: "—"),
        ),
    )
}

/** Selene's Store card (StoreShowcase.Headline): what's on now, taking turns; the plain line until the lists are in. */
fun storeInfo(state: StoreState?, turn: Int): CardInfo {
    val messages = storeMessages(state)
    if (messages.isEmpty()) {
        return CardInfo("Store", "", emptyList())
    }
    val (head, about) = messages[Math.floorMod(turn, messages.size)]
    return CardInfo(head, about, emptyList())
}

/** The Store card's messages: this week's free games, the biggest sale, what's new on Steam, a sale ending, what's free next. */
fun storeMessages(state: StoreState?): List<Pair<String, String>> {
    if (state == null) return emptyList()
    fun names(items: List<StoreItem>): String {
        val titles = items.map { it.title }
        return if (titles.size == 1) titles[0] else titles.dropLast(1).joinToString(", ") + " and " + titles.last()
    }
    val list = ArrayList<Pair<String, String>>()
    val free = state.list("epic:free")
    if (free.isNotEmpty()) {
        val until = free[0].note?.removePrefix("Free until ")?.takeIf { free[0].note?.startsWith("Free until ") == true }
        list += (if (free.size == 1) "Free this week" else "${free.size} free games this week") to
            "${names(free)} ${if (free.size == 1) "is" else "are"} free to keep on Epic Games${until?.let { " until $it" }.orEmpty()}."
    }
    val best = (state.list("steam:sale") + state.list("epic:sale") + state.list("gog:sale"))
        .filter { it.discount > 0 && !it.free && !it.owned }.maxByOrNull { it.discount }
    if (best != null) {
        list += "Up to ${best.discount}% off" to
            if (best.oldPrice != null) "${best.title} is ${best.price} on ${best.storeName}, down from ${best.oldPrice}." else "${best.title} is ${best.price} on ${best.storeName}."
    }
    state.list("steam:new").firstOrNull { !it.owned && it.image != null }?.let { fresh ->
        list += "New on Steam" to "${fresh.title} just came out${fresh.price?.let { " · $it" }.orEmpty()}."
    }
    state.list("epic:sale").filter { !it.owned && it.note?.startsWith("Sale ends ") == true }.maxByOrNull { it.discount }?.let { ending ->
        list += "Sale ends ${ending.note!!.removePrefix("Sale ends ")}" to "${ending.title} is ${ending.discount}% off on Epic Games, ${ending.price} until then."
    }
    val next = state.list("epic:next")
    if (next.isNotEmpty()) {
        val from = next[0].note?.takeIf { it.startsWith("Free from ") }?.removePrefix("Free from ")
        list += "Free next" to "${names(next)} ${if (next.size == 1) "is" else "are"} free to keep on Epic Games${from?.let { " from $it" } ?: " soon"}."
    }
    return list
}

/** Selene's GameFacts.Hours: "Not played", "Under a minute", "42m", "3h 5m", and "123 h" from a hundred hours. */
fun playHours(millis: Long): String {
    if (millis <= 0L) return "Not played"
    val seconds = millis / 1000
    if (seconds < 60) return "Under a minute"
    val hours = seconds / 3600
    val minutes = seconds % 3600 / 60
    return when {
        hours >= 100 -> "$hours h"
        hours >= 1 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

/**
 * The focused card's panel in the game block's place (Selene's card StackPanels under the row). What A does is in the hint
 * bar, so (unlike Selene's Collection card) the panel doesn't repeat it.
 */
@Composable
fun CardInfoPanel(info: CardInfo, modifier: Modifier = Modifier) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    Column(modifier.widthIn(max = 1000.su)) {
        LText(info.headline, type.displayLarge.copy(fontSize = scale.sp(60f)), maxLines = 1)
        if (info.about.isNotEmpty()) LText(info.about, type.bodyLarge, Modifier.padding(top = 8.su), maxLines = 3, color = colors.ink90)
        if (info.stats.isNotEmpty()) {
            Row(Modifier.padding(start = 4.su, top = 24.su)) {
                info.stats.forEachIndexed { i, (label, value) ->
                    if (i > 0) Box(Modifier.padding(horizontal = 26.su).width(Lumen.strokes.divider).height(40.su).background(colors.ink25))
                    Column {
                        LText(label, type.microCaps.copy(fontWeight = FontWeight.SemiBold), color = colors.ink60)
                        LText(value, type.bodyStrong, Modifier.padding(top = 2.su))
                    }
                }
            }
        }
    }
}


/** What a card's pictures open. */
interface ShowcaseActions {
    fun showGame(gameId: String)
    fun openCapture(uri: String)
    fun surprise(gameId: String)
    fun openUrl(url: String)
    fun openStoreGame(store: String, id: String)
}

/**
 * One picture under a card (Selene's `CardShowcase.Entry`, the Store card's `StoreShowcase.Card`): a picture (or a capture's
 * [still], or the card's mark), a caption chip, and what A does. [badge] makes it a Store picture ("FREE", "-40%").
 */
class ShowcaseEntry(
    val id: String,
    val title: String,
    val sub: String = "",
    val image: String? = null,
    val still: String? = null,
    val badge: String? = null,
    val open: () -> Unit,
)

/** Selene's `Ui.CardTiles`: as many 420 + 22 pictures as the screen's width holds after its margins, 2 to 8. */
fun showcaseCount(viewWidthSu: Float): Int = ((viewWidthSu - 140f + 22f) / 442f).toInt().coerceIn(2, 8)

/** The pictures under [card] (`ActivityScreen.FillCard`, `CapturesScreen`, `SurpriseScreen.FillCard`, `NewsCard`, `StoreShowcase.Fill`). */
fun showcaseEntries(
    card: SpotlightCard,
    games: List<GameView>,
    count: Int,
    actions: ShowcaseActions,
    captures: CaptureState = CaptureState.Loading,
    store: StoreState? = null,
    news: dev.odinportal.lumen.core.news.NewsState? = null,
    random: kotlin.random.Random = kotlin.random.Random.Default,
): List<ShowcaseEntry> = when (card) {
    SpotlightCard.ACTIVITY -> games.filter { it.entry.lastPlayedAtMillis != null }
        .sortedByDescending { it.entry.lastPlayedAtMillis }
        .take(count)
        .map { game ->
            ShowcaseEntry(game.id, game.title, formatLastPlayed(game.entry.lastPlayedAtMillis), image = game.heroArt ?: game.coverArt) { actions.showGame(game.id) }
        }
    SpotlightCard.CAPTURES -> (captures as? CaptureState.Loaded)?.captures.orEmpty().take(count).map { capture ->
        ShowcaseEntry(
            capture.uri,
            capture.game,
            captureAgo(capture.takenAt),
            image = capture.uri.takeIf { !capture.isVideo },
            still = capture.uri.takeIf { capture.isVideo },
        ) { actions.openCapture(capture.uri) }
    }
    SpotlightCard.SURPRISE -> {
        val installed = games.filter { it.entry.installState == InstallState.INSTALLED }
        val pool = (installed.ifEmpty { games }).filter { it.heroArt != null || it.coverArt != null }.toMutableList()
        val ideas = ArrayList<GameView>()
        while (ideas.size < count && pool.isNotEmpty()) ideas += pool.removeAt(random.nextInt(pool.size))
        ideas.map { game ->
            ShowcaseEntry(
                game.id,
                game.title,
                if (game.entry.installState == InstallState.INSTALLED) "Installed" else "",
                image = game.heroArt ?: game.coverArt,
            ) { actions.surprise(game.id) }
        }
    }
    SpotlightCard.NEWS -> news?.articles.orEmpty().take(count).map { article ->
        val title = if (article.title.length > 52) article.title.take(51).trimEnd() + "…" else article.title
        ShowcaseEntry(article.url, title, if (article.game) "" else article.source, image = article.image) { actions.openUrl(article.url) }
    }
    SpotlightCard.STORE -> storePicks(store, count).map { item ->
        ShowcaseEntry(
            "${item.store}:${item.id}",
            if (item.free) item.note.orEmpty() else item.price.orEmpty(),
            image = item.image,
            badge = if (item.free) "FREE" else if (item.discount > 0) "-${item.discount}%" else null,
        ) { actions.openStoreGame(item.store, item.id) }
    }
}

/** `StoreShowcase.Fill`: this week's free games, then the biggest sales, none of the headline's games and no game twice. */
fun storePicks(state: StoreState?, count: Int): List<StoreItem> {
    if (state == null) return emptyList()
    fun key(title: String) = title.lowercase().filter { it.isLetterOrDigit() }
    val sales = state.list("steam:sale") + state.list("epic:sale")
    val best = (sales + state.list("gog:sale")).filter { it.discount > 0 && !it.free && !it.owned }.maxByOrNull { it.discount }
    val featured = listOfNotNull(
        state.list("epic:free").firstOrNull(),
        best,
        state.list("steam:new").firstOrNull { !it.owned && it.image != null },
        state.list("epic:sale").filter { !it.owned && it.note?.startsWith("Sale ends ") == true }.maxByOrNull { it.discount },
        state.list("epic:next").firstOrNull(),
    ).map { key(it.title) }.toSet()
    val pool = (state.list("epic:free") + sales.filter { it.discount > 0 }.sortedByDescending { it.discount })
        .filter { !it.owned && !it.image.isNullOrEmpty() }
    val picks = ArrayList<StoreItem>()
    for (item in pool) {
        if (picks.size >= count) break
        val k = key(item.title)
        if (k !in featured && picks.none { key(it.title) == k }) picks += item
    }
    return picks
}

/**
 * Selene's pictures under a card (`CardShowcase.Fill`): 420 x 236 tiles 22 apart that rise 12 into place over 280 ms,
 * 50 ms apart, their pictures fading in over 260 ms as they load. Down from the card goes into them ([HomeKeys.pic]).
 */
@Composable
fun CardShowcaseRow(
    card: SpotlightCard,
    entries: List<ShowcaseEntry>,
    focus: ScreenFocus,
    modifier: Modifier = Modifier,
    still: (suspend (String, Int, Int) -> ImageBitmap?)? = null,
) {
    if (entries.isEmpty()) return
    val motion = Lumen.motion
    val rise = remember(card, entries.map { it.id }) { Animatable(0f) }
    val riseEnd = SHOWCASE_RISE_MILLIS + SHOWCASE_STAGGER_MILLIS * (entries.size - 1)
    LaunchedEffect(rise) {
        if (motion.reduced) rise.snapTo(riseEnd.toFloat()) else rise.animateTo(riseEnd.toFloat(), tween(riseEnd, easing = LinearEasing))
    }
    val risePx = Lumen.scale.px(SHOWCASE_RISE_SU)
    Row(modifier.padding(start = 10.su), horizontalArrangement = Arrangement.spacedBy(22.su)) {
        entries.forEachIndexed { index, entry ->
            // by place, as the focus key is: the focused picture never turns into another place's under the focus
            key(index) {
                ShowcaseTile(
                    card,
                    entry,
                    focus,
                    HomeKeys.pic(card, index),
                    still,
                    Modifier.graphicsLayer {
                        val t = ((rise.value - index * SHOWCASE_STAGGER_MILLIS) / SHOWCASE_RISE_MILLIS).coerceIn(0f, 1f)
                        val eased = LumenEasing.CubicOut.transform(t)
                        alpha = eased
                        translationY = risePx * (1f - eased)
                    },
                )
            }
        }
    }
}

private const val SHOWCASE_RISE_MILLIS = 280
private const val SHOWCASE_STAGGER_MILLIS = 50
private const val SHOWCASE_RISE_SU = 12f
private const val SHOWCASE_WIDTH = 420f
private const val SHOWCASE_HEIGHT = 236f
private const val SHOWCASE_PICTURE_FADE_MILLIS = 260

@Composable
private fun ShowcaseTile(
    card: SpotlightCard,
    entry: ShowcaseEntry,
    focus: ScreenFocus,
    focusKey: String,
    still: (suspend (String, Int, Int) -> ImageBitmap?)?,
    modifier: Modifier,
) {
    val scale = Lumen.scale
    var focused by remember { mutableStateOf(false) }
    val wPx = scale.px(SHOWCASE_WIDTH * 1.04f).toInt()
    val hPx = scale.px(SHOWCASE_HEIGHT * 1.04f).toInt()
    Box(modifier.lumenFocusable(focus, focusKey, entry.open, tapActivatesUnfocused = false, onFocusChanged = { focused = it })) {
        SeleneTile(SHOWCASE_WIDTH, SHOWCASE_HEIGHT, 14f, focused, focusScale = 1.04f, keepRound = true) {
            val picture = entry.image
            val stillUri = entry.still
            when {
                picture != null -> ArtImage(picture, Modifier.fillMaxSize(), wPx, hPx, fadeInMillis = SHOWCASE_PICTURE_FADE_MILLIS)
                stillUri != null && still != null -> CaptureStill(card, stillUri, still, wPx, hPx)
                else -> ShowcaseMark(card)
            }
            ShowcaseChip(entry, Modifier.align(Alignment.BottomStart))
        }
    }
}

/** A clip's still, fading in once Android has made it; the card's mark until then. */
@Composable
private fun BoxScope.CaptureStill(card: SpotlightCard, uri: String, still: suspend (String, Int, Int) -> ImageBitmap?, wPx: Int, hPx: Int) {
    val bitmap by produceState<ImageBitmap?>(null, uri) { value = still(uri, wPx, hPx) }
    val shown = bitmap
    if (shown == null) {
        ShowcaseMark(card)
        return
    }
    val appear = remember(shown) { Animatable(0f) }
    LaunchedEffect(appear) { appear.animateTo(1f, tween(SHOWCASE_PICTURE_FADE_MILLIS, easing = LumenEasing.CubicOut)) }
    Image(shown, null, Modifier.fillMaxSize().graphicsLayer { alpha = appear.value }, contentScale = ContentScale.Crop)
}

/** The caption chip, bottom left: a Store picture's badge and price, else the title and its line. */
@Composable
private fun ShowcaseChip(entry: ShowcaseEntry, modifier: Modifier) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val badge = entry.badge
    if (badge == null && entry.title.isEmpty()) return
    val store = badge != null
    Row(
        modifier
            .padding(10.su)
            .background(Color(0xCC000000), RoundedCornerShape(10.su))
            .padding(start = if (store) 5.su else 10.su, top = 4.su, end = if (store) 10.su else 12.su, bottom = if (store) 4.su else 5.su),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (badge != null) {
            LText(
                badge,
                type.chip.copy(fontWeight = FontWeight.Bold),
                Modifier
                    .background(colors.focus, RoundedCornerShape(7.su))
                    .padding(start = 8.su, top = 2.su, end = 8.su, bottom = 3.su),
                color = colors.onFocus,
            )
            if (entry.title.isNotEmpty()) {
                LText(entry.title, type.chip.copy(fontSize = scale.sp(18f)), Modifier.padding(start = 8.su), color = Color.White, maxLines = 1)
            }
        } else {
            LText(entry.title, type.chip, Modifier.widthIn(max = 250.su), color = Color.White, maxLines = 1)
            if (entry.sub.isNotEmpty()) {
                LText(
                    entry.sub,
                    type.chip.copy(fontSize = scale.sp(15f), fontWeight = FontWeight.Normal),
                    Modifier.padding(start = 10.su, top = 1.su),
                    color = Color(0xCCFFFFFF),
                    maxLines = 1,
                )
            }
        }
    }
}

/** A picture with nothing to show (a clip without a still yet, an article without an image): the card's mark. */
@Composable
private fun BoxScope.ShowcaseMark(card: SpotlightCard) {
    LumenIconImage(card.icon, Lumen.colors.inkAt(0.85f), Modifier.align(Alignment.Center).padding(bottom = 30.su).size(44.su))
}
