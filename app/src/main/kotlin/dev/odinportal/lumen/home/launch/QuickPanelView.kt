package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.home.shell.sliderDrag
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.odinportal.lumen.home.ui.SwitchVisual
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.odinportal.lumen.home.ui.lumenDropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BatteryInfo
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenFocus
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.ui.lerpColor
import dev.odinportal.lumen.home.ui.lumenGlassPanel

/**
 * The in-game quick panel (ADR-0020): Lumen's glass docked at the left over the running game, a status rail (battery,
 * clock) and the controls that are real on this device. Focus is [QuickPanelState]'s; touch is secondary (a tap on an
 * item does what A does, a tap beside the panel closes it).
 */
@Composable
fun QuickPanel(
    state: QuickPanelState,
    battery: BatteryInfo?,
    clock: String,
    modifier: Modifier = Modifier,
) {
    val colors = Lumen.colors
    val quiet = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxSize()
            // the game stays in view; only the panel's side is shaded so the glass reads over bright scenes
            .background(Brush.horizontalGradient(0f to colors.scrimAt(0.55f), 0.6f to Color.Transparent))
            .clickable(interactionSource = quiet, indication = null) { state.onAction(InputAction.BACK, isRepeat = false) },
    ) {
        Row(
            Modifier
                .padding(PANEL_MARGIN.su)
                .width(PANEL_WIDTH.su)
                .fillMaxHeight()
                // the PS5's translucent menu glass (user, 2026-12-06); no shadow over the game
                .lumenGlassPanel(Lumen.shapes.dialog, shadowAlpha = 0f)
                .clickable(interactionSource = quiet, indication = null) {}
                .testTag(PANEL_TAG),
        ) {
            StatusRail(battery, clock)
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = (28f - GLOW_ROOM).su, end = (32f - GLOW_ROOM).su, top = (36f - GLOW_ROOM).su, bottom = 28.su)) {
                // everything scrolls (a small panel or a large font size), the focused row kept in view; no hint bar (the
                // owner, 2026-12-06): the rows use the panel's height down to its bottom padding
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag(SCROLL_TAG)
                        .verticalScroll(rememberScrollState())
                        // room inside the scrolling area's clip for the focused row's glow
                        .padding(GLOW_ROOM.su),
                ) {
                    Header(state)
                    ActionRow(state)
                    Spacer(Modifier.height(ROW_GAP.su))
                    Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP.su)) {
                        for (row in state.rows) {
                            for (item in row) if (item !in TOP_ACTIONS && item != QuickItem.CLOSE_GAME) ControlRow(state, item)
                        }
                    }
                    Spacer(Modifier.height(ROW_GAP.su))
                    ActionButton(
                        state,
                        QuickItem.CLOSE_GAME,
                        if (state.closeArmed) "Close game?" else "Close game",
                        LumenIcon.CLOSE,
                        Modifier.fillMaxWidth(),
                    )
                    if (state.closeArmed) {
                        // with no hint bar this line is the cue that a second A closes the game: scrolled into view
                        val warning = remember { BringIntoViewRequester() }
                        LaunchedEffect(Unit) {
                            withFrameNanos { }
                            warning.bringIntoView()
                        }
                        LText(
                            "Unsaved progress is lost.",
                            Lumen.typography.bodySmall,
                            Modifier.bringIntoViewRequester(warning).padding(top = 12.su, start = 4.su).testTag(CLOSE_WARNING_TAG),
                            color = colors.warning,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRail(battery: BatteryInfo?, clock: String) {
    val colors = Lumen.colors
    Column(
        Modifier
            .width(RAIL_WIDTH.su)
            .fillMaxHeight()
            .background(colors.inkAt(0.05f), Lumen.shapes.dialog)
            .padding(vertical = 36.su),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (battery != null) {
            BatteryGlyph(battery)
            LText("${battery.levelPercent}%", Lumen.typography.captionStrong.copy(color = colors.ink82), Modifier.padding(top = 8.su))
        }
        Spacer(Modifier.weight(1f))
        LText(clock, Lumen.typography.captionStrong.copy(color = colors.ink82), textAlign = TextAlign.Center)
    }
}

/** A battery drawn at its level (an icon that always looks full would say the wrong thing), green while charging. */
@Composable
private fun BatteryGlyph(battery: BatteryInfo) {
    val colors = Lumen.colors
    val scale = Lumen.scale
    val level = battery.levelPercent.coerceIn(0, 100) / 100f
    val fill = when {
        battery.passthrough -> dev.odinportal.lumen.home.ui.PASSTHROUGH_BLUE
        battery.charging || battery.plugged -> colors.success
        battery.levelPercent <= LOW_BATTERY -> colors.warning
        else -> colors.ink
    }
    Canvas(Modifier.size(20.su, 34.su)) {
        val stroke = scale.px(2.5f)
        val cap = Size(size.width * 0.44f, scale.px(4f))
        drawRoundRect(colors.ink82, Offset((size.width - cap.width) / 2f, 0f), cap, CornerRadius(scale.px(1.5f)))
        val body = Size(size.width - stroke, size.height - cap.height - stroke)
        val top = cap.height + stroke / 2f
        drawRoundRect(colors.ink82, Offset(stroke / 2f, top), body, CornerRadius(scale.px(4f)), style = Stroke(stroke))
        val inset = stroke * 1.6f
        val inner = Size(body.width - inset * 2f + stroke, (body.height - inset * 2f + stroke) * level)
        drawRoundRect(fill, Offset(stroke / 2f + inset - stroke / 2f, top + body.height - inset + stroke / 2f - inner.height), inner, CornerRadius(scale.px(2f)))
    }
}

/** The game's name, how long this session has run and today's total, and a kids' profile's time left today. */
@Composable
private fun Header(state: QuickPanelState) {
    val colors = Lumen.colors
    val type = Lumen.typography
    Column(Modifier.padding(bottom = 22.su)) {
        state.title?.let { LText(it, type.panelTitle, maxLines = 2) }
        state.play?.let { play ->
            LText(play.line, type.bodySmall, Modifier.padding(top = 6.su).testTag(PLAY_TAG), maxLines = 2, color = colors.ink70)
            play.leftLine?.let {
                LText(it, type.captionStrong, Modifier.padding(top = 4.su).testTag(LEFT_TAG), color = if (play.lowOnTime) colors.warning else colors.accentInk)
            }
        }
    }
}

@Composable
private fun ActionRow(state: QuickPanelState) {
    // both as tall as the taller one
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.su)) {
        ActionButton(state, QuickItem.HOME, "Home", LumenIcon.HOME, Modifier.weight(1f).fillMaxHeight())
        ActionButton(state, QuickItem.SCREENSHOT, "Screenshot", LumenIcon.SCREENSHOT, Modifier.weight(1f).fillMaxHeight())
    }
}

