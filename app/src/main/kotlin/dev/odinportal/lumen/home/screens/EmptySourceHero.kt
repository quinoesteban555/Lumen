package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import dev.odinportal.lumen.home.shell.lumenFocusable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import dev.odinportal.lumen.home.input.ControllerMap
import dev.odinportal.lumen.home.shell.ScreenFocus
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.ActionPill
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.LocalChrome
import dev.odinportal.lumen.home.ui.lerpColor

/** Selene's `Ui.Rise` as its report result uses it: each part 60 ms after the one before, from 14 below, over 320 ms. */
internal const val HERO_RISE_FIRST = 40
internal const val HERO_RISE_STEP = 60
internal const val HERO_RISE_FROM = 14f
internal const val HERO_RISE_MILLIS = 320

/**
 * An empty tab (or filter) across the whole space between the top bar and the hints. With the Steam code: the sign-in
 * screen's layout (the code at the left, the words at the right). Otherwise Selene's report result (`ReportScreen.Done`):
 * the badge (here the source's logo), the title, a line on how the tab fills up when one is needed, and the fix as an
 * action pill with A in it, centred. Every part rises in (`Ui.Rise`); it comes in again for each tab and filter.
 */
@Composable
fun EmptySourceHero(
    tab: SourceTab,
    action: EmptyAction?,
    focus: ScreenFocus,
    logoPackage: String?,
    modifier: Modifier = Modifier,
) {
    val shown = action ?: EmptyAction("Nothing from ${tab.label}", "", null, null)
    Box(modifier, contentAlignment = Alignment.Center) {
        key(tab, shown.title, shown.panel != null) {
            val panel = shown.panel
            if (panel != null) {
                panel({ SourceBadge(tab, logoPackage, QR_BADGE_SU) }, { HeroActions(shown, focus) })
            } else {
                CentredHero(tab, shown, focus, logoPackage)
            }
        }
    }
}

/** Whether an empty tab offers a fix (a pill to press); only then does its hero carry the source's logo. */
internal fun hasFix(action: EmptyAction): Boolean = action.label != null && action.run != null

@Composable
private fun CentredHero(tab: SourceTab, shown: EmptyAction, focus: ScreenFocus, logoPackage: String?) {
    val colors = Lumen.colors
    val type = Lumen.typography
    var step = 0
    fun delay() = HERO_RISE_FIRST + HERO_RISE_STEP * step++
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // just the words when there's nothing to do about it ("Nothing played yet"): the source's logo only comes with a fix
        // (user, 2026-12-07)
        if (hasFix(shown)) {
            Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { SourceBadge(tab, logoPackage, HERO_BADGE_SU) }
            Spacer(Modifier.height(LumenSpacing.S34.su))
        }
        Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { LText(shown.title, type.screenTitle, textAlign = TextAlign.Center) }
        if (shown.body.isNotEmpty()) {
            Spacer(Modifier.height(LumenSpacing.S10.su))
            Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) {
                LText(
                    shown.body,
                    type.bodyLarge,
                    Modifier.widthIn(max = HERO_BODY_SU.su),
                    maxLines = 2,
                    color = colors.ink70,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (shown.label != null && shown.run != null) {
            if (shown.hasSecondary) Spacer(Modifier.height(LumenSpacing.S40.su))
            Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { HeroActions(shown, focus) }
        }
    }
}

/**
 * An empty tab's hero with a card (the Steam code, a PC): [card] (given its side in su) at the left and, vertically
 * centred beside it, [badge], [title], [lines] (steps or one line), the [status] once there is one, and [actions]. The
 * pair is centred in the space; each part rises in as Selene's report result does (`Ui.Rise`, 60 ms apart).
 */
@Composable
internal fun HeroWithCard(
    modifier: Modifier = Modifier,
    card: @Composable (sizeSu: Float) -> Unit,
    /** null: no logo above the title (the Steam code hero, user 2026-12-06: the code already says what it's for). */
    badge: (@Composable () -> Unit)?,
    title: String,
    lines: @Composable () -> Unit,
    /** The state line, its colour, and whether its dot pulses (still waiting on something). */
    status: Triple<String, Color, Boolean>?,
    actions: @Composable () -> Unit,
    /** False with one action only: the bottom bar's A shows it, so no pills (and no gap for them). */
    hasActions: Boolean = true,
) {
    val type = Lumen.typography
    val fit = signInFit(Lumen.scale, inline = true)
    var step = 0
    fun delay() = HERO_RISE_FIRST + HERO_RISE_STEP * step++
    // the card and its words in one sharp glass panel (user, 2026-12-07: the bare code floated in empty space)
    QrPanel(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(fit.gap.su), verticalAlignment = Alignment.CenterVertically) {
            Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { card(fit.qr) }
            Column(Modifier.widthIn(max = fit.words.su)) {
                if (badge != null) {
                    Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { badge() }
                    Spacer(Modifier.height(LumenSpacing.S22.su))
                }
                Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) {
                    Column {
                        LText(title, type.screenTitle, maxLines = 2)
                        Spacer(Modifier.height(LumenSpacing.S22.su))
                        PanelRule()
                    }
                }
                Spacer(Modifier.height(LumenSpacing.S26.su))
                Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { Column { lines() } }
                if (status != null) {
                    Spacer(Modifier.height(LumenSpacing.S26.su))
                    LiveStatus(status.first, status.second, pulsing = status.third)
                }
                if (hasActions) Spacer(Modifier.height(LumenSpacing.S34.su))
                Rising(delay(), HERO_RISE_FROM, HERO_RISE_MILLIS) { actions() }
            }
        }
    }
}

