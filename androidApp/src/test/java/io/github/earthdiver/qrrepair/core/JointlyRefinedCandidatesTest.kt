package io.github.earthdiver.qrrepair.core

import org.junit.Assert.*
import org.junit.Test

class JointlyRefinedCandidatesTest {
    private fun grid(shift: Double) = GridGeometry(1, FinderRole.TOP_LEFT, shift, 0.0, 8.0, 0.0,
        ImageQuad(PointD(shift, 0.0), PointD(shift + 160, 0.0), PointD(shift + 160, 160.0), PointD(shift, 160.0)), GeometryModel.MANUAL_PROJECTIVE)
    private val flat = grid(0.0); private val fittedFlat = grid(1.0)
    private val curved = listOf(grid(2.0), grid(3.0)); private val fittedCurve = grid(4.0)

    private fun run(candidates: List<GridGeometry>, counts: Map<GridGeometry, Int>, fits: Map<GridGeometry, GridGeometry>) =
        jointlyRefinedCandidates(candidates, flat, counts::getValue, fits::get)

    @Test fun aPoorCurvedGridDoesNotHideTheFittedFlatGrid() {
        val counts = mapOf(curved[0] to 40, curved[1] to 50, fittedCurve to 30, fittedFlat to 5)
        val result = run(curved, counts, mapOf(flat to fittedFlat, curved[0] to fittedCurve))
        // The other candidates stay unfitted: each is fitted when it is selected.
        assertEquals(listOf(fittedFlat) + curved, result)
        assertEquals(listOf(fittedFlat) + curved, run(curved, counts, mapOf(flat to fittedFlat)))
    }

    @Test fun aCurvedGridStaysFirstUnlessTheFlatOneIsBetterThanAll() {
        val fits = mapOf(flat to fittedFlat, curved[0] to fittedCurve)
        for (count in listOf(30, 31)) assertEquals(listOf(fittedCurve, curved[1]),
            run(curved, mapOf(curved[1] to 50, fittedCurve to 30, fittedFlat to count), fits))
        // Without an accepted fit, nothing changes.
        assertEquals(curved, run(curved, emptyMap(), emptyMap()))
        assertEquals(listOf(fittedCurve, curved[1]), run(curved, emptyMap(), fits - flat))
    }

    @Test fun withoutCurvedCandidatesOnlyTheFlatGridIsFitted() {
        val asked = mutableListOf<GridGeometry>()
        assertEquals(listOf(fittedFlat), jointlyRefinedCandidates(emptyList(), flat, { error("Nothing to compare") }) { asked += it; fittedFlat })
        assertEquals(listOf(flat), asked)
        assertTrue(run(emptyList(), emptyMap(), emptyMap()).isEmpty())
    }
}
