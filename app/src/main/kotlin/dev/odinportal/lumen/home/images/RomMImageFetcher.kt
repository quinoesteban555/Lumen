package dev.odinportal.lumen.home.images

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import dev.odinportal.lumen.core.romm.RomMApi
import dev.odinportal.lumen.core.romm.RomMMetadataSource
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException

/**
 * A picture on the player's RomM server (`romm:/assets/...`), fetched with its login only when it is shown and kept in
 * memory, never on disk (NeoStation's RommCoverImage). A few at a time, so a scroll doesn't flood the server.
 */
class RomMImageFetcher(
    private val address: String,
    private val options: Options,
    private val romm: RomMMetadataSource,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bytes = try {
            gate.withPermit { romm.image(address, MAX_BYTES) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            dev.odinportal.lumen.core.diagnostics.LumenLog.w("LumenRomM", "RomM picture failed", e.message)
            throw e
        } ?: run {
            dev.odinportal.lumen.core.diagnostics.LumenLog.w("LumenRomM", "RomM has no such picture", address.substringBefore('?'))
            throw IOException("No picture on the RomM server")
        }
        return SourceFetchResult(
            source = ImageSource(okio.Buffer().write(bytes), options.fileSystem),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(private val romm: RomMMetadataSource) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val address = data.toString().takeIf(RomMApi::isServerImage) ?: return null
            return RomMImageFetcher(address, options, romm)
        }
    }

    class Key : Keyer<Uri> {
        override fun key(data: Uri, options: Options): String? = data.toString().takeIf(RomMApi::isServerImage)
    }

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        val gate = Semaphore(5)
    }
}
