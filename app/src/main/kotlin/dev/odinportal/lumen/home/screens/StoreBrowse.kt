package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import dev.odinportal.lumen.core.store.StoreItem
import dev.odinportal.lumen.home.R
import dev.odinportal.lumen.home.shell.swipeSteps
import dev.odinportal.lumen.home.shell.tapToFocus
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.focusGlow
import java.util.Locale

/** A list of games the Store's Browse shows: a "See more" tile's, or every list ([STORE_ALL_GAMES]). */
data class StoreBrowseSet(val title: String, val keys: List<String>)

internal const val STORE_ALL_GAMES = "All games"

/** Every list the Store loads, for Browse opened from its tab. */
internal val STORE_ALL_SET = StoreBrowseSet(STORE_ALL_GAMES, storeRows(0).flatMap { it.second }.distinct())

/** Browse's orders. Featured keeps the stores' own order (top sellers first). */
enum class StoreSort(val label: String) {
    FEATURED("Featured"),
    DISCOUNT("Biggest discount"),
    PRICE_LOW("Lowest price"),
    PRICE_HIGH("Highest price"),
    NAME("Name"),
}

/**
 * A game's price as a number, for sorting: 0 when free, null when it has none (not out yet). Reads "US$9.99", "₱779.70",
 * "1.234,56 €" and "¥1,980": the last separator is the decimal point only when one or two digits follow it.
 */
internal fun storePriceValue(item: StoreItem): Double? {
    if (item.free) return 0.0
    val raw = item.price.orEmpty().filter { it.isDigit() || it == '.' || it == ',' }.trim('.', ',')
    if (raw.none(Char::isDigit)) return null
    val last = raw.indexOfLast { it == '.' || it == ',' }
    val number = if (last >= 0 && raw.length - last - 1 in 1..2) {
        raw.substring(0, last).filter(Char::isDigit) + "." + raw.substring(last + 1)
    } else {
        raw.filter(Char::isDigit)
    }
    return number.toDoubleOrNull()
}

/** [items] in [sort]'s order; games without a price go last when sorting by price. */
internal fun sortStoreItems(items: List<StoreItem>, sort: StoreSort): List<StoreItem> = when (sort) {
    StoreSort.FEATURED -> items
    StoreSort.DISCOUNT -> items.sortedByDescending { it.discount }
    StoreSort.NAME -> items.sortedBy { it.title.lowercase(Locale.ROOT) }
    StoreSort.PRICE_LOW, StoreSort.PRICE_HIGH -> {
        val priced = items.map { it to storePriceValue(it) }
        val low = sort == StoreSort.PRICE_LOW
        priced.sortedWith(compareBy<Pair<StoreItem, Double?>> { it.second == null }.thenBy { (it.second ?: 0.0) * if (low) 1 else -1 }).map { it.first }
    }
}

/** A "See more" tile's symbol, by the list it opens. */
internal fun storeSetIcon(title: String): Int = when {
    title == STORE_ALL_GAMES -> R.drawable.ic_sym_grid_view
    title.startsWith("Free") -> R.drawable.ic_sym_redeem
    title.contains("sale") || title.contains("deals") -> R.drawable.ic_sym_sell
    title.contains("seller") -> R.drawable.ic_sym_trending_up
    title.startsWith("New") -> R.drawable.ic_sym_new_releases
    title.startsWith("Coming") -> R.drawable.ic_sym_schedule
    title.contains("Game Pass") -> R.drawable.ic_sym_sports_esports
    else -> R.drawable.ic_sym_local_mall
}

/** Browse's grid, in Selene's 1080p units. */
internal const val BROWSE_COLUMNS = 4
private const val GRID_GAP = 22f
private const val GRID_TOP = 58f
private const val SORT_SIZE = 64f

/**
 * The Store's Browse (PS5's): the list's name left and its order right, a round sort button left of a four-wide grid of
 * wide tiles (the stores' pictures, whole). [cell] is the focused tile, [sortFocused] the sort button, [focused] whether the focus is here at all
 * (not up on the tabs).
 */
