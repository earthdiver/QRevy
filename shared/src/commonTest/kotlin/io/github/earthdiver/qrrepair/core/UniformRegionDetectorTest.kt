package io.github.earthdiver.qrrepair.core

import io.github.earthdiver.qrrepair.core.UniformRegionDetector.DARK
import io.github.earthdiver.qrrepair.core.UniformRegionDetector.DATA_LIKE
import io.github.earthdiver.qrrepair.core.UniformRegionDetector.LIGHT
import kotlin.math.max
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Uniform occlusions become unknown only through square evidence, never through narrow shapes or intact function patterns. */
class UniformRegionDetectorTest {
    private val alignment = mapOf(2 to intArrayOf(6, 18), 5 to intArrayOf(6, 30), 7 to intArrayOf(6, 22, 38),
        10 to intArrayOf(6, 28, 50))

    private class Symbol(val dimension: Int, val template: IntArray, val values: IntArray) {
        fun index(x: Int, y: Int) = y * dimension + x
        fun dataLike(x: Int, y: Int) = template[index(x, y)] == DATA_LIKE
        fun cells(xs: IntRange, ys: IntRange) = ys.flatMap { y -> xs.map { x -> x to y } }
        fun fill(cells: Collection<Pair<Int, Int>>, value: Int, dataOnly: Boolean = false) {
            for ((x, y) in cells) if (!dataOnly || dataLike(x, y)) values[index(x, y)] = value
        }
        fun detect(luminance: DoubleArray? = null): Set<Pair<Int, Int>> =
            UniformRegionDetector.detect(dimension, values, template, luminance).withIndex()
                .filter { it.value }.map { it.index % dimension to it.index / dimension }.toSet()
    }

    private fun symbol(version: Int, seed: Int): Symbol {
        val dimension = 17 + 4 * version
        val template = UniformRegionDetector.fixedPatternTemplate(dimension, requireNotNull(alignment[version]))
        val random = Random(seed)
        return Symbol(dimension, template, IntArray(dimension * dimension) {
            if (template[it] == DATA_LIKE) random.nextInt(2) else template[it]
        })
    }

    @Test fun templateContainsOnlyFixedFunctionPatterns() {
        val v2 = UniformRegionDetector.fixedPatternTemplate(25, intArrayOf(6, 18))
        fun at(template: IntArray, d: Int, x: Int, y: Int) = template[y * d + x]
        assertEquals(DARK, at(v2, 25, 0, 0)); assertEquals(LIGHT, at(v2, 25, 1, 1)); assertEquals(DARK, at(v2, 25, 3, 3))
        assertEquals(LIGHT, at(v2, 25, 7, 7)); assertEquals(LIGHT, at(v2, 25, 17, 7))
        assertEquals(DARK, at(v2, 25, 8, 6)); assertEquals(LIGHT, at(v2, 25, 9, 6)); assertEquals(LIGHT, at(v2, 25, 6, 9))
        assertEquals(DARK, at(v2, 25, 18, 18)); assertEquals(LIGHT, at(v2, 25, 17, 17)); assertEquals(DARK, at(v2, 25, 16, 16))
        assertEquals(DARK, at(v2, 25, 8, 17))
        assertEquals(DATA_LIKE, at(v2, 25, 8, 0)); assertEquals(DATA_LIKE, at(v2, 25, 0, 8)); assertEquals(DATA_LIKE, at(v2, 25, 10, 10))
        val v7 = UniformRegionDetector.fixedPatternTemplate(45, intArrayOf(6, 22, 38))
        assertEquals(DATA_LIKE, at(v7, 45, 34, 0))
        assertEquals(DARK, at(v7, 45, 22, 6)); assertEquals(DARK, at(v7, 45, 6, 22)); assertEquals(DARK, at(v7, 45, 22, 22))
    }

    @Test fun ordinaryDataDoesNotFormRegions() {
        for (version in listOf(2, 5, 7, 10)) for (seed in 1..20) {
            assertTrue(symbol(version, seed).detect().isEmpty(), "V$version seed $seed")
        }
    }

    @Test fun occlusionMarksModulesOfItsObservedColor() {
        for (color in listOf(LIGHT, DARK)) {
            val s = symbol(5, 3)
            val occluded = s.cells(10..17, 12..19)
            s.fill(occluded, color)
            val marked = s.detect()
            assertTrue(occluded.filter { (x, y) -> s.dataLike(x, y) }.all { it in marked })
            assertTrue(marked.all { (x, y) -> s.dataLike(x, y) && s.values[s.index(x, y)] == color })
            // Matching outside modules join only through 3x3 windows overlapping the occlusion.
            assertTrue(marked.all { (x, y) -> x in 8..19 && y in 10..21 })
        }
    }

    @Test fun blocksSmallerThanTheSeedAreNotMarked() {
        val s = symbol(5, 4)
        s.fill(s.cells(11..16, 11..16), DARK)
        s.fill(s.cells(12..15, 12..15), LIGHT)
        assertTrue(s.detect().isEmpty())
    }

