package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

class LocalGridSearchTest {
    private fun image(alignment: Boolean = true): LumaImage {
        val pitch = 8
        val size = 41 * pitch
        val random = Random(123)
        val cells = BooleanArray(33 * 33) { random.nextBoolean() }
        fun black(x: Int, y: Int): Boolean {
            if (x !in 0..32 || y !in 0..32) return false
            val fx = if (x >= 25) x - 26 else x
            val fy = if (y >= 25) y - 26 else y
            if (fx in -1..7 && fy in -1..7 && (x < 8 || y < 8)) {
                if (x == 0 && y in 2..4) return false // partially missing outer ring
                return maxOf(abs(fx - 3), abs(fy - 3)) in listOf(0, 1, 3)
            }
            if (x == 6 || y == 6) return (x + y) % 2 == 0
            val r = maxOf(abs(x - 26), abs(y - 26))
            if (r <= 2) return alignment && r != 1
            return cells[33 * y + x]
        }
        return LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            x / 2 + if (black(x / pitch - 4, y / pitch - 4)) 8 else 65
        })
    }

    @Test fun partialFinderNeedsIndependentAlignmentEvidence() {
        val input = image()
        val original = input.pixels.copyOf()
        var calls = 0
        val grid = assertNotNull(LocalGridSearch.estimate(input, RecoveryCancellation.NONE, null) { local, _ ->
            if (++calls == 2) assertTrue(local.pixels.all { it == 0 || it == 255 })
            emptyList()
        })
        assertEquals(2, calls)
        assertEquals(4, grid.version)
        assertEquals(InitialGridSource.THREE_FINDER, grid.source)
        assertTrue(grid.moduleCenterQuad.topLeft.distanceTo(PointD(35.5, 35.5)) < 4)
        assertTrue(grid.autoAssignedFinders.isEmpty())
        assertContentEquals(original, input.pixels)
        assertNull(PartialFinderSearch(image(false), RecoveryCancellation.NONE).estimate(null))
    }

    @Test fun multipleBoundariesAndCancellationStopLocalSearch() {
        val input = image()
        val q = ImageQuad(PointD(32.0,32.0), PointD(296.0,32.0), PointD(296.0,296.0), PointD(32.0,296.0))
        var calls = 0
        assertNull(LocalGridSearch.estimate(input, RecoveryCancellation.NONE, null) { _, _ ->
            calls++
            listOf(q, q)
        })
        assertEquals(1, calls)
        assertFailsWith<RecoveryCancelledException> {
            LocalGridSearch.estimate(input, RecoveryCancellation { true }, null) { _, _ -> error("cancelled") }
        }
    }
}