@Composable
internal fun StoreBrowse(
    set: StoreBrowseSet,
    items: List<StoreItem>,
    sort: StoreSort,
    cell: Int,
    sortFocused: Boolean,
    focused: Boolean,
    k: Float,
    margin: Float,
    width: Float,
    onTapCell: (Int) -> Unit,
    onSort: () -> Unit,
    onFocusSort: () -> Unit,
    onPageStep: (Int) -> Unit,
) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val tile = (width - 2 * margin - (BROWSE_COLUMNS - 1) * GRID_GAP) / BROWSE_COLUMNS
    val pitch = tile + GRID_GAP
    // the cards are as wide as the stores' pictures: rows are shorter than columns are wide
    val rowPitch = tile * 353f / 616f + GRID_GAP
    Box(Modifier.fillMaxSize()) {
        LText(set.title, type.body.copy(fontSize = scale.sp(23f * k)), Modifier.padding(start = (margin * k).su))
        LText(
            "Sort by: ${sort.label}",
            type.body.copy(fontSize = scale.sp(23f * k)),
            Modifier.align(Alignment.TopEnd).padding(end = (margin * k).su).testTag(STORE_SORT_LABEL_TAG),
            color = colors.ink82,
        )
        if (items.isEmpty()) {
            LText("Nothing here right now.", type.body.copy(fontSize = scale.sp(23f * k)), Modifier.align(Alignment.Center), color = colors.ink60)
        } else {
            val row = cell / BROWSE_COLUMNS
            val target = -maxOf(0, row - 1) * rowPitch
            val shift = remember(set, sort) { Animatable(target) }
            LaunchedEffect(target) { shift.animateTo(target, tween(220, easing = LumenEasing.CubicOut)) }
            val ringRoom = 24f
            Box(
                Modifier
                    .padding(top = ((GRID_TOP - ringRoom) * k).su)
                    .fillMaxSize()
                    .clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .storeFade(k, 12f)
                    .swipeSteps(horizontal = false, stepPx = scale.px(rowPitch * k), onStep = onPageStep),
            ) {
                val rows = (items.size + BROWSE_COLUMNS - 1) / BROWSE_COLUMNS
                for (r in maxOf(0, row - 2)..minOf(rows - 1, row + 3)) {
                    for (c in 0 until BROWSE_COLUMNS) {
                        val i = r * BROWSE_COLUMNS + c
                        val item = items.getOrNull(i) ?: break
                        key(item.store + ":" + item.id) {
                            val on = focused && !sortFocused && i == cell
                            Box(
                                Modifier
                                    .offset(x = ((margin + c * pitch) * k).su, y = ((ringRoom + r * rowPitch) * k).su)
                                    .graphicsLayer { translationY = shift.value * k * scale.pxPerSu }
                                    .testTag("$STORE_GRID_TAG:$i")
                                    .tapToFocus(on, onFocus = { onTapCell(i) }),
                            ) {
                                StoreCard(item, tile * k, on, k, small = true)
                            }
                        }
                    }
                }
            }
        }
        // last, so it sits above the grid, which takes swipes over the whole page
        val button = SORT_SIZE * k
        Box(
            Modifier
                .offset(x = ((margin / 2f - SORT_SIZE / 2f) * k).su, y = ((GRID_TOP + 4f) * k).su)
                .size(button.su)
                .focusGlow(focused && sortFocused, cornerRadiusSu = button / 2f, fill = false)
                .clip(CircleShape)
                .background(colors.inkAt(if (focused && sortFocused) 0.22f else 0.12f))
                .testTag(STORE_SORT_TAG)
                .tapToFocus(focused && sortFocused, onFocus = onFocusSort, activateUnfocused = true, onActivate = onSort),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_sym_sort), null, Modifier.size((34f * k).su), colorFilter = ColorFilter.tint(colors.ink))
        }
    }
}

internal const val STORE_GRID_TAG = "store:grid"
internal const val STORE_SORT_TAG = "store:sort"
internal const val STORE_SORT_LABEL_TAG = "store:sortLabel"
