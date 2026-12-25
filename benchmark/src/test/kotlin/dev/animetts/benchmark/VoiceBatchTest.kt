package dev.animetts.benchmark

import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPackArchive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Random
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoiceBatchTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = NavigationPackArchive.Identity("test", "b".repeat(64), "参照", "FISH",
        "model", "config", "ja-JP", 100, 100, 44100, .8f, .8f, "{}")
    private val inputs = listOf("右折してください。", "右折してください。", "右折してください", "左折してください。")
    private fun batch(identity: NavigationPackArchive.Identity = id, data: List<String> = inputs) =
        VoiceBatch(folder.root, identity, data, 2, 4, "test")

    private fun signal(seed: Long): ShortArray {
        val rng = Random(seed)
        return ShortArray(11025) { (rng.nextInt(16000) - 8000).toShort() }
    }

    private fun worker(render: (Long) -> ShortArray = ::signal) = object : VoiceWorker {
        override fun render(text: String, seed: Long) = render(seed)
        override fun close() = Unit
    }

    @Test fun distinctJobsCanRunInParallelAndResumeWithoutLoadingFish() {
        val batch = batch()
        assertEquals(24, batch.rows.size)
        assertEquals(18, batch.tasks.size)
        assertEquals(18, batch.tasks.distinctBy { it.seed }.size)
        assertEquals(batch.tasks, batch(data = inputs.reversed()).tasks)
        val barrier = CyclicBarrier(2)
        val started = AtomicInteger()
        val fresh = batch.run(2) {
            started.incrementAndGet()
            barrier.await(10, TimeUnit.SECONDS)
            worker()
        }
        assertEquals(2, started.get())
        assertEquals(18, fresh.generated)
        val cached = batch.run(2) { error("Unnecessary initialization") }
        assertEquals(18, cached.reused)
        val pack = folder.newFile()
        batch.pack(pack)
        val bank = NavigationLibrary.open(pack, id, true)
        assertEquals(3, bank.instructions)
        assertEquals(18, bank.recordings)
        assertEquals(8, bank.candidates(inputs.first()).size)
        val legacy = folder.newFile()
        batch.legacy(legacy)
        val imported = NavigationPackArchive.read(legacy.inputStream(), id)
        assertEquals(inputs.toSet(), imported.map { it.text }.toSet())
        for (row in imported) assertArrayEquals(row.pcm, bank.read(bank.candidates(row.text).first()))
        assertNotEquals(batch.tasks.first().key, batch(id.copy(temperature = .65f)).tasks.first().key)
    }

    @Test fun interruptedAndCorruptedJobsAreRepairedIndividually() {
        val batch = batch()
        val fail = batch.tasks[2].seed
        assertThrows(IllegalStateException::class.java) {
            batch.run(1) { worker { seed -> if (seed == fail) error("interrupted") else signal(seed) } }
        }
        val destination = folder.newFile()
        destination.writeText("previous")
        assertThrows(IllegalArgumentException::class.java) { batch.pack(destination) }
        assertEquals("previous", destination.readText())
        batch.tasks[0].pcm.writeBytes(batch.tasks[1].pcm.readBytes())
        batch.tasks[1].receipt.delete()
        val stats = batch.run(2) { worker() }
        assertEquals(3, stats.generated)
        batch.pack(destination)
        assertEquals(18, NavigationLibrary.open(destination, id, true).recordings)
    }

    @Test fun reviewGateRejectsMissingFailedAndStaleChecks() {
        val batch = batch(data = listOf("左折します。"))
        batch.run(2) { worker() }
        val report = folder.newFile()
        val rows = batch.tasks.map {
            org.json.JSONObject().put("key", it.key).put("sentence", it.text).put("passed", true)
                .put("sha256", it.receipt.readText().substringAfter(' '))
        }
        fun checkRejected() {
            assertThrows(IllegalArgumentException::class.java) { batch.requireChecks(report) }
        }
        checkRejected()
        report.writeText(rows.joinToString("\n"))
        batch.requireChecks(report)
        rows.first().put("passed", false)
        report.writeText(rows.joinToString("\n"))
        checkRejected()
        rows.first().put("passed", true).put("sha256", "0".repeat(64))
        report.writeText(rows.joinToString("\n"))
        checkRejected()
    }

    @Test fun signalFailuresNeverReachPublication() {
        val invalid = listOf(ShortArray(100), ShortArray(44100), ShortArray(44100) { 1400 },
            ShortArray(44100) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE },
            ShortArray(VoiceQuality.MAX_SAMPLES + 1), ShortArray(100000) + signal(6))
        for (samples in invalid) {
            assertThrows(IllegalArgumentException::class.java) { VoiceQuality.normalize(samples) }
        }
        val batch = batch()
        assertThrows(IllegalStateException::class.java) { batch.run(1) { worker { signal(1) } } }
        assertThrows(IllegalArgumentException::class.java) { batch.pack(folder.newFile()) }
        val fresh = batch(id.copy(temperature = .65f))
        val stats = fresh.run(1) { worker { seed ->
            if (seed == fresh.tasks.first().seed) ShortArray(22050) else signal(seed)
        } }
        assertEquals(1, stats.retries)
        fresh.pack(folder.newFile())
    }
}
