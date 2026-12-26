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
        val grid = assertNotNull(PartialFinderSearch(input, RecoveryCancellation.NONE).estimate(null))
        assertEquals(4, grid.version)
        assertEquals(InitialGridSource.PARTIAL_FINDER, grid.source)
        assertEquals(GridValidation.UNVERIFIED, grid.validation)
        assertEquals(GridDetectionBackend.INTERNAL, grid.backend)
        assertTrue(grid.moduleCenterQuad.topLeft.distanceTo(PointD(35.5, 35.5)) < 4)
        assertTrue(grid.autoAssignedFinders.isEmpty())
        assertContentEquals(original, input.pixels)
        assertNull(PartialFinderSearch(image(false), RecoveryCancellation.NONE).estimate(null))
    }

    @Test fun partialProposalRequiresOptInAndKeepsItsOrigin() {
        val input = image()
        val strict = InitialGridEstimator.estimate(input, emptyList(), unverifiedFallback = false)
        val editable = InitialGridEstimator.estimate(input, emptyList(), unverifiedFallback = true)
        if (strict != null) {
            assertFalse(strict.isUnverified)
            assertEquals(strict, editable)
        } else {
            assertEquals(InitialGridSource.PARTIAL_FINDER, assertNotNull(editable).source)
            assertTrue(editable.isUnverified)
        }
    }

    @Test fun nonQrTexturesDoNotProducePartialFinders() {
        val size = 128
        val random = Random(801)
        val cases = listOf(
            IntArray(size * size) { random.nextInt(256) },
            IntArray(size * size) { if ((it % size / 5 + it / size / 5) % 2 == 0) 0 else 255 },
            IntArray(size * size) { if (maxOf(abs(it % size - 64), abs(it / size - 64)) / 4 % 2 == 0) 0 else 255 },
            // Repeated block glyphs supply strokes, counters and sharp corners without QR structure.
            IntArray(size * size) { i -> val x=i%size%16; val y=i/size%20
                if (x in 2..4 && y in 3..16 || x in 2..12 && (y in 3..5 || y in 9..11)) 0 else 255 })
        for ((index, pixels) in cases.withIndex()) {
            val input = LumaImage(size, size, pixels)
            assertNull(PartialFinderSearch(input, RecoveryCancellation.NONE).estimate(null), "texture=$index")
            // Periodicity can propose a grid on regular textures; partial matching must not add
            // a detection or promote that existing geometry merely because proposals are allowed.
            assertEquals(InitialGridEstimator.estimate(input, emptyList()),
                InitialGridEstimator.estimate(input, emptyList(), unverifiedFallback = true), "texture=$index")
        }
    }

    @Test fun adjustedPixelsUseTheSameArgbPackingForBothPlatforms() {
        val input = image()
        for (binary in listOf(false, true)) {
            val normalized = LocalGridSearch.normalize(input, binary, RecoveryCancellation.NONE)
            val packed = LocalGridSearch.argbPixels(normalized, RecoveryCancellation.NONE)
            for (i in packed.indices) {
                val value = normalized.pixels[i]
                assertEquals(255, packed[i] ushr 24)
                assertEquals(value, packed[i] ushr 16 and 255)
                assertEquals(value, packed[i] ushr 8 and 255)
                assertEquals(value, packed[i] and 255)
                if (binary) assertTrue(value == 0 || value == 255)
            }
        }
    }

    @Test fun cancellationDuringNormalizationNeverStartsTheDetector() {
        var checks = 0
        assertFailsWith<RecoveryCancelledException> {
            LocalGridSearch.estimate(image(), RecoveryCancellation { ++checks >= 8 }, null) { _, _ -> error("expired budget") }
        }
        assertEquals(8, checks)
    }

    @Test fun normalizedBoundaryRecordsMethodReaderAndPreprocessing() {
        val q = ImageQuad(PointD(32.0,32.0), PointD(296.0,32.0), PointD(296.0,296.0), PointD(32.0,296.0))
        for (backend in listOf(GridDetectionBackend.ZXING_CPP, GridDetectionBackend.ZXING_JAVA)) {
            val result = assertNotNull(LocalGridSearch.estimate(image(), RecoveryCancellation.NONE, null) { _, _ ->
                GridBoundaries(listOf(q), backend)
            })
            assertEquals(InitialGridSource.LOCAL_CONTRAST, result.source)
            assertEquals(backend, result.backend)
            assertTrue(result.preprocessing != GridPreprocessing.ORIGINAL)
            assertEquals(GridValidation.VERIFIED, result.validation)
            assertTrue(result.autoAssignedFinders.isEmpty())
        }
    }

    @Test fun multipleBoundariesAndCancellationStopLocalSearch() {
        val input = image()
        val q = ImageQuad(PointD(32.0,32.0), PointD(296.0,32.0), PointD(296.0,296.0), PointD(32.0,296.0))
        var calls = 0
        var multiple = false
        assertNull(LocalGridSearch.estimate(input, RecoveryCancellation.NONE, null,
            onBoundaries = { if (it.size > 1) multiple = true }) { _, _ ->
            calls++
            GridBoundaries(listOf(q, q), GridDetectionBackend.ZXING_JAVA)
        })
        assertEquals(1, calls)
        assertTrue(multiple)
        assertFailsWith<RecoveryCancelledException> {
            LocalGridSearch.estimate(input, RecoveryCancellation { true }, null) { _, _ -> error("cancelled") }
        }
    }
}
