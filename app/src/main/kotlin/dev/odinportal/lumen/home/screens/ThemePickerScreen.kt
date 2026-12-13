package dev.odinportal.lumen.home.screens

import dev.odinportal.lumen.home.shell.LocalInputDispatch
import dev.odinportal.lumen.home.shell.swipeSteps
import dev.odinportal.lumen.home.shell.tapToFocus
import androidx.compose.ui.platform.testTag
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.odinportal.lumen.core.settings.HomeBackground
import dev.odinportal.lumen.home.ui.LumenIconImage
import dev.odinportal.lumen.home.theme.LumenBrushes
import dev.odinportal.lumen.home.input.InputAction
import dev.odinportal.lumen.home.shell.BackStackEntry
import dev.odinportal.lumen.home.shell.Hint
import dev.odinportal.lumen.home.shell.HintSet
import dev.odinportal.lumen.home.shell.ShellController
import dev.odinportal.lumen.home.sound.UiSound
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenEasing
import dev.odinportal.lumen.home.theme.LumenPalette
import dev.odinportal.lumen.home.theme.SelenePalettes
import dev.odinportal.lumen.home.theme.SeleneSwatches
import dev.odinportal.lumen.home.theme.SeleneWallpapers
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.ArtImage
import dev.odinportal.lumen.home.ui.BACKDROP_STILL_MODEL
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.LumenTabs
import dev.odinportal.lumen.home.ui.SeleneTile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dev.odinportal.lumen.home.theme.LumenShapes

/**
 * Selene's look picker (`ProfileSteps` ThemeStep then BackgroundStep), from the menu's Theme and Settings > Theme.
 *
 * Theme: every theme as a swatch tile (its wallpaper under its background colour, "Aa" in its text colour, its accent),
 * five to a row, beside a preview of the home in the focused theme (120 ms after the focus settles), its colours and its
 * name. A applies it and goes on to the background.
 *
 * Background: the theme's own wallpaper first, then the theme's other wallpapers, then every other theme's, three to a
 * row; the real background behind follows the focus (450 ms after it settles). X chooses whether the home shows game art
 * or the background only. A saves; B goes back a step. Leaving without saving puts the look back as it was (Y's Shuffle my
 * wallpapers, as in Selene, is set at once and takes effect at the next start).
 */
