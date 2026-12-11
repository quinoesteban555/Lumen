package dev.odinportal.lumen.core.library

import java.net.URLDecoder
import java.net.URLEncoder

/** How Lumen hands a ROM to an emulator the player added. */
enum class CustomLaunchStyle(val label: String) {
    /** Android's VIEW of the ROM sent to the app: what most emulators take. */
    OPEN("Open the ROM"),

    /** Yuzu's own launch: Eden (stable or nightly), Citron and the other forks that kept its activity. */
    YUZU("Yuzu-based (Eden, Citron)"),
}

/** An emulator app the player assigned to a system Lumen already has ROMs for; [label] is its name on the device. */
data class CustomEmulator(
    val systemId: String,
    val packageName: String,
    val label: String,
    val style: CustomLaunchStyle = CustomLaunchStyle.OPEN,
) {
    /** How it is started. */
    fun launch(): EmulatorLaunch = when (style) {
        CustomLaunchStyle.OPEN -> EmulatorLaunch.Open(packageName)
        CustomLaunchStyle.YUZU -> EmulatorLaunch.Saf(packageName, YUZU_ACTIVITY, "android.nfc.action.TECH_DISCOVERED")
    }

    /** `system|package|style|label` as a preference string; the label is URL-encoded (package names have no `|`). */
    fun encode(): String = listOf(systemId, packageName, style.name, URLEncoder.encode(label, "UTF-8")).joinToString("|")

    companion object {
        const val YUZU_ACTIVITY = "org.yuzu.yuzu_emu.activities.EmulationActivity"

        private val PACKAGE = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

        /** Whether [packageName] is shaped like an Android package name. */
        fun isPackageName(packageName: String): Boolean = PACKAGE.matches(packageName)

        fun decode(text: String): CustomEmulator? {
            val parts = text.split('|')
            if (parts.size != 4) return null
            val (system, pkg, style, label) = parts
            if (Emulation.system(system) == null || !isPackageName(pkg)) return null
            val chosen = CustomLaunchStyle.entries.firstOrNull { it.name == style } ?: return null
            return CustomEmulator(system, pkg, runCatching { URLDecoder.decode(label, "UTF-8") }.getOrDefault(pkg).ifBlank { pkg }, chosen)
        }
    }
}
