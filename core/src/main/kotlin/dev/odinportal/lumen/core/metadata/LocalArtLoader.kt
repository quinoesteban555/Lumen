package dev.odinportal.lumen.core.metadata

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import dev.odinportal.lumen.core.db.GameEntity
import dev.odinportal.lumen.core.library.GameSource

/** Art a source already provides on the device. [isCover] is a portrait picture usable as the cover itself. */
class LocalArt(val bitmap: Bitmap, val isCover: Boolean)

fun interface LocalArtLoader {
    fun load(game: GameEntity): LocalArt?
}

/**
 * Reads a game's own art: a portrait cover from its source (GameNative export images, Moonlight box art) when there
 * is one, else its icon (an Android app's launcher icon).
 */
class AndroidLocalArtLoader(private val context: Context) : LocalArtLoader {
    override fun load(game: GameEntity): LocalArt? {
        game.coverUri?.let { uri -> decodeUri(uri, Derivative.COVER.width, Derivative.COVER.height) }?.let { bitmap ->
            return LocalArt(bitmap, isCover = bitmap.height > bitmap.width * 1.2f)
        }
        // a shortcut's own icon (a Switch port's cover), not its app's
        if (dev.odinportal.lumen.core.library.PinnedShortcuts.shortcutId(game.launchExtras) != null) {
            game.iconUri?.let { decodeUri(it, ICON_SIZE, ICON_SIZE) }?.let { return LocalArt(it, isCover = false) }
        }
        if (game.source == GameSource.ANDROID_NATIVE.name) {
            appIcon(game.packageName)?.let { return LocalArt(it, isCover = false) }
        }
        return game.iconUri?.let { decodeUri(it, ICON_SIZE, ICON_SIZE) }?.let { LocalArt(it, isCover = false) }
    }

    private fun appIcon(packageName: String): Bitmap? = try {
        ArtProcessor.renderIcon(context.packageManager.getApplicationIcon(packageName), ICON_SIZE)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun decodeUri(uri: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val parsed = Uri.parse(uri)
        if (parsed.scheme !in setOf("content", "android.resource", "file")) return null
        val bytes = try {
            context.contentResolver.openInputStream(parsed)?.use { it.readNBytes(MetadataHttp.MAX_IMAGE_BYTES) }
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: return null
        return ArtProcessor.decode(bytes, reqWidth, reqHeight)
    }

    private companion object {
        const val ICON_SIZE = 512
    }
}