@Composable
fun ThemePickerScreen(controller: ShellController, entry: BackStackEntry, profileId: String? = null) {
    val settings by controller.deps.uiSettings.collectAsStateWithLifecycle()
    val original = remember { controller.deps.uiSettings.value }
    // someone else's profile: their look is picked here and kept with them; the screen shows it while picking
    // (someone new is "other" too: they're only created when this step saves)
    val other = remember { controller.profiles.profile(profileId)?.takeIf { it.id != controller.profiles.active?.id } }
    val creating = other?.id == dev.odinportal.lumen.home.shell.ProfileManager.DRAFT_ID
    val startTheme = other?.themeId ?: original.themeId
    val startWallpaper = if (other != null) other.wallpaper else original.wallpaper
    val startShow = other?.homeBackground ?: original.homeBackground
    var saved by remember { mutableStateOf(false) }
    var step by remember { mutableIntStateOf(0) }
    val palettes = SelenePalettes.all
    var theme by remember { mutableIntStateOf(palettes.indexOfFirst { it.id == startTheme }.coerceAtLeast(0)) }
    var previewTheme by remember { mutableIntStateOf(theme) }
    LaunchedEffect(theme) {
        delay(THEME_SETTLE_MILLIS)
        previewTheme = theme
    }
    val themeId = palettes[theme].id
    val ownFolder by controller.deps.ownWallpapers.folder.collectAsStateWithLifecycle()
    val own by produceState(emptyList<String>(), ownFolder) { value = controller.deps.ownWallpapers.pictures() }
    val choices = remember(themeId, own) { wallpaperChoices(themeId, own) }
    // the focused background by its path, so the list growing (your own pictures arriving, another folder) keeps it
    var wallPath by remember(themeId) { mutableStateOf(startWallpaper.takeIf { startTheme == themeId }) }
    val wall = choices.indexOfFirst { it.path == wallPath }.coerceAtLeast(0)
    var show by remember { mutableStateOf(startShow) }
    LaunchedEffect(step, wall, choices) {
        if (step != 1) return@LaunchedEffect
        delay(BACKGROUND_SETTLE_MILLIS)
        controller.backdropPreview = ShellBackdropPreview(SeleneWallpapers.resolve(themeId, choices.getOrNull(wall)?.path))
    }
    DisposableEffect(Unit) {
        onDispose {
            controller.backdropPreview = null
            if (!saved) controller.updateSettings { it.copy(themeId = original.themeId, wallpaper = original.wallpaper, homeBackground = original.homeBackground) }
        }
    }

    ScreenInput(controller, entry) { action, _ ->
        when (step) {
            0 -> when (action) {
                InputAction.LEFT, InputAction.RIGHT, InputAction.UP, InputAction.DOWN -> {
                    gridMove(theme, palettes.size, THEME_COLUMNS, action)?.let {
                        theme = it
                        controller.sounds.play(UiSound.MOVE)
                    }
                }
                InputAction.CONFIRM -> {
                    controller.sounds.play(UiSound.CONFIRM)
                    controller.updateSettings { it.copy(themeId = palettes[theme].id) }
                    step = 1
                }
                else -> return@ScreenInput action != InputAction.BACK
            }
            else -> when (action) {
                InputAction.LEFT, InputAction.RIGHT, InputAction.UP, InputAction.DOWN -> {
                    gridMove(wall, choices.size, WALL_COLUMNS, action)?.let {
                        wallPath = choices[it].path
                        controller.sounds.play(UiSound.MOVE)
                    }
                }
                InputAction.INFO -> {
                    show = if (show == HomeBackground.GAME_ART) HomeBackground.BACKGROUND_ONLY else HomeBackground.GAME_ART
                    controller.sounds.play(UiSound.MOVE)
                }
                // Selene's Y here: takes effect at the next start, the background picked here stays for now
                InputAction.ALT -> {
                    controller.updateSettings { it.copy(shuffleWallpapers = !it.shuffleWallpapers) }
                    controller.sounds.play(UiSound.MOVE)
                }
                InputAction.OPTIONS -> controller.pickWallpapersFolder()
                InputAction.CONFIRM -> {
                    controller.sounds.play(UiSound.CONFIRM)
                    saved = true
                    val chosen = choices.getOrNull(wall)?.path
                    if (creating) {
                        // Selene's "Create profile": saved now, signed in, and their look put in place
                        controller.updateSettings { it.copy(themeId = original.themeId, wallpaper = original.wallpaper, homeBackground = original.homeBackground) }
                        controller.deps.scope.launch { controller.profiles.createFromDraft(themeId, chosen, show, original.themeId, original.wallpaper, original.homeBackground) }
                        controller.navigator.popToRoot()
                        return@ScreenInput true
                    }
                    if (other != null) {
                        controller.profiles.setLook(other.id, themeId, chosen, show)
                        controller.updateSettings { it.copy(themeId = original.themeId, wallpaper = original.wallpaper, homeBackground = original.homeBackground) }
                    } else {
                        controller.updateSettings { it.copy(themeId = themeId, wallpaper = chosen, homeBackground = show) }
                    }
                    // saved from the menu's Theme: home again, in its Spotlight or Collection (user, 2026-12-05); from the
                    // profile steps: back to where they were opened
                    if (profileId == null) controller.navigator.popToRoot() else controller.leaveProfileSteps()
                }
                InputAction.BACK -> {
                    controller.sounds.play(UiSound.BACK)
                    controller.backdropPreview = null
                    step = 0
                }
                else -> return@ScreenInput false
            }
        }
        true
    }
    ScreenHints(
        controller,
        entry,
        if (step == 0) {
            HintSet(left = listOf(Hint(InputAction.BACK, "Back")), right = listOf(Hint(InputAction.CONFIRM, "Next")))
        } else {
            HintSet(
                left = listOf(Hint(InputAction.BACK, "Back"), Hint(InputAction.INFO, "Show"), Hint(InputAction.ALT, "Shuffle"), Hint(InputAction.OPTIONS, "Your folder")),
                right = listOf(Hint(InputAction.CONFIRM, if (creating) "Create profile" else "Save")),
            )
        },
    )

    val scale = Lumen.scale
    val k = scale.seleneFit
    Box(Modifier.fillMaxSize()) {
    AnimatedContent(
        targetState = step,
        transitionSpec = {
            val forward = targetState > initialState
            (slideInHorizontally(tween(300, easing = LumenEasing.CubicOut)) { (if (forward) 1 else -1) * scale.px(70f).toInt() } + fadeIn(tween(300))) togetherWith
                (slideOutHorizontally(tween(220, easing = LumenEasing.CubicOut)) { (if (forward) -1 else 1) * scale.px(70f).toInt() } + fadeOut(tween(220)))
        },
        label = "lookStep",
    ) { shown ->
        // the sample home shows the cards this Spotlight row shows and the clock as Look > 24-hour clock has it
        val context = androidx.compose.ui.platform.LocalContext.current
        val kids = controller.profiles.activeKids != null
        val sample = SampleLook(
            cards = SpotlightCard.entries.filter {
                (it != SpotlightCard.STORE || (controller.deps.store != null && !kids)) &&
                    (it != SpotlightCard.NEWS || (controller.deps.news != null && !kids)) && it.shownBy(settings.spotlight)
            },
            clock = dev.odinportal.lumen.home.shell.clockFormat(context, settings.clock24Hour)
                .format(java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 16); set(java.util.Calendar.MINUTE, 20) }.time),
        )
        androidx.compose.runtime.CompositionLocalProvider(LocalSampleLook provides sample) {
            Box(Modifier.fillMaxSize()) {
                if (shown == 0) {
                    ThemeStep(palettes, theme, palettes[previewTheme], startWallpaper.takeIf { palettes[previewTheme].id == startTheme }, show, k) { theme = it }
                } else {
                    BackgroundStep(palettes[theme], choices, wall, show, settings.shuffleWallpapers, ownFolder, k) { wallPath = choices[it].path }
                }
            }
        }
    }
    // the step dots in the profile steps (not from the menu's Theme, as in Selene)
    if (profileId != null) ProfileStepDots(2 + step, Modifier.align(Alignment.BottomCenter))
    }
}

