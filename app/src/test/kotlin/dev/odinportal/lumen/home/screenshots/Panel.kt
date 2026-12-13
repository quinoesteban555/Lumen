package dev.odinportal.lumen.home.screenshots

import kotlin.math.hypot

/**
 * A handheld's panel as rendered by the screenshot harness: its landscape size in px, its diagonal and the density
 * Robolectric runs at ([qualifierDpi] / 160, set by the test class's `@Config(qualifiers)`). [ppi] is the panel's
 * real pixel density, from which the physical text sizes in [LayoutAudit] are worked out.
 */
data class Panel(
    val label: String,
    val widthPx: Int,
    val heightPx: Int,
    val diagonalInches: Float,
    val qualifierDpi: Int,
) {
    val density: Float get() = qualifierDpi / 160f
    val ppi: Float get() = hypot(widthPx.toFloat(), heightPx.toFloat()) / diagonalInches
    val heightInches: Float get() = heightPx / ppi

    companion object {
        /** The development unit: 1920x1080, `ro.sf.lcd_density=369`, real dpi about 319 x 321 (HARDWARE.md §2.3). */
        val ODIN_3_PORTAL = Panel("odin3portal", 1920, 1080, 6.88f, 369)
        /** AYN Odin 3 / Odin 2 / Thor top screen class: 6" 1920x1080. */
        val SIX_INCH_1080 = Panel("6in-1080p", 1920, 1080, 6.0f, 367)
        /** Retroid Pocket 5 class: 5.5" 1920x1080. */
        val RP5 = Panel("rp5-5.5in-1080p", 1920, 1080, 5.5f, 400)
        /** Retroid Pocket 4 Pro class: 4.7" 1334x750 (16:9). */
        val RP4_PRO = Panel("rp4pro-4.7in-750p", 1334, 750, 4.7f, 326)
        /** AYN Odin 2 Mini / generic 720p class: 5" 1280x720. */
        val HD_720 = Panel("5in-720p", 1280, 720, 5.0f, 294)
        /** Retroid Pocket Mini V2, Retroid Pocket Classic and the Thor's bottom screen class: 3.92" 1240x1080. */
        val NEAR_SQUARE = Panel("3.92in-1240x1080", 1240, 1080, 3.92f, 420)
        /** Retroid Pocket Mini (first model) class: 3.7" 1280x960 (4:3). */
        val FOUR_THREE = Panel("3.7in-1280x960", 1280, 960, 3.7f, 432)
        /** A low-resolution 4" 4:3 handheld (Anbernic RG405M class): 640x480. */
        val VGA_4IN = Panel("4in-640x480", 640, 480, 4.0f, 200)

        // The README's tested sizes (ScreenSweep): window sizes at the densities such devices report.
        /** A 720p handheld at 320 dpi (Retroid Pocket 4 Pro / Odin Lite class): 4.6" 1280x720. */
        val SWEEP_720P = Panel("1280x720", 1280, 720, 4.59f, 320)
        /** The 1080p reference at 400 dpi (Retroid Pocket 5 class; the device renders are ScreenshotTest's own). */
        val SWEEP_1080P = Panel("1920x1080", 1920, 1080, 5.5f, 400)
        /** A 4:3 handheld at 320 dpi: 5" 1280x960. */
        val SWEEP_4_3 = Panel("1280x960", 1280, 960, 5.0f, 320)
        /** A 20:9 phone in landscape at 400 dpi: 6.6" 2400x1080. */
        val SWEEP_20_9 = Panel("2400x1080", 2400, 1080, 6.58f, 400)
        /** A 16:10 handheld at 320 dpi: 7" 1920x1200. */
        val SWEEP_16_10 = Panel("1920x1200", 1920, 1200, 7.07f, 320)
        /** The 720p handheld with Android's font size at 130 % (the class's `@Config(fontScale)`). */
        val SWEEP_720P_FONT = Panel("1280x720-font1.3", 1280, 720, 4.59f, 320)
    }
}
