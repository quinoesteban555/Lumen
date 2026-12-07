package dev.odinportal.lumen.home.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.odinportal.lumen.home.ui.modalFade
import dev.odinportal.lumen.home.ui.modalPanel
import dev.odinportal.lumen.home.ui.rememberModalState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.Destination
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.KidsRules
import dev.odinportal.lumen.home.shell.Profile
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.shell.tapOutside
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenSpacing
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.LumenIcon
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.ui.lumenGlassPanel
import kotlin.math.roundToInt

/** One row of the profile menu: its mark, its name, what A does. */
class ProfileMenuItem(
    val key: String,
    val label: String,
    val icon: LumenIcon,
    val run: () -> Unit,
)

/**
 * The menu under the signed-in profile's avatar in the top bar, as the PS5's (user, 2026-12-06): the profile's name on
 * top, then Profile, Trophies, Switch user and Log out on frosted glass (no Online status: the user, 2026-12-06).
 *
 * - Profile opens the signed-in profile's steps (none for a kids' profile, which can't open them).
 * - Trophies opens the achievements hub (called Trophies in this menu only, as the user asked).
 * - Switch user opens Who's playing?, where B comes back.
 * - Log out leaves the profile as at start: Who's playing? without Back, so someone has to sign in (a kids' profile
 *   signing someone else in asks for the parent's PIN there). Nothing is deleted.
 *
 * Up / Down move, A opens, B (or Up from the first row) closes.
 */
@Stable
class ProfileMenu(private val controller: ShellController) {
    var open by mutableStateOf(false)
        private set
    var index by mutableIntStateOf(0)
        private set
    var openedAt by mutableIntStateOf(0)
        private set

    /** The avatar's bounds in the root, in px: the panel hangs under it. */
    var anchor by mutableStateOf(Rect.Zero)

    val profile: Profile? get() = controller.profiles.active

    fun items(): List<ProfileMenuItem> {
        val profile = profile ?: return emptyList()
        val kids = profile.kids
        return buildList {
            val edit = Destination.ProfileEdit(profile.id)
            if (KidsRules.allows(edit, kids)) add(ProfileMenuItem(ITEM_PROFILE, "Profile", LumenIcon.PERSON) { go(edit) })
            if (KidsRules.allows(Destination.AchievementsHub, kids)) {
                add(ProfileMenuItem(ITEM_TROPHIES, "Trophies", LumenIcon.ACHIEVEMENTS) { go(Destination.AchievementsHub) })
            }
            add(ProfileMenuItem(ITEM_SWITCH, "Switch user", LumenIcon.SWITCH_USER) { go(Destination.Who()) })
            add(ProfileMenuItem(ITEM_LOG_OUT, "Log out", LumenIcon.LOG_OUT) { go(Destination.Who(atStart = true)) })
        }
    }

    private fun go(destination: Destination) {
        close()
        // the screen it opens plays its own sound
        controller.navigate(destination)
    }

    fun show() {
        if (profile == null) return
        index = 0
        open = true
        openedAt++
        controller.sounds.play(UiSound.OPEN_PANEL)
    }

    fun close() {
        open = false
    }

    /** Input while the menu is up; it takes every press. */
    fun handle(action: InputAction): Boolean {
        val items = items()
        when (action) {
            InputAction.BACK, InputAction.MENU -> {
                controller.sounds.play(UiSound.BACK)
                close()
            }
            InputAction.UP -> if (index > 0) {
                index--
                controller.sounds.play(UiSound.MOVE)
            } else {
                // up out of the first row: back to the avatar
                controller.sounds.play(UiSound.BACK)
                close()
            }
            InputAction.DOWN -> if (index < items.size - 1) {
                index++
                controller.sounds.play(UiSound.MOVE)
            }
            InputAction.CONFIRM -> items.getOrNull(index)?.run?.invoke()
            else -> Unit
        }
        return true
    }

    /** A tap on a row: chosen and opened at once. */
    fun tapItem(i: Int) {
        val item = items().getOrNull(i) ?: return
        index = i
        item.run()
    }

