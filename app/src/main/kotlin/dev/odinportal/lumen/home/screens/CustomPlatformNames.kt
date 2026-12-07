package dev.odinportal.lumen.home.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.odinportal.lumen.home.shell.GameCollection

/**
 * Each game's platform of the player's own ([dev.odinportal.lumen.home.shell.ShellController.platforms]) by game id, for
 * the Platform stats; kept by the controller, read in composition so a stat follows a change.
 */
object CustomPlatformNames {
    var byGame: Map<String, GameCollection> by mutableStateOf(emptyMap())
}
