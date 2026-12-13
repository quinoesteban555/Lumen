package dev.odinportal.lumen.core.romm

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * A PSP game's disc ID (such as ULUS10041), which PPSSPP names the game's save folders after. Read from the game's
 * ISO, CSO or PBP file; null for other files (CHD) and anything that can't be read.
 */
object PspDiscId {
    /** A file read at any offset; a read past the end returns fewer bytes. */
    interface Source {
        val size: Long
        fun read(offset: Long, length: Int): ByteArray
    }

    private const val SECTOR = 2048
    private val ID = Regex("[A-Z]{4}[0-9]{5}")

    fun of(fileName: String, source: Source): String? = try {
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "iso" -> iso(source)
            "cso" -> iso(CsoSource(source))
            "pbp" -> pbp(source)
            else -> null
        }
    } catch (e: IOException) {
        null
    } catch (e: DataFormatException) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** A disc ID as PPSSPP names folders: ULUS-10041 becomes ULUS10041; null if it isn't one. */
    internal fun clean(raw: String): String? = raw.trim(' ', '\u0000').replace("-", "").uppercase().takeIf { ID.matches(it) }

    private fun iso(source: Source): String? {
        val pvd = source.read(16L * SECTOR, SECTOR)
        if (pvd.size < SECTOR || String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") return null
        val root = Record(le32(pvd, 156 + 2), le32(pvd, 156 + 10), folder = true, name = "")
        val rootFiles = list(source, root)
        // UMD_DATA.BIN starts with the ID ("ULUS-10041|..."); else PSP_GAME/PARAM.SFO has it
        rootFiles.firstOrNull { !it.folder && it.name == "UMD_DATA.BIN" }?.let { umd ->
            clean(String(source.read(umd.lba.toLong() * SECTOR, minOf(umd.size, 64)), Charsets.US_ASCII).substringBefore('|'))?.let { return it }
        }
        val game = rootFiles.firstOrNull { it.folder && it.name == "PSP_GAME" } ?: return null
        val sfo = list(source, game).firstOrNull { !it.folder && it.name == "PARAM.SFO" } ?: return null
        return sfoDiscId(source.read(sfo.lba.toLong() * SECTOR, minOf(sfo.size, 64 * 1024)))
    }

    private class Record(val lba: Int, val size: Int, val folder: Boolean, val name: String)

    private fun list(source: Source, dir: Record): List<Record> {
        val data = source.read(dir.lba.toLong() * SECTOR, minOf(dir.size, 1024 * 1024))
        val out = mutableListOf<Record>()
        var at = 0
        while (at < data.size) {
            val length = data[at].toInt() and 0xFF
            if (length == 0) {
                // records never cross a sector: the rest of this one is padding
                at = (at / SECTOR + 1) * SECTOR
                continue
            }
            if (at + 33 > data.size) break
            val nameLength = data[at + 32].toInt() and 0xFF
            if (at + 33 + nameLength > data.size) break
            val raw = String(data, at + 33, nameLength, Charsets.US_ASCII)
            if (nameLength > 1) {
                out += Record(le32(data, at + 2), le32(data, at + 10), (data[at + 25].toInt() and 2) != 0, raw.substringBefore(';').uppercase())
            }
            at += length
        }
        return out
    }

    private fun pbp(source: Source): String? {
        val header = source.read(0, 40)
        if (header.size < 40 || header[0] != 0.toByte() || String(header, 1, 3, Charsets.US_ASCII) != "PBP") return null
        val start = le32(header, 8)
        val end = le32(header, 12)
        if (start <= 0 || end <= start) return null
        return sfoDiscId(source.read(start.toLong(), minOf(end - start, 64 * 1024)))
    }

    /** DISC_ID from a PARAM.SFO. */
    internal fun sfoDiscId(sfo: ByteArray): String? {
        if (sfo.size < 20 || sfo[0] != 0.toByte() || String(sfo, 1, 3, Charsets.US_ASCII) != "PSF") return null
        val keys = le32(sfo, 8)
        val values = le32(sfo, 12)
        val count = le32(sfo, 16)
        for (i in 0 until count) {
            val entry = 20 + i * 16
            if (entry + 16 > sfo.size) return null
            val keyAt = keys + le16(sfo, entry)
            val keyEnd = (keyAt until sfo.size).firstOrNull { sfo[it] == 0.toByte() } ?: return null
            if (String(sfo, keyAt, keyEnd - keyAt, Charsets.US_ASCII) != "DISC_ID") continue
            val valueAt = values + le32(sfo, entry + 12)
            val length = le32(sfo, entry + 4)
            if (valueAt + length > sfo.size) return null
            return clean(String(sfo, valueAt, length, Charsets.US_ASCII))
        }
        return null
    }

    /** A CSO (compressed ISO) read as the ISO it holds. */
    private class CsoSource(private val file: Source) : Source {
        private val blockSize: Int
        private val align: Int
        private val index: IntArray
        override val size: Long
        private var cachedBlock = -1
        private var cached = ByteArray(0)

        init {
            val header = file.read(0, 24)
            if (header.size < 24 || String(header, 0, 4, Charsets.US_ASCII) != "CISO") throw IOException("not a CSO")
            size = le64(header, 8)
            blockSize = le32(header, 16)
            align = header[21].toInt() and 0xFF
            if (blockSize <= 0 || blockSize > 1024 * 1024 || size <= 0) throw IOException("not a CSO")
            val blocks = ((size + blockSize - 1) / blockSize).toInt()
            val raw = file.read(24, (blocks + 1) * 4)
            if (raw.size < (blocks + 1) * 4) throw IOException("cut short")
            index = IntArray(blocks + 1) { le32(raw, it * 4) }
        }

        private fun block(n: Int): ByteArray {
            if (n == cachedBlock) return cached
            val plain = index[n] < 0
            val start = (index[n].toLong() and 0x7FFFFFFF) shl align
            val end = (index[n + 1].toLong() and 0x7FFFFFFF) shl align
            val stored = file.read(start, (end - start).toInt().coerceIn(0, blockSize * 2))
            val out = if (plain) stored else {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(stored)
                    val buffer = ByteArray(blockSize)
                    var filled = 0
                    while (filled < blockSize && !inflater.finished() && !inflater.needsInput()) filled += inflater.inflate(buffer, filled, blockSize - filled)
                    buffer.copyOf(filled)
                } finally {
                    inflater.end()
                }
            }
            cachedBlock = n
            cached = out
            return out
        }

        override fun read(offset: Long, length: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var at = offset
            val end = minOf(offset + length, size)
            while (at < end) {
                val n = (at / blockSize).toInt()
                val data = block(n)
                val from = (at - n.toLong() * blockSize).toInt()
                if (from >= data.size) break
                val take = minOf(data.size - from, (end - at).toInt())
                out.write(data, from, take)
                at += take
            }
            return out.toByteArray()
        }
    }

    /** [channel] read at any offset. */
    class ChannelSource(private val channel: FileChannel) : Source {
        override val size: Long = channel.size()

        override fun read(offset: Long, length: Int): ByteArray {
            if (offset >= size || length <= 0) return ByteArray(0)
            val buffer = ByteBuffer.allocate(minOf(length.toLong(), size - offset).toInt())
            var at = offset
            while (buffer.hasRemaining()) {
                val n = channel.read(buffer, at)
                if (n <= 0) break
                at += n
            }
            return buffer.array().copyOf(buffer.position())
        }
    }

    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, at: Int) = le16(b, at) or (le16(b, at + 2) shl 16)
    private fun le64(b: ByteArray, at: Int) = (le32(b, at).toLong() and 0xFFFFFFFFL) or (le32(b, at + 4).toLong() shl 32)
}
