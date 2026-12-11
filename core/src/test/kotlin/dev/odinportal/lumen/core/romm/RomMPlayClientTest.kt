package dev.odinportal.lumen.core.romm

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The play-time calls as they go over the wire to a server at home (Lumen's own HTTP client). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomMPlayClientTest {
    private val server = ServerSocket(0)

    /** Each request: its request line, headers, and body. */
    private val requests = CopyOnWriteArrayList<Triple<String, Map<String, String>, String>>()

    private fun answer(reply: (String) -> String) {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val input = DataInputStream(it.getInputStream().buffered())
                    val line = RomMClient.readLine(input).orEmpty()
                    val headers = generateSequence { RomMClient.readLine(input) }.takeWhile { h -> h.isNotEmpty() }
                        .associate { h -> h.substringBefore(':').lowercase() to h.substringAfter(':').trim() }
                    val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also(input::readFully)
                    requests += Triple(line, headers, String(body, Charsets.UTF_8))
                    it.getOutputStream().apply { write(reply(line).toByteArray(Charsets.UTF_8)); flush() }
                }
            }
        }
    }

    private fun ok(json: String) = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.toByteArray().size}\r\n\r\n$json"

    private val client = RomMClient(RomMConfig("http://127.0.0.1:${server.localPort}", "player", "secret"))

    @After
    fun stop() = server.close()

    @Test
    fun theDeviceAndItsSessionsGoAsJson() {
        answer { line ->
            when {
                line.startsWith("POST /api/devices") -> ok("""{"device_id":"d-1","name":"Odin","created_at":"2025-12-11T10:00:00Z"}""")
                else -> ok("""{"results":[{"index":0,"status":"created","id":5}],"created_count":1,"skipped_count":0}""")
            }
        }
        assertEquals("d-1", client.registerDevice("Odin", "2.1.1", "lumen-x"))
        val results = client.uploadPlay("d-1", listOf(RomMPlayUpload(7, 1_765_447_200_000L, 1_765_450_800_000L)))
        assertEquals(RomMUploadResult("created", 5), results[0])

        val (deviceLine, deviceHeaders, deviceBody) = requests[0]
        assertEquals("POST /api/devices HTTP/1.1", deviceLine)
        assertEquals("application/json", deviceHeaders["content-type"])
        val device = JSONObject(deviceBody)
        assertEquals("Lumen", device.getString("client"))
        assertEquals("lumen-x", device.getString("hostname"))

        val (playLine, _, playBody) = requests[1]
        assertEquals("POST /api/play-sessions HTTP/1.1", playLine)
        assertEquals(7, JSONObject(playBody).getJSONArray("sessions").getJSONObject(0).getInt("rom_id"))
    }

    @Test
    fun otherDevicesSessionsAreAskedFromATimeAndALoginThatMayNotReadThemGetsNone() {
        answer { line -> if (line.contains("start_after=1970")) "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n" else ok("[]") }
        assertEquals(emptyList<RomMPlaySession>(), client.playSessions(1_765_447_200_000L))
        assertEquals("GET /api/play-sessions?start_after=2025-12-11T10%3A00%3A00Z HTTP/1.1", requests[0].first)
        assertNull(client.playSessions(0L))
    }
}
