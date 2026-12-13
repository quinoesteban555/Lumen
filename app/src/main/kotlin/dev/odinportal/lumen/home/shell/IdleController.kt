package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.settings.ButtonGuide
import dev.odinportal.lumen.core.settings.IdleScreenAfter
import dev.odinportal.lumen.core.settings.SpotlightSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class IdlePolicy(
    val hintHideMillis: Long = 2_500,
    val calmMillis: Long = 45_000,
    val dimMillis: Long = 120_000,
    val idleScreenMillis: Long = 600_000,
    val idleScreenCapMillis: Long = 20 * 60_000L,
    val orbitStepMillis: Long = 120_000,
)

data class IdleState(
    val hintsVisible: Boolean = true,
    /** Ambient loops (ring spin, glow pulse) allowed; false after the calm threshold. */
    val ambientActive: Boolean = true,
    /** Top bar dims to 60 % after the calm threshold. */
    val chromeDimmed: Boolean = false,
    val screenDimmed: Boolean = false,
    val idleScreen: Boolean = false,
    /** The idle screen ran for its cap; draw plain black. */
    val idleScreenExpired: Boolean = false,
    val orbitStep: Int = 0,
)

/**
 * Input-idle timer for the OLED protections (DESIGN_SYSTEM §10). It sleeps until the next threshold
 * instead of polling, and does no work while paused.
 */
class IdleController(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val policy: IdlePolicy = IdlePolicy(),
) {
    private val mutableState = MutableStateFlow(IdleState())
    val state: StateFlow<IdleState> = mutableState

    private var lastInputAt = clock()

    /** How long since the last input. */
    val quietMillis: Long get() = clock() - lastInputAt
    private var lastOrbitAt = lastInputAt
    private var job: Job? = null
    private var running = false

    // Selene's idle screen (the screensaver) is off (user, 2026-12-05): the device turns its screen off after a minute
    private var idleScreenEnabled = false
    private var idleScreenMillis = policy.idleScreenMillis

    // the button guide: gone [IdlePolicy.hintHideMillis] after the last input, always shown, or never shown
    private var buttonGuide = ButtonGuide.AUTO_HIDE

    /** Settings' Button guide. Takes effect at once, counted from the last input. */
    fun setButtonGuide(guide: ButtonGuide) {
        if (guide == buttonGuide) return
        buttonGuide = guide
        val current = mutableState.value
        val visible = hintsVisibleAfter(clock() - lastInputAt)
        if (visible != current.hintsVisible) mutableState.value = current.copy(hintsVisible = visible)
        if (running) {
            job?.cancel()
            job = scope.launch { runTimer() }
        }
    }

    private fun hintsVisibleAfter(elapsed: Long): Boolean = when (buttonGuide) {
        ButtonGuide.ALWAYS -> true
        ButtonGuide.OFF -> false
        ButtonGuide.AUTO_HIDE -> elapsed < policy.hintHideMillis
    }

    /**
     * Selene's Idle screen setting (`idle`): the idle screen after that long without input, or never. The shipped choice is
     * the policy's time (Selene's 10 minutes). The dim and the other thresholds stay. Takes effect at once, counted from the
     * last input.
     */
    fun setIdleScreenAfter(after: IdleScreenAfter) {
        val enabled = after != IdleScreenAfter.NEVER
        val millis = if (after == SHIPPED_IDLE_SCREEN) policy.idleScreenMillis else after.millis ?: policy.idleScreenMillis
        setIdleScreenMillis(enabled, millis)
    }

    private fun setIdleScreenMillis(enabled: Boolean, after: Long) {
        if (enabled == idleScreenEnabled && after == idleScreenMillis) return
        idleScreenEnabled = enabled
        idleScreenMillis = after
        if (running) {
            job?.cancel()
            job = scope.launch { runTimer() }
        }
    }

    /** Called on every input, including input that only wakes the screen. */
    var onAnyInput: () -> Unit = {}

    fun start() {
        running = true
        onInput()
    }

    /** Stops the timer and turns ambient loops off, since a paused Lumen may still be drawn under an overlay. */
    fun pause() {
        running = false
        job?.cancel()
        job = null
        val current = mutableState.value
        if (current.ambientActive) mutableState.value = current.copy(ambientActive = false)
        hideHintsLater()
    }

    /**
     * Paused but still on screen (another app's overlay or the system shade has the focus, so Lumen is paused yet seen),
     * the button guide still goes [IdlePolicy.hintHideMillis] after the last input: without this one timer it stayed up
     * for good (QA 2026-12-07: "set to 2.5 s, sometimes it doesn't hide").
     */
    private fun hideHintsLater() {
        if (buttonGuide != ButtonGuide.AUTO_HIDE || !mutableState.value.hintsVisible) return
        val wait = policy.hintHideMillis - (clock() - lastInputAt)
        job = scope.launch {
            if (wait > 0) delay(wait)
            if (!running) mutableState.value = mutableState.value.copy(hintsVisible = false)
        }
    }

    /** Records input. Returns true if the screen was dimmed or showing the idle screen (the input only wakes). */
    fun onInput(): Boolean {
        onAnyInput()
        val now = clock()
        lastInputAt = now
        val before = mutableState.value
        val wasAsleep = before.screenDimmed || before.idleScreen
        var orbit = before.orbitStep
        if (now - lastOrbitAt >= policy.orbitStepMillis) {
            orbit += 1
            lastOrbitAt = now
        }
        val awake = IdleState(hintsVisible = buttonGuide != ButtonGuide.OFF, orbitStep = orbit)
        if (before != awake) mutableState.value = awake
        job?.cancel()
        job = if (running) scope.launch { runTimer() } else null
        if (!running) hideHintsLater()
        return wasAsleep
    }

    private suspend fun runTimer() {
        while (true) {
            val elapsed = clock() - lastInputAt
            val next = evaluate(elapsed) ?: return
            delay(next - elapsed)
        }
    }

    /** Applies the state for [elapsed] ms without input; returns the next threshold, or null when none is left. */
    private fun evaluate(elapsed: Long): Long? {
        val current = mutableState.value
        val dimmed = elapsed >= policy.dimMillis
        var orbit = current.orbitStep
        if (dimmed && !current.screenDimmed) {
            orbit += 1
            lastOrbitAt = clock()
        }
        val idleScreen = idleScreenEnabled && elapsed >= idleScreenMillis
        val next = IdleState(
            hintsVisible = hintsVisibleAfter(elapsed),
            ambientActive = elapsed < policy.calmMillis,
            chromeDimmed = elapsed >= policy.calmMillis,
            screenDimmed = dimmed,
            idleScreen = idleScreen,
            idleScreenExpired = idleScreen && elapsed >= idleScreenMillis + policy.idleScreenCapMillis,
            orbitStep = orbit,
        )
        if (next != current) mutableState.value = next
        val thresholds = buildList {
            if (buttonGuide == ButtonGuide.AUTO_HIDE) add(policy.hintHideMillis)
            add(policy.calmMillis)
            add(policy.dimMillis)
            if (idleScreenEnabled) {
                add(idleScreenMillis)
                add(idleScreenMillis + policy.idleScreenCapMillis)
            }
        }
        return thresholds.filter { it > elapsed }.minOrNull()
    }
}

/** The choice that means the policy's own time (Selene's 10 minutes); the idle screen itself is off by default. */
private val SHIPPED_IDLE_SCREEN = IdleScreenAfter.MIN_10