/** Keeps [item]'s box in view of the scrolling panel while it has the focus. */
@Composable
private fun Modifier.keptInView(state: QuickPanelState, item: QuickItem): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val focused = state.focused == item
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        // after the frame's layout: on opening, the scrolling area and the row have their sizes only then
        withFrameNanos { }
        requester.bringIntoView()
    }
    return this.bringIntoViewRequester(requester)
}

/** Action fill (DESIGN_SYSTEM §15): glass at rest, the focus colour and glow when focused; Close game armed is the warning. */
@Composable
private fun ActionButton(state: QuickPanelState, item: QuickItem, label: String, icon: LumenIcon, modifier: Modifier) {
    val colors = Lumen.colors
    val focused = state.focused == item
    val progress by animateFloatAsState(if (focused) 1f else 0f, Lumen.motion.focusSpec(), label = "quickAction")
    val accent = if (item == QuickItem.CLOSE_GAME && state.closeArmed) colors.warning else colors.focus
    val ink = lerpColor(colors.ink, colors.onFocus, progress)
    val shape = Lumen.shapes.pill
    val glow = Lumen.scale.dp(LumenFocus.action.glowRadiusSu)
    Row(
        modifier
            // a label too long for half the panel (a larger font size or Text size) takes a second line, not an ellipsis
            .heightIn(min = 64.su)
            .keptInView(state, item)
            .lumenDropShadow(shape, Shadow(radius = glow, color = accent, alpha = LumenFocus.action.glowAlpha)) { progress }
            .background(lerpColor(colors.glass86, accent, progress), shape)
            .border(Lumen.strokes.hairline, colors.ink15.copy(alpha = colors.ink15.alpha * (1f - progress)), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.tap(item) }
            .semantics { selected = focused }
            .testTag(tagOf(item))
            .padding(horizontal = 20.su, vertical = 8.su),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        LumenIconImage(icon, ink, Modifier.size(28.su))
        LText(label, Lumen.typography.bodyStrong, Modifier.padding(start = 10.su), maxLines = 2, color = ink)
    }
}

