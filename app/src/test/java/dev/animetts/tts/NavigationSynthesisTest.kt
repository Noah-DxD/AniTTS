package dev.animetts.tts

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class NavigationSynthesisTest {
    private val rate = 24_000
    private val prefix = NavigationSegment.Fixed("300メートル先、")
    private val named = NavigationSegment.Dynamic("試験甲通りを右折してください。", "試験甲通り", "street/turn-right/object")
    private val instruction = NavigationInstruction(prefix.text + named.text, listOf(prefix, named))

    @Test fun requiresAllFixedClipsBeforeOpeningTheModel() {
        var models = 0
        val result = NavigationSynthesis.assemble(instruction, rate, true, { false }, { null },
            { models++; clip() }, { _, _ -> fail("An incomplete assembly cannot teach the cache") })
        assertNull(result)
        assertEquals(0, models)
    }

    @Test fun preparesAndRemembersOnlyMissingContextualSpeech() {
        val learned = mutableMapOf<NavigationSegment, ByteArray>(prefix to clip())
        val generated = mutableListOf<String>()
        val fresh = NavigationSynthesis.assemble(instruction, rate, true, { false }, learned::get,
            { part -> generated += part.text; clip() }, { part, pcm -> learned[part] = pcm })
        assertEquals(listOf(named.text), generated)
        assertEquals(1, fresh?.generated)
        val cached = NavigationSynthesis.assemble(instruction, rate, false, { false }, learned::get,
            { fail("A cached instruction cannot open the model"); null }, { _, _ -> fail() })
        assertEquals(0, cached?.generated)
        assertArrayEquals(fresh?.pcm, cached?.pcm)
    }

    @Test fun rejectsAnUnsafeJoinWithoutLearningItsClip() {
        val loud = ByteArray(rate) { 0x7f.toByte() }
        val result = NavigationSynthesis.assemble(instruction, rate, true, { false }, { if (it == prefix) clip() else null },
            { loud }, { _, _ -> fail("An invalid join cannot teach the cache") })
        assertNull(result)
    }

    @Test fun cancelledGenerationCannotPublishAClip() {
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            NavigationSynthesis.assemble(instruction, rate, true, { cancelled }, { if (it == prefix) clip() else null },
                { cancelled = true; clip() }, { _, _ -> fail() })
        }
    }

    @Test fun captureBoundsPcmAndPropagatesCancellation() {
        assertNull(NavigationSynthesis.capture(rate, { false }) { it(ByteArray(1)) })
        assertNull(NavigationSynthesis.capture(rate, { false }) {
            it(ByteArray(rate * 2 * NavigationSynthesis.MAX_CLIP_SECONDS + 2))
        })
        assertThrows(CancellationException::class.java) {
            NavigationSynthesis.capture(rate, { true }) { it(clip()) }
        }
    }

    @Test fun preparationEstimateCountsNewAudioRatherThanExistingClips() {
        val progress = NavigationPreparationProgress(total = 5).checked().checked(800, 12_000)
        assertEquals(2, progress.checked)
        assertEquals(1, progress.generated)
        assertEquals(2_400L, progress.remainingMs)
        assertEquals(36_000L, progress.remainingBytes)
    }

    private fun clip(): ByteArray {
        val output = ByteBuffer.allocate(rate).order(ByteOrder.LITTLE_ENDIAN)
        repeat(rate / 2) { sample ->
            val middle = sample in rate / 20 until 9 * rate / 20
            output.putShort(if (!middle) 0 else if (sample % 16 < 8) 1_500 else -1_500)
        }
        return output.array()
    }
}
