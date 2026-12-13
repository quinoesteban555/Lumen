package dev.odinportal.lumen.core.romm

import dev.odinportal.lumen.core.library.Emulation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A RomM server's answers (RomM 4's shapes, backend/endpoints) as Lumen reads them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomMTest {
    @Test
    fun platformsMapToLumensSystemsAndOthersAreLeftOut() {
        val platforms = RomMApi.parsePlatforms(
            """[{"id":1,"slug":"gbc","fs_slug":"gbc","name":"Game Boy Color","igdb_slug":"gbc","rom_count":3,"custom_name":null},
               {"id":2,"slug":"ngc","fs_slug":"gamecube","name":"GameCube","igdb_slug":"ngc","rom_count":1},
               {"id":3,"slug":"win","fs_slug":"win","name":"PC","igdb_slug":"win","rom_count":9},
               {"id":4,"slug":"switch","fs_slug":"switch","name":"Nintendo Switch","igdb_slug":"switch","rom_count":2},
               {"id":5,"slug":"switch-2","fs_slug":"switch-2","name":"Nintendo Switch 2","igdb_slug":"switch-2","rom_count":1},
               {"id":6,"slug":"ns2","fs_slug":"Switch 2 dumps","name":"Switch 2","igdb_slug":"switch-2","rom_count":1}]""",
        )
        // Switch 2 games are their own platform, not Switch's
        assertEquals(listOf("gbc", "gc", null, "switch", "switch2", "switch2"), platforms.map { RomMApi.systemFor(it)?.id })
        assertEquals("Game Boy Color", platforms[0].name)
    }

    @Test
    fun theServersBiosFilesAreReadAndThoseItLacksOrThatNameAFolderAreLeftOut() {
        val files = RomMApi.parseFirmware(
            """[{"id":1,"file_name":"scph5501.bin","file_size_bytes":524288,"md5_hash":"490F666E1AFB15B7362B406ED1CEA246","platform_id":4,"missing_from_fs":false},
               {"id":2,"file_name":"gba_bios.bin","file_size_bytes":16384,"md5_hash":null,"platform_id":5},
               {"id":3,"file_name":"gone.bin","platform_id":5,"missing_from_fs":true},
               {"id":4,"file_name":"../escape.bin","platform_id":5}]""",
        )
        assertEquals(listOf("scph5501.bin", "gba_bios.bin"), files.map { it.fileName })
        assertEquals("490f666e1afb15b7362b406ed1cea246", files[0].md5)
        assertNull(files[1].md5)
        // Flycast and the PS2 core read a folder inside RetroArch's system folder
        assertEquals("dc", RomMApi.biosFolder("dreamcast"))
        assertEquals("pcsx2/bios", RomMApi.biosFolder("ps2"))
        assertNull(RomMApi.biosFolder("psx"))
    }

    @Test
    fun aPageOfRomsAndAnOlderServersPlainListBothRead() {
        val (page, total) = RomMApi.parseRoms(
            """{"items":[{"id":11,"name":"uCity","fs_name":"uCity.gbc","fs_size_bytes":131072,"platform_id":1,"has_multiple_files":false},
                         {"id":12,"name":null,"fs_name":"Some Game (USA).gbc","fs_size_bytes":5,"platform_id":1}],"total":2,"limit":500,"offset":0}""",
        )
        assertEquals(2, total)
        assertEquals(listOf("uCity", "Some Game"), page.map { it.name })
        val (list, none) = RomMApi.parseRoms("""[{"id":1,"fs_name":"a.nes","platform_id":2}]""")
        assertNull(none)
        assertEquals("a.nes", list.single().fileName)
    }

    @Test
    fun theListCarriesWhatTheServerKnowsOfEachGame() {
        // RomM 4's list without provider metadata still has the summary, metadatum, covers, screenshots and trailer
        val (page, _) = RomMApi.parseRoms(
            """{"items":[{"id":7,"name":"Bully","fs_name":"Bully (USA).iso","platform_id":3,
                "summary":"Jimmy Hopkins arrives at Bullworth Academy.",
                "path_cover_large":"/assets/romm/resources/roms/3/7/cover/big.png?ts=2026-01-01",
                "path_cover_small":"/assets/romm/resources/roms/3/7/cover/small.png?ts=2026-01-01",
                "url_cover":"https://images.igdb.com/igdb/image/upload/t_cover_big/co1.jpg",
                "merged_screenshots":["/assets/romm/resources/roms/3/7/screenshots/0.jpg","roms/3/7/screenshots/1.jpg",
                    "https://screenscraper.fr/image.php?x=1"],
                "youtube_video_id":"dQw4w9WgXcQ",
                "metadatum":{"genres":["Adventure","Shooter"],"companies":["Rockstar Vancouver","Rockstar Games"],
                    "first_release_date":1129593600000,"player_count":"1"}},
               {"id":8,"fs_name":"Unknown.iso","platform_id":3,"summary":null,"url_cover":"","metadatum":null}],"total":2}""",
        )
        val bully = page[0].info
        assertEquals("Jimmy Hopkins arrives at Bullworth Academy.", bully.description)
        assertEquals("Rockstar Vancouver, Rockstar Games", bully.developer)
        assertEquals("Oct 18, 2005", bully.releaseDate)
        assertEquals(listOf("Adventure", "Shooter"), bully.genres)
        assertEquals(
            listOf(
                "romm:/assets/romm/resources/roms/3/7/cover/big.png?ts=2026-01-01",
                "https://images.igdb.com/igdb/image/upload/t_cover_big/co1.jpg",
                "romm:/assets/romm/resources/roms/3/7/cover/small.png?ts=2026-01-01",
            ),
            bully.covers,
        )
        // a host Lumen doesn't reach is left out
        assertEquals(
            listOf("romm:/assets/romm/resources/roms/3/7/screenshots/0.jpg", "romm:/assets/romm/resources/roms/3/7/screenshots/1.jpg"),
            bully.screenshots,
        )
        assertEquals("dQw4w9WgXcQ", bully.youtubeId)
        assertEquals(RomMInfo(), page[1].info)
        assertTrue(RomMApi.isServerImage(bully.covers.first()))
        assertFalse(RomMApi.isServerImage(bully.covers[1]))
    }

    @Test
    fun aRomIsANotInstalledEmulatorGameOfItsSystem() {
        val rom = RomMRom(11, "uCity", "uCity.gbc", 131072, 1, false, null)
        val game = RomMApi.entry("abcd", rom, Emulation.system("gbc")!!, "http://192.168.1.50:8080")
        assertEquals("romm:abcd:11", game.id)
        assertEquals("gbc", game.launchExtras[Emulation.EXTRA_SYSTEM])
        assertTrue(RomMApi.isRomM(game.launchExtras))
        assertEquals(dev.odinportal.lumen.core.library.InstallState.NOT_INSTALLED, game.installState)
    }

    @Test
    fun plainHttpOnlyReachesTheHomeNetwork() {
        for (host in listOf("192.168.1.50", "10.0.0.2", "172.20.1.1", "localhost", "romm.local", "nas", "100.80.1.2")) assertTrue(host, RomMClient.isLocal(host))
        for (host in listOf("romm.example.com", "8.8.8.8", "172.32.0.1")) assertFalse(host, RomMClient.isLocal(host))
        assertEquals("http://192.168.1.50:8080", RomMClient.parseAddress("192.168.1.50:8080/").toString())
        assertNull(RomMClient.parseAddress("  "))
    }

    @Test
    fun turnedOffTheServerIsLeftAloneButItsLoginStays() = kotlinx.coroutines.runBlocking {
        val stored = mutableMapOf<String, dev.odinportal.lumen.core.metadata.Sealed>()
        val store = RomMStore(
            object : dev.odinportal.lumen.core.metadata.SecretCipher {
                override fun encrypt(plaintext: ByteArray) = dev.odinportal.lumen.core.metadata.Sealed(ByteArray(0), plaintext)
                override fun decrypt(sealed: dev.odinportal.lumen.core.metadata.Sealed) = sealed.ciphertext
            },
            object : dev.odinportal.lumen.core.metadata.SealedStorage {
                override suspend fun read(name: String) = stored[name]
                override suspend fun write(name: String, sealed: dev.odinportal.lumen.core.metadata.Sealed?) {
                    if (sealed == null) stored.remove(name) else stored[name] = sealed
                }
            },
        )
        store.save(RomMConfig("http://192.168.1.50:8080", "player", "secret"))
        var asked = 0
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val library = RomMLibrary(context, store) { asked++; throw RomMException("The server didn't answer.") }

        library.setEnabled(false)
        assertTrue(library.discover(emptyMap()).isEmpty())
        assertEquals("an off server isn't contacted", 0, asked)
        assertFalse(library.state.value.enabled)
        assertNull(library.romIdFor("EMULATION", mapOf(RomMApi.EXTRA_ROM_ID to "7", RomMApi.EXTRA_SERVER to "http://192.168.1.50:8080")))
        // the login is still there, and stays off after a restart
        assertEquals(RomMConfig("http://192.168.1.50:8080", "player", "secret", enabled = false), store.load())
        val restarted = RomMLibrary(context, store) { asked++; throw RomMException("The server didn't answer.") }
        restarted.discover(emptyMap())
        assertEquals(0, asked)

        // turned on with the server down: it says so at once, not "Connected" (user, 2026-12-10)
        restarted.setEnabled(true)
        assertEquals("on again, the server is asked without signing in", 1, asked)
        assertEquals("The server didn't answer.", restarted.state.value.error)
        assertNull(restarted.state.value.games)
        assertTrue(store.load()!!.enabled)
    }

    @Test
    fun theServersListIsReusedForAWhile() = kotlinx.coroutines.runBlocking {
        // 2026-12-13: each return to Lumen asked for a server's 20,000 games again, busy as a game started
        val server = java.net.ServerSocket(0)
        var asked = 0
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                    asked++
                    it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n[]".toByteArray())
                }
            }
        }
        val stored = mutableMapOf<String, dev.odinportal.lumen.core.metadata.Sealed>()
        val store = RomMStore(
            object : dev.odinportal.lumen.core.metadata.SecretCipher {
                override fun encrypt(plaintext: ByteArray) = dev.odinportal.lumen.core.metadata.Sealed(ByteArray(0), plaintext)
                override fun decrypt(sealed: dev.odinportal.lumen.core.metadata.Sealed) = sealed.ciphertext
            },
            object : dev.odinportal.lumen.core.metadata.SealedStorage {
                override suspend fun read(name: String) = stored[name]
                override suspend fun write(name: String, sealed: dev.odinportal.lumen.core.metadata.Sealed?) {
                    if (sealed == null) stored.remove(name) else stored[name] = sealed
                }
            },
        )
        store.save(RomMConfig("http://127.0.0.1:${server.localPort}", "player", "secret"))
        val library = RomMLibrary(org.robolectric.RuntimeEnvironment.getApplication(), store)
        var now = 0L
        library.clock = { now }
        try {
            library.discover(emptyMap())
            assertEquals(1, asked)
            now = 5 * 60 * 1000L
            library.discover(emptyMap())
            assertEquals("5 minutes on: the same list", 1, asked)
            now = 11 * 60 * 1000L
            library.discover(emptyMap())
            assertEquals("after 10 minutes: asked again", 2, asked)
            library.setEnabled(false)
            library.setEnabled(true)
            val before = asked
            library.discover(emptyMap())
            assertEquals("turned back on: asked again", before + 1, asked)
        } finally {
            server.close()
        }
    }

    @Test
    fun afterARestartAGameStaysLinkedBeforeTheServerAnswers() = kotlinx.coroutines.runBlocking {
        // seen on the device (2026-12-13): just after Lumen restarted, a game's page lost "RomM: Linked" and its save
        // wouldn't have synced until the server's list arrived
        val stored = mutableMapOf<String, dev.odinportal.lumen.core.metadata.Sealed>()
        val store = RomMStore(
            object : dev.odinportal.lumen.core.metadata.SecretCipher {
                override fun encrypt(plaintext: ByteArray) = dev.odinportal.lumen.core.metadata.Sealed(ByteArray(0), plaintext)
                override fun decrypt(sealed: dev.odinportal.lumen.core.metadata.Sealed) = sealed.ciphertext
            },
            object : dev.odinportal.lumen.core.metadata.SealedStorage {
                override suspend fun read(name: String) = stored[name]
                override suspend fun write(name: String, sealed: dev.odinportal.lumen.core.metadata.Sealed?) {
                    if (sealed == null) stored.remove(name) else stored[name] = sealed
                }
            },
        )
        val address = "http://192.168.1.50:8080"
        store.save(RomMConfig(address, "player", "secret"))
        val botw = mapOf(Emulation.EXTRA_SYSTEM to "switch", Emulation.EXTRA_DOCUMENT_ID to "A60D-BCE9:ROMs/switch/Breath of the Wild.xci")
        val links = mapOf(RomMLibrary.serverKey(address) to mapOf("rom:switch:A60D-BCE9:ROMs/switch/Breath of the Wild.xci" to 1))
        val library = RomMLibrary(org.robolectric.RuntimeEnvironment.getApplication(), store, storedLinks = { links[it].orEmpty() }) {
            throw java.io.IOException("The server didn't answer.")
        }
        library.discover(emptyMap())
        assertEquals(1, library.romIdFor("EMULATION", botw))
        assertNull("another game", library.romIdFor("EMULATION", botw + (Emulation.EXTRA_DOCUMENT_ID to "A60D-BCE9:ROMs/switch/Other.xci")))
        library.setEnabled(false)
        assertNull("off, nothing is linked", library.romIdFor("EMULATION", botw))
        library.setEnabled(true)
        assertEquals("on again", 1, library.romIdFor("EMULATION", botw))
    }

    @Test
    fun aROMsFolderLumenCanOnlyReadIsCalledOutBeforeTheServerIsAsked() = kotlinx.coroutines.runBlocking {
        // a folder picked before RomM kept read access only: every write was refused (user, 2026-12-08)
        val stored = mutableMapOf<String, dev.odinportal.lumen.core.metadata.Sealed>()
        val store = RomMStore(
            object : dev.odinportal.lumen.core.metadata.SecretCipher {
                override fun encrypt(plaintext: ByteArray) = dev.odinportal.lumen.core.metadata.Sealed(ByteArray(0), plaintext)
                override fun decrypt(sealed: dev.odinportal.lumen.core.metadata.Sealed) = sealed.ciphertext
            },
            object : dev.odinportal.lumen.core.metadata.SealedStorage {
                override suspend fun read(name: String) = stored[name]
                override suspend fun write(name: String, sealed: dev.odinportal.lumen.core.metadata.Sealed?) {
                    if (sealed == null) stored.remove(name) else stored[name] = sealed
                }
            },
        )
        store.save(RomMConfig("http://192.168.1.50:8080", "player", "secret"))
        var asked = 0
        val library = RomMLibrary(org.robolectric.RuntimeEnvironment.getApplication(), store) { asked++; throw RomMException("The server didn't answer.") }
        val tree = "content://com.android.externalstorage.documents/tree/A60D-BCE9%3AROMs"
        assertEquals(RomMLibrary.ROMS_READ_ONLY, library.download(7, "Game.gba", 1, "gba", "Game", tree))
        assertEquals(0, asked)
        assertNull(library.state.value.downloading)
    }

    @Test
    fun aPicturesCacheStampWithASpaceStillMakesARequest() {
        // RomM 4's covers end in `?ts=<updated_at>`, which has a space
        assertEquals(
            "/assets/romm/resources/roms/241/2075/cover/big.png?ts=2026-12-05%2006:33:16",
            RomMClient.encodePath("/assets/romm/resources/roms/241/2075/cover/big.png?ts=2026-12-05 06:33:16"),
        )
        assertEquals("/a/%C3%A9%20b%20.png", RomMClient.encodePath("/a/é%20b .png"))
        java.net.URI("http://192.168.1.50:8080" + RomMClient.encodePath("/x.png?ts=2026-12-05 06:33:16"))
    }

    @Test
    fun playTimeNeedsRomM49OrLater() {
        assertTrue(RomMApi.keepsPlaySessions("4.9.0"))
        assertTrue(RomMApi.keepsPlaySessions("v5.1.2"))
        assertTrue(RomMApi.keepsPlaySessions("development"))
        assertFalse(RomMApi.keepsPlaySessions("4.8.1"))
        assertFalse(RomMApi.keepsPlaySessions("3.10.0"))
        assertFalse(RomMApi.keepsPlaySessions(null))
        assertEquals("4.9.0", RomMApi.parseVersion("""{"SYSTEM":{"VERSION":"4.9.0","SHOW_SETUP_WIZARD":false}}"""))
        assertNull(RomMApi.parseVersion("<html>"))
    }

    @Test
    fun sessionsAreSentToTheSecondWithTheirLength() {
        val json = org.json.JSONObject(RomMApi.playUploadJson("dev-1", listOf(RomMPlayUpload(7, 1_765_447_200_900L, 1_765_450_800_100L))))
        assertEquals("dev-1", json.getString("device_id"))
        val session = json.getJSONArray("sessions").getJSONObject(0)
        assertEquals(7, session.getInt("rom_id"))
        assertEquals("2025-12-11T10:00:00Z", session.getString("start_time"))
        assertEquals("2025-12-11T11:00:00Z", session.getString("end_time"))
        assertEquals(3_599_200L, session.getLong("duration_ms"))

        val results = RomMApi.parseUploadResults(
            """{"results":[{"index":1,"status":"duplicate"},{"index":0,"status":"created","id":42}],"created_count":1,"skipped_count":1}""",
        )
        assertEquals(RomMUploadResult("created", 42), results[0])
        assertEquals(RomMUploadResult("duplicate", null), results[1])
    }

    @Test
    fun theServersSessionsAreReadWithOrWithoutATimeZone() {
        val sessions = RomMApi.parsePlaySessions(
            """[{"id":1,"user_id":1,"device_id":"phone","rom_id":7,"save_slot":null,"start_time":"2025-12-11T10:00:00Z","end_time":"2025-12-11T11:00:00Z","duration_ms":3600000,"created_at":"x","updated_at":"x"},
               {"id":2,"user_id":1,"device_id":null,"rom_id":null,"start_time":"2025-12-11T10:00:00","end_time":"2025-12-11T10:30:00","duration_ms":1800000},
               {"id":3,"rom_id":7,"start_time":"2025-12-11T12:00:00+01:00","duration_ms":60000},
               {"id":4,"rom_id":7,"start_time":"not a time","duration_ms":60000}]""",
        )
        assertEquals(listOf(1L, 2L, 3L), sessions.map { it.id })
        assertEquals(RomMPlaySession(1, 7, "phone", 1_765_447_200_000L, 3_600_000L), sessions[0])
        assertEquals(1_765_447_200_000L, sessions[1].startedAt)
        assertNull(sessions[1].romId)
        assertEquals(1_765_450_800_000L, sessions[2].startedAt)
    }

    @Test
    fun theServersSavesAreReadAndThoseItLacksAreLeftOut() {
        val saves = RomMApi.parseSaves(
            """[{"id":3,"rom_id":7,"file_name":"Zelda [2025-12-11_10-00-00].srm","file_extension":"srm","emulator":"mGBA","updated_at":"2025-12-11T10:00:00Z","content_hash":"ABC","file_size_bytes":8192,"missing_from_fs":false},
               {"id":4,"rom_id":7,"file_name":"gone.srm","file_extension":"srm","updated_at":"2025-12-11T10:00:00Z","missing_from_fs":true},
               {"id":5,"rom_id":7,"file_name":"Zelda.state","file_extension":"state","emulator":null,"updated_at":"2025-12-11T11:00:00","content_hash":null}]""",
        )
        assertEquals(listOf(3L, 5L), saves.map { it.id })
        assertEquals(RomMSave(3, 7, "Zelda [2025-12-11_10-00-00].srm", "srm", "mGBA", 1_765_447_200_000L, "abc", 8192), saves[0])
        assertNull(saves[1].emulator)
        assertNull(saves[1].md5)
    }

    @Test
    fun aCoresSaveFolderIsTheSavesEmulatorAndOddCharactersArePlain() {
        assertEquals("mGBA", RomMApi.emulatorName("mGBA"))
        assertEquals("Beetle PSX HW", RomMApi.emulatorName("Beetle PSX HW"))
        assertEquals("a_b", RomMApi.emulatorName("a/b"))
        assertEquals("retroarch", RomMApi.emulatorName(null))
        assertEquals("retroarch", RomMApi.emulatorName("../"))
    }
}
