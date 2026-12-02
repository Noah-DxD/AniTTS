package dev.animetts.tts

import dev.animetts.engine.BackendId
import dev.animetts.engine.GenerationSettings
import dev.animetts.storage.VoiceProfile
import dev.animetts.storage.digestFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

class ComparisonStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val target = BackendBenchmark.Target(BackendId.POCKET, 1024L, "model-revision")
    private val settings = GenerationSettings(seed = 42L)
    private val prompt = "320メートル先、左折してください。"

    private fun profile(): VoiceProfile {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        return VoiceProfile("profile-id", "試聴", "おはよう。", file, null, digestFile(file), JSONObject(), "Reference.MP3")
    }

    @Test fun cancelledWarmPassRetainsReferenceColdWavScoresAndMeasurementsAcrossRestartAndExport() {
        val root = temp.newFolder()
        val store = ComparisonStore(root)
        val profile = profile()
        val id = store.begin(profile, prompt, listOf(target), 8, settings)
        profile.audio.writeText("changed later")
        val wav = File(store.directory(id), "pocket-cold.wav").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val reading = DeviceReading(80, 1000, null, -1250, 0, 33.5, 1)
        val pass = BackendBenchmark.Pass(120, 1000, 100, 900, 3.0, 4000, wav, reading, null,
            modelLoadMs = 90, referenceConditioningMs = 10, pcmCallbacks = 6, maxPlaybackGapMs = 12)
        store.recordPass(id, target, "codec.cpp CPU · 4 threads", "cold", pass)
        store.finish(id, BackendBenchmark.State(message = "Benchmark cancelled"))
        val scores = mapOf("resemblance" to 3, "pronunciation" to 4)
        store.rate(id, wav.name, scores)
        val reopened = ComparisonStore(root)
        val m = reopened.read(id)
        assertEquals(id, reopened.list().single().id)
        assertEquals(prompt, m.getString("prompt"))
        assertEquals(42, m.getInt("requestedSeed"))
        assertEquals("Benchmark cancelled", m.getString("status"))
        assertEquals(profile.audioHash, digestFile(reopened.audio(id, m.getString("reference"))))
        assertEquals("model-revision", m.getJSONArray("configurations").getJSONObject(0).getString("modelRevision"))
        val row = m.getJSONArray("passes").getJSONObject(0)
        assertEquals(digestFile(wav), row.getString("sha256"))
        assertEquals(0.3, row.getDouble("realTimeFactor"), 1e-8)
        assertEquals(90L, row.getLong("modelLoadMs"))
        assertEquals(10L, row.getLong("referenceConditioningMs"))
        assertEquals(6, row.getInt("pcmCallbacks"))
        assertEquals(12L, row.getLong("maxPlaybackGapMs"))
        assertEquals(3, row.getJSONObject("humanRatings").getInt("resemblance"))
        assertFalse(row.getJSONObject("humanRatings").has("naturalness"))
        assertTrue(row.isNull("deviceAfter"))
        assertEquals(33.5, row.getJSONObject("deviceBefore").getDouble("batteryTempC"), 1e-8)
        assertTrue(row.getJSONObject("deviceBefore").isNull("energyNanoWh"))
        val bytes = ByteArrayOutputStream()
        reopened.export(id, bytes)
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() }
        }
        assertEquals(setOf("comparison.json", "reference.mp3", wav.name), entries.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3), entries["reference.mp3"])
        assertArrayEquals(wav.readBytes(), entries[wav.name])
        val exported = JSONObject(entries.getValue("comparison.json").decodeToString())
        assertEquals(4, exported.getJSONArray("passes").getJSONObject(0).getJSONObject("humanRatings").getInt("pronunciation"))
        reopened.rate(id, wav.name, emptyMap())
        assertEquals(0, reopened.read(id).getJSONArray("passes").getJSONObject(0).getJSONObject("humanRatings").length())
    }

    @Test fun pocketVariantsKeepSeparateConfigurationsAndWavFilesInOneComparison() {
        val store = ComparisonStore(temp.newFolder())
        val bf16 = BackendBenchmark.Target(BackendId.POCKET_BF16, 236202016L, target.revision)
        val id = store.begin(profile(), prompt, listOf(target, bf16), 6, settings)
        val q8Wav = File(store.directory(id), "pocket-cold.wav").apply { writeText("q8") }
        val bf16Wav = File(store.directory(id), "pocket_bf16-cold.wav").apply { writeText("bf16") }
        val pass = BackendBenchmark.Pass(200, 1000, 100, 900, 4.0, 4000, q8Wav)
        store.recordPass(id, target, "codec.cpp CPU", "cold", pass)
        store.recordPass(id, bf16, "codec.cpp CPU", "cold", pass.copy(output = bf16Wav))
        store.finish(id, BackendBenchmark.State(message = "Benchmark complete"))
        val comparison = store.read(id)
        val configs = comparison.getJSONArray("configurations")
        val results = comparison.getJSONArray("passes")
        assertNotEquals(configs.getJSONObject(0).getString("cacheKey"), configs.getJSONObject(1).getString("cacheKey"))
        assertEquals(bf16.modelBytes, configs.getJSONObject(1).getLong("modelBytes"))
        assertEquals("POCKET", results.getJSONObject(0).getString("engine"))
        assertEquals("POCKET_BF16", results.getJSONObject(1).getString("engine"))
        assertEquals("q8", store.audio(id, results.getJSONObject(0).getString("wav")).readText())
        assertEquals("bf16", store.audio(id, results.getJSONObject(1).getString("wav")).readText())
    }

    @Test fun independentRunsAndValidationKeepOriginalAndSiblingFiles() {
        val root = temp.newFolder()
        val store = ComparisonStore(root)
        val profile = profile()
        val one = store.begin(profile, prompt, listOf(target), 4, settings)
        val two = store.begin(profile, prompt, listOf(target), 4, settings)
        assertNotEquals(one, two)
        assertThrows(IllegalArgumentException::class.java) { store.audio(two, "../reference.mp3") }
        assertThrows(IllegalArgumentException::class.java) { store.delete("../") }
        assertThrows(IllegalArgumentException::class.java) { store.rate(one, "pocket-cold.wav", mapOf("expression" to 6)) }
        assertThrows(IllegalArgumentException::class.java) { store.rate(one, "pocket-cold.wav", mapOf("auto" to 5)) }
        assertThrows(IllegalStateException::class.java) { store.delete(one) }
        assertThrows(IllegalStateException::class.java) { store.export(one, ByteArrayOutputStream()) }
        assertEquals("Interrupted before completion", ComparisonStore(root).read(one).getString("status"))
        store.finish(one, BackendBenchmark.State(message = "Benchmark cancelled"))
        store.delete(one)
        assertEquals(two, store.list().single().id)
        assertTrue(profile.audio.isFile)
        assertTrue(store.audio(two, "reference.mp3").isFile)
    }

    @Test fun invalidOrCancelledSnapshotPublishesNoRun() {
        val store = ComparisonStore(temp.newFolder())
        val original = profile()
        assertThrows(CancellationException::class.java) {
            store.begin(original, prompt, listOf(target), 4, settings) { true }
        }
        assertThrows(IllegalStateException::class.java) {
            store.begin(original.copy(audioHash = "wrong"), prompt, listOf(target), 4, settings)
        }
        assertTrue(store.list().isEmpty())
    }
}