/** A control row: glass at rest, the focus ring (content ring, DESIGN_SYSTEM §15) when focused. */
@Composable
private fun ControlRow(state: QuickPanelState, item: QuickItem) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val focused = state.focused == item
    val progress by animateFloatAsState(if (focused) 1f else 0f, Lumen.motion.focusSpec(), label = "quickRow")
    val shape = Lumen.shapes.settingsRow
    val glow = Lumen.scale.dp(LumenFocus.action.glowRadiusSu)
    val look = rowLook(state, item)
    val icon = look.icon
    val label = look.label
    val value = look.value
    val level = when (item) {
        QuickItem.BRIGHTNESS -> state.brightness?.takeIf { state.canSetBrightness }?.let { it / 100f }
        QuickItem.VOLUME -> if (state.muted) 0f else state.volumePercent / 100f
        else -> null
    }
    Column(
        Modifier
            .fillMaxWidth()
            .keptInView(state, item)
            .lumenDropShadow(shape, Shadow(radius = glow, color = colors.focus, alpha = LumenFocus.action.glowAlpha * 0.6f)) { progress }
            .background(lerpColor(colors.glass86, colors.glass, progress), shape)
            .border(Lumen.strokes.hairline, colors.ink15.copy(alpha = colors.ink15.alpha * (1f - progress)), shape)
            .border(Lumen.strokes.focusRing, colors.focus.copy(alpha = progress), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.tap(item) }
            .semantics { selected = focused }
            .testTag(tagOf(item))
            .padding(horizontal = 24.su, vertical = 18.su),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LumenIconImage(icon, colors.ink, Modifier.size(30.su))
            LText(label, type.body, Modifier.padding(start = 14.su).weight(1f))
            when {
                look.switchOn != null -> SwitchVisual(look.switchOn, Modifier.padding(start = 12.su))
                value != null -> LText(
                    value,
                    type.bodyStrong,
                    Modifier.padding(start = 12.su).widthIn(max = VALUE_MAX_WIDTH.su),
                    color = if (value == ALLOW) colors.accentInk else colors.ink,
                )
            }
        }
        if (level != null) {
            val fill by animateFloatAsState(level, Lumen.motion.tween(Lumen.motion.micro), label = "quickLevel")
            // touch: the line follows the finger
            Slider(fill, focused, Modifier.padding(top = 16.su).testTag(sliderTagOf(item)).sliderDrag { state.setLevel(item, it) })
        }
        if (look.why != null && focused) {
            LText(look.why, type.bodySmall, Modifier.padding(top = 10.su), maxLines = 3, color = colors.ink70)
        }
    }
}

/** Track 6 su ink25, fill accent ink, knob 22 su that grows when its row is focused (DESIGN_SYSTEM §15 slider). */
@Composable
private fun Slider(fill: Float, focused: Boolean, modifier: Modifier) {
    val colors = Lumen.colors
    val scale = Lumen.scale
    val grow by animateFloatAsState(if (focused) 1.3f else 1f, Lumen.motion.focusSpec(), label = "quickKnob")
    Canvas(modifier.fillMaxWidth().height(26.su)) {
        val knob = scale.px(11f)
        val h = scale.px(6f)
        val y = (size.height - h) / 2f
        val width = size.width - knob * 2f
        drawRoundRect(colors.ink25, Offset(knob, y), Size(width, h), CornerRadius(h / 2f))
        drawRoundRect(colors.accentInk, Offset(knob, y), Size(width * fill.coerceIn(0f, 1f), h), CornerRadius(h / 2f))
        drawCircle(if (focused) colors.focus else colors.ink, radius = knob * grow, center = Offset(knob + width * fill.coerceIn(0f, 1f), size.height / 2f))
    }
}

