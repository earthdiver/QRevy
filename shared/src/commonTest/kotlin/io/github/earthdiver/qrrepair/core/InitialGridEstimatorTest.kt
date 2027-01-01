package io.github.earthdiver.qrrepair.core

import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InitialGridEstimatorTest {
    @Test fun damagedPerimeterPreservesAnInternallySupportedGrid() {
        val unit = 6
        for (margin in listOf(0, unit)) for (inverted in listOf(false, true)) {
            val size = 21 * unit + 2 * margin
            val edge = margin.toDouble()
            val end = edge + 21 * unit
            val original = render(1, ImageQuad(PointD(edge, edge), PointD(end, edge),
                PointD(end, end), PointD(edge, end)), size = size)
            val pixels = original.pixels.copyOf()
            for (row in 0 until size) for (column in 0 until size) {
                val moduleColumn = (column - margin).toDouble() / unit
                val moduleRow = (row - margin).toDouble() / unit
                if (moduleColumn >= 0 && moduleColumn < 21 && moduleRow >= 0 && moduleRow < 21 &&
                    (moduleColumn < 1 || moduleColumn >= 20 || moduleRow < 1 || moduleRow >= 20))
                    pixels[row * size + column] = 12
                if (inverted) pixels[row * size + column] = 255 - pixels[row * size + column]
            }
            val result = assertNotNull(InitialGridEstimator.estimate(LumaImage(size, size, pixels), emptyList()),
                "margin=$margin inverted=$inverted")
            assertEquals(1, result.version)
            assertTrue(result.autoAssignedFinders.isEmpty())
            assertEquals(FinderPolarity.UNKNOWN, result.confirmedPolarity)
            assertTrue(result.moduleCenterQuad.topLeft.distanceTo(PointD(edge + 2.5, edge + 2.5)) < 1)
        }
    }

    @Test fun identicalFullImageWindowsAreEstimatedOnlyOnce() {
        val random = kotlin.random.Random(42)
        val image = LumaImage(64, 64, IntArray(64 * 64) { random.nextInt(256) })
        val stages = mutableMapOf<String, Int>()
        assertNull(InitialGridEstimator.estimate(image, emptyList(), trace = GridEstimationTrace { stage, detail ->
            if (detail == "START") stages[stage] = (stages[stage] ?: 0) + 1
        }))
        for (stage in listOf("NORMAL_PERIODICITY", "INVERTED_PERIODICITY", "NORMAL_TWO_FINDERS", "INVERTED_TWO_FINDERS"))
            assertEquals(3, stages[stage], stage)
    }

    @Test fun clippedPerimeterCanRetainIndependentTimingEvidence() {
        val image = render(4, ImageQuad(PointD(-30.0, -30.0), PointD(168.0, -30.0),
            PointD(168.0, 168.0), PointD(-30.0, 168.0)), size = 138)
        val estimate = InitialGridEstimate(4, ImageQuad(PointD(-27.0, -27.0), PointD(165.0, -27.0),
            PointD(165.0, 165.0), PointD(-27.0, 165.0)), InitialGridSource.PERIODICITY)
        assertTrue(InitialGridEstimator.hasUniformPerimeter(image, estimate))
        assertTrue(PeriodicityStructure.hasTimingSupport(image, estimate))
        val unknown = LumaImage(138, 138, IntArray(138 * 138) { 128 })
        assertTrue(!PeriodicityStructure.hasTimingSupport(unknown, estimate))
        val uniform = LumaImage(138, 138, IntArray(138 * 138) { 12 })
        assertTrue(!PeriodicityStructure.hasTimingSupport(uniform, estimate))
    }

    /**
     * [timingFlip] inverts every k-th timing module, damaging timing while Finders stay intact;
     * [bend] displaces the middle smoothly, by up to that many modules, while the corners stay.
     */
    private fun render(version: Int, quad: ImageQuad, finders: Boolean = true, size: Int = 400,
        timingFlip: Int = 0, bend: Double = 0.0): LumaImage {
        val n = 17 + 4 * version
        val h = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0),
            PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble())), quad.asList()).inverse()
        fun black(x: Int, y: Int): Boolean {
            for ((sx, sy) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                val dx = x - sx; val dy = y - sy
                if (dx in -1..7 && dy in -1..7) {
                    if (!finders || dx !in 0..6 || dy !in 0..6) return false
                    return dx == 0 || dy == 0 || dx == 6 || dy == 6 || (dx in 2..4 && dy in 2..4)
                }
            }
            if (x == 6 && y in 8..n - 9) return (y % 2 == 0) != (timingFlip > 0 && y % timingFlip == 0)
            if (y == 6 && x in 8..n - 9) return (x % 2 == 0) != (timingFlip > 0 && x % timingFlip == 0)
            return (x * 17 + y * 11 + x * y) % 7 < 3
        }
        return LumaImage(size, size, IntArray(size * size) { i ->
            val m = h.map((i % size).toDouble(), (i / size).toDouble())
            val s = kotlin.math.sin(kotlin.math.PI * m.x / n) * kotlin.math.sin(kotlin.math.PI * m.y / n) * bend
            val x = floor(m.x + s).toInt(); val y = floor(m.y + s).toInt()
            if (x in 0 until n && y in 0 until n && black(x, y)) 12 else 245
        })
    }

    private val perspective = ImageQuad(PointD(55.0, 45.0), PointD(330.0, 65.0),
        PointD(305.0, 350.0), PointD(85.0, 305.0))

    @Test fun strongPerspectiveThreeFinderGridsUseTheMeasuredFinderCorners() {
        // An affine fit through the three Finder centers cannot represent this foreshortening.
        val quads = listOf(
            ImageQuad(PointD(40.0, 60.0), PointD(360.0, 20.0), PointD(330.0, 380.0), PointD(90.0, 300.0)),
            ImageQuad(PointD(30.0, 30.0), PointD(370.0, 70.0), PointD(300.0, 330.0), PointD(100.0, 330.0)))
        for (q in quads) for (version in 1..4) {
            val result = assertNotNull(InitialGridEstimator.estimate(render(version, q), emptyList()), "version $version $q")
            assertEquals(version, result.version)
            assertEquals(InitialGridSource.THREE_FINDER, result.source)
            val n = 17 + 4 * version
            val h = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0),
                PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble())), q.asList())
            val corners = result.moduleCenterQuad.asList()
            // Compare as a set, since the labelling may start at another Finder. Corners at the three
            // Finders lie within half a local module; the extrapolated fourth within two modules.
            val errors = listOf(.5 to .5, n - .5 to .5, n - .5 to n - .5, .5 to n - .5).map { (x, y) ->
                val e = h.map(x, y)
                corners.minOf { it.distanceTo(e) } / e.distanceTo(h.map(if (x < 1) x + 1 else x - 1, y))
            }
            assertTrue(errors.count { it < .5 } >= 3 && errors.all { it < 2 }, "module errors $errors, corners $corners")
        }
    }

    @Test fun quietZoneDoesNotTurnAnInvertedBackgroundIntoAConflictingQrGrid() {
        for (version in listOf(1, 4, 7)) for (margin in listOf(10, 20, 40)) {
            val span = (17 + 4 * version) * 5
            val size = span + 2 * margin
            val a = margin.toDouble(); val b = a + span
            val points = ImageQuad(PointD(a, a), PointD(b, a), PointD(b, b), PointD(a, b)).asList()
            for (rotation in 0..3) {
                val quad = ImageQuad(points[rotation], points[(rotation + 1) % 4],
                    points[(rotation + 2) % 4], points[(rotation + 3) % 4])
                val rendered = render(version, quad, size = size)
                val expected = assertNotNull(GridPeriodicityEstimator.estimate(rendered))
                assertEquals(version, expected.version)
                for (inverted in listOf(false, true)) {
                    val image = if (!inverted) rendered else LumaImage(size, size,
                        IntArray(size * size) { 255 - rendered.pixels[it] })
                    val result = assertNotNull(InitialGridEstimator.estimate(image, emptyList()),
                        "V$version margin=$margin rotation=$rotation inverted=$inverted")
                    assertEquals(version, result.version)
                    assertEquals(InitialGridSource.PERIODICITY, result.source)
                    assertTrue(result.autoAssignedFinders.isEmpty())
                    assertEquals(FinderPolarity.UNKNOWN, result.confirmedPolarity)
                    for ((actual, center) in result.moduleCenterQuad.asList().zip(expected.moduleCenterQuad.asList()))
                        assertTrue(actual.distanceTo(center) < .001)
                }
            }
        }
    }

    @Test fun twoStructurallySupportedOppositePolarityGridsRemainAmbiguous() {
        val firstQuad = ImageQuad(PointD(20.0, 20.0), PointD(125.0, 20.0),
            PointD(125.0, 125.0), PointD(20.0, 125.0))
        val secondQuad = ImageQuad(PointD(220.0, 220.0), PointD(365.0, 220.0),
            PointD(365.0, 365.0), PointD(220.0, 365.0))
        val first = render(1, firstQuad)
        val second = render(3, secondQuad)
        val image = LumaImage(400, 400, IntArray(160000) { i ->
            if (i % 400 in 210..375 && i / 400 in 210..375) 255 - second.pixels[i] else first.pixels[i]
        })
        val inverse = LumaImage(400, 400, IntArray(160000) { 255 - image.pixels[it] })
        val normal = assertNotNull(InitialGridEstimator.fromBoundary(image, firstQuad))
        val inverted = assertNotNull(InitialGridEstimator.fromBoundary(image, secondQuad))
        assertEquals(3, normal.autoAssignedFinders.size)
        assertEquals(3, inverted.autoAssignedFinders.size)
        assertNull(InitialGridEstimator.resolvePeriodicityConflict(image, inverse, normal, inverted))
        assertNull(InitialGridEstimator.resolvePeriodicityConflict(inverse, image, inverted, normal))
    }

    @Test fun cancellationDuringStructuralConflictVerificationPropagates() {
        val image = render(3, perspective)
        val normal = assertNotNull(InitialGridEstimator.fromBoundary(image, perspective))
        val inverse = LumaImage(image.width, image.height, IntArray(image.pixels.size) { 255 - image.pixels[it] })
        var checks = 0
        assertFailsWith<RecoveryCancelledException> {
            InitialGridEstimator.resolvePeriodicityConflict(image, inverse, normal, normal.copy(version = 4),
                RecoveryCancellation { ++checks >= 3 })
        }
        assertEquals(3, checks)
    }

    @Test fun boundaryValidationUsesOneThresholdInsideThePolygonRegardlessOfBackground() {
        val rendered = render(3, perspective)
        val points = perspective.asList()
        val expected = assertNotNull(InitialGridEstimator.fromBoundary(rendered, perspective))
        for (background in listOf(0, 255)) for (inverted in listOf(false, true)) {
            val image = LumaImage(400, 400, IntArray(160000) { i ->
                val x = i % 400; val y = i / 400
                val inside = (0..3).all { k ->
                    val a = points[k]; val b = points[(k + 1) % 4]
                    (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0
                }
                val value = if (inside) { if (rendered.pixels[i] == 12) 110 else 130 } else background
                if (inverted) 255 - value else value
            })
            assertTrue(image.threshold !in 110..129, "Whole-image threshold should not separate the QR tones")
            assertEquals(if (inverted) 125 else 110, image.thresholdInside(perspective))
            val result = assertNotNull(InitialGridEstimator.fromBoundary(image, perspective))
            assertEquals(expected.version, result.version)
            assertEquals(expected.moduleCenterQuad, result.moduleCenterQuad)
            assertEquals(expected.autoAssignedFinders, result.autoAssignedFinders)
            assertEquals(if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL, result.confirmedPolarity)
        }
    }

    @Test fun croppedOuterEdgesAreAcceptedWhenAllModuleCentersRemainInside() {
        val q = ImageQuad(PointD(-1.0, -1.0), PointD(83.0, -1.0),
            PointD(83.0, 83.0), PointD(-1.0, 83.0))
        val rendered = render(1, q, size = 82)
        for (inverted in listOf(false, true)) {
            val image = if (!inverted) rendered else LumaImage(82, 82, IntArray(82 * 82) { 255 - rendered.pixels[it] })
            val result = assertNotNull(InitialGridEstimator.fromBoundary(image, q))
            assertEquals(1, result.version)
            for (p in result.moduleCenterQuad.asList()) assertTrue(image.inBounds(p.x, p.y))
            assertTrue(result.moduleCenterQuad.topLeft.distanceTo(PointD(1.0, 1.0)) < 1e-8)
        }
    }

    @Test fun croppedModuleCentersPreventBoundaryAcceptance() {
        for (shift in listOf(-2.0, 2.0)) {
            val q = ImageQuad(PointD(-1.0 + shift, -1.0), PointD(83.0 + shift, -1.0),
                PointD(83.0 + shift, 83.0), PointD(-1.0 + shift, 83.0))
            assertNull(InitialGridEstimator.fromBoundary(render(1, q, size = 82), q))
        }
    }

    @Test fun contrastOutsideTheBoundaryCannotValidateAFlatInterior() {
        val image = LumaImage(400, 400, IntArray(160000) { i -> if (i % 400 < 40) 0 else 130 })
        assertNull(image.thresholdInside(perspective))
        assertNull(InitialGridEstimator.fromBoundary(image, perspective))
        val outside = shift(perspective, 500.0)
        assertNull(image.thresholdInside(outside))
        assertNull(InitialGridEstimator.fromBoundary(image, outside))
    }

    @Test fun duplicateBoundaryWithUnknownPolarityKeepsVerifiedRolesButConflictingPolaritiesDoNotMerge() {
        val verified = assertNotNull(InitialGridEstimator.fromBoundary(render(3, perspective), perspective))
        val unassigned = verified.copy(autoAssignedFinders = emptyMap(), confirmedPolarity = FinderPolarity.UNKNOWN)
        assertEquals(verified, InitialGridEstimator.mergeNativeEstimates(listOf(unassigned, verified)))
        assertEquals(null, InitialGridEstimator.mergeNativeEstimates(listOf(verified,
            verified.copy(confirmedPolarity = FinderPolarity.INVERTED))))
    }

    @Test fun invertedBoundariesPreserveVersionCornersAndFinderRoles() {
        for (version in listOf(1, 3, 7)) {
            val image = render(version, perspective)
            val inverse = LumaImage(image.width, image.height, IntArray(image.pixels.size) { 255 - image.pixels[it] })
            val normal = assertNotNull(InitialGridEstimator.estimate(image, listOf(perspective)))
            val inverted = assertNotNull(InitialGridEstimator.estimate(inverse, listOf(perspective)))
            assertEquals(normal.version, inverted.version)
            assertEquals(normal.moduleCenterQuad, inverted.moduleCenterQuad)
            assertEquals(normal.autoAssignedFinders, inverted.autoAssignedFinders)
            assertEquals(InitialGridSource.ZXING_CPP, inverted.source)
            assertEquals(FinderPolarity.NORMAL, normal.confirmedPolarity)
            assertEquals(FinderPolarity.INVERTED, inverted.confirmedPolarity)
        }
    }

    @Test fun estimatesUnknownDimensionAndConvertsPerspectiveBoundaryToCenters() {
        for (version in listOf(1, 3, 7)) {
            val image = render(version, perspective)
            val result = assertNotNull(InitialGridEstimator.estimate(image, listOf(perspective)))
            assertEquals(InitialGridSource.ZXING_CPP, result.source)
            assertEquals(version, result.version)
            val n = 17 + 4 * version
            val expected = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0),
                PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble())), perspective.asList()).map(.5, .5)
            assertTrue(expected.distanceTo(result.moduleCenterQuad.topLeft) < 1e-8)
            assertTrue(result.moduleCenterQuad.topLeft.distanceTo(perspective.topLeft) > 1.0)
        }
    }

    @Test fun boundaryStartingCornerDoesNotChangeLogicalGrid() {
        val image = render(3, perspective)
        val p = perspective.asList()
        for (r in 0..3) {
            val rotated = ImageQuad(p[r], p[(r + 1) % 4], p[(r + 2) % 4], p[(r + 3) % 4])
            val result = assertNotNull(InitialGridEstimator.estimate(image, listOf(rotated)))
            assertEquals(InitialGridSource.ZXING_CPP, result.source)
            assertEquals(3, result.version)
            assertTrue(result.moduleCenterQuad.topLeft.distanceTo(p[0]) < 12)
        }
    }

    @Test fun missingFindersRetainExistingPeriodicityRecovery() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val image = render(4, q, finders = false, size = 300)
        val old = assertNotNull(GridPeriodicityEstimator.estimate(image))
        for (candidates in listOf(emptyList(), listOf(q))) {
            val result = assertNotNull(InitialGridEstimator.estimate(image, candidates))
            assertEquals(InitialGridSource.PERIODICITY, result.source)
            assertTrue(result.autoAssignedFinders.isEmpty())
            assertEquals(old.version, result.version)
            assertEquals(old.moduleCenterQuad, result.moduleCenterQuad)
        }
    }

    @Test fun missingFindersPreservePeriodicityCornersAfterInversion() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val image = render(4, q, finders = false, size = 300)
        val inverse = LumaImage(image.width, image.height, IntArray(image.pixels.size) { 255 - image.pixels[it] })
        for (boundaries in listOf(emptyList(), listOf(q))) {
            val normal = assertNotNull(InitialGridEstimator.estimate(image, boundaries))
            val inverted = assertNotNull(InitialGridEstimator.estimate(inverse, boundaries))
            assertEquals(InitialGridSource.PERIODICITY, inverted.source)
            assertEquals(normal.version, inverted.version)
            for ((a, b) in normal.moduleCenterQuad.asList().zip(inverted.moduleCenterQuad.asList())) {
                assertTrue(a.distanceTo(b) < .001)
            }
            assertTrue(inverted.autoAssignedFinders.isEmpty())
            assertEquals(FinderPolarity.UNKNOWN, inverted.confirmedPolarity)
        }
    }

    @Test fun oppositePolarityBackgroundGridOnAUniformSurroundIsNotASymbol() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val image = render(4, q, finders = false)
        val inverse = LumaImage(image.width, image.height, IntArray(image.pixels.size) { 255 - image.pixels[it] })
        val normal = assertNotNull(GridPeriodicityEstimator.estimate(image))
        val inverted = assertNotNull(GridPeriodicityEstimator.estimate(inverse))
        assertEquals(4, normal.version)
        assertEquals(10, inverted.version)
        assertTrue(InitialGridEstimator.hasUniformPerimeter(inverse,
            InitialGridEstimate(inverted.version, inverted.moduleCenterQuad, InitialGridSource.PERIODICITY)))
        for (boundaries in listOf(emptyList(), listOf(q))) for (input in listOf(image, inverse)) {
            val result = assertNotNull(InitialGridEstimator.estimate(input, boundaries))
            assertEquals(4, result.version)
            // Without Finder evidence the grid is offered for review, never as confirmed roles or polarity.
            assertTrue(result.autoAssignedFinders.isEmpty())
            assertEquals(FinderPolarity.UNKNOWN, result.confirmedPolarity)
        }
    }

    @Test fun fallbackPolarityAgreementAllowsSmallCornerDifferencesWithoutConfirmingPolarity() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(310.0, 30.0), PointD(310.0, 310.0), PointD(30.0, 310.0))
        val a = InitialGridEstimate(3, q, InitialGridSource.PERIODICITY)
        val b = a.copy(moduleCenterQuad = shift(q, 1.0))
        val result = assertNotNull(InitialGridEstimator.mergePolarityEstimates(a, b))
        assertEquals(result, InitialGridEstimator.mergePolarityEstimates(b, a))
        assertEquals(a, result)
        assertEquals(FinderPolarity.UNKNOWN, result.confirmedPolarity)
        assertNull(InitialGridEstimator.mergePolarityEstimates(null, null))
    }

    @Test fun conflictingFallbackVersionsCornersOrientationsAndVerifiedPolaritiesAreRejected() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(310.0, 30.0), PointD(310.0, 310.0), PointD(30.0, 310.0))
        val a = InitialGridEstimate(3, q, InitialGridSource.PERIODICITY)
        val p = q.asList()
        for (b in listOf(a.copy(version = 4), a.copy(moduleCenterQuad = shift(q, 3.0)),
            a.copy(moduleCenterQuad = ImageQuad(p[1], p[2], p[3], p[0])))) {
            assertNull(InitialGridEstimator.mergePolarityEstimates(a, b))
            assertNull(InitialGridEstimator.mergePolarityEstimates(b, a))
        }
        val verified = a.copy(source = InitialGridSource.TWO_FINDER,
            autoAssignedFinders = mapOf(FinderRole.TOP_RIGHT to PointD(280.0, 60.0),
                FinderRole.BOTTOM_LEFT to PointD(60.0, 280.0)))
        assertNull(InitialGridEstimator.mergePolarityEstimates(verified, verified))
    }

    private fun shift(q: ImageQuad, dx: Double): ImageQuad = q.asList().map { PointD(it.x + dx, it.y) }
        .let { ImageQuad(it[0], it[1], it[2], it[3]) }

    @Test fun duplicateBoundariesPreserveAutomaticRolesAcrossVersionsAndRotations() {
        val p = perspective.asList()
        for (version in listOf(1, 3, 7)) for (r in 0..3) {
            val logical = ImageQuad(p[r], p[(r + 1) % 4], p[(r + 2) % 4], p[(r + 3) % 4])
            val image = render(version, logical)
            val shifted = shift(perspective, .5)
            val candidates = listOf(perspective, shifted, perspective)
            val result = assertNotNull(InitialGridEstimator.estimate(image, candidates))
            assertEquals(InitialGridSource.ZXING_CPP, result.source)
            assertEquals(version, result.version)
            assertEquals(FinderRole.entries.toSet(), result.autoAssignedFinders.keys)
            assertEquals(result, InitialGridEstimator.estimate(image, candidates.reversed()))
            val expected = assertNotNull(InitialGridEstimator.fromBoundary(image, perspective))
            assertEquals(expected.autoAssignedFinders, result.autoAssignedFinders)
        }
    }

    @Test fun differentStartingCornersAreNormalizedBeforeMerging() {
        val p = perspective.asList()
        val reordered = ImageQuad(p[1], p[2], p[3], p[0])
        val result = assertNotNull(InitialGridEstimator.estimate(render(3, perspective), listOf(reordered, perspective)))
        assertEquals(InitialGridSource.ZXING_CPP, result.source)
        assertEquals(3, result.autoAssignedFinders.size)
    }

    @Test fun overlappingDetectionsOfOneDamagedSymbolUseAVerifiedGrid() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val image = render(5, q).let { original ->
            LumaImage(400, 400, original.pixels.copyOf().also { pixels ->
                for (y in 240 until 400) for (x in 240 until 400) pixels[y * 400 + x] = 12
            })
        }
        val displaced = q.copy(bottomRight = PointD(330.0, 330.0))
        val a = assertNotNull(InitialGridEstimator.fromBoundary(image, q))
        val b = assertNotNull(InitialGridEstimator.fromBoundary(image, displaced))
        assertNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, b)))
        val outcomes = listOf(listOf(q, displaced), listOf(displaced, q), listOf(q, q, displaced)).map { boundaries ->
            val stages = mutableListOf<String>()
            val result = assertNotNull(InitialGridEstimator.estimate(image, boundaries,
                trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }))
            assertEquals(5, result.version)
            assertTrue(result == a || result == b, "Keep an individually verified candidate")
            assertTrue(stages.any { it.startsWith("NATIVE_GROUPING singleSymbol=true") })
            assertEquals(1, stages.count { it == "NATIVE_LOCAL_FINDERS START" })
            assertEquals(0, stages.count { it == "NORMAL_FINDERS START" })
            result
        }
        assertEquals(outcomes[0], outcomes[1])
        assertEquals(outcomes[0], outcomes[2])
    }

    @Test fun duplicateIdentitySurvivesPhysicalRotationAndInversion() {
        val base = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        for (inverted in listOf(false, true)) {
            var image = render(5, base).let { if (inverted) LumaImage(400, 400, IntArray(160000) { i -> 255 - it.pixels[i] }) else it }
            var boundaries = listOf(base, base.copy(bottomRight = PointD(330.0, 330.0)))
            repeat(4) { rotation ->
                val result = assertNotNull(InitialGridEstimator.estimate(image, boundaries), "rotation=$rotation inverted=$inverted")
                assertEquals(5, result.version)
                assertEquals(if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL, result.confirmedPolarity)
                assertTrue(boundaries.any { InitialGridEstimator.fromBoundary(image, it) == result })
                assertEquals(result, InitialGridEstimator.estimate(image, boundaries.reversed()))
                val pixels = IntArray(160000)
                for (y in 0 until 400) for (x in 0 until 400) pixels[x * 400 + 399 - y] = image.pixels[y * 400 + x]
                image = LumaImage(400, 400, pixels)
                boundaries = boundaries.map { q -> q.asList().map { PointD(399 - it.y, it.x) }.let { ImageQuad(it[0], it[1], it[2], it[3]) } }
            }
        }
    }

    @Test fun cancellationDuringDuplicateVerificationPropagates() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        var stopped = false
        assertFailsWith<RecoveryCancelledException> {
            InitialGridEstimator.estimate(render(5, q), listOf(q, q.copy(bottomRight = PointD(330.0, 330.0))),
                RecoveryCancellation { stopped }, GridEstimationTrace { stage, detail ->
                    if (stage == "NATIVE_GROUPING" && detail == "START") stopped = true
                })
        }
    }

    @Test fun nearbyUnverifiedDetectionsNeedImageEvidenceBeforeTheyCanBeAccountedFor() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val image = render(5, q)
        val displaced = shift(q, 5.0)
        assertNull(InitialGridEstimator.fromBoundary(image, displaced))
        val expected = assertNotNull(InitialGridEstimator.fromBoundary(image, q))
        assertEquals(expected, InitialGridEstimator.estimate(image, listOf(displaced, q)))
        assertEquals(expected, InitialGridEstimator.estimate(image, listOf(q, displaced)))
    }

    @Test fun aSingleSymbolWithUnverifiedBoundariesCanUseTheWindowFallback() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val image = render(5, q)
        val boundaries = listOf(shift(q, 5.0), shift(q, 5.25))
        boundaries.forEach { assertNull(InitialGridEstimator.fromBoundary(image, it)) }
        val stages = mutableListOf<String>()
        val result = assertNotNull(InitialGridEstimator.estimate(image, boundaries,
            trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }), stages.joinToString("\n"))
        assertEquals(5, result.version)
        assertTrue(stages.any { it.startsWith("NATIVE_GROUPING singleSymbol=true") })
        assertTrue("SYMBOL_WINDOW START" in stages)
    }

    @Test fun twoObservedFindersCanIdentifyDuplicateBoundariesWithoutRequiringAThird() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val image = render(5, q).let { original -> LumaImage(400, 400, original.pixels.copyOf().also { pixels ->
            for (y in 262..326) for (x in 30..94) pixels[y * 400 + x] = 245
        }) }
        val stages = mutableListOf<String>()
        val result = InitialGridEstimator.estimate(image, listOf(shift(q, 5.0), shift(q, 5.25)),
            trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" })
        assertTrue(stages.any { it.startsWith("NATIVE_GROUPING singleSymbol=true") }, stages.joinToString("\n"))
        assertTrue("SYMBOL_WINDOW START" in stages)
        assertEquals(5, assertNotNull(result, stages.joinToString("\n")).version)
    }

    @Test fun overlappingBoundaryChainsDoNotHideUnresolvedDetections() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val stages = mutableListOf<String>()
        InitialGridEstimator.estimate(render(5, q), listOf(shift(q, -5.0), q, shift(q, 5.0)),
            trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" })
        assertTrue(stages.none { it.startsWith("NATIVE_GROUPING singleSymbol=true") })
        assertTrue("SYMBOL_WINDOW START" !in stages)
    }

    @Test fun overlappingDuplicatesRequireEveryPairToOverlapAlmostCompletely() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q)))
        assertTrue(InitialGridEstimator.overlappingDuplicates(listOf(q, shift(q, 20.0), shift(q, 60.0))))
        // Neighbors overlap, but the ends of the chain are too far apart.
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(shift(q, -40.0), q, shift(q, 40.0))))
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q, shift(q, 200.0))))
        val larger = ImageQuad(PointD(-20.0, -20.0), PointD(380.0, -20.0), PointD(380.0, 380.0), PointD(-20.0, 380.0))
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q, larger)))
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q, q.copy(topLeft = PointD(Double.NaN, 30.0)))))
        // A self-intersecting quad with the same centroid and a similar size is rejected as in Finder grouping.
        val crossed = ImageQuad(q.topLeft, q.bottomRight, q.topRight, q.bottomLeft)
        assertTrue(InitialGridEstimator.overlappingDuplicates(listOf(q, shift(q, 10.0))))
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q, crossed)))
        // So is a quad whose corners run in the opposite order, which Finder grouping also rejects.
        assertTrue(!InitialGridEstimator.overlappingDuplicates(listOf(q, ImageQuad(q.topLeft, q.bottomLeft, q.bottomRight, q.topRight))))
    }

    @Test fun readerReportsWithoutAPositionAreNotBoundaries() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        assertTrue(q.hasPosition())
        // Corner order does not matter here; geometry checks judge the shape later.
        assertTrue(ImageQuad(q.topLeft, q.bottomLeft, q.bottomRight, q.topRight).hasPosition())
        val origin = PointD(0.0, 0.0)
        assertTrue(!ImageQuad(origin, origin, origin, origin).hasPosition())
        assertTrue(!ImageQuad(PointD(5.0, 5.0), PointD(5.0, 5.0), PointD(5.0, 5.0), PointD(5.0, 5.0)).hasPosition())
        assertTrue(!ImageQuad(PointD(0.0, 0.0), PointD(100.0, 0.0), PointD(200.0, 0.0), PointD(50.0, 0.0)).hasPosition())
        assertTrue(!q.copy(topLeft = PointD(Double.NaN, 30.0)).hasPosition())
        assertTrue(ImageQuad(PointD(0.0, 0.0), PointD(1.0, 0.0), PointD(1.0, 1.0), PointD(0.0, 1.0)).hasPosition())
    }

    @Test fun duplicateGridsMustAgreeAtEveryFinderCorner() {
        // Version 5: the module-center quad spans 36 modules of 8 pixels.
        val q = ImageQuad(PointD(30.0, 30.0), PointD(318.0, 30.0), PointD(318.0, 318.0), PointD(30.0, 318.0))
        fun grid(quad: ImageQuad, version: Int = 5, polarity: FinderPolarity = FinderPolarity.NORMAL) =
            InitialGridEstimate(version, quad, InitialGridSource.ZXING_CPP, confirmedPolarity = polarity)
        val a = grid(q)
        assertTrue(InitialGridEstimator.consistentDuplicateGrids(emptyList()))
        assertTrue(InitialGridEstimator.consistentDuplicateGrids(listOf(a)))
        // Within a module at the Finder corners; the bottom-right corner may differ.
        assertTrue(InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(ImageQuad(PointD(35.0, 33.0),
            PointD(312.0, 27.0), PointD(340.0, 300.0), PointD(30.5, 324.0))))))
        assertTrue(InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q, polarity = FinderPolarity.UNKNOWN))))
        // A Finder corner more than a module away is a different grid, even with the same version and polarity.
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q.copy(topRight = PointD(328.0, 30.0))))))
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q.copy(bottomLeft = PointD(30.0, 309.0))))))
        // The same position in another logical orientation is a different grid.
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(ImageQuad(q.topRight, q.bottomRight, q.bottomLeft, q.topLeft)))))
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q, version = 4))))
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q, polarity = FinderPolarity.INVERTED))))
        // Every pair must agree.
        assertTrue(!InitialGridEstimator.consistentDuplicateGrids(listOf(a, grid(q.copy(topLeft = PointD(37.0, 30.0))),
            grid(q.copy(topLeft = PointD(23.0, 30.0))))))
    }

    @Test fun overlappingDetectionsWithoutFinderGroupingAreOneSymbol() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val image = render(5, q)
        val displaced = shift(q, 20.0)
        assertNull(InitialGridEstimator.fromBoundary(image, displaced))
        val expected = assertNotNull(InitialGridEstimator.fromBoundary(image, q))
        for (boundaries in listOf(listOf(displaced, q), listOf(q, displaced))) {
            val (result, stages) = traced(image, boundaries)
            assertTrue(stages.any { it.startsWith("NATIVE_GROUPING singleSymbol=false") }, stages.joinToString("\n"))
            assertTrue("NATIVE_DUPLICATES count=2 accepted=1 versions=[5]" in stages, stages.joinToString("\n"))
            assertEquals(expected, result)
        }
        // Without a verified grid, the search continues as for a single boundary.
        val (_, rejected) = traced(image, listOf(shift(q, 20.0), shift(q, 25.0)))
        assertTrue("NATIVE_DUPLICATES count=2 accepted=0 versions=[]" in rejected, rejected.joinToString("\n"))
        assertTrue(rejected.none { it.startsWith("FINDER_FALLBACKS skipped") }, rejected.joinToString("\n"))
    }

    /** Runs with diagnostics and checks that the same estimate is returned without them. */
    private fun traced(image: LumaImage, boundaries: List<ImageQuad>): Pair<InitialGridEstimate?, List<String>> {
        val stages = mutableListOf<String>()
        val result = InitialGridEstimator.estimate(image, boundaries,
            trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" })
        assertEquals(InitialGridEstimator.estimate(image, boundaries), result, "Diagnostics must not change the estimate")
        return result to stages
    }

    private fun nativeRejection(stages: List<String>, index: Int = 0): String =
        stages.single { it.startsWith("NATIVE_CANDIDATE index=$index ") }.substringAfter(" rejected=", "")

    @Test fun rejectedNativeBoundariesReportTheFailedCheck() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val (verified, accepted) = traced(render(5, q), listOf(q))
        assertEquals(5, assertNotNull(verified).version)
        assertEquals("", nativeRejection(accepted))
        val (_, displaced) = traced(render(5, q), listOf(shift(q, 5.0)))
        assertTrue(Regex("^(FINDER|TIMING|FINDER_AND_TIMING) polarity=(NORMAL|INVERTED) version=\\d+ rotation=\\d " +
            "finder=[0-9.]+ timing=[0-9.]+ separator=[0-9.]+ limit=0.25 other=(NORMAL|INVERTED):\\w+$")
            .matches(nativeRejection(displaced)), nativeRejection(displaced))
        val cropped = ImageQuad(PointD(-3.0, -1.0), PointD(81.0, -1.0), PointD(81.0, 83.0), PointD(-3.0, 83.0))
        val outside = nativeRejection(traced(render(1, cropped, size = 82), listOf(cropped)).second)
        assertTrue(outside.startsWith("OUTSIDE_IMAGE"), outside)
        val flat = LumaImage(400, 400, IntArray(160000) { i -> if (i % 400 < 40) 0 else 130 })
        val threshold = nativeRejection(traced(flat, listOf(perspective)).second)
        assertTrue(threshold.startsWith("THRESHOLD"), threshold)
        val p = perspective.asList()
        val geometry = nativeRejection(traced(render(3, perspective), listOf(ImageQuad(p[0], p[3], p[2], p[1]))).second)
        assertTrue(Regex("^GEOMETRY polarity=NORMAL notConvex other=INVERTED:GEOMETRY$").matches(geometry), geometry)
    }

    @Test fun ungroupedNativeBoundariesReportWhyFinderFallbacksAreSkipped() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val (_, chain) = traced(render(5, q), listOf(shift(q, -5.0), q, shift(q, 5.0)))
        assertTrue(chain.any { Regex("^NATIVE_GROUPING singleSymbol=false .* rejected=NO_CONSISTENT_FIT").containsMatchIn(it) },
            chain.joinToString("\n"))
        val a = ImageQuad(PointD(20.0, 20.0), PointD(165.0, 20.0), PointD(165.0, 165.0), PointD(20.0, 165.0))
        val b = shift(a, 200.0)
        val ia = render(3, a); val ib = render(3, b)
        val (_, separate) = traced(LumaImage(400, 400, IntArray(160000) { minOf(ia.pixels[it], ib.pixels[it]) }), listOf(a, b))
        assertTrue(separate.any { it.startsWith("NATIVE_GROUPING singleSymbol=false") && it.endsWith(" rejected=SEPARATE_DETECTIONS") },
            separate.joinToString("\n"))
        assertTrue("FINDER_FALLBACKS skipped reason=MULTIPLE_UNGROUPED_BOUNDARIES count=2" in separate, separate.joinToString("\n"))
    }

    @Test fun aGridWithPoorTimingIsProposedAfterEveryOtherMethodAndNeverForACrop() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        // The bend defeats periodicity, which would otherwise verify the grid without its timing pattern.
        val damaged = render(5, q, timingFlip = 3, bend = .7)
        assertNull(InitialGridEstimator.estimate(damaged, listOf(q)), "A crop does not use proposals")
        val stages = mutableListOf<String>()
        val proposal = assertNotNull(InitialGridEstimator.estimate(damaged, listOf(q),
            trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }, order = GridSearchOrder.OUTLINES_LAST))
        assertEquals(5, proposal.version)
        val timing = assertNotNull(proposal.timingMismatch)
        assertTrue(timing > .2 && timing <= .35, "timing=$timing")
        assertTrue(proposal.autoAssignedFinders.isEmpty(), "A proposal never assigns Finder roles")
        assertEquals(FinderPolarity.UNKNOWN, proposal.confirmedPolarity)
        val pitch = (326.0 - 30.0) / 37
        // Corners are unaffected by the bend.
        proposal.moduleCenterQuad.asList().zip(q.asList()).forEach { (center, corner) ->
            assertTrue(center.distanceTo(corner) < pitch, "$center is not the module center near $corner")
        }
        assertTrue(stages.any { it.startsWith("GRID_PROPOSAL accepted source=ZXING_CPP version=5 timing=") },
            stages.joinToString("\n"))
        // A measured grid always wins, and a timing pattern near chance is never proposed.
        assertEquals(InitialGridEstimator.estimate(render(5, q), listOf(q)),
            InitialGridEstimator.estimate(render(5, q), listOf(q), order = GridSearchOrder.OUTLINES_LAST))
        assertNull(InitialGridEstimator.estimate(render(5, q, timingFlip = 2, bend = .7), listOf(q), order = GridSearchOrder.OUTLINES_LAST))
        // Three-Finder hypotheses propose grids too, still last among the methods.
        val threeFinder = render(3, q, timingFlip = 3, bend = .9)
        assertNull(InitialGridEstimator.estimate(threeFinder, listOf(q)))
        val fromFinders = assertNotNull(InitialGridEstimator.estimate(threeFinder, listOf(q), order = GridSearchOrder.OUTLINES_LAST))
        assertEquals(InitialGridSource.THREE_FINDER to 3, fromFinders.source to fromFinders.version)
        assertNotNull(fromFinders.timingMismatch)
    }

    @Test fun separateDetectionsNeverFallBackToAProposal() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        val single = render(5, q, timingFlip = 3, bend = .7)
        // Two equally damaged symbols side by side: either one could be offered first.
        val pair = LumaImage(800, 400, IntArray(800 * 400) { i -> single.pixels[(i / 800) * 400 + (i % 800) % 400] })
        val right = q.asList().map { PointD(it.x + 400, it.y) }.let { ImageQuad(it[0], it[1], it[2], it[3]) }
        for (boundaries in listOf(listOf(q, right), listOf(right, q))) {
            val stages = mutableListOf<String>()
            assertNull(InitialGridEstimator.estimate(pair, boundaries,
                trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }, order = GridSearchOrder.OUTLINES_LAST))
            assertTrue(stages.any { it.startsWith("GRID_PROPOSAL none reason=MULTIPLE_UNGROUPED_BOUNDARIES count=2 offers=2") },
                stages.joinToString("\n"))
        }
    }

    @Test fun differentProposalsWithCloseScoresAreAmbiguous() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(326.0, 30.0), PointD(326.0, 326.0), PointD(30.0, 326.0))
        fun grid(version: Int, shift: Double = 0.0) = InitialGridEstimate(version,
            q.asList().map { PointD(it.x + shift, it.y) }.let { ImageQuad(it[0], it[1], it[2], it[3]) },
            InitialGridSource.ZXING_CPP, timingMismatch = .3)
        fun resolve(vararg offers: Pair<InitialGridEstimate, Double>) =
            GridProposals().apply { offers.forEach { (e, score) -> offer(e, score) } }.resolve()
        val pitch = 296.0 / 36
        // A different version or a shift of a whole module within the margin leaves no usable grid.
        for (rival in listOf(grid(4), grid(5, pitch))) {
            val (best, competing) = resolve(grid(5) to .10, rival to .12)
            assertNull(best); assertSame(rival, competing?.estimate)
        }
        // The same grid offered twice, or a different grid outside the margin, keeps the best offer.
        for (other in listOf(grid(5, .3 * pitch) to .11, grid(4) to .14)) {
            val (best, competing) = resolve(grid(5) to .10, other)
            assertEquals(grid(5), best?.estimate); assertNull(competing)
        }
    }

    @Test fun finderFallbacksAndWindowsReportTheirOutcome() {
        val random = kotlin.random.Random(42)
        val (noise, stages) = traced(LumaImage(64, 64, IntArray(64 * 64) { random.nextInt(256) }), emptyList())
        assertNull(noise)
        for (prefix in listOf("PERIODICITY_CHECK normal=", "THREE_FINDER_CHECK polarity=NORMAL ",
            "THREE_FINDER_CHECK polarity=INVERTED ", "TWO_FINDER_CHECK polarity=NORMAL ", "TWO_FINDER_CHECK polarity=INVERTED "))
            assertTrue(stages.any { it.startsWith(prefix) }, prefix)
        assertTrue(stages.any { Regex("^WINDOW_CHECK margin=\\d+ fill=\\d+ rejected reason=NO_GRID$").matches(it) }, stages.joinToString("\n"))
        val (image, _) = labelledSymbol(0)
        val (grid, accepted) = traced(image, emptyList())
        assertEquals(InitialGridSource.THREE_FINDER, assertNotNull(grid).source)
        assertTrue(accepted.any { Regex("^THREE_FINDER_CHECK polarity=NORMAL .* accepted=[1-9]").containsMatchIn(it) }, accepted.joinToString("\n"))
        assertTrue(accepted.any { Regex("^WINDOW_CHECK .* accepted source=THREE_FINDER version=6$").containsMatchIn(it) }, accepted.joinToString("\n"))
    }

    @Test fun multipleNativeSymbolsDoNotSilentlySelectTheFirst() {
        val a = ImageQuad(PointD(20.0, 20.0), PointD(165.0, 20.0), PointD(165.0, 165.0), PointD(20.0, 165.0))
        val b = shift(a, 200.0)
        val ia = render(3, a); val ib = render(3, b)
        val image = LumaImage(400, 400, IntArray(160000) { minOf(ia.pixels[it], ib.pixels[it]) })
        assertNotNull(InitialGridEstimator.fromBoundary(image, a))
        assertNotNull(InitialGridEstimator.fromBoundary(image, b))
        for (candidates in listOf(listOf(a, b), listOf(a, a, b), listOf(b, a, a))) {
            val result = InitialGridEstimator.estimate(image, candidates)
            assertTrue(result == null || result.source == InitialGridSource.PERIODICITY)
            assertTrue(result?.autoAssignedFinders.isNullOrEmpty())
        }
    }

    @Test fun dimensionOrientationOutliersAndShiftChainsDoNotMerge() {
        val q = ImageQuad(PointD(30.0, 30.0), PointD(310.0, 30.0), PointD(310.0, 310.0), PointD(30.0, 310.0))
        val a = InitialGridEstimate(3, q, InitialGridSource.ZXING_CPP)
        val p = q.asList()
        assertNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, a.copy(version = 4))))
        assertNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, a.copy(moduleCenterQuad = ImageQuad(p[1], p[2], p[3], p[0])))))
        val outlier = a.copy(moduleCenterQuad = q.copy(bottomRight = PointD(313.0, 310.0)))
        assertNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, outlier)))
        val b = a.copy(moduleCenterQuad = shift(q, 2.0))
        val c = a.copy(moduleCenterQuad = shift(q, 4.0))
        assertNotNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, b)))
        assertNotNull(InitialGridEstimator.mergeNativeEstimates(listOf(b, c)))
        assertNull(InitialGridEstimator.mergeNativeEstimates(listOf(a, b, c)))
    }

    @Test fun duplicateWeakCandidatesDoNotGainConfidenceFromRepetition() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val shifted = shift(q, 2.0)
        val result = assertNotNull(InitialGridEstimator.estimate(render(4, q), listOf(shifted, shifted)))
        assertEquals(InitialGridSource.ZXING_CPP, result.source)
        assertTrue(result.autoAssignedFinders.isEmpty())
    }

    @Test fun unverifiedExtraBoundaryIsNotSilentlyDiscarded() {
        val image = render(3, perspective)
        val invalid = perspective.copy(topLeft = PointD(Double.NaN, 0.0))
        val result = InitialGridEstimator.estimate(image, listOf(perspective, invalid))
        assertTrue(result == null || result.source == InitialGridSource.PERIODICITY)
        assertTrue(result?.autoAssignedFinders.isNullOrEmpty())
    }

    @Test fun invalidBoundariesCannotBreakImport() {
        val image = render(3, perspective)
        val p = perspective.asList()
        for (q in listOf(
            perspective.copy(topLeft = PointD(Double.NaN, 0.0)),
            perspective.copy(topLeft = PointD(-20.0, 0.0)),
            ImageQuad(p[0], p[2], p[1], p[3]),
            ImageQuad(p[0], p[0], p[0], p[0]),
            ImageQuad(p[0], p[3], p[2], p[1]),
        )) assertNull(InitialGridEstimator.fromBoundary(image, q))
    }

    @Test fun flatImageIsNotAcceptedEvenWithNativeBoundary() {
        assertNull(InitialGridEstimator.estimate(LumaImage(400, 400, IntArray(160000) { 245 }), listOf(perspective)))
    }
    @Test fun autoAssignmentUsesLogicalRolesUnderAllFourImageRotations() {
        val p = perspective.asList()
        for (version in listOf(1, 3, 7)) for (r in 0..3) {
            val logical = ImageQuad(p[r], p[(r + 1) % 4], p[(r + 2) % 4], p[(r + 3) % 4])
            val result = assertNotNull(InitialGridEstimator.estimate(render(version, logical), listOf(perspective)))
            assertEquals(FinderRole.entries.toSet(), result.autoAssignedFinders.keys, "V$version rotation $r")
            val n = 17 + 4 * version
            val h = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0),
                PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble())), logical.asList())
            val expected = mapOf(FinderRole.TOP_LEFT to h.map(3.5, 3.5),
                FinderRole.TOP_RIGHT to h.map(n - 3.5, 3.5), FinderRole.BOTTOM_LEFT to h.map(3.5, n - 3.5))
            for ((role, point) in expected) assertTrue(point.distanceTo(result.autoAssignedFinders.getValue(role)) < 1e-7)
        }
    }

    /**
     * A slightly keystoned symbol: a label covers the top of the lower-left Finder and part of the
     * left timing pattern, and a dark object covers the lower-right corner. Independently generated;
     * no external image pixels are used.
     */
    private fun labelledSymbol(rotations: Int): Pair<LumaImage, ImageQuad> {
        val version = 6
        val n = 17 + 4 * version
        val corners = listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0), PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble()))
        val h = Homography.fromCorrespondences(corners,
            listOf(PointD(40.0, 34.0), PointD(352.0, 42.0), PointD(349.0, 364.0), PointD(32.0, 354.0)))
        val base = render(version, ImageQuad(h.map(0.0, 0.0), h.map(n.toDouble(), 0.0),
            h.map(n.toDouble(), n.toDouble()), h.map(0.0, n.toDouble())))
        val inverse = h.inverse()
        var image = LumaImage(400, 400, IntArray(400 * 400) { i ->
            val m = inverse.map((i % 400).toDouble(), (i / 400).toDouble())
            when {
                m.x >= 0 && m.x < 21 && m.y >= n - 12 && m.y < n - 6 -> 250
                m.x + m.y > 2 * n - 16 -> 12
                else -> base.pixels[i]
            }
        })
        var quad = ImageQuad(h.map(.5, .5), h.map(n - .5, .5), h.map(n - .5, n - .5), h.map(.5, n - .5))
        repeat(rotations) {
            val rotated = IntArray(image.pixels.size)
            for (y in 0 until 400) for (x in 0 until 400) rotated[x * 400 + 399 - y] = image.pixels[y * 400 + x]
            val turned = quad.asList().map { PointD(399 - it.y, it.x) }
            quad = ImageQuad(turned[0], turned[1], turned[2], turned[3])
            image = LumaImage(400, 400, rotated)
        }
        return image to quad
    }

    @Test fun threeFindersWithOnePartlyCoveredProposeAVerifiedGrid() {
        for (rotations in 0..3) {
            val (image, quad) = labelledSymbol(rotations)
            val expected = assertNotNull(InitialGridEstimator.estimate(image, emptyList()), "rotations=$rotations")
            val stages = mutableListOf<String>()
            val result = assertNotNull(InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.OUTLINES_LAST,
                trace = GridEstimationTrace { stage, _ -> stages += stage },
                detectNormalized = { _, _ -> error("Existing verified Finders must win before adjusted detection") }))
            assertEquals(expected, result)
            val quick = assertNotNull(InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.QUICK_REPAIR,
                tripletExpired = { false }, detectNormalized = { _, _ -> error("Original triplet must win on import") }))
            assertEquals(expected, quick.copy(moduleCenterQuad = expected.moduleCenterQuad))
            assertTrue(quick.moduleCenterQuad.asList().zip(expected.moduleCenterQuad.asList()).all { (a, b) ->
                a.distanceTo(b) < 1e-6
            })
            var adjusted = false
            InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.QUICK_REPAIR,
                tripletExpired = { true }, detectNormalized = { _, _ ->
                    adjusted = true
                    GridBoundaries(emptyList(), GridDetectionBackend.UNKNOWN)
                })
            assertTrue(adjusted, "A slow triplet must leave time for adjusted detection")
            assertTrue("PARTIAL_FINDERS" !in stages)
            assertEquals(InitialGridSource.THREE_FINDER, result.source)
            assertEquals(GridDetectionBackend.INTERNAL, result.backend)
            assertEquals(6, result.version)
            // Roles are not established here, so compare the physical corners in any order. Corners near
            // the Finders are measured; the covered fourth corner is extrapolated by the affine proposal
            // and left to later refinement, so it only needs to be within one module (8 pixels).
            val errors = quad.asList().map { expected -> result.moduleCenterQuad.asList().minOf { it.distanceTo(expected) } }.sorted()
            assertTrue(errors.take(3).all { it < 2.5 } && errors.last() < 8.0, "rotations=$rotations errors=$errors")
            assertNull(GridPeriodicityEstimator.estimate(image), "Must reproduce the periodicity failure")
            assertTrue(result.autoAssignedFinders.isEmpty(), "A covered Finder must not confirm roles")
        }
    }

    @Test fun damagedFinderCanKeepGridProposalWithoutAutoAssignment() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val image = render(4, q)
        // Damage three black cells of just one Finder, leaving the remaining evidence intact.
        for (mx in 0..2) for (y in 28..34) for (x in 28 + mx * 7..34 + mx * 7) image.pixels[y * 400 + x] = 245
        val result = assertNotNull(InitialGridEstimator.estimate(image, listOf(q)))
        assertEquals(InitialGridSource.ZXING_CPP, result.source)
        assertTrue(result.autoAssignedFinders.isEmpty())
    }

    @Test fun symmetricFinderAndTimingEvidencePreventsAutoAssignment() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val image = render(4, q)
        for (my in 0..6) for (mx in 0..6) {
            val black = mx == 0 || my == 0 || mx == 6 || my == 6 || (mx in 2..4 && my in 2..4)
            for (dy in 0..6) for (dx in 0..6) image.pixels[(28 + (26 + my) * 7 + dy) * 400 + 28 + (26 + mx) * 7 + dx] = if (black) 12 else 245
        }
        // Mirror the timing tracks too, so all four logical rotations have equal evidence.
        for (i in 8..24) for ((mx, my) in listOf(26 to i, i to 26)) {
            for (dy in 0..6) for (dx in 0..6) image.pixels[(28 + my * 7 + dy) * 400 + 28 + mx * 7 + dx] = if (i % 2 == 0) 12 else 245
        }
        val result = InitialGridEstimator.estimate(image, listOf(q))
        assertTrue(result?.autoAssignedFinders.isNullOrEmpty())
    }

    @Test fun centerOnlyAgreementDoesNotAutoAssignAShiftedGrid() {
        val q = ImageQuad(PointD(28.0, 28.0), PointD(259.0, 28.0), PointD(259.0, 259.0), PointD(28.0, 259.0))
        val shifted = q.asList().map { PointD(it.x + 2.0, it.y) }
        val result = assertNotNull(InitialGridEstimator.fromBoundary(render(4, q),
            ImageQuad(shifted[0], shifted[1], shifted[2], shifted[3])))
        assertEquals(4, result.version)
        assertTrue(result.autoAssignedFinders.isEmpty())
    }

    @Test fun cropMarginDoesNotChangeTheEstimatedGrid() {
        val unit = 6
        for (version in listOf(2, 3, 5)) {
            val span = (17 + 4 * version) * unit
            // From a crop that removed the quiet zone to one with a wide clean margin.
            for (modules in listOf(0, 1, 2, 4, 8, 16, 32)) {
                val margin = modules * unit
                val size = span + 2 * margin
                val a = margin.toDouble(); val b = a + span
                val image = render(version, ImageQuad(PointD(a, a), PointD(b, a), PointD(b, b), PointD(a, b)), size = size)
                val result = assertNotNull(InitialGridEstimator.estimate(image, emptyList()), "V$version margin=$modules")
                assertEquals(version, result.version, "V$version margin=$modules")
                val expected = listOf(PointD(a + unit / 2.0, a + unit / 2.0), PointD(b - unit / 2.0, a + unit / 2.0),
                    PointD(b - unit / 2.0, b - unit / 2.0), PointD(a + unit / 2.0, b - unit / 2.0))
                for ((actual, center) in result.moduleCenterQuad.asList().zip(expected))
                    assertTrue(actual.distanceTo(center) < unit * .5, "V$version margin=$modules $actual $center")
            }
        }
    }

    @Test fun lightCropMarginIsNotReadAsAnInvertedGrid() {
        val unit = 6
        val span = 29 * unit
        for (modules in listOf(4, 12, 40)) {
            val margin = modules * unit
            val size = span + 2 * margin
            val a = margin.toDouble(); val b = a + span
            val image = render(3, ImageQuad(PointD(a, a), PointD(b, a), PointD(b, b), PointD(a, b)), size = size)
            val inverse = LumaImage(size, size, IntArray(size * size) { 255 - image.pixels[it] })
            // In the opposite polarity the light margin is a uniform dark surround, not a larger symbol.
            GridPeriodicityEstimator.estimate(inverse)?.let { alias ->
                assertTrue(InitialGridEstimator.hasUniformPerimeter(inverse,
                    InitialGridEstimate(alias.version, alias.moduleCenterQuad, InitialGridSource.PERIODICITY)), "margin=$modules")
                assertTrue(!PeriodicityStructure.hasTimingSupport(inverse,
                    InitialGridEstimate(alias.version, alias.moduleCenterQuad, InitialGridSource.PERIODICITY)), "margin=$modules")
            }
            val genuine = assertNotNull(GridPeriodicityEstimator.estimate(image))
            assertTrue(!InitialGridEstimator.hasUniformPerimeter(image,
                InitialGridEstimate(genuine.version, genuine.moduleCenterQuad, InitialGridSource.PERIODICITY)))
        }
    }


    @Test fun affineAndCornerFittedOffersOfOneHypothesisDoNotMakeTheProposalAmbiguous() {
        // Mild perspective with a damaged timing pattern: both boundaries of the same Finder triplet are
        // proposals of one grid, a fraction of a module apart, with nearly equal scores.
        val q = ImageQuad(PointD(50.0, 40.0), PointD(350.0, 50.0), PointD(340.0, 350.0), PointD(60.0, 340.0))
        for ((version, flip) in listOf(2 to 3, 2 to 4, 2 to 5, 5 to 3)) {
            val stages = mutableListOf<String>()
            val result = assertNotNull(InitialGridEstimator.estimate(render(version, q, timingFlip = flip), emptyList(),
                trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }, order = GridSearchOrder.OUTLINES_LAST),
                "version $version flip $flip\n" + stages.joinToString("\n"))
            assertEquals(version, result.version)
            assertTrue(stages.none { "AMBIGUOUS" in it }, stages.joinToString("\n"))
        }
    }

    @Test fun quickImportEarlyFallbackPrefersTheLocalContrastProposalOverAPartialRing() {
        val quad = ImageQuad(PointD(10.0, 10.0), PointD(90.0, 10.0), PointD(90.0, 90.0), PointD(10.0, 90.0))
        val local = InitialGridEstimate(2, quad, InitialGridSource.LOCAL_CONTRAST)
        val partial = InitialGridEstimate(2, quad, InitialGridSource.PARTIAL_FINDER)
        assertEquals(local, InitialGridEstimator.probingFallback(local, partial))
        assertEquals(partial, InitialGridEstimator.probingFallback(null, partial))
        // Without a partial ring the early routes do not end; the full search and final selection decide.
        assertNull(InitialGridEstimator.probingFallback(local, null))
    }

    @Test fun aWrongVersionWhoseSeparatorsReadDarkIsNotAcceptedFromThreeFinders() {
        // Every fourth timing module is damaged, so the true version 3 fails the timing gate. Version 1 on the
        // same three Finders matched them and its five timing modules per axis on average, but its module
        // centers fell on the Finder rings and the separators read dark.
        val q = ImageQuad(PointD(50.0, 40.0), PointD(350.0, 50.0), PointD(340.0, 350.0), PointD(60.0, 340.0))
        val image = render(3, q, timingFlip = 4)
        val stages = mutableListOf<String>()
        assertNull(InitialGridEstimator.estimate(image, emptyList(), trace = GridEstimationTrace { stage, detail -> stages += "$stage $detail" }),
            stages.joinToString("\n"))
        assertTrue(stages.any { it.startsWith("THREE_FINDER_CHECK") && "SEPARATOR=" in it }, stages.joinToString("\n"))
        val proposal = assertNotNull(InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.OUTLINES_LAST))
        assertEquals(3, proposal.version)
    }

    @Test fun sharedResultsNeverChangeTheGridOfAnotherOrder() {
        val q = ImageQuad(PointD(50.0, 40.0), PointD(350.0, 50.0), PointD(340.0, 350.0), PointD(60.0, 340.0))
        val covered = labelledSymbol(1)
        val cases = listOf(render(3, q) to emptyList(), render(3, q, timingFlip = 4) to emptyList(), render(5, q, timingFlip = 3) to listOf(q),
            render(2, q, finders = false) to emptyList(), covered.first to emptyList(), covered.first to listOf(covered.second),
            LumaImage(400, 400, IntArray(160_000) { 225 }) to emptyList())
        for ((index, case) in cases.withIndex()) {
            val (image, boundaries) = case
            var detections = 0
            val detect = { _: LumaImage, _: RecoveryCancellation ->
                detections++; GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA) }
            for (stopAfter in listOf(null, 1, 30, 1000)) {
                val steps = GridEstimationSteps()
                // Quick repair may finish, run out of time, or find that its check of the original Finders takes too long.
                var checks = 0
                val limit = stopAfter?.let { RecoveryCancellation { ++checks > it } } ?: RecoveryCancellation.NONE
                val quick = try {
                    InitialGridEstimator.estimate(image, boundaries, limit, order = GridSearchOrder.QUICK_REPAIR,
                        tripletExpired = { index % 2 == 0 }, steps = steps, detectNormalized = detect)
                } catch (_: RecoveryCancelledException) { null }
                if (stopAfter == null) assertEquals(InitialGridEstimator.estimate(image, boundaries, order = GridSearchOrder.QUICK_REPAIR,
                    tripletExpired = { index % 2 == 0 }, detectNormalized = detect), quick, "case=$index")
                for (order in listOf(GridSearchOrder.OUTLINES_FIRST, GridSearchOrder.OUTLINES_LAST, GridSearchOrder.CROP)) {
                    val label = "case=$index order=$order stopAfter=$stopAfter"
                    val fresh = InitialGridEstimator.estimate(image, boundaries, order = order, detectNormalized = detect)
                    assertEquals(fresh, InitialGridEstimator.estimate(image, boundaries, order = order, steps = steps, detectNormalized = detect), label)
                    // Repeating an estimate asks the detector nothing new.
                    detections = 0
                    assertEquals(fresh, InitialGridEstimator.estimate(image, boundaries, order = order, steps = steps, detectNormalized = detect), label)
                    assertEquals(0, detections, label)
                }
            }
        }
    }

    @Test fun anInterruptedSearchKeepsThePolarityWhosePeriodicityIsKnown() {
        // Uniform pixels have no window of their own; a symbol without Finders is searched in one.
        val q = ImageQuad(PointD(50.0, 40.0), PointD(350.0, 50.0), PointD(340.0, 350.0), PointD(60.0, 340.0))
        for (image in listOf(LumaImage(400, 400, IntArray(160_000) { 225 }), render(2, q, finders = false))) {
            val steps = GridEstimationSteps()
            var stopped = false
            assertFailsWith<RecoveryCancelledException> {
                InitialGridEstimator.estimate(image, emptyList(), RecoveryCancellation { stopped }, steps = steps,
                    trace = GridEstimationTrace { stage, detail -> if (stage == "INVERTED_PERIODICITY" && detail == "START") stopped = true })
            }
            val events = mutableListOf<String>()
            val resumed = InitialGridEstimator.estimate(image, emptyList(), steps = steps,
                trace = GridEstimationTrace { stage, detail -> events += "$stage $detail" })
            assertEquals(InitialGridEstimator.estimate(image, emptyList()), resumed)
            val periodicity = events.filter { "_PERIODICITY" in it && "durationMs" !in it }
            assertEquals(listOf("REUSED step=NORMAL_PERIODICITY", "INVERTED_PERIODICITY START"), periodicity.take(2), events.joinToString("\n"))
        }
    }
}
