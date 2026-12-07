package dev.odinportal.lumen.home.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import dev.odinportal.lumen.home.ui.LText
import dev.odinportal.lumen.home.ui.SeleneLoadingMark
import dev.odinportal.lumen.home.update.plainNotes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val ASKING = 0
private const val DOWNLOADING = 1
private const val HANDED_OVER = 2
private const val FAILED = 3

/**
 * Selene's UpdateScreen: the new version, its notes, and one press to install it. Lumen downloads the APK from GitHub and
 * hands it to Android, which asks to confirm and installs it only if it's signed like this Lumen.
 */
@Composable
fun UpdateScreen(controller: ShellController, entry: BackStackEntry) {
    val updates = controller.deps.updates ?: return
    val installer = controller.deps.updateInstaller ?: return
    val release by updates.available.collectAsStateWithLifecycle()
    val shown = release ?: return
    var state by remember { mutableIntStateOf(ASKING) }
    var progress by remember { mutableFloatStateOf(0f) }
    var status by remember { mutableStateOf("Settings, favourites and your theme stay as they are.") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val notesScroll = rememberScrollState()
    val refusal by installer.refusal.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(refusal) {
        val reason = refusal ?: return@LaunchedEffect
        if (state == HANDED_OVER) {
            state = FAILED
            status = reason
        }
    }

    fun start() {
        val url = shown.apkUrl
        if (url == null) {
            state = FAILED
            status = "This release has no app to download. Get it from GitHub instead."
            return
        }
        state = DOWNLOADING
        progress = 0f
        status = "Downloading…"
        job = scope.launch {
            try {
                val apk = installer.download(url, shown.version) { progress = it }
                progress = 1f
                if (installer.install(apk)) {
                    state = HANDED_OVER
                    status = "Android asks you to confirm. Lumen starts again once it's in."
                } else {
                    state = FAILED
                    status = "Android didn't take the update. Allow Lumen to install apps, then try again."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = FAILED
                status = "The download didn't finish (${e.message ?: "no connection"}). Try again in a moment."
            }
        }
    }

    ScreenInput(controller, entry) { action, _ ->
        when (action) {
            InputAction.CONFIRM -> if (state == ASKING || state == FAILED) {
                controller.sounds.play(UiSound.CONFIRM)
                start()
            }
            InputAction.BACK -> {
                job?.cancel()
                return@ScreenInput false
            }
            InputAction.UP, InputAction.DOWN -> scope.launch {
                notesScroll.animateScrollTo(notesScroll.value + if (action == InputAction.DOWN) 160 else -160)
            }
            else -> return@ScreenInput false
        }
        true
    }
    ScreenHints(
        controller,
        entry,
        when (state) {
            ASKING -> HintSet(left = listOf(Hint(InputAction.BACK, "Later")), right = listOf(Hint(InputAction.CONFIRM, "Update now")))
            DOWNLOADING -> HintSet(left = listOf(Hint(InputAction.BACK, "Cancel")), right = emptyList())
            HANDED_OVER -> HintSet(left = listOf(Hint(InputAction.BACK, "Close")), right = emptyList())
            else -> HintSet(left = listOf(Hint(InputAction.BACK, "Close")), right = listOf(Hint(InputAction.CONFIRM, "Try again")))
        },
    )

    val colors = Lumen.colors
    val type = Lumen.typography
    val scale = Lumen.scale
    val k = scale.seleneFit
    val barAlpha by animateFloatAsState(if (state == DOWNLOADING || state == HANDED_OVER) 1f else 0f, tween(200), label = "updateBar")
    val fill by animateFloatAsState(progress, tween(220, easing = LumenEasing.CubicOut), label = "updateFill")
    Box(Modifier.fillMaxSize().background(colors.scrimAt(0.94f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width((900f * k).su), horizontalAlignment = Alignment.CenterHorizontally) {
            SeleneLoadingMark(colors.ink, Modifier.size((84f * k).su))
            LText("Lumen ${shown.version}", type.title.copy(fontSize = scale.sp(48f * k), fontWeight = FontWeight.SemiBold), Modifier.padding(top = (18f * k).su))
            LText(
                "You have ${controller.deps.versionName}.",
                type.bodyLarge.copy(fontSize = scale.sp(21f * k)),
                Modifier.padding(top = (8f * k).su),
                color = colors.ink70,
            )
            Box(
                Modifier.padding(top = (30f * k).su).fillMaxWidth().heightIn(max = (540f * k).su)
                    .background(colors.glassAt(0.86f), Lumen.shapes.dialog)
                    .padding(horizontal = (28f * k).su, vertical = (22f * k).su),
            ) {
                Column(Modifier.verticalScroll(notesScroll)) {
                    LText(
                        plainNotes(shown.notes),
                        type.body.copy(fontSize = scale.sp(17f * k), lineHeight = scale.sp(26f * k)),
                        maxLines = Int.MAX_VALUE,
                        color = colors.ink85,
                    )
                }
            }
            LText(status, type.label.copy(fontSize = scale.sp(19f * k)), Modifier.padding(top = (26f * k).su), maxLines = 2, color = colors.ink75, textAlign = TextAlign.Center)
            Box(
                Modifier.padding(top = (18f * k).su).width((620f * k).su).graphicsLayer { alpha = barAlpha }
                    .background(colors.inkAt(0.15f), Lumen.shapes.chip),
            ) {
                Box(Modifier.width((620f * k * fill).su).padding(vertical = (3f * k).su).background(colors.focus, Lumen.shapes.chip))
            }
        }
    }
}