/** What the background follows while the picker previews it (null in it: the theme's video). */
data class ShellBackdropPreview(val wallpaper: String?)

/** One background choice: null [path] is the theme's own (Selene's "Theme's own"). */
private class WallpaperChoice(val path: String?, val group: String)

private fun wallpaperChoices(themeId: String, own: List<String>): List<WallpaperChoice> = buildList {
    val name = SelenePalettes.byId(themeId).name
    add(WallpaperChoice(null, "Theme"))
    add(WallpaperChoice(SeleneWallpapers.SYSTEM, "Android"))
    SeleneWallpapers.forTheme(themeId).drop(1).forEach { add(WallpaperChoice(it, name)) }
    SeleneWallpapers.groups.filter { it != themeId }.forEach { other ->
        val group = SelenePalettes.byId(other).name
        SeleneWallpapers.forTheme(other).forEach { add(WallpaperChoice(it, group)) }
    }
    own.forEach { add(WallpaperChoice(it, "Your wallpapers")) }
}

/** Selene's `Ui.GridMove`: edges stop; Down from a row above a short last row lands on the last item. */
private fun gridMove(index: Int, count: Int, columns: Int, action: InputAction): Int? {
    val next = when (action) {
        InputAction.LEFT -> if (index % columns == 0) null else index - 1
        InputAction.RIGHT -> if (index % columns == columns - 1 || index + 1 >= count) null else index + 1
        InputAction.UP -> (index - columns).takeIf { it >= 0 }
        InputAction.DOWN -> when {
            index + columns < count -> index + columns
            index / columns < (count - 1) / columns -> count - 1
            else -> null
        }
        else -> null
    }
    return next?.takeIf { it in 0 until count }
}

internal const val THEME_SWATCH_TAG = "theme:swatch"

@Composable
internal fun StepHeader(title: String, k: Float) {
    LText(title, Lumen.typography.title.copy(fontSize = Lumen.scale.sp(44f * k)))
}