    fun hints(): HintSet = HintSet(
        left = listOf(Hint(InputAction.BACK, "Close")),
        right = listOf(Hint(InputAction.CONFIRM, "Select")),
    )

    companion object {
        const val ITEM_PROFILE = "profile"
        const val ITEM_TROPHIES = "trophies"
        const val ITEM_SWITCH = "switch"
        const val ITEM_LOG_OUT = "logout"
    }
}

internal fun profileMenuItemTag(key: String) = "profileMenu:$key"
internal const val PROFILE_MENU_TAG = "profileMenu"

/** The profile menu, opened from the menu's profile item (top right, under the top bar): the PS5's, on translucent glass, the profile's name on top. */
@Composable
fun ProfileMenuOverlay(menu: ProfileMenu) {
    // [ModalMotion], as every modal: fades in as the panel rises, fades out in place
    val modal = rememberModalState(menu.open)
    if (!modal.visible) return
    val profile = menu.profile ?: return
    val items = menu.items()
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .modalFade(modal)
            // a tap on the shade is B: the menu closes
            .then(if (menu.open) Modifier.tapOutside() else Modifier)
            .background(colors.scrimAt(0.35f)),
    ) {
        key(menu.openedAt) {
            Column(
                Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        val margin = scale.px(LumenSpacing.CHROME_MARGIN).roundToInt()
                        val anchor = menu.anchor
                        val gap = scale.px(10f).roundToInt()
                        // right edge under the avatar's right edge (or the chrome margin before it is placed)
                        val right = if (anchor == Rect.Zero) constraints.maxWidth - margin else (anchor.right - origin.x).roundToInt()
                        val top = if (anchor == Rect.Zero) scale.px(LumenSpacing.TOP_BAR_HEIGHT).roundToInt() else (anchor.bottom - origin.y).roundToInt() + gap
                        val x = (right - placeable.width).coerceIn(0, (constraints.maxWidth - placeable.width).coerceAtLeast(0))
                        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, top) }
                    }
                    .modalPanel(modal)
                    .testTag(PROFILE_MENU_TAG)
                    // taps on the panel stay on it (the shade around closes it)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .lumenGlassPanel(Lumen.shapes.dialog)
                    .padding(8.su)
                    .widthIn(min = MENU_MIN_WIDTH_SU.su)
                    .width(IntrinsicSize.Max),
            ) {
                // the PS5's header: the profile's name, small, over the rows
                LText(
                    profile.name,
                    type.label.copy(fontSize = scale.sp(15f), fontWeight = FontWeight.SemiBold),
                    Modifier.padding(start = 16.su, end = 16.su, top = 10.su, bottom = 10.su),
                    color = colors.inkAt(0.7f),
                    maxLines = 1,
                )
                items.forEachIndexed { i, item ->
                    val on = menu.open && i == menu.index
                    // thin lines between the rows, as the PS5's; none beside the focused row's fill
                    val besideFocus = menu.open && (i == menu.index || i - 1 == menu.index)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.su)
                            .height(scale.strokeDp(1f))
                            .background(if (besideFocus) Color.Transparent else colors.inkAt(DIVIDER_ALPHA)),
                    )
                    ProfileMenuRow(item, on, Modifier.pointerInput(i) { detectTapGestures { menu.tapItem(i) } })
                }
            }
        }
    }
}

/** A row: the mark and the name; the focused one filled with the focus colour. */
@Composable
private fun ProfileMenuRow(item: ProfileMenuItem, on: Boolean, modifier: Modifier) {
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val ink = if (on) colors.onFocus else colors.ink
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(profileMenuItemTag(item.key))
            .then(modifier)
            .background(if (on) colors.focus else Color.Transparent, Lumen.shapes.settingsRow)
            .padding(start = 16.su, end = 20.su, top = 13.su, bottom = 13.su),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LumenIconImage(item.icon, ink, Modifier.size(26.su))
        LText(
            item.label,
            type.label.copy(fontSize = scale.sp(18f)),
            Modifier.padding(start = 18.su),
            color = ink,
            maxLines = 1,
        )
    }
}

private const val MENU_MIN_WIDTH_SU = 340f
private const val DIVIDER_ALPHA = 0.12f
