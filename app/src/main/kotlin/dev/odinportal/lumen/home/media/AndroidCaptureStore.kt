package dev.odinportal.lumen.home.media

import dev.odinportal.lumen.core.diagnostics.LumenLog
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Screenshots (Pictures/Screenshots, DCIM) and screen recordings (Movies, DCIM) from the media store. The permission is
 * asked through the current MainActivity's launcher; the pending callback lives here so a recreated activity still answers.
 */
class AndroidCaptureStore(private val context: Context) : CaptureStore {
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var pending: ((Boolean) -> Unit)? = null
    private val stills = StillCache(STILLS_BYTES)

    /** Memory pressure from the system: stills not on screen are let go once Lumen is hidden. */
    fun onTrimMemory(level: Int) = stills.onTrimMemory(level)

    fun attach(launcher: ActivityResultLauncher<Array<String>>) {
        this.launcher = launcher
    }

    fun detach(launcher: ActivityResultLauncher<Array<String>>) {
        if (this.launcher === launcher) this.launcher = null
    }

    fun onResult(granted: Map<String, Boolean>) {
        val callback = pending
        pending = null
        callback?.invoke(granted.values.any { it } || hasAccess())
    }

    override fun hasAccess(): Boolean = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun requestAccess(onResult: (Boolean) -> Unit): Boolean {
        val current = launcher ?: return false
        pending = onResult
        return try {
            current.launch(PERMISSIONS)
            true
        } catch (_: ActivityNotFoundException) {
            pending = null
            false
        }
    }

    override fun openAppSettings(): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            dev.odinportal.lumen.home.display.MainDisplayLaunch.options(),
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    override suspend fun files(): List<CaptureFile> = withContext(Dispatchers.IO) {
        val images = query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, IMAGE_FOLDERS, video = false)
        val videos = query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, VIDEO_FOLDERS, video = true)
        (images + videos).sortedByDescending { it.takenAt }
    }

    private fun query(collection: Uri, folders: List<String>, video: Boolean): List<CaptureFile> {
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            if (video) add(MediaStore.MediaColumns.DURATION)
        }.toTypedArray()
        val selection = folders.joinToString(" OR ") { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" }
        val args = folders.map { "$it%" }.toTypedArray()
        val found = ArrayList<CaptureFile>()
        try {
            context.contentResolver.query(collection, projection, selection, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val taken = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                val modified = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val duration = if (video) cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION) else -1
                while (cursor.moveToNext() && found.size < MAX_FILES) {
                    val takenAt = cursor.getLong(taken).takeIf { it > 0 } ?: (cursor.getLong(modified) * 1000)
                    found += CaptureFile(
                        uri = ContentUris.withAppendedId(collection, cursor.getLong(id)).toString(),
                        takenAt = takenAt,
                        isVideo = video,
                        durationMillis = if (duration >= 0) cursor.getLong(duration) else 0L,
                    )
                }
            }
        } catch (e: SecurityException) {
            LumenLog.w(TAG, "Captures: no access to the media store", error = e)
        }
        return found
    }

    override suspend fun still(uri: String, widthPx: Int, heightPx: Int): ImageBitmap? {
        val key = "$uri@$widthPx"
        stills.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                context.contentResolver.loadThumbnail(Uri.parse(uri), Size(widthPx, heightPx), null).asImageBitmap()
                    .also { stills.put(key, it) }
            } catch (e: IOException) {
                LumenLog.w(TAG, "Captures: no still", "$uri: ${e.message}")
                null
            } catch (e: SecurityException) {
                LumenLog.w(TAG, "Captures: no access to a capture", uri)
                null
            }
        }
    }

    override suspend fun frameAt(uri: String, atMillis: Long, widthPx: Int, heightPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.parse(uri))
            retriever.getScaledFrameAtTime(atMillis * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, widthPx, heightPx)?.asImageBitmap()
        } catch (e: RuntimeException) {
            // IllegalArgumentException / IllegalStateException / SecurityException: a file it can't read
            LumenLog.w(TAG, "Captures: no frame", "$uri at $atMillis ms: ${e.message}")
            null
        } finally {
            try {
                retriever.release()
            } catch (e: IOException) {
                LumenLog.w(TAG, "Captures: retriever release failed", e.message)
            }
        }
    }

    companion object {
        private const val TAG = "LumenCaptures"
        private const val MAX_FILES = 500
        private const val STILLS_BYTES = 24 * 1024 * 1024
        val PERMISSIONS = arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        private val IMAGE_FOLDERS = listOf("Pictures/Screenshots/", "DCIM/")
        private val VIDEO_FOLDERS = listOf("Movies/", "DCIM/", "Pictures/Screenshots/")
    }
}

/**
 * Video stills by key, up to [maxBytes]. Emptied on TRIM_MEMORY_UI_HIDDEN (a game in front gets the memory): stills on
 * screen are held by the screen itself, so nothing visible changes; others are read again when next shown.
 */
internal class StillCache(maxBytes: Int) {
    private val lru = object : LruCache<String, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().byteCount
    }

    val bytes: Int get() = lru.size()

    fun get(key: String): ImageBitmap? = lru.get(key)

    fun put(key: String, still: ImageBitmap) {
        lru.put(key, still)
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) lru.evictAll()
    }
}
