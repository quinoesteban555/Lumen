package dev.odinportal.lumen.home.screenshots

import android.app.Application
import java.io.File
import org.junit.Assert.assertTrue
import org.robolectric.annotation.Config

/**
 * The always-on form-factor regression checks: the main screens rendered at the two hardest panels and checked by
 * [LayoutAudit]. Nothing runs past the screen's edge or sits flush against it, nothing is cut by its box or squeezed
 * to a few letters, and (where a screen has no layers) no two texts are drawn over each other, the hint bar included.
 * The full matrix is [FormFactorMatrix].
 */
abstract class FormFactorLayoutTest : ScreenshotTest() {
    override val outDir: File get() = File("build/screenshots/formfactor-checks/${panel.label}")

    /** The screens checked here, by test method. */
    protected abstract val checked: Set<String>

    override fun renders(method: String): Boolean = method in checked

    /** Further issue kinds asserted here. */
    protected open val alsoChecked: Set<LayoutAudit.Kind> = emptySet()

    /** The words of render [name] that must be on screen whole. */
    protected open fun keyWords(name: String): List<String> = KEY_WORDS[name].orEmpty()

    /** Whether this render's audit is asserted (false: only written, as in an opt-in sweep's extra screens). */
    protected open val asserted: Boolean get() = true

    override fun audit(name: String, report: LayoutAudit.Report) {
        outDir.mkdirs()
        File(outDir, "$name.audit.txt").writeText(report.format())
        if (!asserted) return
        val kinds = buildSet {
            addAll(listOf(LayoutAudit.Kind.OFF_SCREEN, LayoutAudit.Kind.EDGE, LayoutAudit.Kind.CLIPPED, LayoutAudit.Kind.SQUEEZED))
            addAll(alsoChecked)
            // screens drawn in one layer (no dialog, menu or crossfade over them) also keep their texts apart
            if (name !in LAYERED) add(LayoutAudit.Kind.OVERLAP)
        }
        // (a game's page: the bands below pass under the hint bar veiled, blurred and faded out, until Down brings them up)
        val found = report.issues.filter { it.kind in kinds && !(name in VEILED_UNDER_HINTS && it.kind == LayoutAudit.Kind.OVERLAP && it.withHint) }
        assertTrue("${panel.label} $name:\n${found.joinToString("\n")}", found.isEmpty())
        // the words that went missing on master (squeezed to nothing, cut, or run under a neighbour) are shown whole
        val missing = keyWords(name).filter { it !in report.whole }
        assertTrue("${panel.label} $name: not shown whole: $missing", missing.isEmpty())
    }

    companion object {
        /**
         * Renders whose texts lie over others by design: a menu, dialog or PIN pad over the screen, a crossfade's hidden side, and
         * Activity, whose second row of covers passes under the hint bar (as on the Odin; formfactor.md FF-R1).
         */
        val LAYERED = setOf("spotlight", "spotlight-compat", "start-menu", "media-consent", "notice", "launch-cover", "activity", "pin-pad")

        /** Renders whose lower bands pass under the hint bar veiled by design: their texts may lie under a hint there. */
        val VEILED_UNDER_HINTS = setOf("details", "details-plain", "details-compat")

        /** Per render, words that must be on screen whole. */
        val KEY_WORDS = mapOf(
            "home" to listOf("PLAYTIME", "LAST PLAYED"),
            // a GameNative game GameNative's list rates: the fifth stat whole beside the other four
            "home-compat" to listOf("PLAYTIME", "LAST PLAYED", "RELEASED", "COMPATIBILITY", "Plays well"),
            "spotlight-compat" to listOf("PLAYTIME", "LAST PLAYED", "PLATFORM", "COMPATIBILITY", "Plays well"),
            "details-compat" to listOf("PLAYTIME", "LAST PLAYED", "PLATFORM", "COMPATIBILITY", "Plays well"),
            "settings" to listOf("Recently Changed", "Users and Accounts", "Home Screen"),
            "settings-sound" to listOf("Music volume", "Sound volume", "Interface sounds"),
            "achievements" to listOf("Persona 5 Royal", "62%"),
            "activity" to listOf("GAMES THIS WEEK", "Activity"),
            "game-options" to listOf("Hollow Knight", "Favourite", "Move", "Rename"),
            "steamgriddb-key" to listOf("Open page", "Paste", "Save"),
            "steam-sign-in" to listOf("Sign in with Steam", "Waiting for your phone"),
            "system-status" to listOf("System status"),
            "theme-picker" to listOf("Choose your theme"),
            "pin-pad" to listOf("Cancel", "Delete", "Parental PIN"),
            "quick-panel" to listOf("Home", "Screenshot", "Volume", "Brightness", "Playing for 1h 12m · Today 2h 5m"),
            // scrolled to its end with the focus: the last rows whole above the hints
            "quick-panel-end" to listOf("Notifications", "Performance", "Close game"),
        )
    }
}

/** Retroid Pocket Mini V2, Retroid Pocket Classic, the AYN Thor's lower screen: 3.92" 1240x1080, the narrowest canvas. */
@Config(application = Application::class, qualifiers = "w480dp-h420dp-land-420dpi")
class FormFactorNearSquareLayoutTest : FormFactorLayoutTest() {
    override val panel = Panel.NEAR_SQUARE
    override val checked = setOf(
        "home", "spotlight", "details", "homeCompat", "spotlightCompat", "detailsCompat", "gameOptions", "settings", "settingsSoundSection", "achievements", "achievementsHub",
        "activity", "apps", "steamSignIn", "steamGridDbKey", "themePicker", "systemStatus", "store", "search", "startMenu",
        "onboarding", "mediaConsent", "notice", "launchCover",
    )
}

/** Retroid Pocket 4 Pro class: 4.7" 1334x750, 16:9 at the largest UI scale (the canvas of UI size Large on the Odin). */
@Config(application = Application::class, qualifiers = "w662dp-h378dp-land-326dpi")
class FormFactorSmall169LayoutTest : FormFactorLayoutTest() {
    override val panel = Panel.RP4_PRO
    override val checked = setOf("home", "homeCompat", "activity", "store", "achievements", "settingsSoundSection", "gameOptions", "apps")
}
