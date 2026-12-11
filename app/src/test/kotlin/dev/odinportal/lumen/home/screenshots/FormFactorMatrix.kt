package dev.odinportal.lumen.home.screenshots

import android.app.Application
import java.io.File
import org.robolectric.annotation.Config

/**
 * The screenshot set ([ScreenshotTest]) at other handhelds' panels, each render checked by [LayoutAudit]. Renders and
 * reports go to `app/build/screenshots/formfactor/<panel>/`.
 *
 * Rendering every profile takes a while, so a profile renders only when asked: `LUMEN_FORMFACTOR=all` (or a
 * comma-separated list of [Panel.label]s) in the environment, for example
 * `LUMEN_FORMFACTOR=all ./gradlew :app:testDebugUnitTest --tests '*FormFactor*' --rerun`.
 * The always-on regression checks are in `FormFactorLayoutTest`.
 */
abstract class FormFactorMatrix : ScreenshotTest() {
    override val outDir: File get() = File("build/screenshots/formfactor/${panel.label}")

    override val enabled: Boolean
        get() {
            val asked = System.getenv("LUMEN_FORMFACTOR")?.split(',')?.map { it.trim() }.orEmpty()
            return "all" in asked || panel.label in asked
        }

    override fun audit(name: String, report: LayoutAudit.Report) {
        outDir.mkdirs()
        File(outDir, "$name.audit.txt").writeText(report.format())
    }
}

@Config(application = Application::class, qualifiers = "w844dp-h480dp-land-367dpi")
class FormFactorSixInchTest : FormFactorMatrix() {
    override val panel = Panel.SIX_INCH_1080
}

@Config(application = Application::class, qualifiers = "w774dp-h440dp-land-400dpi")
class FormFactorRp5Test : FormFactorMatrix() {
    override val panel = Panel.RP5
}

@Config(application = Application::class, qualifiers = "w662dp-h378dp-land-326dpi")
class FormFactorRp4ProTest : FormFactorMatrix() {
    override val panel = Panel.RP4_PRO
}

@Config(application = Application::class, qualifiers = "w704dp-h400dp-land-294dpi")
class FormFactor720pTest : FormFactorMatrix() {
    override val panel = Panel.HD_720
}

@Config(application = Application::class, qualifiers = "w480dp-h420dp-land-420dpi")
class FormFactorNearSquareTest : FormFactorMatrix() {
    override val panel = Panel.NEAR_SQUARE
}

@Config(application = Application::class, qualifiers = "w482dp-h364dp-land-432dpi")
class FormFactorFourThreeTest : FormFactorMatrix() {
    override val panel = Panel.FOUR_THREE
}

@Config(application = Application::class, qualifiers = "w518dp-h392dp-land-200dpi")
class FormFactorVgaTest : FormFactorMatrix() {
    override val panel = Panel.VGA_4IN
}

/** The development unit itself, with its renders checked too (the reference the others are compared with). */
@Config(application = Application::class, qualifiers = "w840dp-h480dp-land-369dpi")
class FormFactorReferenceTest : FormFactorMatrix() {
    override val panel = Panel.ODIN_3_PORTAL
}
