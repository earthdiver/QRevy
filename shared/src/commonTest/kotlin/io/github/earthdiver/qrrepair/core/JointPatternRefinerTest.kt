package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JointPatternRefinerTest {
    private val seed = GridGeometry(1, FinderRole.TOP_LEFT, 35.2, 34.6, 6.0, 0.0).asProjective()
    private val size = 170
    private fun image(): LumaImage {
        val pixels = IntArray(size * size) { i ->
        val x = ((i % size - 16) / 6.0).roundToInt()
        val y = ((i / size - 16) / 6.0).roundToInt()
        val finder = listOf(3 to 3, 17 to 3, 3 to 17).firstOrNull { (cx, cy) -> max(abs(x - cx), abs(y - cy)) <= 4 }
        val radius = finder?.let { (cx, cy) -> max(abs(x - cx), abs(y - cy)) }
        if (radius != null && radius != 2 && radius != 4) 20 else 235
        }
        return LumaImage(size, size, IntArray(pixels.size) { i ->
            var sum = 0
            for (dy in -1..1) for (dx in -1..1)
                sum += pixels[(i / size + dy).coerceIn(0, size - 1) * size + (i % size + dx).coerceIn(0, size - 1)]
            sum / 9
        })
    }

    @Test fun acceptanceReportsUnweightedResidualsOnIdenticalFineScaleProbes() {
        val image = image()
        val result = assertNotNull(JointPatternRefiner.refine(image, seed, intArrayOf(), false))
        val pitch = seed.localModulePitch(10.0, 10.0)
        val crop = assertNotNull(ProjectivePatternImage.crop(image, seed.moduleCenterQuad(), pitch, false) { false })
        val layer = assertNotNull(crop.blurred(.035 * pitch) { false })
        val probes = ProjectivePatternTemplate(21, intArrayOf()).observations(seed, crop, .035)
        fun residuals(geometry: GridGeometry): Double = probes.sumOf { p ->
            val point = geometry.moduleToImage((p.x + 1) * 10, (p.y + 1) * 10)
            val value = DoubleArray(3)
            assertTrue(layer.sample(point.x, point.y, value))
            (value[0] - p.target) * (value[0] - p.target)
        }
        assertEquals(residuals(seed), result.initialResidualSumSquares, 1e-8)
        assertEquals(residuals(result.geometry), result.residualSumSquares, 1e-8)
        assertTrue(result.residualSumSquares < result.initialResidualSumSquares)
    }

    @Test fun missingEvidenceAndCancellationLeaveTheOriginalMappingAvailable() {
        assertNull(JointPatternRefiner.refine(LumaImage(size, size, IntArray(size * size) { 128 }), seed, intArrayOf(), false))
        assertNull(JointPatternRefiner.refine(image(), seed, intArrayOf(), false, stopped = { true }))
        assertNull(JointPatternRefiner.refine(image(), seed, intArrayOf(), false, maxIterationsPerScale = 1))
    }

    @Test fun userPlacedBottomRightCornerSuppliesThePositionThatFindersDoNotMeasure() {
        val image = image()
        val truth = PointD(136.0, 136.0)
        // Finders lie at the true pitch; only the unsupported corner of the starting grid is wrong.
        val quad = ImageQuad(PointD(16.0, 16.0), PointD(136.0, 16.0), PointD(141.0, 140.0), PointD(16.0, 136.0))
        val start = seed.copy(imageQuad = quad).reanchored()
        fun corner(geometry: GridGeometry) = geometry.moduleToImage(20.0, 20.0).distanceTo(truth) / 6.0
        val planar = assertNotNull(ProjectivePatternRefiner.refine(image, start, emptyList(), intArrayOf(), false,
            cornerReferences = mapOf(2 to truth)))
        assertTrue(corner(planar) < .05)
        val joint = assertNotNull(JointPatternRefiner.refine(image, start, intArrayOf(), false, cornerReferences = mapOf(2 to truth)))
        assertTrue(corner(joint.geometry) < .05)
        assertTrue(joint.residualSumSquares < joint.initialResidualSumSquares)
        // A placed corner never replaces missing image evidence.
        val blank = LumaImage(size, size, IntArray(size * size) { 128 })
        assertNull(ProjectivePatternRefiner.refine(blank, start, emptyList(), intArrayOf(), false, cornerReferences = mapOf(2 to truth)))
        assertNull(JointPatternRefiner.refine(blank, start, intArrayOf(), false, cornerReferences = mapOf(2 to truth)))
    }

    @Test fun eachCornerReferencePullsItsOwnCorner() {
        val image = image()
        val truth = listOf(PointD(16.0, 16.0), PointD(136.0, 16.0), PointD(136.0, 136.0), PointD(16.0, 136.0))
        for (index in 0..3) {
            // The reference disagrees slightly with the image, so each fit must move toward it at that corner only.
            val target = truth[index] + PointD(1.5, -1.5)
            val references = mapOf(index to target)
            fun corner(geometry: GridGeometry) = geometry.moduleCenterQuad().asList()[index].distanceTo(target)
            val free = assertNotNull(ProjectivePatternRefiner.refine(image, seed, emptyList(), intArrayOf(), false))
            val planar = assertNotNull(ProjectivePatternRefiner.refine(image, seed, emptyList(), intArrayOf(), false,
                cornerReferences = references))
            assertTrue(corner(planar) < corner(free), "planar corner $index: ${corner(planar)} / ${corner(free)}")
            val joint = JointPatternRefiner.refine(image, seed, intArrayOf(), false, cornerReferences = references)
            val jointFree = assertNotNull(JointPatternRefiner.refine(image, seed, intArrayOf(), false))
            if (joint != null) assertTrue(corner(joint.geometry) < corner(jointFree.geometry),
                "joint corner $index: ${corner(joint.geometry)} / ${corner(jointFree.geometry)}")
        }
    }
}