@Composable
private fun ThemeStep(palettes: List<LumenPalette>, focused: Int, preview: LumenPalette, previewWallpaper: String?, show: HomeBackground, stepK: Float, onTap: (Int) -> Unit) {
    val k = pickerK(THEME_COLUMNS * SWATCH_PITCH + 60f, stepK)
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    Column(Modifier.fillMaxSize().padding(top = (110f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
        Column {
            StepHeader("Choose your theme", k)
            Row(Modifier.padding(top = (60f * k).su)) {
                Column(Modifier.width((THEME_COLUMNS * SWATCH_PITCH * k).su)) {
                    palettes.chunked(THEME_COLUMNS).forEachIndexed { r, row ->
                        Row {
                            row.forEachIndexed { c, palette ->
                                val i = r * THEME_COLUMNS + c
                                // touch: the first tap picks a theme (it previews), the next is A (Next)
                                Box(Modifier.testTag("$THEME_SWATCH_TAG:$i").tapToFocus(i == focused, onFocus = { onTap(i) })) { ThemeSwatch(palette, i == focused, k) }
                            }
                        }
                    }
                }
                Column(Modifier.padding(start = (60f * k).su)) {
                    LText("PREVIEW", type.microCaps.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.SemiBold), color = colors.inkAt(0.55f))
                    LookPreview(preview, SeleneWallpapers.resolve(preview.id, previewWallpaper), show == HomeBackground.GAME_ART, previewWidth(760f, THEME_COLUMNS * SWATCH_PITCH + 60f, k), Modifier.padding(top = (10f * k).su))
                    key(preview.id) {
                        Row(Modifier.padding(top = (18f * k).su), horizontalArrangement = Arrangement.spacedBy((8f * k).su)) {
                            SeleneSwatches.of(preview.id).forEachIndexed { i, swatch ->
                                Rising(delayMillis = i * 25, fromSu = 8f * k, millis = 200) {
                                    Box(
                                        Modifier.size((46f * k).su, (26f * k).su)
                                            .background(swatch, Lumen.shapes.chip)
                                            .border(scale.strokeDp(1f), colors.inkAt(0.25f), Lumen.shapes.chip),
                                    )
                                }
                            }
                        }
                    }
                    LText(
                        preview.name + if (preview.light) "  ·  light" else "",
                        type.headline.copy(fontSize = scale.sp(26f * k)),
                        Modifier.padding(top = (14f * k).su),
                    )
                }
            }
        }
    }
}

/** Selene's theme swatch, larger for the handheld (user, 2026-12-05): 170 × 98, radius 16, its wallpaper, "Aa" and the accent dot. */
@Composable
private fun ThemeSwatch(palette: LumenPalette, focused: Boolean, k: Float) {
    val type = Lumen.typography
    val scale = Lumen.scale
    val swatches = SeleneSwatches.of(palette.id)
    val background = swatches.first()
    val text = swatches.getOrElse(2) { Color.White }
    Column(Modifier.padding(start = (9f * k).su, end = (9f * k).su, top = (6f * k).su, bottom = (8f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
        SeleneTile(170f * k, 98f * k, 16f * k, focused, gapSu = 5f * k, focusScale = 1.08f) {
            Box(Modifier.fillMaxSize().background(background).border(scale.strokeDp(1f), Color.White.copy(alpha = 0x40 / 255f), Lumen.shapes.tileClip)) {
                SeleneWallpapers.defaultFor(palette.id)?.let { ArtImage(SeleneWallpapers.model(it), Modifier.fillMaxSize(), decodeWidth = 400, decodeHeight = 232) }
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to background.copy(alpha = 0xE6 / 255f), 0.55f to background.copy(alpha = 0x55 / 255f), 1f to background.copy(alpha = 0f))))
                Row(Modifier.fillMaxSize().padding(horizontal = (16f * k).su, vertical = (12f * k).su), verticalAlignment = Alignment.CenterVertically) {
                    LText("Aa", type.headline.copy(fontSize = scale.sp(28f * k)), Modifier.weight(1f), color = text)
                    Box(
                        Modifier.size((24f * k).su)
                            .background(palette.colors.accent, CircleShape)
                            .border(scale.strokeDp(1f), Color.Black.copy(alpha = 0x66 / 255f), CircleShape),
                    )
                }
            }
        }
        LText(
            palette.name,
            type.label.copy(fontSize = scale.sp(17f * k)),
            Modifier.padding(top = (8f * k).su).widthIn(max = (180f * k).su),
            color = Lumen.colors.inkAt(0.75f),
            maxLines = 1,
        )
    }
}