    @Test fun narrowProtrusionsAreExcluded() {
        val s = symbol(5, 5)
        s.fill(s.cells(9..19, 9..20), DARK)
        s.fill(s.cells(10..17, 10..17), LIGHT)
        val protrusion = s.cells(18..19, 12..13)
        s.fill(protrusion, LIGHT)
        val marked = s.detect()
        assertTrue(s.cells(10..17, 10..17).all { it in marked })
        assertTrue(protrusion.none { it in marked })
    }

    @Test fun intactFixedLinesJoinSeparatedParts() {
        val s = symbol(5, 6)
        // The part above the intact timing row is only four modules tall and has no seed of its own.
        val occluded = s.cells(10..20, 2..14)
        s.fill(occluded, LIGHT, dataOnly = true)
        val marked = s.detect()
        assertTrue(occluded.filter { (x, y) -> s.dataLike(x, y) }.all { it in marked })
    }

    @Test fun occludedFinderAndSeparatorBecomeUnknown() {
        val s = symbol(2, 7)
        val occluded = s.cells(0..9, 0..9)
        s.fill(occluded, DARK)
        val marked = s.detect()
        assertTrue((8 to 2) in marked && (2 to 8) in marked && (9 to 9) in marked)
        assertTrue(occluded.all { it in marked })
    }

    @Test fun functionPatternsCoveredByEitherColorBecomeUnknown() {
        for (color in listOf(LIGHT, DARK)) for (area in 0..3) {
            val s = symbol(7, 23)
            val covered = when (area) {
                0 -> s.cells(0..6, 0..6)
                1 -> s.cells(20..24, 20..24)
                2 -> s.cells(10..16, 4..8)
                else -> s.cells(4..8, 10..16)
            }
            s.fill(covered, color)
            val marked = s.detect()
            assertTrue(covered.all { it in marked }, "color $color area $area")
            val luminance = DoubleArray(s.values.size) {
                when {
                    (it % s.dimension to it / s.dimension) in covered -> 150.0
                    s.values[it] == LIGHT -> 240.0
                    else -> 20.0
                }
            }
            assertEquals(covered.toSet(), s.detect(luminance), "luminance color $color area $area")
        }
    }

    @Test fun distinctLuminanceRefinesTheRegionWithinDetection() {
        val s = symbol(5, 8)
        val occluded = s.cells(10..17, 12..19)
        val strip = s.cells(18..23, 15..16)
        val cluster = s.cells(28..30, 22..22)
        val single = 24 to 4
        val ordinaryNeighbors = s.cells(8..9, 12..14)
        s.fill(occluded + strip + cluster + single + ordinaryNeighbors, LIGHT)
        val gray = (occluded + strip + cluster + single).toSet()
        val luminance = DoubleArray(s.dimension * s.dimension) {
            val cell = it % s.dimension to it / s.dimension
            when {
                cell in gray -> 150.0
                s.values[it] == LIGHT -> 240.0
                else -> 20.0
            }
        }
        val binary = s.detect()
        assertTrue(ordinaryNeighbors.all { it in binary }, "binary detection includes matching ordinary neighbors")
        val refined = s.detect(luminance)
        val expected = (occluded + strip + cluster).filter { (x, y) -> s.dataLike(x, y) }.toSet()
        assertEquals(expected, refined)
        assertFalse(single in refined)
        assertEquals(LIGHT, s.values[s.index(10, 12)], "detection never changes sampled values")
    }

    @Test fun unevenOcclusionWithNarrowExtensionHasNoReadableHoles() {
        for (color in listOf(LIGHT, DARK)) for (variation in listOf(0.5, 2.0, 5.0)) {
            val s = symbol(5, 18)
            val body = s.cells(10..19, 12..21).toSet()
            val extension = s.cells(20..24, 15..16).toSet()
            val occluded = body + extension
            val darkerBody = s.cells(17..19, 14..17).toSet()
            s.fill(occluded, color)
            val luminance = DoubleArray(s.dimension * s.dimension) { i ->
                val cell = i % s.dimension to i / s.dimension
                val level = when {
                    cell in extension || cell in darkerBody -> 150.0 - variation
                    cell in body -> 150.0
                    s.values[i] == color -> 240.0
                    else -> 20.0
                }
                if (color == LIGHT) level else 255.0 - level
            }
            assertEquals(occluded, s.detect(luminance), "color $color, luminance variation $variation")
        }
    }

    @Test fun separateOcclusionsAreRefinedByTheirOwnLuminance() {
        // A bright sticker or a torn area with paper luminance must survive next to a gray occlusion.
        for (secondLevel in listOf(255.0, 225.0)) {
            val s = symbol(5, 11)
            val gray = s.cells(9..18, 10..19).toSet()
            val second = s.cells(24..30, 21..27).toSet()
            s.fill(gray + second, LIGHT)
            val luminance = DoubleArray(s.dimension * s.dimension) {
                val cell = it % s.dimension to it / s.dimension
                when {
                    cell in gray -> 150.0
                    cell in second -> secondLevel
                    s.values[it] == LIGHT -> 225.0
                    else -> 20.0
                }
            }
            val marked = s.detect(luminance)
            val binary = s.detect()
            val expected = (gray + second).filter { (x, y) -> s.dataLike(x, y) }
            assertTrue(expected.all { it in marked }, "second occlusion at $secondLevel")
            if (secondLevel == 255.0) assertEquals(expected.toSet(), marked)
            else assertEquals(binary.filter { it.first >= 22 }.toSet(), marked.filter { it.first >= 22 }.toSet(),
                "an indistinct occlusion keeps its binary region")
        }
    }

