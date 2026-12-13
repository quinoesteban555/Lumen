package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.romm.RomMApi
import dev.odinportal.lumen.core.romm.RomMState

/** How far the RomM download is: "Downloading · 42%", or "Unpacking · 80%" once it's unpacked ([RomMState.unpacking]). */
fun rommProgressLabel(state: RomMState): String {
    val percent = (state.progress * 100).toInt().coerceIn(0, 100)
    return "${if (state.unpacking) "Unpacking" else "Downloading"} · $percent%"
}

/** [game]'s download from RomM when it's the one downloading now, else null. */
fun rommDownloadOf(state: RomMState, game: GameEntry): RomMState? {
    val rom = game.launchExtras[RomMApi.EXTRA_ROM_ID]?.toIntOrNull() ?: return null
    return state.takeIf { it.downloading != null && it.downloadingRom == rom }
}