@Composable
private fun BackgroundStep(palette: LumenPalette, choices: List<WallpaperChoice>, focused: Int, show: HomeBackground, shuffle: Boolean, ownFolder: String?, stepK: Float, onTap: (Int) -> Unit) {
    val k = pickerK(WALL_COLUMNS * 226f + 40f, stepK)
    val dispatch = LocalInputDispatch.current
    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    Column(Modifier.fillMaxSize().padding(top = (110f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
        Column {
            StepHeader("Choose your background", k)
            Row(Modifier.padding(top = (40f * k).su)) {
                Column(Modifier.width((WALL_COLUMNS * 226f * k).su)) {
                    val group = choices.getOrNull(focused)?.group.orEmpty()
                    LText(group.uppercase(), type.microCaps.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.SemiBold), Modifier.padding(start = (11f * k).su), color = colors.inkAt(0.55f))
                    WallpaperGrid(palette, choices, focused, k, onTap)
                }
                Column(Modifier.padding(start = (40f * k).su)) {
                    LText("PREVIEW", type.microCaps.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.SemiBold), color = colors.inkAt(0.55f))
                    LookPreview(palette, SeleneWallpapers.resolve(palette.id, choices.getOrNull(focused)?.path), show == HomeBackground.GAME_ART, previewWidth(700f, WALL_COLUMNS * 226f + 40f, k), Modifier.padding(top = (10f * k).su))
                    Row(Modifier.padding(top = (22f * k).su), verticalAlignment = Alignment.CenterVertically) {
                        LText("SHOW", type.microCaps.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.SemiBold), Modifier.width((LOOK_TITLE_W * k).su), color = colors.inkAt(0.55f))
                        LumenTabs(listOf("Game art", "Background only"), if (show == HomeBackground.GAME_ART) 0 else 1, onTap = { if (it != (if (show == HomeBackground.GAME_ART) 0 else 1)) dispatch(InputAction.INFO) })
                    }
                    Row(Modifier.padding(top = (8f * k).su), verticalAlignment = Alignment.CenterVertically) {
                        LText("SHUFFLE MY WALLPAPERS", type.microCaps.copy(fontSize = scale.sp(13f * k), fontWeight = FontWeight.SemiBold), Modifier.width((LOOK_TITLE_W * k).su), color = colors.inkAt(0.55f))
                        LumenTabs(listOf("Off", "On"), if (shuffle) 1 else 0, onTap = { if ((it == 1) != shuffle) dispatch(InputAction.ALT) })
                    }
                    // where your own pictures come from (Selene: "Your own pictures go in Selene's Wallpapers folder.")
                    val ownNote = if (ownFolder == null) "Your own pictures: choose their folder with View." else "Your own pictures come from ${treeFolderLabel(ownFolder)}."
                    LText(ownNote, type.bodySmall.copy(fontSize = scale.sp(14f * k)), Modifier.padding(start = (6f * k).su, top = (10f * k).su), color = colors.inkAt(0.55f))
                }
            }
        }
    }
}

