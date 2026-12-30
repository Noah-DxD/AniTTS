import dev.animetts.benchmark.ExtendVoicePack
import dev.animetts.storage.digestFile
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExtendVoicePackTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = NavigationPackArchive.Identity("0f0e0d0c-0000-4000-8000-000000000001", "a".repeat(64), "参照",
        "IRODORI", "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    private val left = "左方向です"
    private val right = "右方向です"
    private var seed = 0
    private fun take(text: String, number: Int): NavigationLibrary.Recording {
        val data = ByteArray(100)
        "OggS".toByteArray().copyInto(data)
        data[26] = 1
        data[27] = 19
        "OpusHead".toByteArray().copyInto(data, 28)
        data[37] = 1
        data[60] = (++seed).toByte()
        return NavigationLibrary.Recording(text, NavigationVariations.forText(text).first(), number,
            folder.newFile().apply { writeBytes(ByteArray(200)) }, folder.newFile().apply { writeBytes(data) })
    }

    private fun pack(vararg rows: NavigationLibrary.Recording, identity: NavigationPackArchive.Identity = id) =
        folder.newFile().also { NavigationLibrary.write(it, identity, rows.toList()) }
    private fun list(items: List<String>) = folder.newFile().apply { writeText(JSONArray(items).toString()) }
    private fun merge(base: File, out: File, approved: List<String>, vararg inputs: File) {
        ExtendVoicePack.main(arrayOf("merge", base.path, out.path, "--approved", list(approved).path,
            "--files", list(inputs.map { it.absolutePath }).path))
    }

    @Test fun preservesOriginalNumbersAndStreamsWhileAddingOnlyApprovedTakes() {
        val one = take(left, 1)
        val three = take(left, 3)
        val other = take(right, 1)
        val base = pack(one, three, other)
        val before = digestFile(base)
        val two = take(left, 2)
        val last = take(left, 16)
        val batch = pack(last, take(right, 2))
        val out = File(folder.root, "expanded.anv")
        val approvals = listOf(two, last).map { digestFile(it.opus!!) }
        merge(base, out, approvals, batch, pack(two))
        assertEquals(before, digestFile(base))
        val bank = NavigationLibrary.open(out, id, verifyAll = true)
        assertEquals(2, bank.instructions)
        assertEquals(5, bank.recordings)
        assertEquals(listOf(1, 2, 3, 16), bank.candidates(left).map { it.number })
        assertEquals(listOf(one, two, three, last).map { digestFile(it.opus!!) }, bank.candidates(left).map { it.sha256 })
        assertEquals(digestFile(other.opus!!), bank.candidates(right).single().sha256)
        assertThrows(IllegalArgumentException::class.java) { merge(base, base, approvals, batch, pack(two)) }
        assertEquals(before, digestFile(base))
    }

    @Test fun refusesConflictingUnknownOrUnverifiableAdditions() {
        val original = take(left, 1)
        val base = pack(original)
        val out = File(folder.root, "expanded.anv")
        fun fails(take: NavigationLibrary.Recording, input: File = pack(take)) {
            assertThrows(IllegalArgumentException::class.java) {
                merge(base, out, listOf(digestFile(take.opus!!)), input)
            }
            assertFalse(out.exists())
        }
        val extra = take(left, 2)
        fails(original)
        fails(take(left, 1))
        fails(take(right, 2))
        fails(extra, pack(extra, identity = id.copy(modelRevision = "other")))
        fails(extra, pack(take(left, 3)))
        fails(extra, pack(extra).apply { writeBytes(readBytes().also { it[it.lastIndex] = 1 }) })
    }

    @Test fun addsRecordedSentencesAsOtherWordings() {
        val original = take(left, 1)
        val base = pack(original, take(right, 1))
        val before = digestFile(base)
        val sources = folder.newFile().apply { writeText(JSONObject().put("source", left).toString()) }
        val uses = File(folder.root, "uses.jsonl")
        ExtendVoicePack.main(arrayOf("wordings", sources.path, uses.path))
        val words = uses.readLines().map { JSONObject(it).getString("sentence") }
        assertEquals(listOf("左の方ですよ", "左方向に進んでね", "左だよ", "左に行きましょう"), words)
        val recorded = words.mapIndexed { i, text -> take(text, i + 1) }
        val out = File(folder.root, "varied.anv")
        fun reword(vararg files: File) = ExtendVoicePack.main(arrayOf("reword", base.path, out.path, uses.path, list(files.map { it.path }).path))
        assertThrows(IllegalArgumentException::class.java) { reword(pack(take("右の方ですよ", 1))) }
        assertThrows(IllegalArgumentException::class.java) { reword(pack(recorded[0]), pack(recorded[0])) }
        assertFalse(out.exists())
        reword(pack(recorded[0], recorded[1]), pack(recorded[2], recorded[3]))
        val bank = NavigationLibrary.open(out, id, verifyAll = true)
        assertEquals(2, bank.instructions)
        assertEquals(6, bank.recordings)
        assertEquals(1, bank.varied)
        assertEquals((listOf(left) + words).toSet(), bank.candidates(left).map { it.wording.text }.toSet())
        assertEquals((listOf(original) + recorded).map { digestFile(it.opus!!) }.toSet(), bank.candidates(left).map { it.sha256 }.toSet())
        assertEquals(before, digestFile(base))
        assertThrows(IllegalArgumentException::class.java) { reword(pack(recorded[0])) }
    }

    @Test fun indexesExactSourcesWithVerifiedProfileAndPayloads() {
        val recording = take(left, 5)
        val base = pack(recording)
        val out = File(folder.root, "index.jsonl")
        val identity = folder.newFile()
        fun index() = ExtendVoicePack.main(arrayOf("index", base.path, out.path, identity.path))
        identity.writeText(id.copy(audioHash = "b".repeat(64)).json().toString())
        assertThrows(IllegalArgumentException::class.java) { index() }
        assertFalse(out.exists())
        identity.writeText(JSONObject().put("identity", id.json()).toString())
        index()
        val row = JSONObject(out.readLines().single())
        assertEquals(left, row.getString("source"))
        assertEquals(left, row.getString("sentence"))
        assertEquals("ORIGINAL", row.getString("style"))
        assertEquals(5, row.getInt("take"))
        assertEquals(digestFile(recording.opus!!), row.getString("key"))
    }
}
