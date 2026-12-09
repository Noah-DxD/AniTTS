package dev.animetts.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.FloatBuffer

class FishSharedSlowCacheTest {
    @Test fun growingCacheCopiesOnlyTheValidPrefixOfEveryHead() {
        val heads = 8
        val width = 128
        val oldCapacity = 3
        val newCapacity = 5
        val valid = 2
        val source = FloatArray(heads * oldCapacity * width) { it.toFloat() }
        val destination = FloatArray(heads * newCapacity * width) { -1f }
        val expected = destination.copyOf()
        for (head in 0 until heads) {
            val start = head * oldCapacity * width
            source.copyInto(expected, head * newCapacity * width, start, start + valid * width)
        }
        val before = FloatBuffer.wrap(source)
        val after = FloatBuffer.wrap(destination)

        FishSharedSlowCache.copyValidHeads(before, oldCapacity, after, newCapacity, valid)

        assertArrayEquals(expected, destination, 0f)
        assertEquals(0, before.position())
        assertEquals(0, after.position())
    }
}