/** Selene's ScrollingGrid: three across, rows 142 tall in a 560 window that glides (220 ms) to keep the focus in view. */
@Composable
private fun WallpaperGrid(palette: LumenPalette, choices: List<WallpaperChoice>, focused: Int, k: Float, onTap: (Int) -> Unit) {
    val scale = Lumen.scale
    val dispatch = LocalInputDispatch.current
    val rowH = 142f * k
    val windowH = 560f * k
    val visibleRows = (windowH / rowH).toInt()
    val focusedRow = focused / WALL_COLUMNS
    val rows = (choices.size + WALL_COLUMNS - 1) / WALL_COLUMNS
    val firstRow = (focusedRow - visibleRows / 2).coerceIn(0, (rows - visibleRows).coerceAtLeast(0))
    val shift = remember { Animatable(firstRow.toFloat()) }
    LaunchedEffect(firstRow) { shift.animateTo(firstRow.toFloat(), tween(220, easing = LumenEasing.CubicOut)) }
    val topFade = scale.px(if (firstRow > 0) 140f * k else 0f)
    val bottomFade = scale.px(150f * k)
    Box(
        Modifier
            .width((WALL_COLUMNS * 226f * k).su)
            .height(windowH.su)
            .swipeSteps(horizontal = false, stepPx = scale.px(rowH)) { dispatch(if (it > 0) InputAction.DOWN else InputAction.UP) }
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val h = size.height
                drawRect(
                    Brush.verticalGradient(
                        0f to (if (topFade > 0f) Color.Transparent else Color.Black),
                        (topFade / h).coerceIn(0f, 0.5f) to Color.Black,
                        ((h - bottomFade) / h).coerceIn(0.5f, 1f) to Color.Black,
                        1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        choices.forEachIndexed { i, choice ->
            val r = i / WALL_COLUMNS
            if (r < firstRow - 1 || r > firstRow + visibleRows + 1) return@forEachIndexed
            val c = i % WALL_COLUMNS
            Box(
                Modifier
                    .offset(x = (c * 226f * k).su)
                    .graphicsLayer { translationY = (r - shift.value) * rowH * scale.pxPerSu }
                    .padding(start = (11f * k).su, end = (11f * k).su, top = (13f * k).su, bottom = (14f * k).su)
                    .tapToFocus(i == focused, onFocus = { onTap(i) }),
            ) {
                SeleneTile(204f * k, 115f * k, 12f * k, i == focused, gapSu = 5f * k, focusScale = 1.06f) {
                    val path = choice.path ?: SeleneWallpapers.defaultFor(palette.id)
                    if (SeleneWallpapers.isSystem(choice.path)) {
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2B3A55), Color(0xFF10151F)))))
                        LText(
                            "Android wallpaper",
                            Lumen.typography.label.copy(fontSize = scale.sp(15f * k)),
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0x99 / 255f)).padding(vertical = (5f * k).su),
                            color = Color.White,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    } else {
                        ArtImage(if (path != null) SeleneWallpapers.model(path) else BACKDROP_STILL_MODEL, Modifier.fillMaxSize(), decodeWidth = 320, decodeHeight = 180)
                    }
                    if (choice.path == null) {
                        LText(
                            "Theme's own",
                            Lumen.typography.label.copy(fontSize = scale.sp(15f * k)),
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0x99 / 255f)).padding(vertical = (5f * k).su),
                            color = Color.White,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

/** What the sample home copies from the player's own: the Spotlight cards it leads with and the clock's format. */
private data class SampleLook(val cards: List<SpotlightCard>, val clock: String)

private val LocalSampleLook = androidx.compose.runtime.staticCompositionLocalOf {
    SampleLook(listOf(SpotlightCard.CAPTURES, SpotlightCard.ACTIVITY, SpotlightCard.STORE), "4:20 PM")
}

/**
 * Selene's `Preview` / `SampleHome`: Clair Obscur: Expedition 33 on a home drawn in [palette] at 1920 × 1080, scaled into a
 * 16:9 box [widthSu] wide: the background, the game's art when [art], Selene's three shades, the tabs and the clock, the
 * row (the player's Spotlight cards, the game picked and glowing, more covers), its logo with Play and Details, and the hints. A new look
 * fades in over 160 ms.
 */
@Composable
private fun LookPreview(palette: LumenPalette, wallpaper: String?, art: Boolean, widthSu: Float, modifier: Modifier = Modifier) {
    val outer = Lumen.colors
    val scale = Lumen.scale
    val shape = Lumen.shapes.dialog
    Box(
        modifier
            .size(widthSu.su, (widthSu * 9f / 16f).su)
            .clip(shape)
            .background(outer.glassAt(0.7f))
            .border(scale.strokeDp(1f), outer.inkAt(0.25f), shape),
    ) {
        androidx.compose.animation.Crossfade(Triple(palette, wallpaper, art), animationSpec = tween(160), label = "lookPreview") { (p, w, a) ->
            SampleHome(p, w, a)
        }
    }
}

@Composable
private fun SampleHome(palette: LumenPalette, wallpaper: String?, art: Boolean) {
    val colors = palette.colors
    val brushes = remember(colors) { LumenBrushes(colors, false) }
    val display = Lumen.typography.title.fontFamily
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(brushes.backdropBase).background(brushes.backdrop)) {
        val unit = maxWidth.value / 1920f
        fun v(x: Float) = (x * unit).dp
        fun sp(x: Float) = with(density) { (x * unit).dp.toSp() }
        fun text(size: Float, alpha: Float = 1f, color: Color = colors.ink, weight: FontWeight = FontWeight.Normal) =
            androidx.compose.ui.text.TextStyle(fontFamily = display, fontSize = sp(size), color = color.copy(alpha = color.alpha * alpha), fontWeight = weight)
        val scrim = colors.scrim
        when {
            SeleneWallpapers.isSystem(wallpaper) -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2B3A55), Color(0xFF10151F)))))
            wallpaper != null -> ArtImage(SeleneWallpapers.model(wallpaper), Modifier.fillMaxSize(), decodeWidth = 960, decodeHeight = 540)
            palette.id == "selene" -> ArtImage(BACKDROP_STILL_MODEL, Modifier.fillMaxSize(), decodeWidth = 960, decodeHeight = 540)
        }
        if (art) ArtImage(sample("expedition33-hero.jpg"), Modifier.fillMaxSize(), decodeWidth = 960, decodeHeight = 540)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to scrim.copy(alpha = 0.8f), 0.5f to scrim.copy(alpha = 0.45f), 1f to scrim.copy(alpha = 0.1f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to scrim.copy(alpha = 0.75f), 0.26f to scrim.copy(alpha = 0f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to scrim.copy(alpha = 0f), 1f to scrim.copy(alpha = 0.8f))))

        // the top bar: the tabs (the first one picked, underlined as in Lumen) and the clock
        Row(Modifier.align(Alignment.TopCenter).padding(top = v(34f))) {
            listOf("All games", "Installed", "Recently played", "Favourites").forEachIndexed { i, name ->
                Column(Modifier.padding(horizontal = v(24f)), horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.foundation.text.BasicText(name, style = text(21f, if (i == 0) 1f else 0.6f, weight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal))
                    if (i == 0) Box(Modifier.padding(top = v(8f)).size(v(64f), v(4f)).background(colors.focus, RoundedCornerShape(v(2f))))
                }
            }
        }
        val look = LocalSampleLook.current
        androidx.compose.foundation.text.BasicText(look.clock, Modifier.align(Alignment.TopEnd).padding(top = v(36f), end = v(70f)), style = text(32f))

        // the row: the Spotlight cards, then games, the sample game picked (bigger, its ring glowing)
        Row(Modifier.padding(start = v(80f), top = v(140f)), verticalAlignment = Alignment.Top) {
            look.cards.forEach { card ->
                Box(
                    Modifier.padding(end = v(18f)).size(v(160f))
                        .background(colors.glassAt(0.72f), RoundedCornerShape(v(14f)))
                        .border(v(1f), colors.inkAt(0.12f), RoundedCornerShape(v(14f))),
                    contentAlignment = Alignment.Center,
                ) {
                    LumenIconImage(card.icon, colors.inkAt(0.9f), Modifier.size(v(76f)))
                }
            }
            Box(
                Modifier.padding(end = v(18f)).size(v(220f))
                    .dropShadowGlow(colors.focus, v(30f))
                    .clip(RoundedCornerShape(v(LumenShapes.SHARP_SU)))
                    .border(v(4f), colors.focus, RoundedCornerShape(v(LumenShapes.SHARP_SU))),
            ) {
                ArtImage(sample("expedition33-cover.jpg"), Modifier.fillMaxSize(), decodeWidth = 300, decodeHeight = 450, alignment = Alignment.TopCenter)
            }
            SAMPLE_COVERS.forEach { cover ->
                Box(
                    Modifier.padding(end = v(18f)).size(v(160f)).clip(RoundedCornerShape(v(LumenShapes.SHARP_SU)))
                        .border(v(1f), colors.inkAt(0.12f), RoundedCornerShape(v(LumenShapes.SHARP_SU))),
                ) {
                    ArtImage(sample(cover), Modifier.fillMaxSize(), decodeWidth = 220, decodeHeight = 330, alignment = Alignment.TopCenter)
                }
            }
        }

        // the picked game: its logo, Play / Details, a line about it
        Column(Modifier.padding(start = v(80f), top = v(430f))) {
            ArtImage(sample("expedition33-logo.png"), Modifier.size(v(620f), v(230f)), decodeWidth = 620, decodeHeight = 230, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
            Row(Modifier.padding(top = v(34f))) {
                Box(Modifier.background(colors.focus, RoundedCornerShape(v(LumenShapes.SHARP_SU))).padding(start = v(54f), end = v(54f), top = v(12f), bottom = v(14f))) {
                    androidx.compose.foundation.text.BasicText("Play", style = text(24f, color = colors.onFocus, weight = FontWeight.SemiBold))
                }
                Box(
                    Modifier.padding(start = v(16f)).background(colors.glassAt(0.72f), RoundedCornerShape(v(LumenShapes.SHARP_SU)))
                        .border(v(1f), colors.inkAt(0.22f), RoundedCornerShape(v(LumenShapes.SHARP_SU)))
                        .padding(start = v(44f), end = v(44f), top = v(12f), bottom = v(14f)),
                ) {
                    androidx.compose.foundation.text.BasicText("Details", style = text(24f))
                }
            }
            androidx.compose.foundation.text.BasicText("Playtime 45 h   ·   Last played Today", Modifier.padding(start = v(4f), top = v(26f)), style = text(22f, 0.85f))
        }

        // the hints along the bottom
        @Composable
        fun hint(glyph: String, label: String) {
            Row(Modifier.padding(end = v(30f)), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(v(34f)).background(colors.inkAt(0.9f), CircleShape), contentAlignment = Alignment.Center) {
                    androidx.compose.foundation.text.BasicText(glyph, style = text(16f, color = colors.scrim, weight = FontWeight.Bold))
                }
                androidx.compose.foundation.text.BasicText(label, Modifier.padding(start = v(12f)), style = text(22f))
            }
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = v(80f), bottom = v(44f))) {
            hint("☰", "Collection")
            hint("≡", "Menu")
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(end = v(40f), bottom = v(44f))) {
            hint("X", "Details")
            hint("A", "Play")
        }
    }
}

