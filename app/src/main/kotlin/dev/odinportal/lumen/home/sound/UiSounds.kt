package dev.odinportal.lumen.home.sound

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Selene's interface sounds with the volumes Selene plays them at (`Ui.cs:929-940`, `HomeNav.cs:9115-9145`,
 * `LoginScene.cs:1205`). The files are bundled under `assets/third_party/sounds` (credits in `third_party/CREDITS.txt`).
 */
enum class UiSound(val asset: String, val volume: Float) {
    /** Focus moved, tab changed (Selene's Tick). */
    MOVE("navigation.wav", 0.7f),

    /** A pressed on a control (Selene's Confirm). */
    CONFIRM("activation.wav", 0.85f),

    /** B closed a screen (Selene's Back). */
    BACK("CloseAdditionalView.wav", 0.8f),

    /** Settings, details, the view switch or another panel opened. */
    OPEN_PANEL("OpenPanel.wav", 0.8f),

    /** A card came in (Selene's NotifySound: OpenPanel.wav, softer, when the theme has no Notification.wav). */
    NOTIFY("OpenPanel.wav", 0.55f),

    /** A switch flipped (Selene's Key). */
    KEY("Key.wav", 0.8f),

    /** Something finished (Selene's Chime). */
    SUCCESS("Success.wav", 0.85f),

    /** Cold start. */
    BOOT("Boot.wav", 0.9f),

    /** Something went wrong. */
    ALERT("Alert.wav", 0.85f),

    /** Entering the home from first-run setup (Selene's profile pick). */
    LOGIN_SELECT("LoginSelect.wav", 0.9f),

    /** Play pressed. */
    GAME_STARTING("GameStarting.wav", 0.5f),

    /** The game is in front. */
    GAME_READY("GameReady.wav", 1.0f);

    val assetPath: String get() = "$SOUND_ASSET_DIR/$asset"

    companion object {
        const val SOUND_ASSET_DIR = "third_party/sounds"
    }
}

/** Plays preloaded samples. [volume] is 0..1. */
interface SoundPlayer {
    fun play(sound: UiSound, volume: Float)
    fun release()
}

/**
 * Selene's sound policy over a [SoundPlayer]: the Interface sounds switch, the volume setting, and move ticks
 * limited to one per [MOVE_MIN_INTERVAL_MILLIS] so held D-pad repeat does not machine-gun (`HomeNav.cs:2319`).
 */
class UiSounds(
    private val player: SoundPlayer,
    private val enabled: () -> Boolean,
    private val volumePercent: () -> Int,
    private val clock: () -> Long,
) {
    private var lastMoveAt: Long? = null

    fun play(sound: UiSound) {
        if (!enabled()) return
        val percent = volumePercent().coerceIn(0, 100)
        if (percent == 0) return
        if (sound == UiSound.MOVE) {
            val now = clock()
            val last = lastMoveAt
            if (last != null && now - last < MOVE_MIN_INTERVAL_MILLIS) return
            lastMoveAt = now
        }
        // one press asking twice (a row's Confirm and the screen it opens) is heard once
        val now = clock()
        if (sound != UiSound.MOVE && sound == lastSound && now - lastAt < SAME_SOUND_GAP_MILLIS) return
        lastSound = sound
        lastAt = now
        player.play(sound, sound.volume * percent / 100f)
    }

    private var lastSound: UiSound? = null
    private var lastAt = 0L

    companion object {
        const val MOVE_MIN_INTERVAL_MILLIS = 55L
        const val SAME_SOUND_GAP_MILLIS = 80L
    }
}

/** Plays an interface sound from UI code that has no controller at hand (settings rows). */
val LocalUiSound = staticCompositionLocalOf<(UiSound) -> Unit> { {} }
