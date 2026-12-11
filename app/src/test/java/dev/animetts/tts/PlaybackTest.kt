package dev.animetts.tts

import dev.animetts.engine.BackendId
import dev.animetts.engine.ComputeMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fallbackDeadlineAppliesOnlyBeforeFirstPcmAndWhenConfigured() {
        val disabled = FirstAudioWindow(300, null)
        assertFalse(disabled.canFallback)
        assertEquals(Long.MAX_VALUE, disabled.remaining(5_000))
        val timeout = FirstAudioWindow(300, 500)
        assertTrue(timeout.canFallback)
        assertEquals(1L, timeout.remaining(799))
        assertEquals(0L, timeout.remaining(800))
        val started = FirstAudioWindow(300, 500)
        started.accept(750)
        started.accept(999)
        assertEquals(450L, started.firstMs)
        assertFalse(started.canFallback)
        assertEquals(Long.MAX_VALUE, started.remaining(1_000))
    }

    @Test fun rateConversionIsIndependentOfChunkBoundaries() {
        val input = ShortArray(101) { (it * 47 - 800).toShort() }
        for (speed in listOf(25, 50, 75, 100, 125, 200, 400)) {
            val a = RateConverter(speed)
            val expected = a.convert(input) + a.finish()
            val b = RateConverter(speed)
            val actual = java.io.ByteArrayOutputStream()
            input.toList().chunked(7).forEach { actual.write(b.convert(it.toShortArray())) }
            actual.write(b.finish())
            assertArrayEquals("speed $speed", expected, actual.toByteArray())
        }
    }

    @Test fun cacheUsesLengthPrefixedInputsAndVoiceDirectories() {
        val cache = AudioCache(folder.root)
        assertNotEquals(cache.path("v1", "ab", "c"), cache.path("v1", "a", "bc"))
        assertNotEquals(cache.path("v1", "同じ"), cache.path("v2", "同じ"))
    }

    @Test fun cachePublishesOnlyCompleteSpeechAndEvictsLeastRecentlyUsed() {
        val cache = AudioCache(folder.root)
        val first = cache.path("v1", "one")
        val second = cache.path("v2", "two")
        val pcm = byteArrayOf(1, 0, -1, -1)
        runCatching { cache.generate(first, 4, {}) { output -> output(pcm); error("cancelled") } }
        assertFalse(cache.replay(first) { fail("partial audio") })
        cache.generate(first, 4, {}) { it(pcm) }
        assertTrue(cache.replay(first) { assertArrayEquals(pcm, it) })
        first.setLastModified(1000)
        cache.generate(second, 4, {}) { it(pcm) }
        assertFalse(first.exists())
        assertTrue(second.exists())
        cache.forget("v2")
        assertFalse(second.exists())
    }

    @Test fun preparedCachePersistsSeparatelyAndRequiresAnExactUtterance() {
        val automatic = AudioCache(folder.newFolder("automatic"))
        val root = folder.newFolder("prepared")
        val prepared = AudioCache(root)
        val original = prepared.path("voice", "rev", "ja-JP", "100", "300メートル先、左折してください。")
        val otherDistance = prepared.path("voice", "rev", "ja-JP", "100", "500メートル先、左折してください。")
        val otherDirection = prepared.path("voice", "rev", "ja-JP", "100", "300メートル先、右折してください。")
        val pcm = byteArrayOf(1, 0, 2, 0)
        prepared.generate(original, 64, {}) { it(pcm) }
        val abandoned = java.io.File(original.parentFile, "abandoned.pcm.part").apply { writeBytes(pcm) }
        automatic.trim(0)
        val reopened = AudioCache(root)
        reopened.trim(64)
        assertFalse(abandoned.exists())
        assertTrue(reopened.replay(original) { assertArrayEquals(pcm, it) })
        assertFalse(reopened.contains(otherDistance))
        assertFalse(reopened.contains(otherDirection))
        reopened.forget("voice")
        assertFalse(reopened.contains(original))
    }

    @Test fun experimentalModesKeepExistingEngineCacheIdentities() {
        val fish = BackendId.FISH
        val qwen = BackendId.QWEN
        val default = ComputeMode()
        assertEquals(fish.cacheKey, fish.synthesisCacheKey(default))
        assertEquals(qwen.cacheKey, qwen.synthesisCacheKey(default))
        assertEquals(4, listOf(default, ComputeMode(statefulFish = true), ComputeMode(sharedFish = true),
            ComputeMode(statefulFish = true, sharedFish = true)).map(fish::synthesisCacheKey).toSet().size)
        assertNotEquals(qwen.cacheKey, qwen.synthesisCacheKey(ComputeMode(causalQwen = true)))
        assertEquals(fish.cacheKey, fish.synthesisCacheKey(ComputeMode(causalQwen = true)))
        assertEquals(qwen.cacheKey, qwen.synthesisCacheKey(ComputeMode(statefulFish = true, sharedFish = true)))
        for (engine in BackendId.entries.filter { it != fish && it != qwen })
            assertEquals(engine.cacheKey, engine.synthesisCacheKey(ComputeMode(true, true, true)))
    }

    @Test fun fishArenaOnlyAppliesToStatefulDacAndKeepsCacheIdentitiesDistinct() {
        val fish = BackendId.FISH
        val options = ComputeMode(statefulFish = true, sharedFish = true, causalQwen = true, arenaFish = true)
        val originalDac = options.copy(statefulFish = false)
        assertEquals(ComputeMode(sharedFish = true), originalDac.forBackend(fish))
        assertEquals(fish.synthesisCacheKey(originalDac.copy(arenaFish = false)), fish.synthesisCacheKey(originalDac))
        assertEquals(options.copy(causalQwen = false), options.forBackend(fish))
        val fishKeys = listOf(options, options.copy(sharedFish = false), options.copy(arenaFish = false),
            options.copy(sharedFish = false, arenaFish = false)).map(fish::synthesisCacheKey)
        assertEquals(4, fishKeys.toSet().size)
        for (engine in BackendId.entries.filter { it != fish }) {
            assertFalse(options.forBackend(engine).arenaFish)
            assertEquals(engine.synthesisCacheKey(options.copy(arenaFish = false)), engine.synthesisCacheKey(options))
        }
    }
}
