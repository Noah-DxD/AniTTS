import dev.animetts.benchmark.PublishVoice
import dev.animetts.storage.digestFile
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import dev.animetts.tts.NavigationVariations
import dev.animetts.voices.Tier
import dev.animetts.voices.VoiceCatalog
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PublishVoiceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun publishesImmutableVersionsThatTheAppCanParse() {
        val id = NavigationPackArchive.Identity("0f0e0d0c-0000-4000-8000-000000000001", "a".repeat(64), "参照", "FISH",
            "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
        val pcm = folder.newFile().apply { writeBytes(ByteArray(200) { 1 }) }
        var seed = 0
        val rows = listOf("右折してください。" to 4, "目的地に到着しました。" to 2).flatMap { (text, count) ->
            NavigationVariations.forText(text).take(count).map { wording ->
                val data = ByteArray(100) { 5 }
                "OggS".toByteArray().copyInto(data); data[4] = 0; data[26] = 1; data[27] = 19
                "OpusHead".toByteArray().copyInto(data, 28); data[37] = 1; data[46] = 0; data[60] = (++seed).toByte()
                NavigationLibrary.Recording(text, wording, 1, pcm, folder.newFile().apply { writeBytes(data) })
            }
        }
        val pack = folder.newFile().also { NavigationLibrary.write(it, id, rows) }
        val out = folder.newFolder()
        val info = JSONObject().put("name", "Voice").put("version", 1).put("sample", "右折してください。")
        val release = PublishVoice.publish(info, pack, out)
        assertEquals(listOf(Tier.ESSENTIAL, Tier.STANDARD, Tier.ENHANCED, Tier.COMPLETE), release.sizes.map { it.tier })
        assertEquals(listOf(2, 4, 5, 6), release.sizes.map { it.recordings })
        assertEquals(listOf("turns", "arrival"), release.features)
        assertEquals(NavigationLibrary.openAny(pack).fingerprint, release.sizes.last().fingerprint)
        for (file in release.modules + release.sample!!) {
            assertEquals(file.bytes, File(out, file.path).length())
            assertEquals(file.sha256, digestFile(File(out, file.path)))
        }
        assertThrows(IllegalArgumentException::class.java) { PublishVoice.publish(info, pack, out) }
        PublishVoice.publish(info.put("version", 2), pack, out)
        assertEquals(2, VoiceCatalog.parse(File(out, "catalog.json").readText()).voices.single().version)
        assertTrue(File(out, release.modules.first().path).isFile)
        assertEquals(listOf(id.profileId, "catalog.json"), out.list()!!.sorted())
        // The reference transcript stays out of the public list.
        assertFalse("参照" in File(out, "catalog.json").readText())
    }
}
