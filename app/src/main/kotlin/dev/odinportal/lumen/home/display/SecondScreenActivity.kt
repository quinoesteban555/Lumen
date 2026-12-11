package dev.odinportal.lumen.home.display

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.odinportal.lumen.home.LumenApp
import dev.odinportal.lumen.home.theme.Lumen
import dev.odinportal.lumen.home.theme.LumenTheme
import dev.odinportal.lumen.home.theme.su
import dev.odinportal.lumen.home.ui.ArtOrGeneratedCover
import dev.odinportal.lumen.home.ui.GameLogo
import dev.odinportal.lumen.home.ui.LText
import kotlinx.coroutines.launch

/**
 * The second screen ([SecondScreen]): the game's art full screen under a soft dim, its logo or name and its play time.
 * Display only: its window takes neither keys nor touches, so the controller stays with Lumen or the game. It closes
 * when it isn't where [SecondScreen.target] says (the display went, the setting was turned off, Android moved it).
 */
class SecondScreenActivity : ComponentActivity() {
    private var attachedTo: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val graph = LumenApp.graph(this)
        val second = graph.secondScreen
        val displayId = display.displayId
        if (!second.attach(displayId)) {
            finish()
            return
        }
        attachedTo = displayId
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        lifecycleScope.launch { second.target.collect { if (it != displayId) close() } }
        setContent {
            val settings by graph.uiSettings.collectAsStateWithLifecycle()
            val content by second.content.collectAsStateWithLifecycle()
            LumenTheme(settings = settings, reducedMotion = settings.reducedMotion) {
                SecondScreenView(content)
            }
        }
    }

    /**
     * This became the focused activity (its display the focused one), though its window takes no keys: a key now would
     * wait on it until Android called Lumen not responding. Lumen in front takes focus back; behind a game (Android
     * brought this forward on its own) it closes, which hands focus back to the game. It comes back with Lumen.
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity || attachedTo == null) return
        if (!LumenApp.graph(this).secondScreen.onSecondScreenFocused(this)) close()
    }

    /** Android moves a removed display's tasks to the main display: this one never stays there. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (attachedTo != null && display.displayId != attachedTo) close()
    }

    override fun onDestroy() {
        attachedTo?.let { LumenApp.graph(this).secondScreen.detach(it) }
        attachedTo = null
        super.onDestroy()
    }

    private fun close() {
        attachedTo?.let { LumenApp.graph(this).secondScreen.detach(it) }
        attachedTo = null
        if (!isFinishing) finishAndRemoveTask()
    }
}

/** Selene's loading-screen look, still: the art, a radial dim, the logo (or name) and the play time under it. */
@Composable
fun SecondScreenView(content: SecondScreenContent?) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        content ?: return@Box
        val game = content.game
        val scale = Lumen.scale
        ArtOrGeneratedCover(game, content.art, Modifier.fillMaxSize(), decodeWidth = null, decodeHeight = scale.px(scale.viewHeightSu).toInt())
        val dim = remember {
            Brush.radialGradient(0f to Color.Black.copy(alpha = DIM_CENTRE), 1f to Color.Black.copy(alpha = DIM_EDGE))
        }
        Box(Modifier.fillMaxSize().background(dim))
        Column(
            Modifier.align(Alignment.Center).padding(48.su),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.su),
        ) {
            val name = @Composable {
                LText(
                    game.title,
                    Lumen.typography.display,
                    Modifier.widthIn(max = (scale.viewWidthSu * 0.8f).su),
                    maxLines = 3,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
            val logo = game.logoArt
            if (logo != null) {
                GameLogo(
                    logo,
                    Modifier.widthIn(max = (scale.viewWidthSu * 0.7f).su).height((scale.viewHeightSu * 0.4f).su),
                    alignment = Alignment.Center,
                    fallback = name,
                )
            } else {
                name()
            }
            content.playTime?.let { LText(it, Lumen.typography.title, color = Lumen.colors.ink85, maxLines = 1) }
        }
    }
}

private const val DIM_CENTRE = 0.35f
private const val DIM_EDGE = 0.7f