/** Selene's result badge (96 round, ink 14 %, the glyph about half as wide): the source's own logo in it. */
@Composable
private fun SourceBadge(tab: SourceTab, logoPackage: String?, sizeSu: Float) {
    val colors = Lumen.colors
    Box(
        Modifier
            .size(sizeSu.su)
            .background(colors.inkAt(BADGE_FILL), Lumen.shapes.circle)
            .border(Lumen.strokes.hairline, colors.ink15, Lumen.shapes.circle),
        contentAlignment = Alignment.Center,
    ) {
        SourceLogoGlyph(tab, logoPackage, colors.ink, sizeSu * BADGE_GLYPH)
    }
}

/** The fix (and a second one beside it), the main one with A in it as Selene's main action pill has. */
@Composable
private fun HeroActions(shown: EmptyAction, focus: ScreenFocus) {
    val label = shown.label ?: return
    val run = shown.run ?: return
    // one action: the bottom bar's A says it already, so no pill in the middle (user, 2026-12-06); an unseen spot keeps
    // the focus (and so A and its hint) where the pill was
    if (!shown.hasSecondary) {
        Box(Modifier.size(1.su).lumenFocusable(focus, HomeKeys.EMPTY_ACTION, run))
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(LumenSpacing.S14.su), verticalAlignment = Alignment.CenterVertically) {
        val focused = focus.focusedKey == HomeKeys.EMPTY_ACTION
        val progress by animateFloatAsState(if (focused) 1f else 0f, Lumen.motion.focusSpec(), label = "emptyActionKey")
        ActionPill(label, focus, HomeKeys.EMPTY_ACTION, run, leading = { ink -> ConfirmDisc(ink, progress) })
        val secondaryLabel = shown.secondaryLabel
        val secondaryRun = shown.secondaryRun
        if (secondaryLabel != null && secondaryRun != null) {
            ActionPill(secondaryLabel, focus, HomeKeys.EMPTY_SECONDARY, secondaryRun)
        }
    }
}

/** A in Selene's 26-su disc: the pill's ink as the disc, the letter dark at rest and in the focus colour when focused. */
@Composable
internal fun ConfirmDisc(disc: Color, focused: Float) {
    val colors = Lumen.colors
    val letter = ControllerMap.confirmButton(LocalChrome.current.swapConfirmBack).letter
    Box(Modifier.size(26.su).background(disc, Lumen.shapes.circle), contentAlignment = Alignment.Center) {
        // the letter's own box trimmed to its glyph height, so it sits in the middle of the disc (user, 2026-12-06: sat low)
        LText(letter, Lumen.typography.keyLetter.merge(CENTRED_LETTER), color = lerpColor(colors.scrim, colors.focus, focused))
    }
}

/** The centred hero's badge is Selene's 96 at 1.75 (it stands alone in the space); beside a card it is smaller. */
private const val HERO_BADGE_SU = 168f
private const val QR_BADGE_SU = 72f
private const val BADGE_FILL = 0.14f
private const val BADGE_GLYPH = 52f / 96f
private const val HERO_BODY_SU = 900f

/** Test tag of the PC card beside the Moonlight tab's words. */
internal const val PC_HERO_CARD_TAG = "empty:pc"

/**
 * The PC beside the Moonlight tab's words, in the place the Steam code has on the GameNative tab: a monitor on an accent
 * tile once a PC is known ([lit]), its [name] (null: none found yet) and a [detail] line in [tone].
 */
@Composable
internal fun PcHeroCard(sizeSu: Float, name: String?, detail: String, tone: Color, lit: Boolean) {
    val colors = Lumen.colors
    val shapes = Lumen.shapes
    val tileShape = Lumen.shapes.iconTile
    Box(
        Modifier
            .size(sizeSu.su)
            .background(colors.glass86, shapes.dialog)
            .border(Lumen.strokes.hairline, colors.ink15, shapes.dialog)
            .testTag(PC_HERO_CARD_TAG)
            .padding(LumenSpacing.S22.su),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(PC_TILE_SU.su)
                    .background(
                        if (lit) {
                            androidx.compose.ui.graphics.Brush.verticalGradient(listOf(colors.accent.copy(alpha = 0.62f), colors.accent.copy(alpha = 0.34f)))
                        } else {
                            androidx.compose.ui.graphics.SolidColor(colors.ink10)
                        },
                        tileShape,
                    )
                    .border(Lumen.strokes.hairline, if (lit) colors.accentLight.copy(alpha = 0.35f) else colors.ink15, tileShape),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.foundation.Canvas(Modifier.size((PC_TILE_SU * 0.52f).su)) {
                    drawSetupIcon(SetupIcon.PC, if (lit) colors.ink else colors.ink60)
                }
            }
            Spacer(Modifier.height(LumenSpacing.S18.su))
            LText(name ?: "Looking for PCs…", Lumen.typography.bodyStrong, maxLines = 1, color = if (name != null) colors.ink else colors.ink70, textAlign = TextAlign.Center)
            if (detail.isNotEmpty()) {
                Spacer(Modifier.height(LumenSpacing.S6.su))
                LText(detail, Lumen.typography.label, maxLines = 1, color = tone, textAlign = TextAlign.Center)
            }
        }
    }
}


private const val PC_TILE_SU = 96f

private val CENTRED_LETTER = androidx.compose.ui.text.TextStyle(
    lineHeight = androidx.compose.ui.unit.TextUnit(1f, androidx.compose.ui.unit.TextUnitType.Em),
    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
        androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
    ),
)
