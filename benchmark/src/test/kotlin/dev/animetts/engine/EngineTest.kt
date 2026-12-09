package dev.animetts.engine

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import java.util.Random

class EngineTest {
    private fun tokenizer(): FishTokenizer {
        val model = System.getenv("FISH_MODEL_DIR")?.let(::File)
            ?: listOf(File(".work/model"), File("../.work/model")).firstOrNull { it.isDirectory }
        assumeTrue("Install tokenizer assets or set FISH_MODEL_DIR for parity tests", model?.resolve("tokenizer.tiktoken")?.isFile == true)
        return FishTokenizer(requireNotNull(model))
    }

    // Golden IDs computed with upstream FishTokenizer and tiktoken 0.12.0.
    @Test fun upstreamTokenizerParity() {
        val t = tokenizer()
        assertArrayEquals(intArrayOf(64817, 99699, 134093, 1773), t.encode("右折してください。"))
        assertArrayEquals(intArrayOf(18, 15, 15, 38750, 83377, 32610, 60726, 5373, 77559, 99699, 134093, 1773), t.encode("300メートル先、左折してください。"))
        assertArrayEquals(intArrayOf(27, 91, 64476, 25, 15, 91, 29), t.speaker())
        assertArrayEquals(intArrayOf(19389, 2115, 8630, 451, 25173, 896, 89, 3172, 5356, 68395, 10269, 26397, 13), t.encode("Turn left onto Nieuwezijds Voorburgwal."))
        assertArrayEquals(intArrayOf(80788, 916, 220, 17, 20, 15, 22962, 7746, 2577, 13, 198, 32571, 126263, 1773), t.encode("Ga over 250 meter linksaf.\n次へ。"))
        assertArrayEquals(intArrayOf(144236, 320, 56521, 8, 78919, 100540, 133054, 139173, 134557, 197, 119158, 227, 22441, 24562, 1773), t.encode("😊 (happy) 新宿ＡＢＣ\t駅　前。"))
    }

    @Test fun packedPromptContainsOrderedReferenceFramesAndTranscript() {
        val t = tokenizer()
        val rows = Array(BOOKS) { intArrayOf(it + 30, it + 70) }
        val ref = Reference("a", rows)
        val p = prompt(t, listOf(ref, ref), "b")
        val n = p.size / (BOOKS + 1)
        val first = 1 + t.speaker().size + 1
        assertEquals(t.special("<|interleave|>").toLong(), p[0])
        assertEquals(t.semanticStart + 30L, p[first])
        assertEquals(t.semanticStart + 70L, p[first + 1])
        assertEquals(t.end.toLong(), p[first + 2])
        assertEquals(t.encode("b")[0].toLong(), p[n - 1])
        for (i in 0 until BOOKS) {
            assertEquals((i + 70).toLong(), p[(i + 1) * n + first + 1])
            assertEquals(0L, p[(i + 2) * n - 1])
        }
    }

    @Test fun boundariesAndSampling() {
        val text = "🚙 300メートル先、左折してください。".repeat(40)
        assertEquals(text, splitText(text).joinToString(""))
        assertTrue(splitText(text).all { !it.last().isHighSurrogate() })
        val sample = Sampler(GenerationSettings(topP = 0.01f), Random(1))
        val scores = FloatBuffer.wrap(floatArrayOf(100f, 1f, 3f, 0f, 20f, 99f))
        assertEquals(4, sample.sample(scores, first = 1, count = 3, lane = 0, eos = 4))
        assertEquals(2, sample.sample(scores, first = 1, count = 3, lane = 1))
    }

    @Test fun compactSlowLogitsPreserveTokenIdsAndSeededSampling() {
        val offset = FishEngine.COMPACT_OFFSET
        val first = 151658
        val eos = 151647
        val logits = FloatArray(155776) { (it % 29) / 10f }
        val compact = logits.copyOfRange(offset, offset + FishEngine.COMPACT_LOGITS)
        val settings = GenerationSettings()
        val original = Sampler(settings, Random(42))
        val reduced = Sampler(settings, Random(42))
        val originalScores = FloatBuffer.wrap(logits)
        val reducedScores = FloatBuffer.wrap(compact)
        repeat(30) {
            val expected = original.sample(originalScores, first, 4096, 0, eos)
            val actual = reduced.sample(reducedScores, first, 4096, 0, eos, logitOffset = offset)
            assertEquals(expected, actual)
            val frame = LongArray(BOOKS + 1).also { it[0] = expected.toLong() }
            original.remember(frame)
            reduced.remember(frame)
        }
        reducedScores.put(eos - offset, 100f)
        assertEquals(eos, reduced.sample(reducedScores, first, 4096, 0, eos, logitOffset = offset))
    }
}
