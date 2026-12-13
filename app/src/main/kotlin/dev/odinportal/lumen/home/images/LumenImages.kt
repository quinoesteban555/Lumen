package dev.odinportal.lumen.home.images

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memoryCacheMaxSizePercentWhileInBackground
import coil3.request.Options
import coil3.request.allowHardware
import coil3.size.Dimension
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.metadata.ArtProcessor

object LumenImages {
    const val ICON_SCHEME = "lumen-icon"
    /** An app's tile art for the Apps grid (`lumen-app-tile://<package>`, core's [ArtProcessor.renderAppTile]). */
    const val APP_TILE_SCHEME = "lumen-app-tile"
    private const val RESOURCE_SCHEME = "android.resource"
    private const val DEFAULT_ICON_PX = 192

    /**
     * The share of the memory cache kept while Lumen is hidden (a game in front): on TRIM_MEMORY_UI_HIDDEN Coil shrinks
     * the cache to it and gives it back its full size when an activity starts again. Pictures on screen stay either way
     * (the screen holds them), so coming back looks the same; the rest is decoded again from local files if needed.
     */
    const val BACKGROUND_CACHE_SHARE = 0.25

    fun newImageLoader(context: Context, romm: dev.odinportal.lumen.core.romm.RomMMetadataSource? = null): ImageLoader = ImageLoader.Builder(context)
        .allowHardware(true)
        .memoryCacheMaxSizePercentWhileInBackground(BACKGROUND_CACHE_SHARE)
        .components {
            add(PackageIconFetcher.Factory())
            add(PackageIconKeyer())
            add(AppTileFetcher.Factory())
            add(AppTileKeyer())
            add(TrustedHttpsFetcher.Factory())
            if (romm != null) {
                add(RomMImageFetcher.Factory(romm))
                add(RomMImageFetcher.Key())
            }
            // avatars that move (Selene's GIF avatars, your own, Steam's animated one)
            add(coil3.gif.AnimatedImageDecoder.Factory())
        }
        .build()

    /** Icon model for a game: core's icon URI if present, else the package icon through [ICON_SCHEME] (not the emulator's for a ROM). */
    fun iconModel(game: GameEntry): String? =
        game.artwork.iconUri ?: game.packageName.takeIf { it.isNotBlank() && game.source != dev.odinportal.lumen.core.library.GameSource.EMULATION }?.let { "$ICON_SCHEME://$it" }

    fun appTileModel(packageName: String): String = "$APP_TILE_SCHEME://$packageName"

    /** Package whose tile art [uri] denotes, or null if [uri] is not an app-tile URI. */
    internal fun appTileTarget(uri: Uri): String? =
        uri.authority?.takeIf { uri.scheme == APP_TILE_SCHEME && it.isNotBlank() }

    /** Package whose launcher icon [uri] denotes, or null if [uri] is not a package-icon URI. */
    internal fun packageIconTarget(uri: Uri): String? = when (uri.scheme) {
        ICON_SCHEME -> uri.authority?.takeIf { it.isNotBlank() }
        RESOURCE_SCHEME -> uri.authority?.takeIf { it.isNotBlank() && (uri.path.isNullOrEmpty() || uri.path == "/") }
        else -> null
    }

    internal fun targetPx(dimension: Dimension): Int = when (dimension) {
        is Dimension.Pixels -> dimension.px.coerceAtLeast(1)
        else -> DEFAULT_ICON_PX
    }
}

/** Loads `lumen-icon://<package>` and bare `android.resource://<package>` as the package's launcher icon. */
class PackageIconFetcher(
    private val packageName: String,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val packageManager = options.context.packageManager
        val drawable = try {
            packageManager.getApplicationIcon(packageName)
        } catch (error: PackageManager.NameNotFoundException) {
            throw IllegalStateException("No icon: package $packageName is not installed", error)
        }
        val width = LumenImages.targetPx(options.size.width)
        val height = LumenImages.targetPx(options.size.height)
        val software = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(Canvas(software))
        val bitmap = if (options.allowHardware) software.copy(Bitmap.Config.HARDWARE, false) ?: software else software
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val target = LumenImages.packageIconTarget(data) ?: return null
            return PackageIconFetcher(target, options)
        }
    }
}

/**
 * Renders `lumen-app-tile://<package>` once per size (Coil's memory cache keeps it; nothing is drawn per frame): the
 * adaptive icon's background full bleed under its foreground, or a legacy icon on its own colour.
 */
class AppTileFetcher(
    private val packageName: String,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val drawable = try {
            options.context.packageManager.getApplicationIcon(packageName)
        } catch (error: PackageManager.NameNotFoundException) {
            throw IllegalStateException("No icon: package $packageName is not installed", error)
        }
        val side = LumenImages.targetPx(options.size.width)
        val software = ArtProcessor.renderAppTile(drawable, side)
        val bitmap = if (options.allowHardware) software.copy(Bitmap.Config.HARDWARE, false)?.also { software.recycle() } ?: software else software
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val target = LumenImages.appTileTarget(data) ?: return null
            return AppTileFetcher(target, options)
        }
    }
}

class AppTileKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String? = LumenImages.appTileTarget(data)?.let(LumenImages::appTileModel)
}

class PackageIconKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String? {
        val target = LumenImages.packageIconTarget(data) ?: return null
        return "${LumenImages.ICON_SCHEME}://$target"
    }
}

/**
 * `https` images from the hosts Lumen's metadata already trusts (Steam's CDNs: achievement icons), fetched directly,
 * size-capped and without redirects. Anything else is refused, as the rest of Lumen's network access is.
 */
class TrustedHttpsFetcher(private val url: String, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Lumen")
            val status = connection.responseCode
            if (status != 200) throw java.io.IOException("Image answered HTTP $status")
            val buffer = okio.Buffer()
            connection.inputStream.use { input ->
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    if (buffer.size + read > MAX_BYTES) throw java.io.IOException("Image larger than $MAX_BYTES bytes")
                    buffer.write(chunk, 0, read)
                }
            }
            coil3.fetch.SourceFetchResult(
                source = coil3.decode.ImageSource(buffer, options.fileSystem),
                mimeType = connection.contentType,
                dataSource = DataSource.NETWORK,
            )
        } finally {
            connection.disconnect()
        }
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "https") return null
            val host = data.authority?.lowercase() ?: return null
            if (!dev.odinportal.lumen.core.metadata.UrlConnectionHttp.isAllowedHost(host)) return null
            return TrustedHttpsFetcher(data.toString(), options)
        }
    }

    private companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
    }
}

