package dev.animetts.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPcmTest {
    @Test fun clauseSplicesPreserveSpeechAndOuterMarginsAtFishAndQwenRates() {
        for (rate in listOf(44_100, 24_000)) {
            val intro = quiet(rate, 30)
            val left = speech(rate, 90)
            val right = speech(rate, 110, amplitude = 5_000)
            val outro = quiet(rate, 50)
            val clips = listOf(clip(rate, intro + left + quiet(rate, 250)),
                clip(rate, quiet(rate, 310) + right + outro))
            val originals = clips.map { it.pcm.copyOf() }

            val joined = NavigationPcm.compose(clips)
            assertNotNull(joined)
            assertEquals(rate, joined!!.sampleRate)
            val samples = readSamples(joined)
            val seam = intro.size + left.size
            val pause = frames(rate, 140)
            assertEquals(seam + pause + right.size + outro.size, samples.size)
            assertArrayEquals(intro + left, samples.copyOfRange(0, seam))
            assertArrayEquals(right + outro, samples.copyOfRange(seam + pause, samples.size))
            assertTrue(samples.copyOfRange(seam, seam + pause).all { abs(it.toInt()) <= 128 })
            assertEquals(0, samples[seam + pause / 2 - 1].toInt())
            assertEquals(0, samples[seam + pause / 2].toInt())
            originals.forEachIndexed { index, pcm -> assertArrayEquals(pcm, clips[index].pcm) }
        }
    }

    @Test fun shortMarginsAddPaddingAndRepeatedClausesMaintainSampleAlignment() {
        val rate = 24_000
        val shortQuiet = quiet(rate, 12)
        val first = speech(rate, 70)
        val second = speech(rate, 50, amplitude = 3_000)
        val third = speech(rate, 80, amplitude = 4_500)
        val clips = listOf(clip(rate, first + shortQuiet), clip(rate, shortQuiet + second + shortQuiet),
            clip(rate, shortQuiet + third))

        val joined = readSamples(requireNotNull(NavigationPcm.compose(clips)))
        val pause = frames(rate, 140)
        val secondStart = first.size + pause
        val thirdStart = secondStart + second.size + pause
        assertEquals(thirdStart + third.size, joined.size)
        assertArrayEquals(first, joined.copyOfRange(0, first.size))
        assertArrayEquals(second, joined.copyOfRange(secondStart, secondStart + second.size))
        assertArrayEquals(third, joined.copyOfRange(thirdStart, joined.size))
        assertTrue(joined.copyOfRange(first.size + shortQuiet.size, secondStart - shortQuiet.size).all { it == 0.toShort() })
    }

    @Test fun rejectsUnsafeMarginsAndDoesNotTrimLateAudio() {
        val rate = 24_000
        val valid = clause(rate)
        val earlyVoice = clip(rate, quiet(rate, 11) + speech(rate, 60) + quiet(rate, 45))
        val lateVoice = clip(rate, quiet(rate, 45) + speech(rate, 60) + quiet(rate, 11))
        assertNull(NavigationPcm.compose(listOf(valid, earlyVoice)))
        assertNull(NavigationPcm.compose(listOf(lateVoice, valid)))
        val discontinuity = clip(rate, quiet(rate, 45) + speech(rate, 60) + quiet(rate, 45) + shortArrayOf(-4_000))
        assertNull(NavigationPcm.compose(listOf(discontinuity, valid)))
    }

    @Test fun lowLevelNoiseGetsAQuietBridgeThatLeavesBothInputClipsUntouched() {
        val rate = 24_000
        val left = speech(rate, 90) + ShortArray(frames(rate, 15)) { 190 }
        val right = ShortArray(frames(rate, 17)) { -210 } + speech(rate, 110)
        val samples = readSamples(requireNotNull(NavigationPcm.compose(listOf(clip(rate, left), clip(rate, right)))))
        val rightStart = left.size + frames(rate, 140)
        val fade = frames(rate, 5)
        assertArrayEquals(left, samples.copyOfRange(0, left.size))
        assertArrayEquals(right, samples.copyOfRange(rightStart, samples.size))
        assertEquals(190, samples[left.size].toInt())
        assertEquals(-210, samples[rightStart - 1].toInt())
        assertTrue(samples.copyOfRange(left.size + fade, rightStart - fade).all { it == 0.toShort() })
    }

    @Test fun quietBridgeRequiresBothLowPeakAndLowEnergyRelativeToSpeech() {
        val rate = 24_000
        val valid = clause(rate)
        val quiet = frames(rate, 16)
        val noisy = clip(rate, speech(rate, 90) + ShortArray(quiet) { 499 })
        val spike = clip(rate, speech(rate, 90) + ShortArray(quiet) { if (it == quiet - 1) 513 else 140 })
        assertNull(NavigationPcm.compose(listOf(noisy, valid)))
        assertNull(NavigationPcm.compose(listOf(spike, valid)))
    }

    @Test fun rejectsSilenceClippingAndLargeLoudnessJumps() {
        val rate = 24_000
        val valid = clause(rate)
        assertNull(NavigationPcm.compose(listOf(valid, clip(rate, quiet(rate, 150)))))
        val clipped = clip(rate, quiet(rate, 40) + speech(rate, 60) + ShortArray(3) { Short.MIN_VALUE } + quiet(rate, 40))
        assertNull(NavigationPcm.compose(listOf(valid, clipped)))
        assertNull(NavigationPcm.compose(listOf(valid, clause(rate, amplitude = 1_000))))
    }

    @Test fun rejectsMixedRatesMalformedFramesAndExcessiveInputs() {
        val valid = clause(24_000)
        assertNull(NavigationPcm.compose(listOf(valid, clause(44_100))))
        assertNull(NavigationPcm.compose(listOf(valid, valid.copy(pcm = byteArrayOf(1)))))
        assertNull(NavigationPcm.compose(listOf(valid, valid.copy(pcm = byteArrayOf()))))
        assertNull(NavigationPcm.compose(List(9) { valid }))
        assertNull(NavigationPcm.compose(listOf(valid)))
        assertNull(NavigationPcm.compose(listOf(valid, valid.copy(pcm = ByteArray(1_440_000)))))
    }

    @Test fun propagatesCancellationBeforeAndDuringComposition() {
        val valid = clause(24_000)
        assertThrows(CancellationException::class.java) {
            NavigationPcm.compose(listOf(valid, valid)) { true }
        }
        var probes = 0
        assertThrows(CancellationException::class.java) {
            NavigationPcm.compose(listOf(valid, valid)) { ++probes == 4 }
        }
        assertEquals(4, probes)
    }

    private fun clause(rate: Int, amplitude: Int = 4_000) =
        clip(rate, quiet(rate, 40) + speech(rate, 160, amplitude) + quiet(rate, 80))

    private fun quiet(rate: Int, duration: Int) = ShortArray(frames(rate, duration)) {
        if (it % 2 == 0) 128 else -128
    }

    private fun speech(rate: Int, duration: Int, amplitude: Int = 4_000) =
        ShortArray(frames(rate, duration)) {
            val angle = it % 32
            if (angle < 16) (amplitude - angle * 9).toShort() else (-amplitude + (angle - 16) * 9).toShort()
        }

    private fun clip(rate: Int, samples: ShortArray): NavigationPcm.Clip {
        val pcm = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        pcm.asShortBuffer().put(samples)
        return NavigationPcm.Clip(pcm.array(), rate)
    }

    private fun readSamples(clip: NavigationPcm.Clip): ShortArray {
        val buffer = ByteBuffer.wrap(clip.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun frames(rate: Int, duration: Int) = rate * duration / 1_000
}
