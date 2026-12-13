package dev.odinportal.lumen.core.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** Decoding, cropping, blurring and WebP encoding of ingest art (ADR-0008). Runs on the ingest worker only. */
object ArtProcessor {
    private const val LOSSY_QUALITY = 82
    private const val LOGO_QUALITY = 90
    private const val PROBE_WIDTH = 96
    private const val BACKDROP_DIVISOR = 16
    private const val TILE_PROBE = 48

    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun isSupportedImage(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val jpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        val png = bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        val webp = String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
        val gif = String(bytes, 0, 4, Charsets.US_ASCII) == "GIF8"
        return jpeg || png || webp || gif
    }

    /** Decodes at the smallest power-of-two sample that still covers the requested size. Null for undecodable data. */
    fun decode(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        if (!isSupportedImage(bytes)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth > ArtMath.MAX_SOURCE_DIMENSION || bounds.outHeight > ArtMath.MAX_SOURCE_DIMENSION) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = ArtMath.inSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** Crops [rect] out of [source] and scales it to exactly [width] x [height]. */
    fun cropTo(source: Bitmap, rect: CropRect, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            source,
            Rect(rect.left, rect.top, rect.left + rect.width, rect.top + rect.height),
            Rect(0, 0, width, height),
            filterPaint,
        )
        return out
    }

    fun centerCropTo(source: Bitmap, width: Int, height: Int): Bitmap =
        cropTo(source, ArtMath.centerCrop(source.width, source.height, width, height), width, height)

    /** [ArtMath.isSeeThrough] on a small copy of [source]. */
    fun isSeeThrough(source: Bitmap): Boolean {
        if (!source.hasAlpha()) return false
        val width = minOf(PROBE_WIDTH, source.width)
        val height = (source.height * width.toDouble() / source.width).roundToInt().coerceIn(1, PROBE_WIDTH)
        val probe = if (width == source.width && height == source.height) source else Bitmap.createScaledBitmap(source, width, height, false)
        val pixels = IntArray(width * height)
        probe.getPixels(pixels, 0, width, 0, 0, width, height)
        if (probe !== source) probe.recycle()
        return ArtMath.isSeeThrough(IntArray(pixels.size) { pixels[it] ushr 24 })
    }

    fun fitTo(source: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val size = ArtMath.fitWithin(source.width, source.height, maxWidth, maxHeight)
        if (size.width == source.width && size.height == source.height) return source
        return Bitmap.createScaledBitmap(source, size.width, size.height, true)
    }

