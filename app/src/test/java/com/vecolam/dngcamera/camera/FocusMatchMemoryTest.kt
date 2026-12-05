package com.vecolam.dngcamera.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusMatchMemoryTest {

    // S23 3x, measured: autofocus 5.78 -> manual 4.73, autofocus 4.55 -> manual 3.64
    private val points = listOf(5.78f to 4.73f, 4.55f to 3.64f)

    @Test
    fun interpolatesTheOffsetBetweenLearnedPoints() {
        val mid = (5.78f + 4.55f) / 2f
        val expected = ((4.73f - 5.78f) + (3.64f - 4.55f)) / 2f
        assertEquals(expected, FocusMatchMemory.offsetAt(points, mid), 0.0001f)
    }

    @Test
    fun usesTheNearestPointOutsideTheLearnedRange() {
        assertEquals(4.73f - 5.78f, FocusMatchMemory.offsetAt(points, 7.5f), 0.0001f)
        assertEquals(3.64f - 4.55f, FocusMatchMemory.offsetAt(points, 2.0f), 0.0001f)
    }

    @Test
    fun encodesAndDecodesPairs() {
        val decoded = FocusMatchMemory.decode(FocusMatchMemory.encode(points))
        assertEquals(points.size, decoded.size)
        points.zip(decoded).forEach { (a, b) ->
            assertEquals(a.first, b.first, 0.0001f)
            assertEquals(a.second, b.second, 0.0001f)
        }
        assertEquals(emptyList<Pair<Float, Float>>(), FocusMatchMemory.decode(null))
        assertEquals(emptyList<Pair<Float, Float>>(), FocusMatchMemory.decode("garbage"))
    }
}
