package dev.odinportal.lumen.core.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/** A PSP game's disc ID read from its ISO, CSO or PBP, as PPSSPP names its save folders. */
class PspDiscIdTest {
    private class Bytes(private val data: ByteArray) : PspDiscId.Source {
        override val size = data.size.toLong()
        override fun read(offset: Long, length: Int): ByteArray =
            if (offset >= data.size) ByteArray(0) else data.copyOfRange(offset.toInt(), minOf(data.size, offset.toInt() + length))
    }

    private fun sfo(id: String): ByteArray {
        val key = "DISC_ID\u0000".toByteArray()
        val value = "$id\u0000".toByteArray().copyOf(16)
        val keysAt = 20 + 16
        val valuesAt = keysAt + key.size
        return ByteBuffer.allocate(valuesAt + value.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(0); put("PSF".toByteArray()); putInt(0x0101); putInt(keysAt); putInt(valuesAt); putInt(1)
            putShort(0); putShort(0x0204); putInt(id.length + 1); putInt(16); putInt(0)
            put(key); put(value)
        }.array()
    }

    private fun record(name: String, lba: Int, size: Int, folder: Boolean): ByteArray {
        val raw = if (name == ".") byteArrayOf(0) else if (name == "..") byteArrayOf(1) else name.toByteArray()
        val length = 33 + raw.size + (if (raw.size % 2 == 0) 1 else 0)
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(length.toByte()); put(0); putInt(lba); putInt(Integer.reverseBytes(lba)); putInt(size); putInt(Integer.reverseBytes(size))
            put(ByteArray(7)); put(if (folder) 2 else 0); put(0); put(0); putInt(0); put(raw.size.toByte()); put(raw)
        }.array()
    }

    /** An ISO with PSP_GAME/PARAM.SFO holding [sfoId], and UMD_DATA.BIN holding [umd] if given. */
    private fun iso(sfoId: String, umd: String? = null): ByteArray {
        val image = ByteArray(2048 * 26)
        fun at(sector: Int, bytes: ByteArray) = bytes.copyInto(image, sector * 2048)
        val pvd = ByteArray(2048)
        pvd[0] = 1
        "CD001".toByteArray().copyInto(pvd, 1)
        record(".", 20, 2048, true).copyInto(pvd, 156)
        at(16, pvd)
        val sfo = sfo(sfoId)
        val root = record(".", 20, 2048, true) + record("..", 20, 2048, true) + record("PSP_GAME", 21, 2048, true) +
            (umd?.let { record("UMD_DATA.BIN;1", 23, it.length, false) } ?: ByteArray(0))
        at(20, root)
        at(21, record(".", 21, 2048, true) + record("..", 20, 2048, true) + record("PARAM.SFO;1", 22, sfo.size, false))
        at(22, sfo)
        umd?.let { at(23, it.toByteArray()) }
        return image
    }

    private fun cso(iso: ByteArray): ByteArray {
        val block = 2048
        val blocks = (iso.size + block - 1) / block
        val header = 24 + (blocks + 1) * 4
        val body = java.io.ByteArrayOutputStream()
        val index = IntArray(blocks + 1)
        for (i in 0 until blocks) {
            index[i] = header + body.size()
            val plain = iso.copyOfRange(i * block, minOf(iso.size, (i + 1) * block))
            val deflater = Deflater(9, true)
            deflater.setInput(plain)
            deflater.finish()
            val out = ByteArray(block * 2)
            val n = deflater.deflate(out)
            deflater.end()
            if (n < plain.size) body.write(out, 0, n) else {
                index[i] = index[i] or Int.MIN_VALUE
                body.write(plain)
            }
        }
        index[blocks] = header + body.size()
        return ByteBuffer.allocate(header + body.size()).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("CISO".toByteArray()); putInt(24); putLong(iso.size.toLong()); putInt(block); put(1); put(0); putShort(0)
            index.forEach { putInt(it) }
            put(body.toByteArray())
        }.array()
    }

    @Test
    fun anIsoGivesItsParamSfoDiscId() {
        assertEquals("ULUS10041", PspDiscId.of("Game.iso", Bytes(iso("ULUS10041"))))
    }

    @Test
    fun umdDataComesFirstWithoutItsDash() {
        assertEquals("ULES00151", PspDiscId.of("Game.ISO", Bytes(iso("ULUS10041", umd = "ULES-00151|0001|G"))))
    }

    @Test
    fun aCsoIsReadAsTheIsoItHolds() {
        assertEquals("NPUH10023", PspDiscId.of("Game.cso", Bytes(cso(iso("NPUH10023")))))
    }

    @Test
    fun aPbpGivesItsParamSfoDiscId() {
        val sfo = sfo("NPUZ00001")
        val pbp = ByteBuffer.allocate(40 + sfo.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(0); put("PBP".toByteArray()); putInt(0x10000); putInt(40)
            repeat(7) { putInt(40 + sfo.size) }
            put(sfo)
        }.array()
        assertEquals("NPUZ00001", PspDiscId.of("EBOOT.PBP", Bytes(pbp)))
    }

    @Test
    fun otherFilesAndDamagedOnesHaveNone() {
        assertNull(PspDiscId.of("Game.chd", Bytes(iso("ULUS10041"))))
        assertNull(PspDiscId.of("Game.iso", Bytes(ByteArray(100))))
        assertNull(PspDiscId.of("Game.cso", Bytes("CISO".toByteArray() + ByteArray(40))))
        assertNull("not an ID", PspDiscId.of("Game.iso", Bytes(iso("HELLO"))))
    }
}
