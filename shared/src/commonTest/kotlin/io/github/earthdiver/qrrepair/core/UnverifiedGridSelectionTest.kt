package io.github.earthdiver.qrrepair.core

import kotlin.test.*

class UnverifiedGridSelectionTest {
    private val quad = ImageQuad(PointD(0.0, 0.0), PointD(200.0, 0.0), PointD(200.0, 200.0), PointD(0.0, 200.0))
    private fun grid(source: InitialGridSource = InitialGridSource.THREE_FINDER, version: Int = 1) =
        InitialGridEstimate(version, quad, source, unverifiedTimingMismatch = .3)
    private val lastResort = grid(InitialGridSource.PARTIAL_FINDER)

    @Test fun anEmptyPoolMayUseTheLastResortButMultipleSymbolsCannot() {
        val pool = UnverifiedGrids()
        assertSame(lastResort, pool.select(0, { true }, lastResort, null))
        assertNull(pool.select(2, { true }, lastResort, null))
        assertNull(pool.select(0, { true }, null, null))
    }

    @Test fun aLastResortCannotResolveCompetingVersionsOrRejectedEvidence() {
        val pool = UnverifiedGrids().apply {
            offer(grid(version = 1), .10)
            offer(grid(version = 2), .12)
        }
        val events = mutableListOf<String>()
        assertNull(pool.select(1, { true }, lastResort, GridEstimationTrace { stage, detail -> events += "$stage $detail" }))
        assertTrue(events.any { it.startsWith("UNVERIFIED_GRID none reason=AMBIGUOUS") })
        val rejected = UnverifiedGrids().apply { offer(grid(), .10) }
        assertNull(rejected.select(1, { false }, lastResort, null))
    }

    @Test fun twoFinderScoresDoNotOverrideStrongerCandidates() {
        val stronger = grid()
        val pool = UnverifiedGrids().apply {
            offer(grid(InitialGridSource.TWO_FINDER, 2), .01)
            offer(stronger, .20)
        }
        assertSame(stronger, pool.select(1, { true }, lastResort, null))
    }

    @Test fun unsupportedTwoFinderOffersAreRemovedBeforeTheLastResortIsConsidered() {
        val pool = UnverifiedGrids().apply { offer(grid(InitialGridSource.TWO_FINDER), .1) }
        assertSame(lastResort, pool.select(1, { it.source != InitialGridSource.TWO_FINDER }, lastResort, null))
    }

    @Test fun selectionRetainsTheExactOriginAndReportsIt() {
        val measured = grid(InitialGridSource.LOCAL_CONTRAST).copy(
            backend = GridDetectionBackend.ZXING_JAVA, preprocessing = GridPreprocessing.LOCAL_CONTRAST)
        val pool = UnverifiedGrids().apply { offer(measured, .1) }
        val events = mutableListOf<String>()
        val selected = pool.select(1, { true }, lastResort, GridEstimationTrace { stage, detail -> events += "$stage $detail" })
        assertSame(measured, selected)
        assertTrue(events.last().contains("validation=UNVERIFIED backend=ZXING_JAVA preprocessing=LOCAL_CONTRAST"))
    }
}
