package dev.animetts.tts

import dev.animetts.tts.NavigationClipStore.Kind.LEARNED
import dev.animetts.tts.NavigationClipStore.Kind.PREPARED
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class NavigationClipStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val identity = NavigationClipStore.Identity(
        "voice-a", NavigationClipStore.referenceIdentity("audio", "これは参照です。"), "FISH",
        "revision-a", "dac-stateful-transformer-shared", "ja-JP", 100, 100, 44_100, "seed=42"
    )
    private val original = NavigationClipStore.Key(identity, "試験甲通りを右折してください。", "street-right-object")
    private val signal = ByteArray(256) { it.toByte() }
    private val budget = 32_768L

    @Test fun liveReviewBindsToTheAudioThatWasAuditioned() {
        val store = NavigationClipStore(folder.root)
        assertTrue(store.put(original, LEARNED, signal, budget))
        assertNull(store.read(original, requireReviewed = true))
        val first = store.entries().single()
        assertArrayEquals(signal, store.readEntry(first))
        assertTrue(store.markReviewed(first))
        assertArrayEquals(signal, NavigationClipStore(folder.root).read(original, requireReviewed = true))

        val replacement = ByteArray(signal.size) { 5 }
        assertTrue(store.put(original, LEARNED, replacement, budget))
        assertFalse(store.markReviewed(first))
        assertNull(store.read(original, requireReviewed = true))
        assertArrayEquals(replacement, store.read(original))
    }

    @Test fun exactContextAndEveryVoiceSettingIsolateClips() {
        val store = NavigationClipStore(folder.root)
        assertTrue(store.put(original, LEARNED, signal, budget, "street", "試験甲通り"))
        assertArrayEquals(signal, store.read(original))
        val incompatible = listOf(
            identity.copy(profileId = "voice-b"), identity.copy(referenceId = "re-enrolled"),
            identity.copy(engine = "QWEN"), identity.copy(modelRevision = "revision-b"),
            identity.copy(synthesisConfig = "dac-original-transformer-shared"),
            identity.copy(synthesisConfig = "dac-stateful-transformer-original"), identity.copy(language = "ja"),
            identity.copy(speed = 120), identity.copy(pitch = 105), identity.copy(sampleRate = 24_000),
            identity.copy(settings = "seed=43")
        )
        for (different in incompatible) assertNull(store.read(original.copy(identity = different)))
        assertNull(store.read(original.copy(text = "試験甲通りを左折してください。")))
        assertNull(store.read(original.copy(text = "試験甲通りを右折してください")))
        assertNull(store.read(original.copy(context = "street-right-destination")))
    }

    @Test fun exactReferenceTranscriptParticipatesWithoutStorageOfOriginalTranscript() {
        val same = NavigationClipStore.referenceIdentity("audio", "試験甲通り")
        assertEquals(same, NavigationClipStore.referenceIdentity("audio", "試験甲通り"))
        assertTrue(same != NavigationClipStore.referenceIdentity("audio", "試験甲通り。"))
        assertTrue(same != NavigationClipStore.referenceIdentity("other-audio", "試験甲通り"))
        assertTrue(NavigationClipStore.referenceIdentity("a", "bc") != NavigationClipStore.referenceIdentity("ab", "c"))
        val store = NavigationClipStore(folder.root)
        assertTrue(store.put(original, PREPARED, signal, budget))
        val contents = folder.root.walkTopDown().single(File::isFile).readBytes().toString(Charsets.UTF_8)
        assertFalse(contents.contains("これは参照です。"))
    }

    @Test fun preparedAndLearnedEntriesPersistAndPreparedWins() {
        val store = NavigationClipStore(folder.root)
        val preparedPcm = ByteArray(256) { 0 }
        assertTrue(store.put(original, LEARNED, signal, budget, "street", "試験甲通り"))
        assertTrue(store.put(original, PREPARED, preparedPcm, budget, "route", "試験甲通り"))

        val reopened = NavigationClipStore(folder.root)
        val rows = reopened.entries("voice-a")
        assertEquals(setOf("street", "route"), rows.map { it.category }.toSet())
        assertEquals(listOf("試験甲通り", "試験甲通り"), rows.map { it.label })
        assertTrue(rows.all { it.key == original })
        assertArrayEquals(preparedPcm, reopened.read(original))
        assertEquals(1, reopened.clear(PREPARED, "voice-a", "route"))
        assertArrayEquals(signal, reopened.read(original))
        assertTrue(reopened.remove(reopened.entries().single()))
        assertNull(reopened.read(original))
    }

    @Test fun learnedLruAndLowerQuotaLeavePreparedClipsUntouched() {
        var timestamp = 1_750_000_000_000L
        val store = NavigationClipStore(folder.root) { timestamp.also { timestamp += 1000 } }
        val newer = original.copy(text = "試験甲街道を右折してください。")
        val added = original.copy(text = "試験丙通りを右折してください。")
        assertTrue(store.put(original, LEARNED, signal, budget))
        assertTrue(store.put(newer, LEARNED, signal, budget))
        assertTrue(store.put(newer, PREPARED, signal, budget))
        assertArrayEquals(signal, store.read(original))
        val twoClips = store.stats().learnedBytes
        assertTrue(store.put(added, LEARNED, signal, twoClips + 100))
        assertTrue(store.contains(original, LEARNED))
        assertFalse(store.contains(newer, LEARNED))
        assertTrue(store.contains(newer, PREPARED))
        assertTrue(store.contains(added, LEARNED))
        assertEquals(2, store.stats().learnedCount)

        store.trimLearned(0)
        assertEquals(0, store.stats().learnedCount)
        assertEquals(1, store.stats().preparedCount)
        assertFalse(store.put(added, PREPARED, signal, store.stats().preparedBytes))
        assertTrue(store.contains(newer, PREPARED))
    }

    @Test fun cancellationAndCorruptionCannotPublishOrReplayPartialAudio() {
        val store = NavigationClipStore(folder.root)
        var checks = 0
        assertFalse(store.put(original, LEARNED, signal, budget, cancelled = { ++checks == 2 }))
        assertEquals(0, folder.root.walkTopDown().count(File::isFile))
        assertFalse(store.put(original, LEARNED, byteArrayOf(1), budget))
        assertFalse(store.put(original, LEARNED, signal, 10))
        assertTrue(store.put(original, LEARNED, signal, budget))
        val stored = folder.root.walkTopDown().single(File::isFile)
        RandomAccessFile(stored, "rw").use { file ->
            file.seek(file.length() - 1)
            file.writeByte(0)
        }
        assertNull(store.read(original))
        assertFalse(stored.exists())

        assertTrue(store.put(original, LEARNED, signal, budget))
        RandomAccessFile(stored, "rw").use { it.setLength(it.length() - 2) }
        assertFalse(store.contains(original, LEARNED))
    }

    @Test fun forgedPathAndInterruptedStagesAreNeverRead() {
        val store = NavigationClipStore(folder.root)
        assertTrue(store.put(original, LEARNED, signal, budget))
        val stored = folder.root.walkTopDown().single(File::isFile)
        val forged = File(stored.parentFile, "learned-${"1".repeat(64)}.clip")
        assertTrue(stored.renameTo(forged))
        val partial = File(stored.parentFile, "clip-123.part").apply { writeBytes(signal) }
        val reopened = NavigationClipStore(folder.root)
        assertFalse(partial.exists())
        assertNull(reopened.read(original))
        assertTrue(reopened.entries().isEmpty())
    }
}
