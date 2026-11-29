package dev.animetts.tts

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
}
