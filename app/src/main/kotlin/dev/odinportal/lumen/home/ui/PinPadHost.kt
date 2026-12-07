package dev.odinportal.lumen.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.text.style.TextAlign
import dev.odinportal.lumen.home.shell.ParentalPin
import dev.odinportal.lumen.home.shell.PinPad
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.su

internal const val PIN_PAD_TAG = "pin:pad"
internal fun pinKeyTag(index: Int) = "pin:key:$index"

/** One sentence for a forgotten PIN: the only way round it removes everything the PIN protects. */
internal const val PIN_FORGOT_HELP =
    "Forgot the PIN? Clearing Lumen's storage in Android Settings > Apps removes it, with Lumen's profiles and settings."

/**
 * The parent's PIN pad over the whole shell: what it is for, four dots, a line for a wrong entry, and the 3 by 4 keys
 * (D-pad and A, or a tap). Entering it shows how to get past a forgotten one. Comes and goes with [ModalMotion].
 */
@Composable
fun PinPadHost(pad: PinPad?, onKey: (Int) -> Unit) {
    val modal = rememberModalState(pad != null)
    // the last pad stays drawn while it fades out
    val last = remember { mutableStateOf<PinPad?>(null) }
    if (pad != null) last.value = pad
    if (!modal.visible) return
    val shown = pad ?: last.value ?: return
    PinPadView(shown, modal, open = pad != null, onKey)
}

@Composable
private fun PinPadView(pad: PinPad, modal: ModalState, open: Boolean, onKey: (Int) -> Unit) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val k = Lumen.scale.seleneFit
    val keySize = pinKeySize(k)
    Box(
        Modifier
            .fillMaxSize()
            .modalFade(modal)
            .background(colors.scrimAt(0.94f))
            .pointerInput(pad) { detectTapGestures { } }
            .then(if (open) Modifier.testTag(PIN_PAD_TAG) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.modalPanel(modal), horizontalAlignment = Alignment.CenterHorizontally) {
            LText(pad.title, type.headline.copy(fontSize = Lumen.scale.sp(34f * k)))
            Spacer(Modifier.height((8f * k).su))
            LText(pad.prompt, type.body, color = colors.ink75)
            Spacer(Modifier.height((22f * k).su))
            Row(horizontalArrangement = Arrangement.spacedBy((18f * k).su)) {
                repeat(ParentalPin.LENGTH) { i ->
                    val filled = i < pad.entered.length
                    Box(
                        Modifier
                            .size((18f * k).su)
                            .background(if (filled) colors.ink else Color.Transparent, Lumen.shapes.circle)
                            .border(Lumen.strokes.focusBorder, colors.ink70, Lumen.shapes.circle),
                    )
                }
            }
            Spacer(Modifier.height((14f * k).su))
            // the line keeps its height so the keys don't move when it shows
            LText(pad.error ?: " ", type.label, color = colors.warning)
            Spacer(Modifier.height((14f * k).su))
            Column(verticalArrangement = Arrangement.spacedBy((14f * k).su)) {
                PinPad.KEYS.chunked(PinPad.COLUMNS).forEachIndexed { row, keys ->
                    Row(horizontalArrangement = Arrangement.spacedBy((18f * k).su)) {
                        keys.forEachIndexed { column, key ->
                            val index = row * PinPad.COLUMNS + column
                            PinKey(key, focused = pad.focused == index, size = keySize, modifier = Modifier.testTag(pinKeyTag(index))) { if (modal.entering) onKey(index) }
                        }
                    }
                }
            }
            if (pad.mode == PinPad.Mode.VERIFY) {
                Spacer(Modifier.height((26f * k).su))
                LText(
                    PIN_FORGOT_HELP,
                    type.caption.copy(textAlign = TextAlign.Center),
                    Modifier.width((560f * k).su).padding(horizontal = (8f * k).su),
                    maxLines = 3,
                )
            }
        }
    }
}

/**
 * One size for every key: Selene's 112 x 72 (on its 1080-px canvas, [k]), grown where that is too small for the labels
 * ("Cancel" and "Delete", a digit's line) at the text size in use: Android's font size and Lumen's Text size enlarge the
 * letters but not that canvas, and a small panel shrinks the canvas but not the letters.
 */
@Composable
private fun pinKeySize(k: Float): DpSize {
    val measurer = rememberTextMeasurer()
    val type = Lumen.typography
    val density = LocalDensity.current
    val wordPx = PinPad.KEYS.filter { it.length > 1 }.maxOfOrNull { measurer.measure(it, type.label, maxLines = 1).size.width } ?: 0
    val digitPx = measurer.measure("0", type.panelTitle, maxLines = 1).size.height
    val scale = Lumen.scale
    return with(density) {
        DpSize(
            maxOf((112f * k).su, (wordPx + scale.px(2 * PIN_KEY_PAD_X_SU)).toDp()),
            maxOf((72f * k).su, (digitPx + scale.px(2 * PIN_KEY_PAD_Y_SU)).toDp()),
        )
    }
}

private const val PIN_KEY_PAD_X_SU = 8f
private const val PIN_KEY_PAD_Y_SU = 6f

@Composable
private fun PinKey(key: String, focused: Boolean, size: DpSize, modifier: Modifier, onTap: () -> Unit) {
    val colors = Lumen.colors
    val digit = key.length == 1
    Box(
        modifier
            .size(size)
            .background(buttonFill(colors, if (focused) 1f else 0f), Lumen.shapes.pill)
            .pointerInput(onTap) { detectTapGestures { onTap() } },
        contentAlignment = Alignment.Center,
    ) {
        LText(
            key,
            if (digit) Lumen.typography.panelTitle else Lumen.typography.label,
            color = buttonText(colors, if (focused) 1f else 0f),
        )
    }
}
