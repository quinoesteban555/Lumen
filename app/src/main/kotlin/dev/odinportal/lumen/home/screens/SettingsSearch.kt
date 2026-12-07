package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import dev.odinportal.lumen.home.ui.focusGlow
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.SETTINGS_SCRIM
import dev.odinportal.lumen.home.ui.SettingsItem
import dev.odinportal.lumen.home.ui.TextEntry
import dev.odinportal.lumen.home.ui.TextEntryField
import dev.odinportal.lumen.home.ui.isFocusable
import dev.odinportal.lumen.home.ui.rowAbout
import dev.odinportal.lumen.home.ui.rowLabel


/** A setting found by name: its row's key, its name, and where it lives ("Group · Section"). */
@Immutable
data class SettingHit(val key: String, val label: String, val where: String)

private const val MAX_HITS = 60

/**
 * Selene's settings search (`SettingsScreen.OpenSearch`): every word typed is somewhere in a setting's name, description,
 * group or section; names starting with the words come first, then names holding them.
 */
fun findSettings(items: List<SettingsItem>, query: String): List<SettingHit> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    val words = q.lowercase().split(' ').filter { it.isNotEmpty() }
    return items
        .filter { it.isFocusable && it.rowLabel != null }
        .mapNotNull { item ->
            val label = item.rowLabel ?: return@mapNotNull null
            val group = settingsGroupOf(item.key)
            val section = settingsSectionOf(item.key)
            val hay = listOfNotNull(label, item.rowAbout, group.label, section).joinToString(" ").lowercase()
            if (!words.all { it in hay }) return@mapNotNull null
            SettingHit(item.key, label, group.label + (section?.let { " · $it" } ?: ""))
        }
        .sortedBy { hit ->
            when {
                hit.label.startsWith(q, ignoreCase = true) -> 0
                hit.label.contains(q, ignoreCase = true) -> 1
                else -> 2
            }
        }
        .take(MAX_HITS)
}

object SettingsSearchKeys {
    const val FIELD = "settings_search_field"
    const val RESULTS = "settings_search_results"
    fun hit(key: String) = "settings_hit:$key"
    fun hitLabel(key: String) = "settings_hit_label:$key"
}

/**
 * Selene's "Find a setting": the field on the system keyboard and the matching settings in a row of tiles under it. [hit]
 * is the focused tile (-1 while the field has the focus).
 */
@Composable
fun SettingsSearchView(
    query: String,
    onQueryChange: (String) -> Unit,
    settled: String,
    hits: List<SettingHit>,
    hit: Int,
    field: TextEntry,
    hitsRequester: FocusRequester,
    onSearch: () -> Unit,
    onTapHit: (Int) -> Unit,
) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    // Selene's layout is 1080 tall; on the handheld's shorter canvas it shrinks evenly to stay clear of the hints.
    val k = minOf(1f, (scale.viewHeightSu - 104f) / (1080f - 140f))
    // the system keyboard covers the lower half: the field and the matches move up clear of it
    val top by animateFloatAsState(if (field.keyboardUp) IME_TOP else 90f, Lumen.motion.tween(220), label = "settingsSearchTop")
    Box(Modifier.fillMaxSize().background(colors.scrimAt(SETTINGS_SCRIM))) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = (top * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
            LText("Find a setting", type.screenTitle.copy(fontSize = scale.sp(40f * k)), Modifier.padding(bottom = (24f * k).su))
            TextEntryField(
                value = query,
                onValueChange = onQueryChange,
                entry = field,
                k = k,
                placeholder = "Type a setting's name",
                keyboardOptions = SEARCH_KEYBOARD,
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                tag = SettingsSearchKeys.FIELD,
            )
            Box(
                Modifier
                    .padding(top = (26f * k).su)
                    .width((scale.viewWidthSu - 160f).su)
                    .height((170f * k).su)
                    .focusRequester(hitsRequester)
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                if (hits.isEmpty()) {
                    if (settled.isNotBlank()) LText("No setting matches that.", type.label, color = colors.inkAt(0.55f))
                } else {
                    HitRow(hits, hit, k, onTapHit)
                }
            }
        }
    }
}

/** The matches as Selene's setting tiles (276 × 132, the focused one 6 % larger); the row glides to keep it in view. */
@Composable
private fun HitRow(hits: List<SettingHit>, focused: Int, k: Float, onTap: (Int) -> Unit) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val motion = Lumen.motion
    val listState = rememberLazyListState()
    LaunchedEffect(focused, hits) {
        if (focused < 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val whole = visible.any { it.index == focused && it.offset >= 0 && it.offset + it.size <= listState.layoutInfo.viewportEndOffset }
        if (!whole) listState.animateScrollToItem((focused - 1).coerceAtLeast(0))
    }
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(SettingsSearchKeys.RESULTS),
        contentPadding = PaddingValues(horizontal = 70.su),
        horizontalArrangement = Arrangement.spacedBy(16.su),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(hits, key = { _, hit -> hit.key }) { index, hit ->
            val on = index == focused
            val grow by animateFloatAsState(if (on) 1.06f else 1f, motion.tween(180), label = "settingTile")
            val shape = Lumen.shapes.tileClip
            Column(
                Modifier
                    .testTag(SettingsSearchKeys.hit(hit.key))
                    .pointerInput(index) { detectTapGestures { onTap(index) } }
                    .graphicsLayer {
                        scaleX = grow
                        scaleY = grow
                    }
                    .size((276f * k).su, (132f * k).su)
                    .background(colors.glassAt(0.85f), shape)
                    .focusGlow(on, fill = false)
                    .padding(horizontal = 20.su),
                verticalArrangement = Arrangement.Center,
            ) {
                LText(hit.label, type.labelStrong, Modifier.testTag(SettingsSearchKeys.hitLabel(hit.key)), maxLines = 2, wholeWords = true)
                LText(hit.where, type.caption, Modifier.padding(top = LumenSpacing.S6.su), color = colors.accentInk)
            }
        }
    }
}