    @Test fun unevenLightingDoesNotSpreadLuminanceRefinement() {
        for (columns in listOf(10..17, 22..29)) for (shadedEdge in listOf(200.0, 175.0, 160.0)) {
            val s = symbol(5, 12)
            val occluded = s.cells(columns, 12..19).toSet()
            s.fill(occluded, LIGHT)
            val luminance = DoubleArray(s.dimension * s.dimension) {
                val x = it % s.dimension; val y = it / s.dimension
                when {
                    (x to y) in occluded -> 150.0
                    // Paper becomes darker towards the right edge.
                    s.values[it] == LIGHT -> 250.0 + (shadedEdge - 250.0) * x / (s.dimension - 1)
                    else -> 20.0
                }
            }
            val expected = occluded.filter { (x, y) -> s.dataLike(x, y) }.toSet()
            val marked = s.detect(luminance)
            assertTrue(expected.all { it in marked }, "occlusion at $columns, shaded edge $shadedEdge")
            // Shaded paper is never added beyond the binary region, whose boundary may already include it.
            assertTrue((marked - expected).all { it in s.detect() }, "occlusion at $columns, shaded edge $shadedEdge")
            if (shadedEdge >= 175.0) assertEquals(expected, marked, "occlusion at $columns, shaded edge $shadedEdge")
        }
    }

    @Test fun shadowsDistinctFromTheOcclusionStayReadable() {
        for (level in listOf(185.0, 170.0)) for (seed in 14..17) for (edge in listOf(0, 3)) for ((corner, size) in
            listOf((34 to 34) to 20, (34 to 34) to 12, (20 to 14) to 12)) {
            val s = symbol(10, seed)
            val occluded = s.cells(12..19, 14..21).toSet()
            s.fill(occluded, LIGHT)
            fun shade(x: Int, y: Int): Double {
                val outside = max(max(corner.first - x, x - (corner.first + size - 1)),
                    max(corner.second - y, y - (corner.second + size - 1)))
                return when {
                    outside <= 0 -> 1.0
                    edge == 0 -> 0.0
                    else -> max(0.0, 1.0 - outside / (edge + 1.0))
                }
            }
            val luminance = DoubleArray(s.dimension * s.dimension) {
                val x = it % s.dimension; val y = it / s.dimension
                when {
                    (x to y) in occluded -> 150.0
                    s.values[it] == LIGHT -> 245.0 + (level - 245.0) * shade(x, y)
                    else -> 20.0 - 10.0 * shade(x, y)
                }
            }
            assertEquals(occluded.filter { (x, y) -> s.dataLike(x, y) }.toSet(), s.detect(luminance),
                "seed $seed shadow $level at $corner size $size edge $edge")
        }
    }

    @Test fun luminanceClustersIncludeFunctionModules() {
        val s = symbol(5, 13)
        val occluded = s.cells(10..17, 12..19)
        // Two separator modules and one format module share the occlusion luminance.
        val mixed = listOf(0 to 7, 1 to 7, 0 to 8)
        s.fill(occluded + mixed, LIGHT)
        val gray = (occluded + mixed).toSet()
        val luminance = DoubleArray(s.dimension * s.dimension) {
            when {
                (it % s.dimension to it / s.dimension) in gray -> 150.0
                s.values[it] == LIGHT -> 240.0
                else -> 20.0
            }
        }
        val marked = s.detect(luminance)
        assertTrue(occluded.filter { (x, y) -> s.dataLike(x, y) }.all { it in marked })
        assertTrue(mixed.all { it in marked })
    }

    @Test fun indistinctLuminanceKeepsTheBinaryRegion() {
        val s = symbol(5, 9)
        val occluded = s.cells(10..17, 12..19).toSet()
        s.fill(occluded, LIGHT)
        val luminance = DoubleArray(s.dimension * s.dimension) {
            when {
                (it % s.dimension to it / s.dimension) in occluded -> 235.0
                s.values[it] == LIGHT -> 245.0
                else -> 20.0
            }
        }
        assertEquals(s.detect(), s.detect(luminance))
    }

    @Test fun texturedOcclusionKeepsTheBinaryRegion() {
        val s = symbol(5, 10)
        val occluded = s.cells(10..17, 12..19).toSet()
        s.fill(occluded, LIGHT)
        val luminance = DoubleArray(s.dimension * s.dimension) {
            val x = it % s.dimension; val y = it / s.dimension
            when {
                (x to y) in occluded -> if ((x + y) % 2 == 0) 110.0 else 210.0
                s.values[it] == LIGHT -> 245.0
                else -> 20.0
            }
        }
        assertEquals(s.detect(), s.detect(luminance))
    }
}