    fun smartSquare(source: Bitmap, side: Int): Bitmap {
        val probeWidth = 64
        val probeHeight = (source.height * probeWidth.toDouble() / source.width).roundToInt().coerceIn(1, 512)
        val probe = Bitmap.createScaledBitmap(source, probeWidth, probeHeight, true)
        val pixels = IntArray(probeWidth * probeHeight)
        probe.getPixels(pixels, 0, probeWidth, 0, 0, probeWidth, probeHeight)
        val luma = IntArray(pixels.size) { i ->
            val c = pixels[i]
            (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        val window = ArtMath.smartSquare(luma, probeWidth, probeHeight)
        val rect = ArtMath.scaleCrop(window, probeWidth, probeHeight, source.width, source.height)
        return cropTo(source, rect, side, side)
    }

    /** The 240x135 pre-blurred backdrop: downscale first, then a box blur on the small copy. */
    fun blurred(source: Bitmap, width: Int, height: Int, radius: Int): Bitmap {
        val small = centerCropTo(source, width, height)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        ArtMath.boxBlur(pixels, width, height, radius)
        small.setPixels(pixels, 0, width, 0, 0, width, height)
        return small
    }

    /**
     * A backdrop for art that is too small or the wrong shape (an app icon, a wide header): the source blurred at
     * 1/16 size, tinted towards its darkened dominant colour, scaled up smoothly to [width] x [height].
     */
    fun backdrop(source: Bitmap, width: Int, height: Int, tint: Int?): Bitmap {
        val smallWidth = (width / BACKDROP_DIVISOR).coerceAtLeast(8)
        val smallHeight = (height / BACKDROP_DIVISOR).coerceAtLeast(8)
        val small = centerCropTo(source, smallWidth, smallHeight)
        val pixels = IntArray(smallWidth * smallHeight)
        small.getPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
        ArtMath.boxBlur(pixels, smallWidth, smallHeight, radius = 3)
        val shade = ArtMath.darken(tint ?: Color.BLACK, 0.55f)
        for (i in pixels.indices) pixels[i] = mix(pixels[i] or (0xFF shl 24), shade, 0.45f)
        small.setPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
        return Bitmap.createScaledBitmap(small, width, height, true)
    }

    /**
     * A console store's square tile (user, 2026-12-07: RDR2's and Split Fiction's lost their names, cut from the cover):
     * the game's key art [hero], its middle square (where store art keeps its subject), with its own [logo] over a soft
     * shade at the foot.
     */
    fun keyArtTile(hero: Bitmap, logo: Bitmap, side: Int): Bitmap {
        val out = centerCropTo(hero, side, side).copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val shadeTop = side * 0.5f
        val shade = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(
                0f, shadeTop, 0f, side.toFloat(),
                android.graphics.Color.TRANSPARENT, android.graphics.Color.argb(150, 0, 0, 0),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, shadeTop, side.toFloat(), side.toFloat(), shade)
        val boxWidth = side * 0.8f
        val boxHeight = side * 0.3f
        val scale = minOf(boxWidth / logo.width, boxHeight / logo.height)
        val drawWidth = (logo.width * scale).roundToInt().coerceAtLeast(1)
        val drawHeight = (logo.height * scale).roundToInt().coerceAtLeast(1)
        val left = (side - drawWidth) / 2
        val bottom = (side * 0.93f).roundToInt()
        canvas.drawBitmap(logo, null, Rect(left, bottom - drawHeight, left + drawWidth, bottom), filterPaint)
        return out
    }

    /** A square picture at [side], whole: a square one is only scaled, a not-quite-square one fitted on its blurred self. */
    fun fitSquare(source: Bitmap, side: Int): Bitmap {
        val ratio = source.width.toFloat() / source.height
        if (ratio in 0.98f..1.02f) return Bitmap.createScaledBitmap(source, side, side, true)
        return coverTile(source, side)
    }

    /** A square tile from a portrait [cover] when there is no key art: the whole cover, name and all, on its blurred self. */
    fun coverTile(cover: Bitmap, side: Int): Bitmap {
        val out = blurred(cover, side / 8, side / 8, 2).let { Bitmap.createScaledBitmap(it, side, side, true) }.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        canvas.drawColor(android.graphics.Color.argb(70, 0, 0, 0))
        val scale = minOf(side.toFloat() / cover.width, side.toFloat() / cover.height)
        val drawWidth = (cover.width * scale).roundToInt().coerceAtLeast(1)
        val drawHeight = (cover.height * scale).roundToInt().coerceAtLeast(1)
        val left = (side - drawWidth) / 2
        val top = (side - drawHeight) / 2
        canvas.drawBitmap(cover, null, Rect(left, top, left + drawWidth, top + drawHeight), filterPaint)
        return out
    }

    /** A cover or square made from an icon or a wide picture: [art] centred on its own [backdrop]. */
    fun composed(art: Bitmap, width: Int, height: Int, tint: Int?, artWidthFraction: Float): Bitmap {
        val out = backdrop(art, width, height, tint)
        val boxWidth = width * artWidthFraction
        val boxHeight = height * 0.8f
        val scale = minOf(boxWidth / art.width, boxHeight / art.height)
        val drawWidth = (art.width * scale).roundToInt().coerceAtLeast(1)
        val drawHeight = (art.height * scale).roundToInt().coerceAtLeast(1)
        val left = (width - drawWidth) / 2
        val top = ((height - drawHeight) * 0.45f).roundToInt()
        Canvas(out).drawBitmap(art, null, Rect(left, top, left + drawWidth, top + drawHeight), filterPaint)
        return out
    }

    /** Renders a launcher icon at [size]; adaptive icons are drawn full bleed (both layers, no mask). */
    fun renderIcon(drawable: Drawable, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (drawable is AdaptiveIconDrawable) {
            val inset = size / 4
            listOfNotNull(drawable.background, drawable.foreground).forEach { layer ->
                layer.setBounds(-inset, -inset, size + inset, size + inset)
                layer.draw(canvas)
            }
        } else {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        return out
    }

    /**
     * An app's Apps-grid tile at [size] x [size] ([AppTile]): an adaptive icon's background full bleed with its foreground
     * large and centred; a legacy icon (or an adaptive one without a background) centred on its own edge or dominant
     * colour. Square corners: the grid clips the rounding.
     */
    fun renderAppTile(drawable: Drawable, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val adaptive = drawable as? AdaptiveIconDrawable
        val background = adaptive?.background
        val foreground = adaptive?.foreground
        if (background != null) {
            background.drawIn(canvas, AppTile.backgroundRect(size))
            foreground?.drawIn(canvas, AppTile.foregroundRect(size))
            return out
        }
        val art = foreground ?: drawable
        val rect = if (adaptive != null) AppTile.foregroundRect(size) else AppTile.legacyRect(size)
        val probe = Bitmap.createBitmap(TILE_PROBE, TILE_PROBE, Bitmap.Config.ARGB_8888)
        art.drawIn(Canvas(probe), CropRect(0, 0, TILE_PROBE, TILE_PROBE))
        val pixels = IntArray(TILE_PROBE * TILE_PROBE)
        probe.getPixels(pixels, 0, TILE_PROBE, 0, 0, TILE_PROBE, TILE_PROBE)
        probe.recycle()
        canvas.drawColor(ArtMath.appTileFill(pixels, TILE_PROBE, TILE_PROBE))
        art.drawIn(canvas, rect)
        return out
    }

    private fun Drawable.drawIn(canvas: Canvas, rect: CropRect) {
        setBounds(rect.left, rect.top, rect.left + rect.width, rect.top + rect.height)
        draw(canvas)
    }

    fun samplePixels(source: Bitmap, width: Int, height: Int): IntArray {
        val small = Bitmap.createScaledBitmap(source, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels
    }

    /** Writes WebP atomically (temp file + rename) and returns the file size. Logos keep their alpha channel. */
    fun writeWebp(bitmap: Bitmap, target: File, alpha: Boolean = false): Long {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".part")
        FileOutputStream(temp).use { out ->
            val ok = bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, if (alpha) LOGO_QUALITY else LOSSY_QUALITY, out)
            if (!ok) throw IOException("WebP encoding failed for ${target.name}")
        }
        // replacing the old file in one step (File.renameTo won't replace one everywhere: not on Windows, where tests run)
        try {
            java.nio.file.Files.move(temp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            temp.delete()
            throw IOException("Could not move ${target.name} into place", e)
        }
        return target.length()
    }

    private fun mix(color: Int, toward: Int, amount: Float): Int {
        val keep = 1f - amount
        val r = ((color shr 16) and 0xFF) * keep + ((toward shr 16) and 0xFF) * amount
        val g = ((color shr 8) and 0xFF) * keep + ((toward shr 8) and 0xFF) * amount
        val b = (color and 0xFF) * keep + (toward and 0xFF) * amount
        return ArtMath.argb(r.roundToInt(), g.roundToInt(), b.roundToInt())
    }
}
