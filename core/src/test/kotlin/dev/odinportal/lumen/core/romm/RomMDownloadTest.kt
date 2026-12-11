package dev.odinportal.lumen.core.romm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A RomM download that stops goes on where it stopped, and only while the server's file is the same. */
class RomMDownloadTest {
    private val server = ServerSocket(0)
    private val heads = CopyOnWriteArrayList<List<String>>()

    /** Answers each request with [reply] (the status line and headers, a blank line, then the body). */
    private fun answer(reply: (List<String>) -> String) {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = BufferedReader(InputStreamReader(it.getInputStream(), Charsets.ISO_8859_1))
                    val head = generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                    heads += head
                    it.getOutputStream().apply { write(reply(head).toByteArray(Charsets.ISO_8859_1)); flush() }
                }
            }
        }
    }

    private val client = RomMClient(RomMConfig("http://127.0.0.1:${server.localPort}", "player", "secret"))
    private val rom = RomMRom(7, "Tetris", "Tetris.gb", 10, 1, false, null)

    private fun header(name: String, at: Int = 0): String? =
        heads[at].firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()

    private fun fetch(rom: RomMRom, resume: Resume? = null): Pair<Transfer, String> {
        var got: Pair<Transfer, String>? = null
        client.download(rom, resume) { body, transfer -> got = transfer to String(body.readBytes(), Charsets.ISO_8859_1) }
        return got!!
    }

    @After
    fun stop() = server.close()

    @Test
    fun aFirstDownloadAsksForTheWholeFileUncompressedAndKeepsItsValidator() {
        answer { "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nETag: \"abc\"\r\n\r\n0123456789" }
        val (transfer, body) = fetch(rom)
        assertEquals("0123456789", body)
        assertEquals(Transfer(0, 10, "\"abc\""), transfer)
        assertNull(header("Range"))
        assertEquals("identity", header("Accept-Encoding"))
    }

    @Test
    fun aStoppedDownloadAsksOnlyForTheRestWhileTheFileIsTheSame() {
        answer { "HTTP/1.1 206 Partial Content\r\nContent-Length: 4\r\nContent-Range: bytes 6-9/10\r\nETag: \"abc\"\r\n\r\n6789" }
        val (transfer, body) = fetch(rom, Resume(6, "\"abc\""))
        assertEquals("6789", body)
        assertEquals(Transfer(6, 10, "\"abc\""), transfer)
        assertEquals("bytes=6-", header("Range"))
        assertEquals("\"abc\"", header("If-Range"))
    }

    @Test
    fun aFileChangedOnTheServerComesWholeAgain() {
        // If-Range didn't match: the server sends it all, so the partial file starts over
        answer { "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nETag: \"new\"\r\n\r\nabcdefghij" }
        val (transfer, _) = fetch(rom, Resume(6, "\"abc\""))
        assertEquals(0, transfer.start)
        assertEquals("\"new\"", transfer.validator)
    }

    @Test
    fun aFileAlreadyWholeIsComplete() {
        answer { "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nContent-Range: bytes */10\r\n\r\n" }
        val (transfer, body) = fetch(rom, Resume(10, "\"abc\""))
        assertTrue(transfer.complete)
        assertEquals(10, transfer.start)
        assertEquals("", body)
    }

    @Test
    fun withoutAStrongValidatorItCantResume() {
        // a weak ETag can't vouch for the bytes: Last-Modified stands for it; with neither there's nothing to resume by
        answer { "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nETag: W/\"abc\"\r\nLast-Modified: Tue, 08 Dec 2026 10:00:00 GMT\r\n\r\n0123456789" }
        assertEquals("Tue, 08 Dec 2026 10:00:00 GMT", fetch(rom).first.validator)
        // a resume without a validator asks for the whole file
        fetch(rom, Resume(6, null))
        assertNull(header("Range", at = 1))
    }

    @Test
    fun aGameOfSeveralFilesIsAskedForInRangesSoRomMSendsItsStoredZip() {
        answer { "HTTP/1.1 206 Partial Content\r\nContent-Length: 10\r\nContent-Range: bytes 0-9/10\r\nETag: \"zip\"\r\n\r\nPK34567890" }
        val (transfer, _) = fetch(rom.copy(multipleFiles = true))
        assertEquals("bytes=0-", header("Range"))
        assertEquals(Transfer(0, 10, "\"zip\""), transfer)
        assertEquals("Game Pack.zip", RomMApi.savedName("Game Pack", multipleFiles = true))
        assertEquals("Game.zip", RomMApi.savedName("Game.zip", multipleFiles = true))
        assertEquals("Tetris.gb", RomMApi.savedName("Tetris.gb", multipleFiles = false))
    }

    @Test
    fun aCompressedAnswerIsRefusedRatherThanSavedAsTheGame() {
        answer { "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nContent-Encoding: gzip\r\n\r\nxyz" }
        try {
            fetch(rom)
            fail("a gzip body would be saved as the game")
        } catch (e: RomMException) {
            assertFalse(e.message.isNullOrBlank())
        }
    }

    @Test
    fun contentRangeIsRead() {
        assertEquals(100L to 1000L, RomMClient.parseContentRange("bytes 100-199/1000"))
        assertEquals(0L to -1L, RomMClient.parseContentRange("bytes 0-9/*"))
        assertNull(RomMClient.parseContentRange("items 1-2/3"))
    }
}
