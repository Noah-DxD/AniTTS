package dev.animetts.voices

import dev.animetts.storage.digestFile
import dev.animetts.tts.NavigationBanks
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import dev.animetts.tts.OpusDecoder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class VoiceLibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = FixtureServer()
    private val voice = "0f0e0d0c-0000-4000-8000-000000000001"
    private val identity = NavigationPackArchive.Identity(voice, "a".repeat(64), "参照です。", "FISH",
        "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    private val decoder = OpusDecoder { data, n -> ByteArray(n) { data.last() } }
    private var free = 1L shl 40
    private val budget = 1L shl 30

    @After fun stop() = server.close()

    private inner class Device(val root: File = folder.newFolder()) {
        val banks = NavigationBanks(File(root, "banks"), decoder)
        val store = VoiceStore(File(root, "voices"), banks)
        val staging = File(root, "staging")
        val installer = VoiceInstaller(store, banks, staging, VoiceDownload(true) {}, 11) { free }
        fun install(release: VoiceRelease, tier: Tier, limit: Long = budget, cancelled: () -> Boolean = { false },
                    progress: (Phase, Long, Long) -> Unit = { _, _, _ -> }) =
            installer.install(server.url, release, release.size(tier)!!, limit, { it() }, cancelled, progress)
        fun works(): Boolean = store.get(voice)!!.let { v ->
            store.intact(v) && banks.scope(v.identity) == v.fingerprint && banks.sources(v.identity)!!.all { source ->
                NavigationLibrary.open(File(root, "banks/$voice.anv"), v.identity, verifyAll = true).candidates(source).isNotEmpty()
            }
        }
    }

    private fun opus(seed: Int, size: Int = 3000) = ByteArray(size) { (seed + it % 7).toByte() }.also { payload ->
        "OggS".toByteArray().copyInto(payload)
        payload[4] = 0; payload[26] = 1; payload[27] = 19
        "OpusHead".toByteArray().copyInto(payload, 28)
        payload[37] = 1; payload[46] = 0
        payload[60] = seed.toByte(); payload[61] = (seed shr 8).toByte()
        payload[payload.lastIndex] = 1
    }

    /** Three instructions with 4, 2 and 1 takes. */
    private fun pack(changed: Int = 0, id: NavigationPackArchive.Identity = identity): File {
        val pcm = folder.newFile().apply { writeBytes(ByteArray(200) { 1 }) }
        val rows = listOf("右折してください。" to 4, "左折してください。" to 2, "目的地に到着しました。" to 1).flatMapIndexed { i, (text, takes) ->
            NavigationVariations.forText(text).take(takes).mapIndexed { n, wording ->
                val seed = 16 * i + n + 1 + if (i == 0 && n == 3) changed else 0
                NavigationLibrary.Recording(text, wording, 1, pcm, folder.newFile().apply { writeBytes(opus(seed)) })
            }
        }
        return folder.newFile().also { NavigationLibrary.write(it, id, rows); reorderSettings(it) }
    }

    /** Packs are published on a PC, whose JSON key order differs from the phone's. */
    private fun reorderSettings(file: File) {
        val all = file.readBytes()
        val header = ByteBuffer.wrap(all)
        val size = header.getInt(4)
        val length = header.getInt(40)
        val old = all.decodeToString(44, 44 + length)
        val json = JSONObject(old)
        val text = json.keys().asSequence().toList().reversed()
            .joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + JSONObject.valueToString(json[it]) }.toByteArray()
        assertTrue(text.size == length && text.decodeToString() != old)
        text.copyInto(all, 44)
        MessageDigest.getInstance("SHA-256").digest(all.copyOfRange(40, 40 + size)).copyInto(all, 8)
        file.writeBytes(all)
    }

    private fun publish(pack: File, version: Int = 1, edit: (JSONObject) -> Unit = {}): VoiceRelease {
        val bank = NavigationLibrary.openAny(pack)
        val out = folder.newFolder()
        val parts = NavigationLibrary.layers(bank, out)
        val files = parts.mapIndexed { i, file ->
            val path = "$voice/$version/module-${i + 1}.anv"
            server.files[path] = file.readBytes()
            JSONObject().put("file", path).put("bytes", file.length()).put("sha256", digestFile(file))
        }
        val sizes = parts.indices.map { i ->
            val merged = File(out, "size-$i")
            val lib = NavigationLibrary.assemble(merged, parts.take(i + 1).map(NavigationLibrary::openAny))
            JSONObject().put("tier", Tier.entries[i].id).put("modules", i + 1).put("instructions", lib.instructions)
                .put("recordings", lib.recordings).put("bytes", merged.length()).put("fingerprint", lib.fingerprint)
        }
        val row = JSONObject().put("id", voice).put("version", version).put("library", 3).put("name", "Test voice")
            .put("language", "ja-JP").put("modules", JSONArray(files)).put("sizes", JSONArray(sizes))
        edit(row)
        val text = JSONObject().put("format", 1).put("voices", JSONArray(listOf(row))).toString()
        server.files["catalog.json"] = text.toByteArray()
        return VoiceCatalog.parse(VoiceDownload(true) {}.text(server.url, VoiceCatalog.MAX_BYTES)).voices.single()
    }

    private fun fails(expected: Problem, action: () -> Unit) {
        val error = assertThrows(VoiceException::class.java) { action() }
        assertEquals(expected, error.problem)
    }

    @Test fun modulesAddTakesAndKeepEveryInstructionAtEachSize() {
        val pack = pack()
        val release = publish(pack)
        assertEquals(listOf(3, 5, 6, 7), release.sizes.map { it.recordings })
        assertTrue(release.sizes.all { it.instructions == 3 })
        // The complete size reproduces the original pack bit for bit.
        assertEquals(NavigationLibrary.openAny(pack).fingerprint, release.size(Tier.COMPLETE)!!.fingerprint)
        assertEquals(pack.length(), release.size(Tier.COMPLETE)!!.bytes)
        val editions = pack.inputStream().use { NavigationLibrary.choices(null, it) }
        assertEquals(editions.map { it.bytes to it.recordings }, release.sizes.map { it.bytes to it.recordings })
    }

    @Test fun growsByDownloadingOnlyMissingModulesAndShrinksOffline() {
        val release = publish(pack())
        val phone = Device()
        phone.install(release, Tier.ESSENTIAL)
        assertTrue(phone.works())
        assertEquals(3, phone.store.get(voice)!!.recordings)
        server.requests.clear()
        val plan = phone.installer.plan(release, release.size(Tier.COMPLETE)!!)
        assertEquals(release.modules.drop(1).sumOf { it.bytes }, plan.download)
        phone.install(release, Tier.COMPLETE)
        assertEquals(release.modules.drop(1).map { it.path }, server.requests.toList())
        assertTrue(phone.works())
        assertEquals(7, phone.store.get(voice)!!.recordings)
        server.close()
        for (tier in listOf(Tier.STANDARD, Tier.ESSENTIAL)) {
            phone.install(release, tier)
            assertTrue(phone.works())
            assertEquals(release.size(tier)!!.bytes, phone.banks.bytes(voice))
        }
        assertFalse(phone.staging.resolve(voice).exists())
    }

    @Test fun updateReusesUnchangedModulesAndAFailedUpdateKeepsTheOldLibrary() {
        val first = publish(pack())
        val phone = Device()
        phone.install(first, Tier.COMPLETE)
        val scope = phone.banks.playbackScope(identity)
        val second = publish(pack(changed = 100), version = 2)
        val changed = second.modules.last()
        val good = server.files.getValue(changed.path)
        server.requests.clear()
        server.files[changed.path] = good.copyOf().also { it[it.size - 20] = 77 }
        fails(Problem.DAMAGED) { phone.install(second, Tier.COMPLETE) }
        assertEquals(scope, phone.banks.playbackScope(identity))
        assertEquals(1, phone.store.get(voice)!!.release!!.version)
        assertTrue(phone.works())
        server.files[changed.path] = good
        phone.install(second, Tier.COMPLETE)
        assertEquals(listOf(changed.path, changed.path), server.requests.toList())
        assertEquals(2, phone.store.get(voice)!!.release!!.version)
        assertNotEquals(scope, phone.banks.playbackScope(identity))
        assertTrue(phone.works())
    }

    @Test fun resumesAfterDropsCancelAndRestart() {
        val release = publish(pack())
        val module = release.modules.first()
        val phone = Device()
        server.cut = 4000
        phone.install(release, Tier.ESSENTIAL)
        assertEquals(listOf(module.path, "${module.path}@4000-", "${module.path}@8000-").take(server.requests.count { "module" in it }),
            server.requests.filter { "module" in it })
        assertTrue(server.requests.count { "module" in it } > 1)
        assertTrue(phone.works())

        val other = Device()
        server.cut = Int.MAX_VALUE
        var seen = 0L
        assertThrows(CancellationException::class.java) {
            server.cut = 5000
            other.install(release, Tier.ESSENTIAL, cancelled = { seen >= 5000 }) { _, done, _ -> seen = done }
        }
        assertNull(other.store.get(voice))
        server.cut = Int.MAX_VALUE
        val restarted = Device(other.root)
        val plan = restarted.installer.plan(release, release.size(Tier.ESSENTIAL)!!)
        assertEquals(5000, plan.staged)
        assertEquals(module.bytes - 5000, plan.download)
        server.requests.clear()
        restarted.install(release, Tier.ESSENTIAL)
        assertEquals(listOf("${module.path}@5000-"), server.requests.toList())
        assertTrue(restarted.works())
    }

    @Test fun recoversWhenTheServerIgnoresRangesOrChangesTheFile() {
        val release = publish(pack())
        val item = release.modules.first()
        val directory = folder.newFolder()
        File(directory, item.sha256 + ".part").writeBytes(ByteArray(700) { 9 })
        server.ranges = false
        val file = VoiceDownload(true) {}.file(fileUrl(server.url, item), item, directory, { false }) {}
        assertEquals(item.sha256, digestFile(file))
        server.ranges = true
        file.delete()
        File(directory, item.sha256 + ".part").writeBytes(ByteArray(700) { 9 })
        fails(Problem.DAMAGED) { VoiceDownload(true) {}.file(fileUrl(server.url, item), item, directory, { false }) {} }
        assertTrue(directory.listFiles()!!.isEmpty())
        VoiceDownload(true) {}.file(fileUrl(server.url, item), item, directory, { false }) {}
        server.files[item.path] = ByteArray(50)
        fails(Problem.DAMAGED) { VoiceDownload(true) {}.file(fileUrl(server.url, item), item, folder.newFolder(), { false }) {} }
    }

    @Test fun startupClearsInterruptedImportsAndKeepsRecentDownloads() {
        val device = Device()
        val import = File(device.staging, "import-123.anv").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val download = File(device.staging, "$voice/part").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(20)) }
        assertEquals(30, device.installer.stagedBytes())
        device.installer.expire()
        assertFalse(import.exists())
        assertEquals(20, device.installer.stagedBytes())
        device.installer.expire(download.lastModified() + 8L * 24 * 3600 * 1000)
        assertEquals(0, device.installer.stagedBytes())
    }

    @Test fun reportsUnderstandableProblems() {
        val release = publish(pack())
        val phone = Device()
        fails(Problem.LIMIT) { phone.install(release, Tier.COMPLETE, limit = release.size(Tier.COMPLETE)!!.bytes - 1) }
        free = 1000
        fails(Problem.SPACE) { phone.install(release, Tier.ESSENTIAL) }
        free = 1L shl 40
        fails(Problem.UNSUPPORTED) { phone.install(release.copy(minApp = 99), Tier.ESSENTIAL) }
        fails(Problem.UNSUPPORTED) { phone.install(release.copy(format = 4), Tier.ESSENTIAL) }
        server.status = 503
        fails(Problem.SERVER) { phone.install(release, Tier.ESSENTIAL) }
        server.status = 404
        fails(Problem.GONE) { phone.install(release, Tier.ESSENTIAL) }
        server.status = 0
        server.redirect = "http://example.com/other.anv"
        fails(Problem.SERVER) { phone.install(release, Tier.ESSENTIAL) }
        server.redirect = null
        server.cut = 100
        phone.staging.deleteRecursively()
        server.ranges = false
        fails(Problem.INTERRUPTED) { phone.install(release, Tier.ESSENTIAL) }
        server.close()
        phone.staging.deleteRecursively()
        fails(Problem.OFFLINE) { phone.install(release, Tier.ESSENTIAL) }
        assertNull(phone.store.get(voice))
        assertEquals(0L, phone.banks.bytes())
        assertEquals(Problem.INCOMPATIBLE.text, describe(java.io.EOFException()))
        assertEquals(Problem.UNKNOWN.text, describe(IllegalStateException("/data/user/0/secret")))
    }

    @Test fun rejectsAPackForAnotherVoiceOrAMismatchedDescription() {
        val stranger = identity.copy(profileId = "0f0e0d0c-0000-4000-8000-000000000002")
        val phone = Device()
        fails(Problem.INCOMPATIBLE) { phone.install(publish(pack(id = stranger)), Tier.ESSENTIAL) }
        val wrong = publish(pack()) { it.getJSONArray("sizes").getJSONObject(0).put("fingerprint", "b".repeat(64)) }
        fails(Problem.DAMAGED) { phone.install(wrong, Tier.ESSENTIAL) }
        assertEquals(0L, phone.banks.bytes())
        assertFalse(phone.staging.resolve(voice).exists())
    }

    @Test fun recordAndPackStayPairedAcrossAProcessDeath() {
        val phone = Device()
        val first = publish(pack())
        phone.install(first, Tier.ESSENTIAL)
        val old = File(phone.root, "voices/$voice.json").readText()
        val oldPack = File(phone.root, "banks/$voice.anv").readBytes()
        phone.install(first, Tier.COMPLETE)
        val new = File(phone.root, "voices/$voice.json").readText()
        val newPack = File(phone.root, "banks/$voice.anv").readBytes()

        // Died after publishing the pack, before the record.
        File(phone.root, "voices/$voice.json").writeText(old)
        File(phone.root, "voices/$voice.next").writeText(new)
        Device(phone.root).run {
            store.recover()
            assertEquals(Tier.COMPLETE, store.get(voice)!!.tier)
            assertTrue(works())
        }
        // Died before publishing the pack.
        File(phone.root, "voices/$voice.json").writeText(old)
        File(phone.root, "voices/$voice.next").writeText(new)
        File(phone.root, "banks/$voice.anv").writeBytes(oldPack)
        Device(phone.root).run {
            store.recover()
            assertEquals(Tier.ESSENTIAL, store.get(voice)!!.tier)
            assertTrue(works())
            assertFalse(File(root, "voices/$voice.next").exists())
        }
        assertFalse(newPack.contentEquals(oldPack))
    }

    @Test fun repairsAMissingPackAndRemovesCompletely() {
        val release = publish(pack())
        val phone = Device()
        phone.install(release, Tier.STANDARD)
        File(phone.root, "banks/$voice.anv").delete()
        val fresh = Device(phone.root)
        assertFalse(fresh.store.intact(fresh.store.get(voice)!!))
        assertEquals(0, fresh.installer.plan(release, release.size(Tier.STANDARD)!!).reused.size)
        fresh.install(release, Tier.STANDARD)
        assertTrue(fresh.works())
        fresh.store.remove(voice)
        assertNull(Device(phone.root).store.get(voice))
        assertEquals(0L, fresh.banks.bytes())
        assertTrue(File(phone.root, "voices/modules").listFiles()!!.isEmpty())
    }

    @Test fun browsingAnotherVoiceKeepsOutstandingOffers() {
        val phone = Device()
        phone.install(publish(pack()), Tier.COMPLETE)
        val other = identity.copy(profileId = "other")
        pack(id = other).inputStream().use { phone.banks.install(it, other) }
        val scope = phone.banks.scope(identity)!!
        val session = phone.banks.playbackScope(identity)
        val offer = phone.banks.prefetch("右折してください。", identity, scope)!!
        assertEquals(7, phone.banks.details(other)!!.recordings)
        assertNotNull(phone.banks.preview(other, phone.banks.sources(other)!!.first()))
        assertEquals(session, phone.banks.playbackScope(identity))
        assertTrue(phone.banks.played("右折してください。", identity, scope, offer.token))
    }

    @Test fun catalogKeepsGoodEntriesAndRejectsUnsafeOnes() {
        val good = publish(pack()).json()
        fun parse(vararg rows: JSONObject) = VoiceCatalog.parse(JSONObject().put("format", 1).put("voices", JSONArray(rows.toList())).toString())
        fun changed(edit: (JSONObject) -> Unit) = JSONObject(good.toString()).also(edit)
        assertEquals(VoiceRelease.parse(good), parse(good).voices.single())
        for (path in listOf("../x.anv", "/x.anv", "https://example.com/x.anv", "a//b", "a/..", "a?b", "%2e%2e/x")) {
            val bad = changed { it.getJSONArray("modules").getJSONObject(0).put("file", path) }
            assertEquals(path, 1, parse(bad).skipped)
        }
        val newer = parse(changed { it.put("library", 9).remove("modules") }).voices.single()
        assertEquals("Test voice", newer.name)
        assertFalse(newer.supported(11))
        assertEquals(2, parse(good, changed { it.put("version", 2) }).voices.single().version)
        val mixed = parse(changed { it.put("id", "nope") }, good, changed { it.getJSONArray("sizes").getJSONObject(1).put("recordings", 1) })
        assertEquals(1, mixed.voices.size)
        assertEquals(2, mixed.skipped)
        fails(Problem.UNSUPPORTED) { VoiceCatalog.parse("""{"format":2,"voices":[]}""") }
        fails(Problem.CATALOG) { VoiceCatalog.parse("<html>") }
    }

    @Test fun sourcesNeedHttpsOutsideLocalTests() {
        assertEquals("https://host.example/v/catalog.json", voiceSource(" https://host.example/v/ ", false))
        assertEquals("https://host.example/list.json", voiceSource("https://host.example/list.json", false))
        assertEquals("http://127.0.0.1:8080/catalog.json", voiceSource("http://127.0.0.1:8080", true))
        for (bad in listOf("", "http://127.0.0.1:8080", "http://host.example", "https://user:pw@host.example", "file:///x", "https://h/?a=b"))
            assertNull(bad, voiceSource(bad, false))
        assertNull(voiceSource("http://192.168.0.4", true))
    }

    /** Private, opt-in check with the existing 48-instruction library. Prints totals only. */
    @Test fun existingLibraryRoundTrips() {
        val source = System.getenv("ANITTS_LIBRARY")?.let(::File)
        assumeTrue(source != null)
        val bank = NavigationLibrary.openAny(source!!)
        val parts = NavigationLibrary.layers(bank, folder.newFolder())
        val sizes = parts.indices.map { i ->
            val merged = folder.newFile()
            val lib = NavigationLibrary.assemble(merged, parts.take(i + 1).map(NavigationLibrary::openAny))
            assertEquals(bank.sources.sorted(), lib.sources)
            lib.recordings to merged.length()
        }
        assertEquals(bank.recordings, sizes.last().first)
        println("instructions=${bank.instructions} modules=${parts.map { it.length() }} sizes=$sizes")
    }
}