/** The picked tile's glow (Selene's DropShadowEffect in the focus colour, blur 30, opacity 0.9). */
private fun Modifier.dropShadowGlow(color: Color, radius: androidx.compose.ui.unit.Dp): Modifier = drawBehind {
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            this.color = color.copy(alpha = 0.9f).toArgb()
            setShadowLayer(radius.toPx(), 0f, 0f, color.copy(alpha = 0.9f).toArgb())
        }
        val r = size.minDimension * 14f / 220f
        canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
    }
}

private fun sample(file: String) = "file:///android_asset/third_party/sample/$file"

private val SAMPLE_COVERS = listOf("cover-1145350.jpg", "cover-1030300.jpg", "cover-1086940.jpg", "cover-1245620.jpg", "cover-1091500.jpg")

private const val THEME_COLUMNS = 5
/** One swatch and its gaps, across. */
private const val SWATCH_PITCH = 190f

/**
 * The step's scale: [k], or less on a panel too narrow (4:3, near-square) for the grid ([besideSelene] wide, with the
 * gap) and at least [PREVIEW_MIN] of preview beside it, so the swatches shrink a little rather than push the preview off.
 * On the device it is [k].
 */
@Composable
private fun pickerK(besideSelene: Float, k: Float): Float {
    val scale = Lumen.scale
    val room = scale.viewWidthSu - 2 * scale.byWidth(PICKER_MARGIN_NARROW_SU, PICKER_MARGIN_SU)
    return minOf(k, room / (besideSelene + PREVIEW_MIN))
}

/**
 * The preview's width: Selene's [selene] (scaled by [k]), or what's left beside the grid ([besideSelene] wide, with the
 * gap) on a narrower panel, so the preview never runs off the side. On the device it is Selene's.
 */
@Composable
private fun previewWidth(selene: Float, besideSelene: Float, k: Float): Float {
    val scale = Lumen.scale
    val room = scale.viewWidthSu - 2 * scale.byWidth(PICKER_MARGIN_NARROW_SU, PICKER_MARGIN_SU) - besideSelene * k
    return minOf(selene * k, room)
}

private const val PICKER_MARGIN_SU = 48f
private const val PICKER_MARGIN_NARROW_SU = 32f
private const val PREVIEW_MIN = 400f
private const val WALL_COLUMNS = 3
private const val THEME_SETTLE_MILLIS = 120L
private const val BACKGROUND_SETTLE_MILLIS = 450L

// Selene's `TitleWidth(176)`, a little wider for Lumen's caps
private const val LOOK_TITLE_W = 210f
