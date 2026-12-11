package dev.odinportal.lumen.core.library

data class DiscoveredGame(
    val id: String,
    val title: String,
    val packageName: String,
    val componentClass: String?,
    val source: GameSource,
    val artwork: GameArtwork = GameArtwork(),
    val launchExtras: Map<String, String> = emptyMap(),
    val installState: InstallState = InstallState.INSTALLED,
)

interface LibrarySource {
    val source: GameSource

    /** The app that provides this source's games, or null when the games are apps themselves. */
    val providerPackage: String?

    suspend fun discover(): List<DiscoveredGame>

    /** What the last [discover] found wrong with the folder the player chose, said to them; null when nothing. */
    val folderProblem: String? get() = null
}

object GameIds {
    fun android(packageName: String) = "android:$packageName"
    fun gameNative(gameSource: String, appId: Int) = "gamenative:$gameSource:$appId"
    fun moonlight(hostUuid: String, appId: String) = "moonlight:$hostUuid:$appId"
    fun droidDeck(gameSource: String, appId: String) = "droiddeck:$gameSource:$appId"
    fun rom(system: String, documentId: String) = "rom:$system:$documentId"
    fun shortcut(packageName: String, shortcutId: String) = "shortcut:$packageName:$shortcutId"
}