/** What a control row shows: its icon and name, a value or a switch, and why "Allow" is asked for. */
internal data class RowLook(val icon: LumenIcon, val label: String, val value: String? = null, val switchOn: Boolean? = null, val why: String? = null)

internal fun rowLook(state: QuickPanelState, item: QuickItem): RowLook = when (item) {
    QuickItem.BRIGHTNESS -> if (state.canSetBrightness) {
        RowLook(LumenIcon.BRIGHTNESS, "Brightness", "${state.brightness}%")
    } else {
        RowLook(LumenIcon.BRIGHTNESS, "Brightness", ALLOW, why = WHY_BRIGHTNESS)
    }
    QuickItem.AUTO_BRIGHTNESS -> if (state.canSetBrightness) {
        RowLook(LumenIcon.BRIGHTNESS, "Auto-brightness", switchOn = state.autoBrightness)
    } else {
        RowLook(LumenIcon.BRIGHTNESS, "Auto-brightness", ALLOW, why = WHY_BRIGHTNESS)
    }
    QuickItem.VOLUME -> RowLook(if (state.muted) LumenIcon.MUTED else LumenIcon.SOUND, "Volume", if (state.muted) "Muted" else "${state.volumePercent}%")
    QuickItem.DO_NOT_DISTURB -> if (state.canSetDoNotDisturb) {
        RowLook(LumenIcon.DO_NOT_DISTURB, "Do Not Disturb", switchOn = state.doNotDisturb)
    } else {
        RowLook(LumenIcon.DO_NOT_DISTURB, "Do Not Disturb", ALLOW, why = "Lets Lumen turn Do Not Disturb on and off.")
    }
    QuickItem.WIFI -> when (state.wifi) {
        WifiStatus.CONNECTED -> RowLook(LumenIcon.WIFI, "Wi-Fi", "Connected")
        WifiStatus.ON -> RowLook(LumenIcon.WIFI_OFF, "Wi-Fi", "Not connected")
        else -> RowLook(LumenIcon.WIFI_OFF, "Wi-Fi", "Off")
    }
    QuickItem.BLUETOOTH -> {
        val bluetooth = state.bluetooth
        RowLook(LumenIcon.BLUETOOTH, "Bluetooth", if (bluetooth?.on != true) "Off" else bluetooth.audioDevice ?: "On")
    }
    QuickItem.NOTIFICATIONS -> RowLook(LumenIcon.NOTIFICATIONS, "Notifications")
    QuickItem.PERFORMANCE -> RowLook(LumenIcon.PERFORMANCE, "Performance", state.tuner?.label.orEmpty())
    QuickItem.HOME -> RowLook(LumenIcon.HOME, "Home")
    QuickItem.SCREENSHOT -> RowLook(LumenIcon.SCREENSHOT, "Screenshot")
    QuickItem.CLOSE_GAME -> RowLook(LumenIcon.CLOSE, "Close game")
}

internal fun tagOf(item: QuickItem): String = "quick:${item.name}"

internal fun sliderTagOf(item: QuickItem): String = "quick:slider:${item.name}"

internal const val PANEL_TAG = "quick:panel"
internal const val SCROLL_TAG = "quick:scroll"
internal const val CLOSE_WARNING_TAG = "quick:close-warning"
internal const val PLAY_TAG = "quick:play"
internal const val LEFT_TAG = "quick:left"

private const val ALLOW = "Allow"
private const val WHY_BRIGHTNESS = "Lets Lumen change the screen brightness."

/** Home and Screenshot share the top row; Close game is last, away from them. */
private val TOP_ACTIONS = setOf(QuickItem.HOME, QuickItem.SCREENSHOT)
private const val ROW_GAP = 14f

/** The scrolling area reaches this far past the rows, so the focus glow isn't cut by its edge. */
private const val GLOW_ROOM = 14f

/** A long Bluetooth device name ends in an ellipsis before it pushes the row's name out. */
private const val VALUE_MAX_WIDTH = 240f

/** Docked at the left over the game, full height (DESIGN_SYSTEM su; the 1080-su canvas). */
private const val PANEL_WIDTH = 640f
private const val PANEL_MARGIN = 24f
private const val RAIL_WIDTH = 92f
private const val LOW_BATTERY = 15
