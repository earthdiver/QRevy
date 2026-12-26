package io.github.earthdiver.qrrepair.core

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContourGridSearchTest {
    /** Alignment centers of the versions below, from ISO/IEC 18004 Annex E. */
    private val alignment = mapOf(1 to intArrayOf(), 3 to intArrayOf(6, 22), 7 to intArrayOf(6, 22, 38), 10 to intArrayOf(6, 28, 50),
        15 to intArrayOf(6, 26, 48, 70))
    /** Version information of the versions from 7, from ISO/IEC 18004 Annex D. */
    private val information = mapOf(7 to 0x07C94, 10 to 0x0A4D3, 15 to 0x0F928)

    private fun modules(version: Int): BooleanArray {
        val n = 17 + 4 * version
        val cells = UniformRegionDetector.fixedPatternTemplate(n, alignment.getValue(version))
        val dark = BooleanArray(n * n) { i ->
            when (cells[i]) { UniformRegionDetector.DARK -> true; UniformRegionDetector.LIGHT -> false
                else -> { val x = i % n; val y = i / n; (x * 73 xor y * 151 xor x * y * 31) % 11 < 5 } }
        }
        information[version]?.let { bits -> for (k in 0..17) {
            val u = n - 11 + k % 3; val v = k / 3; val value = bits shr k and 1 == 1
            dark[v * n + u] = value; dark[u * n + v] = value
        } }
        return dark
    }

    private class Scene(val image: LumaImage, val position: (Double, Double) -> PointD)
    /**
     * A symbol bent like a label on a can: columns move down by up to [bend] modules in the middle. [turns] rotates the
     * symbol by quarter turns, and [blur] is a Gaussian blur in modules.
     */
    private fun scene(version: Int, pitch: Double, bend: Double = 0.0, blur: Double = 0.0, inverted: Boolean = false, turns: Int = 0,
        origin: PointD = PointD(5.0, 5.0), side: Int = ((27 + 4 * version + bend) * pitch).roundToInt()): Scene {
        val n = 17 + 4 * version; val dark = modules(version)
        fun turned(x: Double, y: Double): PointD {
            var p = PointD(x, y); repeat(turns) { p = PointD(n - 1 - p.y, p.x) }; return p
        }
        fun lift(x: Double) = bend * sin(PI * (x + .5) / n)
        fun position(x: Double, y: Double): PointD {
            val p = turned(x, y)
            return PointD((p.x + .5 + origin.x) * pitch - .5, (p.y + .5 + lift(p.x) + origin.y) * pitch - .5)
        }
        fun value(px: Double, py: Double): Double {
            val x = (px + .5) / pitch - origin.x - .5; var p = PointD(x, (py + .5) / pitch - origin.y - .5 - lift(x))
            repeat((4 - turns) % 4) { p = PointD(n - 1 - p.y, p.x) }
            val mx = floor(p.x + .5).toInt(); val my = floor(p.y + .5).toInt()
            return if (mx in 0 until n && my in 0 until n && dark[my * n + mx]) 40.0 else 225.0
        }
        var pixels = DoubleArray(side * side) { i ->
            listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).sumOf { dx -> value(i % side + dx, i / side + dy) } } / 4
        }
        if (blur > 0) {
            val radius = (3 * blur * pitch).roundToInt()
            val weights = DoubleArray(2 * radius + 1) { val d = (it - radius) / (blur * pitch); exp(-d * d / 2) }.let { w -> w.map { it / w.sum() } }
            for (vertical in listOf(false, true)) pixels = DoubleArray(side * side) { i ->
                weights.indices.sumOf { k ->
                    val x = (i % side + if (vertical) 0 else k - radius).coerceIn(0, side - 1)
                    val y = (i / side + if (vertical) k - radius else 0).coerceIn(0, side - 1)
                    weights[k] * pixels[y * side + x]
                }
            }
        }
        return Scene(LumaImage(side, side, IntArray(side * side) { pixels[it].roundToInt().let { v -> if (inverted) 255 - v else v } }), ::position)
    }
    private fun find(image: LumaImage, boundaries: List<ImageQuad> = emptyList(), trace: GridEstimationTrace? = null) =
        ContourGridSearch.find(image, boundaries, RecoveryCancellation.NONE, trace)

    @Test fun bentSymbolsGiveTheirVersionOrientationAndPolarity() {
        for ((version, bend) in listOf(1 to 1.5, 3 to 2.5, 7 to 3.0)) for (turns in 0..3) for (inverted in listOf(false, true)) {
            val label = "version=$version turns=$turns inverted=$inverted"
            val pitch = 7.0; val scene = scene(version, pitch, bend, inverted = inverted, turns = turns)
            val grid = assertNotNull(find(scene.image), label)
            assertEquals(version, grid.version, label)
            assertEquals(GridValidation.UNVERIFIED, grid.validation, label)
            assertEquals(if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL, grid.confirmedPolarity, label)
            val far = 13.0 + 4 * version
            for ((role, x, y) in listOf(Triple(FinderRole.TOP_LEFT, 3.0, 3.0), Triple(FinderRole.TOP_RIGHT, far, 3.0), Triple(FinderRole.BOTTOM_LEFT, 3.0, far)))
                assertTrue(grid.autoAssignedFinders.getValue(role).distanceTo(scene.position(x, y)) < .4 * pitch, "$label $role")
            // The flat grid cannot follow the bend, but it must keep the corner without a Finder in reach.
            val last = 16.0 + 4 * version
            assertTrue(grid.moduleCenterQuad.bottomRight.distanceTo(scene.position(last, last)) < 2.5 * pitch, label)
        }
    }

    @Test fun blurredOutlinesAreFittedAgain() {
        for (version in listOf(10, 15)) {
            val pitch = 4.0; val scene = scene(version, pitch, blur = .6); val stages = mutableListOf<String>()
            val grid = assertNotNull(find(scene.image, trace = { stage, _ -> stages += stage }), "version=$version")
            assertTrue("CONTOUR_BLURRED" in stages, "The outlines alone must not be enough for version=$version")
            assertEquals(version, grid.version)
            val last = 16.0 + 4 * version
            for ((corner, x, y) in grid.moduleCenterQuad.asList().zip(listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)))
                .map { (p, m) -> Triple(p, m.x, m.y) }) assertTrue(corner.distanceTo(scene.position(x, y)) < .5 * pitch, "version=$version corner=$x,$y")
        }
    }

    @Test fun rounderOutlinesShowTheThirdBlurredFinder() {
        val notes = mutableListOf<String>()
        find(scene(15, 5.0, blur = .7).image, trace = { stage, detail -> if (stage == "CONTOUR_BLURRED") notes += detail })
        assertEquals(3, notes.first().split("fit=").size - 1, notes.first())
    }

    @Test fun blurredFinderFitMeasuresPositionAndBlurAndRejectsOtherPatterns() {
        for (blur in listOf(.4, .5, .6)) {
            val pitch = 6.0; val scene = scene(3, pitch, blur = blur)
            fun corners(x: Double, y: Double, error: Double) = listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).map { (u, v) ->
                scene.position(x + u * (3.5 + error) + error, y + v * (3.5 + error) - error) }
            fun sample(x: Double, y: Double): Double? {
                if (x < 0 || y < 0 || x > scene.image.width - 1.001 || y > scene.image.height - 1.001) return null
                return scene.image.sampleMean(x, y, 0.0)
            }
            val fit = assertNotNull(BlurredFinderFit.fit(corners(3.0, 3.0, .4), ::sample), "blur=$blur")
            for ((actual, expected) in fit.corners.zip(corners(3.0, 3.0, 0.0)))
                assertTrue(actual.distanceTo(expected) < .2 * pitch, "blur=$blur $actual $expected")
            assertTrue(fit.sigma in blur - .05..blur + .05, "blur=$blur sigma=${fit.sigma}")
            assertNull(BlurredFinderFit.fit(corners(14.0, 14.0, 0.0), ::sample), "Data modules are not a Finder")
        }
    }

    @Test fun ambiguousOrUnsupportedImagesGiveNoGrid() {
        val pitch = 6.0
        assertNull(find(LumaImage(200, 200, IntArray(40000) { 128 })))
        val random = kotlin.random.Random(7)
        assertNull(find(LumaImage(200, 200, IntArray(40000) { random.nextInt(256) })))
        val single = scene(3, pitch)
        assertNotNull(find(single.image))
        // A detected boundary around another place shows that the outlines may belong to a different symbol.
        val elsewhere = ImageQuad(PointD(1.0, 1.0), PointD(20.0, 1.0), PointD(20.0, 20.0), PointD(1.0, 20.0))
        assertNull(find(single.image, listOf(elsewhere)))
        val other = scene(3, pitch); val w = single.image.width
        val pair = LumaImage(2 * w, w, IntArray(2 * w * w) { val x = it % (2 * w); val y = it / (2 * w)
            if (x < w) single.image.luma(x, y) else other.image.luma(x - w, y) })
        assertNull(find(pair), "Two similar symbols leave the choice open")
    }

    @Test fun outlinesPrecedeOtherRoutesOnlyOnRequest() {
        val scene = scene(3, 6.0)
        fun estimate(fallback: Boolean, first: Boolean) = InitialGridEstimator.estimate(scene.image, emptyList(),
            unverifiedFallback = fallback, outlinesFirst = first)
        val ordinary = assertNotNull(estimate(fallback = true, first = false))
        assertTrue(!ordinary.isUnverified, "The flat symbol is verified by another route")
        val outlines = assertNotNull(estimate(fallback = true, first = true))
        assertTrue(outlines.isUnverified)
        assertEquals(ordinary.version, outlines.version)
        assertTrue(ordinary.moduleCenterQuad.asList().zip(outlines.moduleCenterQuad.asList()).all { (a, b) -> a.distanceTo(b) < 3 })
        assertEquals(ordinary, estimate(fallback = false, first = true), "Unverified grids need the caller's consent")
    }

    @Test fun cancellationStopsTheSearch() {
        val scene = scene(3, 6.0)
        for (allowed in listOf(0, 3, 200)) {
            var checks = 0
            assertFailsWith<RecoveryCancelledException>("allowed=$allowed") {
                ContourGridSearch.find(scene.image, emptyList(), RecoveryCancellation { ++checks > allowed })
            }
        }
    }

    @Test fun finderCornersFollowTheBendOfAGivenGrid() {
        val version = 3; val pitch = 7.0; val scene = scene(version, pitch, bend = 2.5); val last = 16.0 + 4 * version
        val quad = ImageQuad(scene.position(0.0, 0.0), scene.position(last, 0.0), scene.position(last, last), scene.position(0.0, last))
        val base = GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        val found = assertNotNull(ContourGridSearch(scene.image, false) { false }.finderCorners(base))
        assertEquals(12, found.size)
        assertTrue(found.maxOf { base.moduleToImage(it.module.x, it.module.y).distanceTo(scene.position(it.module.x, it.module.y)) } > .8 * pitch,
            "The flat grid must miss some Finder corners")
        for (corner in found) assertTrue(corner.image.distanceTo(scene.position(corner.module.x, corner.module.y)) < .3 * pitch, "${corner.module}")
        assertNull(ContourGridSearch(LumaImage(200, 200, IntArray(40000) { 200 }), false) { false }.finderCorners(base))
    }

    private fun quad(scene: Scene, version: Int, mirrored: Boolean = false): ImageQuad {
        val last = 16.0 + 4 * version; val a = scene.position(last, 0.0); val b = scene.position(0.0, last)
        return ImageQuad(scene.position(0.0, 0.0), if (mirrored) b else a, scene.position(last, last), if (mirrored) a else b)
    }
    private fun base(version: Int, pitch: Double, quad: ImageQuad) = GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
        pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()

    @Test fun finderCornersFollowAMirroredGrid() {
        for (version in listOf(1, 3, 7)) {
            val pitch = 7.0; val scene = scene(version, pitch, bend = 2.0)
            val found = assertNotNull(ContourGridSearch(scene.image, false) { false }.finderCorners(base(version, pitch, quad(scene, version, mirrored = true))))
            // The mirrored grid swaps the two module axes of the symbol.
            for (corner in found) assertTrue(corner.image.distanceTo(scene.position(corner.module.y, corner.module.x)) < .3 * pitch, "version=$version ${corner.module}")
        }
    }

    @Test fun anOutlineWithoutAFinderPatternIsNotUsed() {
        val version = 3; val pitch = 8.0; val scene = scene(version, pitch); val base = base(version, pitch, quad(scene, version))
        assertNotNull(ContourGridSearch(scene.image, false) { false }.finderCorners(base))
        // The outer edge at the top right stays, but its light ring and core shrink toward one corner.
        val changed = LumaImage(scene.image.width, scene.image.height, IntArray(scene.image.pixels.size) { i ->
            val x = floor((i % scene.image.width + .5) / pitch - 5 - (10 + 4 * version)).toInt(); val y = floor((i / scene.image.width + .5) / pitch - 5).toInt()
            if (x !in 0..6 || y !in 0..6) scene.image.pixels[i]
            else if (x !in 1..4 || y !in 1..4 || (x in 2..3 && y in 2..3)) 40 else 225
        })
        assertNotNull(CurvedFinderContours(changed, false, scaleLimits = listOf(640), boxDivisor = 14) { false }.squares().single().takeIf { it.size == 3 },
            "The changed outline must still be found")
        assertNull(ContourGridSearch(changed, false) { false }.finderCorners(base))
    }

    @Test fun symbolsOfAnyPolarityAndVersionLeaveTheChoiceOpen() {
        for (first in listOf(1, 3, 7)) for (second in listOf(1, 3, 7)) for (inverted in listOf(false, true)) {
            val a = scene(first, 6.0).image; val b = scene(second, 6.0, inverted = inverted).image
            for ((left, right) in listOf(a to b, b to a)) {
                val w = left.width + right.width; val h = maxOf(left.height, right.height)
                val pair = LumaImage(w, h, IntArray(w * h) { i -> val x = i % w; val y = i / w
                    val part = if (x < left.width) left else right
                    part.luma(if (x < left.width) x else x - left.width, minOf(y, part.height - 1)) })
                assertNull(find(pair), "versions=$first,$second inverted=$inverted firstIsLeft=${left === a}")
            }
        }
    }

    @Test fun workingMemoryIncludesTheEnlargedCopyAndNeedsNoInvertedOne() {
        for (inverted in listOf(false, true)) {
            val small = scene(3, 5.0, inverted = inverted).image
            // Enlarging takes about 1.6 MB before any binarization.
            val limited = ContourGridSearch(small, inverted, 1_000_000) { false }
            assertTrue(limited.run().isEmpty() && limited.memoryLimited)
            val ample = ContourGridSearch(small, inverted, 12L * 1024 * 1024) { false }
            assertTrue(ample.run().any { it.reliable } && !ample.memoryLimited)
        }
    }

    @Test fun sharedWorkGivesTheSameOutlinesForBothPolarities() {
        for (light in listOf(false, true)) for (pitch in listOf(6.0, 18.0)) {
            val image = scene(3, pitch, bend = 2.0, inverted = light).image; val shared = CurvedFinderContours.Shared(); var complete = 0
            for (inverted in listOf(false, true, false)) for (limit in listOf(640, 384)) for (box in listOf(0, 14)) {
                fun outlines(work: CurvedFinderContours.Shared?, bytes: Long = CurvedFinderContours.DEFAULT_WORKING_BYTES) =
                    CurvedFinderContours(image, inverted, bytes, listOf(limit), fastConvolution = true, boxDivisor = box, shared = work) { false }
                val expected = outlines(null).squares()
                if (expected.single().size == 3) complete++
                assertEquals(expected, outlines(shared).squares(), "light=$light pitch=$pitch inverted=$inverted limit=$limit box=$box")
            }
            assertTrue(complete >= 4, "light=$light pitch=$pitch complete=$complete")
            // One blur of each scale serves every search.
            assertEquals(setOf(minOf(640, image.width), minOf(384, image.width)), shared.gaussian.keys)
            // Kept work gives way when the next scale needs its memory.
            val area = 384L * 384; val retained = shared.bytes(image)
            val tight = CurvedFinderContours(image, light, area * 27 + 384 * 1500 + 8192 + retained / 2, listOf(384), fastConvolution = true, shared = shared) { false }
            if (image.width > 384) { assertEquals(3, tight.squares().single().size); assertTrue(!tight.memoryLimited && shared.gaussian.size == 1) }
        }
    }

    @Test fun imagesWithoutContrastNeedNoWorkingMemory() {
        for (contrast in listOf(0, 4, 5, 6, 12)) for (inverted in listOf(false, true)) {
            val scene = scene(3, 6.0, inverted = inverted).image; val low = scene.pixels.min(); val range = scene.pixels.max() - low
            val image = LumaImage(scene.width, scene.height, IntArray(scene.pixels.size) { 120 + (scene.pixels[it] - low) * contrast / range })
            val search = ContourGridSearch(image, inverted, 0) { false }
            assertTrue(search.run().isEmpty()); assertEquals(contrast >= 5, search.memoryLimited, "contrast=$contrast")
            // The skipped binarizations would have found nothing.
            if (contrast < 5) for (box in listOf(0, 7, 14, 28))
                assertTrue(CurvedFinderContours(image, inverted, scaleLimits = listOf(640), fastConvolution = true, boxDivisor = box) { false }.squares().single().isEmpty())
        }
    }

    @Test fun anInterruptedBlurIsNotKept() {
        val image = scene(3, 6.0).image; val shared = CurvedFinderContours.Shared(); var checks = 0
        fun outlines(stop: () -> Boolean) = CurvedFinderContours(image, false, scaleLimits = listOf(640), fastConvolution = true, shared = shared, stopped = stop).squares()
        outlines { ++checks > 100 }
        assertTrue(checks > 100 && shared.gaussian.isEmpty())
        assertEquals(3, outlines { false }.single().size)
    }

    @Test fun imagesTooSmallForASymbolGiveNoGrid() {
        for ((w, h) in listOf(1 to 1, 1 to 100, 100 to 1, 2 to 100, 20 to 200)) for (first in listOf(false, true)) {
            val image = LumaImage(w, h, IntArray(w * h) { 128 })
            assertNull(InitialGridEstimator.estimate(image, emptyList(), unverifiedFallback = true, outlinesFirst = first), "$w x $h")
        }
        val scene = scene(3, 6.0)
        assertNull(ContourGridSearch(LumaImage(1, 100, IntArray(100) { 128 }), false) { false }.finderCorners(base(3, 6.0, quad(scene, 3))))
    }

    @Test fun aSymbolThatNeedsMoreStagesStillLeavesTheChoiceOpen() {
        fun join(left: LumaImage, right: LumaImage): LumaImage { val w = left.width + right.width; val h = maxOf(left.height, right.height)
            return LumaImage(w, h, IntArray(w * h) { i -> val x = i % w; val y = i / w; val part = if (x < left.width) left else right
                part.luma(if (x < left.width) x else x - left.width, minOf(y, part.height - 1)) }) }
        for (bend in listOf(0.0, 2.5)) for (inverted in listOf(false, true)) {
            val clear = scene(3, 6.0, bend).image; val blurred = scene(10, 4.0, blur = .7, inverted = inverted).image
            val blank = LumaImage(clear.width, clear.height, IntArray(clear.pixels.size) { 225 })
            val label = "bend=$bend inverted=$inverted"
            assertEquals(3, find(clear)?.version, label)
            assertEquals(10, find(join(blank, blurred))?.version, label)
            assertNull(find(join(clear, blurred)), label)
        }
    }

    @Test fun boundariesOnAdjustedLuminanceMustSurroundTheOutlines() {
        val pitch = 6.0; val scene = scene(3, pitch, bend = 3.0)
        val image = LumaImage(2 * scene.image.width, scene.image.height, IntArray(2 * scene.image.pixels.size) { i ->
            val x = i % (2 * scene.image.width); if (x < scene.image.width) scene.image.luma(x, i / (2 * scene.image.width)) else 225 })
        val elsewhere = scene.image.width.toDouble().let { ImageQuad(PointD(it + 40, 40.0), PointD(it + 180, 40.0), PointD(it + 180, 180.0), PointD(it + 40, 180.0)) }
        // In the unbounded search without the preference, another method finds this grid first.
        for ((first, bounded) in listOf(true to false, true to true, false to true)) {
            fun estimate(boundaries: List<ImageQuad>): Pair<InitialGridEstimate?, List<String>> {
                val rejected = mutableListOf<String>()
                val grid = InitialGridEstimator.estimate(image, emptyList(), unverifiedFallback = true, outlinesFirst = first,
                    tripletExpired = if (bounded) ({ false }) else null,
                    trace = { stage, detail -> if (stage == "CONTOUR_GRID" && "ADJUSTED" in detail) rejected += detail }) { _, _ ->
                    GridBoundaries(boundaries, GridDetectionBackend.entries.first()) }
                return grid to rejected
            }
            val label = "first=$first bounded=$bounded"
            val (grid, none) = estimate(emptyList())
            assertEquals(3, grid?.version, label); assertEquals(FinderPolarity.NORMAL, grid?.confirmedPolarity, label); assertTrue(none.isEmpty(), label)
            val (other, rejected) = estimate(listOf(quad(scene, 3), elsewhere))
            // Another method may still find the symbol, but without the evidence of the outlines.
            assertTrue(rejected.isNotEmpty() && other != grid, label)
        }
    }
}
