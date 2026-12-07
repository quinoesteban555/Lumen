package dev.odinportal.lumen.home.images

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import dev.odinportal.lumen.core.metadata.ArtProcessor
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Full-colour launcher icons of other apps (GameNative, DroidDeck, Moonlight, Shizuku) as square tiles for the setup
 * cards: an adaptive icon's background full bleed under its foreground, a legacy icon on its own colour (the Apps
 * grid's tile). Rendered once per package and process; an app that isn't installed is not cached, so it shows as soon
 * as it is.
 */
object AppIcons {
    internal const val TILE_PX = 192

    private val cache = ConcurrentHashMap<String, ImageBitmap>()

    fun cached(packageName: String): ImageBitmap? = cache[packageName]

    /** Forgets every icon (tests, which install and remove fake apps in one process). */
    @androidx.annotation.VisibleForTesting
    fun clear() = cache.clear()

    /** The app's icon tile, or null when the app isn't installed or its icon can't be drawn. */
    fun load(context: Context, packageName: String): ImageBitmap? {
        cache[packageName]?.let { return it }
        val icon = try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val tile = runCatching { ArtProcessor.renderAppTile(icon, TILE_PX).asImageBitmap() }.getOrNull() ?: return null
        return cache.putIfAbsent(packageName, tile) ?: tile
    }
}

/**
 * [packageName]'s icon tile (null: none, or not installed), read off the main thread the first time; [refresh] reads it
 * again (the screen came back, an app may have been installed).
 */
@Composable
fun rememberAppIcon(packageName: String?, refresh: Any? = null): State<ImageBitmap?> {
    val context = LocalContext.current.applicationContext
    return produceState(packageName?.let(AppIcons::cached), packageName, refresh) {
        if (packageName == null) {
            value = null
            return@produceState
        }
        // the state outlives a change of package (produceState keeps it): never show the last package's icon
        value = AppIcons.cached(packageName) ?: withContext(Dispatchers.Default) { AppIcons.load(context, packageName) }
    }
}
