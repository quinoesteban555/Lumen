package dev.odinportal.lumen.core.romm

import android.content.Context
import dev.odinportal.lumen.core.db.LumenDatabase
import dev.odinportal.lumen.core.db.SaveSyncEntity
import dev.odinportal.lumen.core.library.Emulation
import dev.odinportal.lumen.core.library.GameEntry
import dev.odinportal.lumen.core.library.GameSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** RetroArch saves with a RomM server: which copy wins, and that the device's copy is never lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomMSaveSyncTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = LumenDatabase.createInMemory(context)
    private val prefs = context.getSharedPreferences("romm_saves_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    private val folder = FakeFolder("srm")
    private val melonFolder = FakeFolder("sav")
    private val pspTree = MemoryTree()
    private val edenTree = MemoryTree()
    private var edenLaunched: Map<String, Long>? = null
    private var reachesAppData = true
    private val folders = mapOf(SaveEmulator.RETROARCH to folder, SaveEmulator.MELONDS to melonFolder, SaveEmulator.PPSSPP to PspSaveFolder(pspTree), SaveEmulator.EDEN to SwitchSaveFolder(edenTree))
    private val server = FakeServer()
    private var now = 1_000L

    private val sync = RomMSaveSync(
        romm = db.rommDao(),
        prefs = prefs,
        server = { "k" to server },
        romIdFor = { _, extras -> if (extras[Emulation.EXTRA_DOCUMENT_ID]?.let { it.endsWith("Zelda.gba") || it.endsWith("Zelda.xci") } == true) 7 else null },
        folderFor = { emulator, _, _ -> folders.getValue(emulator) },
        idOf = { emulator, game ->
            when {
                emulator != SaveEmulator.EDEN -> "ULUS10041"
                game.launchExtras[Emulation.EXTRA_DOCUMENT_ID]?.endsWith(".xci") == true -> null
                else -> "01007EF00011E000"
            }
        },
        edenLaunches = { edenLaunched },
        appDataReach = { reachesAppData },
        device = { _, _ -> "lumen-device" },
        clock = { now },
    )

    private val zelda = GameEntry(
        id = "rom:gba:Zelda", title = "Zelda", packageName = "com.retroarch.aarch64", component = null, source = GameSource.EMULATION,
        lastPlayedAtMillis = null, totalPlayMillis = 0, launchExtras = mapOf(Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/gba/Zelda.gba"),
    )

    @After
    fun tearDown() = db.close()

    private fun on() = sync.turnOn(SaveEmulator.RETROARCH, "content://saves")

    private fun record(localMd5: String?, serverId: Long?) = runBlocking { db.rommDao().upsertSaveSync(SaveSyncEntity(zelda.id, "k", localMd5, serverId, 0)) }

    private fun serverSave(id: Long, bytes: ByteArray, at: Long, emulator: String? = "mGBA") =
        RomMSave(id, 7, "Zelda.srm", "srm", emulator, at, md5(bytes), bytes.size.toLong()).also { server.saves[it] = bytes }

    @Test
    fun theDecisionTableTakesTheSideThatChangedAndAsksWhenBothDid() {
        val last = SaveSyncEntity("g", "k", "a", 1, 0)
        fun server(id: Long, md5: String?) = RomMSave(id, 7, "s.srm", "srm", null, 0, md5, 1)
        assertEquals(SaveStep.NONE, SaveDecision.beforeLaunch("a", null, last))
        assertEquals("the device has none", SaveStep.DOWNLOAD, SaveDecision.beforeLaunch(null, server(1, "a"), last))
        assertEquals(SaveStep.NONE, SaveDecision.beforeLaunch("a", server(1, "a"), last))
        assertEquals("only the device changed: it goes up after play", SaveStep.NONE, SaveDecision.beforeLaunch("b", server(1, "a"), last))
        assertEquals(SaveStep.DOWNLOAD, SaveDecision.beforeLaunch("a", server(2, "c"), last))
        assertEquals(SaveStep.ASK, SaveDecision.beforeLaunch("b", server(2, "c"), last))
        assertEquals("both changed to the same save", SaveStep.RECORD, SaveDecision.beforeLaunch("c", server(2, "c"), last))
        assertEquals("first sync, different copies", SaveStep.ASK, SaveDecision.beforeLaunch("b", server(2, "c"), null))
        assertTrue(SaveDecision.uploadAfterPlay("b", last))
        assertFalse(SaveDecision.uploadAfterPlay("a", last))
        assertFalse(SaveDecision.uploadAfterPlay(null, last))
    }

    @Test
    fun onlyRetroArchGamesAreSyncedAndOnlyWhileItIsOn() {
        assertFalse(sync.covers(zelda))
        on()
        assertTrue(sync.covers(zelda))
        assertFalse(sync.covers(zelda.copy(packageName = "me.magnum.melonds")))
        sync.turnOff(SaveEmulator.RETROARCH)
        assertFalse(sync.covers(zelda))
        assertEquals("the folder is kept for next time", "content://saves", sync.lastFolder(SaveEmulator.RETROARCH))
    }

    @Test
    fun aMissingSaveComesDownIntoTheCoresFolderTheServerNames() = runBlocking {
        on()
        folder.cores += "mGBA"
        val bytes = byteArrayOf(1, 2, 3)
        serverSave(5, bytes, 100)
        assertEquals(SaveCheck.Ready(restored = true), sync.beforeLaunch(zelda))
        assertArrayEquals(bytes, folder.files["mGBA/Zelda.srm"])
        // nothing changed since: nothing happens before the next play, and nothing goes up after it
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(zelda))
        sync.afterPlay(listOf(zelda))
        assertTrue(server.uploads.isEmpty())
    }

    @Test
    fun aSaveChangedOnlyHereGoesUpAfterPlayOnce() = runBlocking {
        on()
        val old = byteArrayOf(1)
        serverSave(5, old, 100)
        folder.files["mGBA/Zelda.srm"] = old
        record(md5(old), 5)
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(9)
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(zelda))
        sync.afterPlay(listOf(zelda))
        assertEquals(listOf("mGBA:Zelda.srm"), server.uploads.map { "${it.first}:${it.second}" })
        sync.afterPlay(listOf(zelda))
        assertEquals(1, server.uploads.size)
    }

    @Test
    fun aSaveChangedOnlyOnTheServerReplacesTheDevicesWhichIsAlreadyThere() = runBlocking {
        on()
        val old = byteArrayOf(1)
        folder.files["mGBA/Zelda.srm"] = old
        record(md5(old), 5)
        serverSave(6, byteArrayOf(2), 200)
        assertEquals(SaveCheck.Ready(restored = true), sync.beforeLaunch(zelda))
        assertArrayEquals(byteArrayOf(2), folder.files["mGBA/Zelda.srm"])
        assertTrue("the device's copy was on the server already", folder.backups.isEmpty())
    }

    @Test
    fun whenBothChangedThePlayerChoosesAndTheDevicesCopyIsKept() = runBlocking {
        on()
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(3)
        folder.modified = 50
        record(md5(byteArrayOf(1)), 5)
        serverSave(6, byteArrayOf(2), 200)
        assertEquals(SaveCheck.Ask(deviceAt = 50, serverAt = 200), sync.beforeLaunch(zelda))
        assertArrayEquals("nothing changes until the player picks", byteArrayOf(3), folder.files["mGBA/Zelda.srm"])

        assertNull(sync.resolve(zelda, keepDevice = false))
        assertArrayEquals(byteArrayOf(2), folder.files["mGBA/Zelda.srm"])
        assertArrayEquals(byteArrayOf(3), folder.backups.single())
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(zelda))
    }

    @Test
    fun keepingTheDevicesSaveSendsItUp() = runBlocking {
        on()
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(3)
        record(md5(byteArrayOf(1)), 5)
        serverSave(6, byteArrayOf(2), 200)
        assertNull(sync.resolve(zelda, keepDevice = true))
        assertEquals(1, server.uploads.size)
        assertArrayEquals(byteArrayOf(3), folder.files["mGBA/Zelda.srm"])
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(zelda))
    }

    @Test
    fun aServerThatDoesNotAnswerLetsTheGameStart() = runBlocking {
        on()
        server.down = true
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(zelda))
    }

    @Test
    fun eachEmulatorIsTurnedOnByItself() {
        val melon = zelda.copy(packageName = "me.magnum.melondualds")
        on()
        assertFalse(sync.covers(melon))
        sync.turnOn(SaveEmulator.MELONDS, "content://roms")
        assertTrue(sync.covers(melon))
        assertFalse(sync.covers(zelda.copy(packageName = "org.ppsspp.ppssppgold")))
        sync.turnOff(SaveEmulator.RETROARCH)
        assertTrue("turning RetroArch off leaves melonDS on", sync.covers(melon))
        assertEquals(setOf(SaveEmulator.MELONDS), sync.folders.value.keys)
    }

    @Test
    fun aMelonDsSaveGoesUpAsMelonDsAndRetroArchSavesAreNotItsOwn() = runBlocking {
        val melon = zelda.copy(packageName = "me.magnum.melonds")
        sync.turnOn(SaveEmulator.MELONDS, "content://roms")
        serverSave(5, byteArrayOf(1), 100)
        assertEquals("a RetroArch .srm isn't brought down for melonDS", SaveCheck.Ready(), sync.beforeLaunch(melon))
        assertTrue(melonFolder.files.isEmpty())

        melonFolder.files["Zelda.sav"] = byteArrayOf(4)
        sync.afterPlay(listOf(melon))
        assertEquals(listOf("melonds:Zelda.sav"), server.uploads.map { "${it.first}:${it.second}" })

        melonFolder.files.clear()
        assertEquals(SaveCheck.Ready(restored = true), sync.beforeLaunch(melon))
        assertArrayEquals(byteArrayOf(4), melonFolder.files["Zelda.sav"])
    }

    @Test
    fun aPpssppGamesSaveFoldersGoUpAsOneZipAndComeBack() = runBlocking {
        val psp = zelda.copy(packageName = "org.ppsspp.ppsspp")
        sync.turnOn(SaveEmulator.PPSSPP, "content://psp")
        pspTree.put("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN", byteArrayOf(1, 2))
        pspTree.put("PSP/SAVEDATA/ULUS10041DATA00/PARAM.SFO", byteArrayOf(3))
        pspTree.put("PSP/SAVEDATA/ULES00001SAVE/DATA.BIN", byteArrayOf(9))
        sync.afterPlay(listOf(psp))
        assertEquals(listOf("ppsspp:ULUS10041.zip"), server.uploads.map { "${it.first}:${it.second}" })
        val sent = server.saves.entries.single { it.key.fileName == "ULUS10041.zip" }.value
        assertEquals(listOf("ULUS10041DATA00/DATA.BIN", "ULUS10041DATA00/PARAM.SFO"), unzipSave(sent).map { it.first })
        sync.afterPlay(listOf(psp))
        assertEquals("unchanged: not sent again", 1, server.uploads.size)

        // on a device without it, the folders come back
        pspTree.remove("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN")
        pspTree.remove("PSP/SAVEDATA/ULUS10041DATA00/PARAM.SFO")
        db.rommDao().forgetSaveSync("k")
        assertEquals(SaveCheck.Ready(restored = true), sync.beforeLaunch(psp))
        assertArrayEquals(byteArrayOf(1, 2), pspTree.files["PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN"])
        assertArrayEquals("another game's save is left alone", byteArrayOf(9), pspTree.files["PSP/SAVEDATA/ULES00001SAVE/DATA.BIN"])
        sync.afterPlay(listOf(psp))
        assertEquals("what came down isn't sent back", 1, server.uploads.size)
    }

    @Test
    fun anEdenSaveGoesUpWithoutItsProfileAndComesBackIntoThisDevicesProfile() = runBlocking {
        val switch = zelda.copy(packageName = "dev.eden.eden_emulator.nightly")
        val here = "nand/user/save/0000000000000000/A5BF017C06C0648616731DD61EB00396"
        sync.turnOn(SaveEmulator.EDEN, RomMSaveSync.APP_DATA)
        assertTrue(sync.covers(switch))
        edenTree.put("$here/01007EF00011E000/0/game_data.sav", byteArrayOf(1))
        edenTree.put("$here/01007EF00011E000/option.sav", byteArrayOf(2))
        sync.afterPlay(listOf(switch))
        assertEquals(listOf("eden:01007EF00011E000.zip"), server.uploads.map { "${it.first}:${it.second}" })
        val sent = server.saves.entries.single().value
        assertEquals(listOf("01007EF00011E000/0/game_data.sav", "01007EF00011E000/option.sav"), unzipSave(sent, depth = 8).map { it.first })

        // another device, with its own profile
        edenTree.files.clear()
        edenTree.dirs.clear()
        edenTree.dirs += ""
        edenTree.folder(edenTree.folder(edenTree.folder(edenTree.folder(edenTree.folder("", "nand"), "user"), "save"), "0000000000000000"), "F64B9479FE9A0A69D8962846C5866CCB")
        db.rommDao().forgetSaveSync("k")
        assertEquals(SaveCheck.Ready(restored = true), sync.beforeLaunch(switch))
        assertArrayEquals(byteArrayOf(1), edenTree.files["nand/user/save/0000000000000000/F64B9479FE9A0A69D8962846C5866CCB/01007EF00011E000/0/game_data.sav"])
        sync.afterPlay(listOf(switch))
        assertEquals("what came down isn't sent back", 1, server.uploads.size)
    }

    @Test
    fun anXciWithoutItsTitleInItsNameLearnsItFromWhatEdenStarted() = runBlocking {
        val luigi = zelda.copy(packageName = "dev.eden.eden_emulator.nightly", launchExtras = mapOf(Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/switch/Zelda.xci"))
        val here = "nand/user/save/0000000000000000/A5BF017C06C0648616731DD61EB00396"
        sync.turnOn(SaveEmulator.EDEN, RomMSaveSync.APP_DATA)
        edenTree.put("$here/0100DCA0064A6000/LM1Ahotel.save", byteArrayOf(5))
        now = 1_797_131_714_000L
        assertEquals(SaveCheck.Ready(), sync.beforeLaunch(luigi))
        // Eden started it a second later; another game long before
        edenLaunched = mapOf("0100DCA0064A6000" to now + 1_000, "0100A5C00D162000" to now - 3_600_000)
        sync.afterPlay(listOf(luigi))
        assertEquals(listOf("eden:0100DCA0064A6000.zip"), server.uploads.map { "${it.first}:${it.second}" })

        // known from then on, without Eden's record
        edenLaunched = null
        edenTree.put("$here/0100DCA0064A6000/LM1Ahotel.save", byteArrayOf(6))
        sync.afterPlay(listOf(luigi))
        assertEquals(2, server.uploads.size)
    }

    @Test
    fun aLinkedGameWhoseSavesLumenCantReachIsReportedAfterPlay() = runBlocking {
        val switch = zelda.copy(packageName = "dev.eden.eden_emulator.nightly")
        val unlinked = switch.copy(id = "rom:switch:Other", launchExtras = mapOf(Emulation.EXTRA_DOCUMENT_ID to "primary:ROMs/switch/Other.nsp"))
        sync.turnOn(SaveEmulator.EDEN, RomMSaveSync.APP_DATA)
        on()
        reachesAppData = false
        assertEquals("Shizuku off: the linked Eden game only", SavesSent(needShizuku = listOf(switch)), sync.afterPlay(listOf(switch, unlinked, zelda)))
        assertTrue(server.uploads.isEmpty())
        assertEquals("one play not sent; its save unread", SaveState(ahead = 1, behind = 0, syncedAt = null), sync.state(switch))
        reachesAppData = true
        edenTree.put("nand/user/save/0000000000000000/A5BF017C06C0648616731DD61EB00396/01007EF00011E000/game.sav", byteArrayOf(1))
        assertEquals(SavesSent(sent = listOf(switch)), sync.afterPlay(listOf(switch)))
        assertEquals(1, server.uploads.size)
        assertEquals(SaveState(0, 0, now), sync.state(switch))
    }

    @Test
    fun aSaveThatCouldntGoIsTriedAgainWithoutCountingAnotherPlay() = runBlocking {
        on()
        val old = byteArrayOf(1)
        serverSave(5, old, 100)
        folder.files["mGBA/Zelda.srm"] = old
        record(md5(old), 5)
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(9)
        server.down = true
        assertEquals(SavesSent(failed = listOf(zelda)), sync.afterPlay(listOf(zelda)))
        assertEquals(setOf(zelda.id), sync.unsent())
        // still offline: tried again, the device is still one play ahead, not two
        assertEquals(SavesSent(failed = listOf(zelda)), sync.afterPlay(listOf(zelda), retry = true))
        assertEquals(1, sync.state(zelda)?.ahead)
        server.down = false
        assertEquals(SavesSent(sent = listOf(zelda)), sync.afterPlay(listOf(zelda), retry = true))
        assertEquals(1, server.uploads.size)
        assertTrue(sync.unsent().isEmpty())
    }

    @Test
    fun aWaitingSaveTheServerAlreadyHasNoLongerWaits() = runBlocking {
        on()
        val save = byteArrayOf(1)
        folder.files["mGBA/Zelda.srm"] = save
        // sent from another try (or synced before launch) after this one was counted as waiting
        record(md5(save), 5)
        prefs.edit().putInt("unsent." + zelda.id, 1).commit()
        assertEquals(setOf(zelda.id), sync.unsent())
        assertEquals(SavesSent(), sync.afterPlay(listOf(zelda), retry = true))
        assertTrue(server.uploads.isEmpty())
        assertTrue(sync.unsent().isEmpty())
    }

    @Test
    fun theGamesPageSaysWhetherTheLastSaveReachedTheServer() = runBlocking {
        on()
        assertNull("nothing synced yet", sync.state(zelda))
        val changes = sync.changed.value
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(1)
        server.down = true
        assertEquals(SavesSent(failed = listOf(zelda)), sync.afterPlay(listOf(zelda)))
        assertEquals("the server down: behind unknown", SaveState(1, null, null), sync.state(zelda))
        assertTrue("the page reads it again", sync.changed.value > changes)
        server.down = false
        now = 5_000
        assertEquals("it goes after the next play", SavesSent(sent = listOf(zelda)), sync.afterPlay(listOf(zelda)))
        assertEquals("the latest", SaveState(0, 0, 5_001), sync.state(zelda))
        assertEquals("unchanged: nothing sent, nothing said", SavesSent(), sync.afterPlay(listOf(zelda)))
        sync.turnOff(SaveEmulator.RETROARCH)
        assertNull("sync off", sync.state(zelda))
    }

    @Test
    fun theGamesPageCountsSavesAheadAndBehind() = runBlocking {
        // the player asked (2026-12-13): say whether it's the latest save, or how many ahead or behind
        on()
        val synced = byteArrayOf(1)
        serverSave(5, synced, 100)
        folder.files["mGBA/Zelda.srm"] = synced
        record(md5(synced), 5)
        assertEquals(SaveState(0, 0, 0), sync.state(zelda))
        // another device sent two since
        serverSave(6, byteArrayOf(2), 200)
        serverSave(7, byteArrayOf(3), 300)
        assertEquals("2 behind", SaveState(0, 2, 0), sync.state(zelda))
        // played here twice with the server down: two ahead as well
        server.down = true
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(8)
        sync.afterPlay(listOf(zelda))
        folder.files["mGBA/Zelda.srm"] = byteArrayOf(9)
        sync.afterPlay(listOf(zelda))
        server.down = false
        assertEquals("2 ahead, 2 behind", SaveState(2, 2, 0), sync.state(zelda))
    }

    @Test
    fun aSaveTheServerAlreadyHasIsTheLatestEvenNeverSyncedHere() {
        val save = RomMSave(5, 7, "Zelda.srm", "srm", null, 100, "a", 1)
        assertEquals(SaveState(0, 0, null), SaveCompare.of("a", localKnown = true, unsent = 0, last = null, server = listOf(save)))
        assertEquals("only on the server", SaveState(0, 1, null), SaveCompare.of(null, localKnown = true, unsent = 0, last = null, server = listOf(save)))
        assertEquals("only here", SaveState(1, 0, null), SaveCompare.of("b", localKnown = true, unsent = 0, last = null, server = emptyList()))
        assertNull("nothing anywhere", SaveCompare.of(null, localKnown = true, unsent = 0, last = null, server = emptyList()))
    }

    @Test
    fun edensRecordGivesTheOneTitleStartedThen() {
        val launches = EdenLaunches.parse("""{"0100DCA0064A6000":{"timestamp":1797131715,"launch_count":7},"0100A5C00D162000":{"timestamp":1797021932}}""")!!
        assertEquals(1_797_131_715_000L, launches["0100DCA0064A6000"])
        assertEquals("0100DCA0064A6000", EdenLaunches.startedWith(launches, 1_797_131_714_000L))
        assertNull("nothing started then", EdenLaunches.startedWith(launches, 1_797_200_000_000L))
        assertNull("two started then: not a guess", EdenLaunches.startedWith(mapOf("0100DCA0064A6000" to 10_000L, "0100A5C00D162000" to 11_000L), 9_000L))
        assertNull(EdenLaunches.parse("not json"))
    }

    private inner class FakeFolder(private val extension: String) : SaveFolder {
        val files = LinkedHashMap<String, ByteArray>()
        val cores = mutableListOf<String>()
        val backups = mutableListOf<ByteArray>()
        var modified = 10L

        override fun find(name: String): LocalSave? = files.entries.firstOrNull { it.key.substringAfterLast('/') == "$name.$extension" }?.let { (path, bytes) ->
            LocalSave(path.substringBeforeLast('/', "").ifEmpty { null }, path.substringAfterLast('/'), modified, bytes)
        }

        override fun folders(): List<String> = cores + files.keys.mapNotNull { it.substringBeforeLast('/', "").ifEmpty { null } }

        override fun write(folder: String?, name: String, bytes: ByteArray) {
            files[if (folder == null) name else "$folder/$name"] = bytes
        }

        override fun backUp(save: LocalSave, at: Long) {
            backups += save.bytes
        }
    }

    private inner class FakeServer : RomMSaveServer {
        val saves = LinkedHashMap<RomMSave, ByteArray>()
        val uploads = mutableListOf<Pair<String, String>>()
        var down = false
        private var nextId = 100L

        override fun saves(romId: Int): List<RomMSave> {
            if (down) throw java.io.IOException("down")
            return saves.keys.filter { it.romId == romId }
        }

        override fun saveContent(save: RomMSave, maxBytes: Int): ByteArray = saves.getValue(save)

        override fun uploadSave(romId: Int, emulator: String, deviceId: String, fileName: String, bytes: ByteArray): RomMSave {
            if (down) throw java.io.IOException("down")
            uploads += emulator to fileName
            now += 1
            return RomMSave(nextId++, romId, fileName, fileName.substringAfterLast('.'), emulator, now, md5(bytes), bytes.size.toLong()).also { saves[it] = bytes }
        }

        override fun version(): String = "5.4.1"
        override fun registerDevice(name: String, clientVersion: String, hostname: String) = "lumen-device"
        override fun uploadPlay(deviceId: String, sessions: List<RomMPlayUpload>) = emptyMap<Int, RomMUploadResult>()
        override fun playSessions(startAfter: Long) = emptyList<RomMPlaySession>()
    }
}
