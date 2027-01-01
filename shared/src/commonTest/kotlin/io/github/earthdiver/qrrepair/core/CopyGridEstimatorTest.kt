package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

class CopyGridEstimatorTest {
    private val cells = Random(7).let { random -> BooleanArray(33 * 33) { random.nextBoolean() } }

    private fun black(x: Int, y: Int): Boolean {
        if (x !in 0..32 || y !in 0..32) return false
        val fx = if (x >= 25) x - 26 else x
        val fy = if (y >= 25) y - 26 else y
        if (fx in -1..7 && fy in -1..7 && (x < 8 || y < 8)) return maxOf(abs(fx - 3), abs(fy - 3)) in listOf(0, 1, 3)
        if (x == 6 || y == 6) return (x + y) % 2 == 0
        val r = maxOf(abs(x - 26), abs(y - 26))
        return if (r <= 2) r != 1 else cells[33 * y + x]
    }

    /** A version 4 symbol with 8 pixels per module; its first module center is at (35.5, 35.5). */
    private fun symbol(width: Int = 328) = LumaImage(width, 328, IntArray(width * 328) { i ->
        if (black((i % width) / 8 - 4, (i / width) / 8 - 4)) 20 else 230
    })
    private fun blank(width: Int = 328) = LumaImage(width, 328, IntArray(width * 328) { 230 })
    private fun search(found: InitialGridEstimate?, image: LumaImage, boundaries: List<ImageQuad> = emptyList()) =
        CopyGridEstimator.estimate(found, image, boundaries, RecoveryCancellation.NONE, null, GridEstimationSteps()) { _, _ ->
            GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA) }
    private fun known(source: InitialGridSource) =
        InitialGridEstimate(2, ImageQuad(PointD(5.0, 5.0), PointD(300.0, 5.0), PointD(300.0, 300.0), PointD(5.0, 300.0)), source)
    private fun assertSymbol(grid: InitialGridEstimate?) {
        assertNotNull(grid); assertEquals(4, grid.version)
        val expected = listOf(PointD(35.5, 35.5), PointD(291.5, 35.5), PointD(291.5, 291.5), PointD(35.5, 291.5))
        for ((actual, corner) in grid.moduleCenterQuad.asList().zip(expected)) assertTrue(actual.distanceTo(corner) < 2.0, "$actual $corner")
    }

    @Test fun theContrastCorrectedCopySuppliesAGridThatTheImageDidNot() {
        val outline = ImageQuad(PointD(32.0, 32.0), PointD(295.0, 32.0), PointD(295.0, 295.0), PointD(32.0, 295.0))
        var copies = 0
        val grid = CopyGridEstimator.estimate(null, symbol(), emptyList(), RecoveryCancellation.NONE, null, GridEstimationSteps()) { copy, _ ->
            copies++; assertEquals(328, copy.width); GridBoundaries(listOf(outline), GridDetectionBackend.ZXING_JAVA) }
        assertSymbol(grid); assertEquals(1, copies)
        assertEquals(GridPreprocessing.LOCAL_CONTRAST, grid!!.preprocessing); assertEquals(GridDetectionBackend.ZXING_JAVA, grid.backend)
    }

    @Test fun aGridOfTheHalfSizeCopyIsReturnedInImageCoordinates() {
        // Local contrast correction does not support so wide an image, which leaves the half-size copy.
        val image = symbol(1640); assertFalse(LocalGridSearch.supports(image))
        val grid = search(null, image)
        assertSymbol(grid)
        for ((role, center) in grid!!.autoAssignedFinders) {
            val expected = when (role) { FinderRole.TOP_LEFT -> PointD(59.5, 59.5); FinderRole.TOP_RIGHT -> PointD(267.5, 59.5); else -> PointD(59.5, 267.5) }
            assertTrue(center.distanceTo(expected) < 2.0, "$role $center")
        }
    }

    @Test fun onlyACellPeriodGivesWayToAGridOfACopy() {
        assertSymbol(search(known(InitialGridSource.PERIODICITY), symbol()))
        for (source in InitialGridSource.entries - InitialGridSource.PERIODICITY) {
            val found = known(source)
            assertSame(found, CopyGridEstimator.estimate(found, symbol(), emptyList(), RecoveryCancellation.NONE, null, GridEstimationSteps()) { _, _ ->
                error("No copy is needed") })
        }
    }

    @Test fun withoutABetterGridTheCellPeriodStays() {
        val found = known(InitialGridSource.PERIODICITY)
        assertSame(found, search(found, blank()))
        assertNull(search(null, blank()))
    }

    private fun square(left: Double, top: Double, side: Double) = ImageQuad(PointD(left, top), PointD(left + side, top),
        PointD(left + side, top + side), PointD(left, top + side))

    /** A copy can lose the smaller or fainter of two symbols, which must not decide between them. */
    @Test fun aSymbolDetectedOnlyOnTheImageKeepsTheChoiceOpen() {
        val here = square(32.0, 32.0, 263.0)
        for (width in listOf(480, 1640)) { // The contrast-corrected copy, and the half-size copy alone.
            val image = symbol(width); val other = square(360.0, 200.0, 70.0)
            assertEquals(width == 480, LocalGridSearch.supports(image))
            assertSymbol(search(null, image)); assertSymbol(search(null, image, listOf(here)))
            // Repeated detections of the same symbol are no second one.
            assertSymbol(search(null, image, listOf(here, square(40.0, 36.0, 250.0))))
            assertNull(search(null, image, listOf(here, other)))
            val period = known(InitialGridSource.PERIODICITY)
            assertSame(period, search(period, image, listOf(here, other)))
        }
    }

    @Test fun aStopRequestEndsTheSearch() {
        assertFailsWith<RecoveryCancelledException> {
            CopyGridEstimator.estimate(null, symbol(), emptyList(), { true }, null, GridEstimationSteps()) { _, _ -> GridBoundaries(emptyList(), GridDetectionBackend.UNKNOWN) }
        }
    }
}
