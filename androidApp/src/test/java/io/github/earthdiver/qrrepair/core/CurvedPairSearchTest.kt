package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** Synthetic bent symbols on which one Finder is covered. */
class CurvedPairSearchTest {
    private val text = "Bent symbol with two Finders"
    private val encoded = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.QR_VERSION to 4)).matrix
    private val n = encoded.width
    private val last = n - 1.0
    private val size = 280
    private val flat = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)),
        listOf(PointD(40.0, 38.0), PointD(236.0, 45.0), PointD(226.0, 238.0), PointD(34.0, 227.0)))
    private val inverse = flat.inverse()
    private fun bend(x: Double) = 1.4 * sin(2 * PI * x / last)
    private fun truth(x: Double, y: Double) = flat.map(x, y + bend(x))

    private fun render(covered: Set<FinderRole>, inverted: Boolean) = LumaImage(size, size, IntArray(size * size) { index ->
        var sum = 0
        for (j in -1..1) for (i in -1..1) {
            val p = inverse.map(index % size + i / 3.0, index / size + j / 3.0)
            val x = floor(p.x + .5).toInt(); val y = floor(p.y - bend(p.x) + .5).toInt()
            val finder = when { x !in 0 until n || y !in 0 until n -> null; x < 8 && y < 8 -> FinderRole.TOP_LEFT
                x >= n - 8 && y < 8 -> FinderRole.TOP_RIGHT; x < 8 && y >= n - 8 -> FinderRole.BOTTOM_LEFT; else -> null }
            sum += if (finder != null && finder in covered) 128
                else if (x in 0 until n && y in 0 until n && encoded[x, y].toInt() == 1) 20 else 235
        }
        if (inverted) 255 - sum / 9 else sum / 9
    })
    private fun estimate(image: LumaImage) = InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.QUICK_REPAIR)

    @Test fun cornersRolesAndPolarityFollowFromAnyTwoFinders() {
        for (covered in FinderRole.entries) for (inverted in listOf(false, true)) {
            val name = "covered=$covered inverted=$inverted"
            val grid = estimate(render(setOf(covered), inverted))
            assertNotNull(name, grid); grid!!
            assertEquals(name, 4, grid.version)
            assertEquals(name, FinderRole.entries.toSet() - covered, grid.autoAssignedFinders.keys)
            assertEquals(name, if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL, grid.confirmedPolarity)
            val expected = listOf(truth(0.0, 0.0), truth(last, 0.0), truth(last, last), truth(0.0, last))
            for ((a, b) in grid.moduleCenterQuad.asList().zip(expected)) assertTrue("$name $a $b", a.distanceTo(b) < 6.0)
        }
    }

    @Test fun quickRepairReadsTheFollowedGridFirst() {
        for (covered in FinderRole.entries) {
            val image = render(setOf(covered), false)
            val settings = PreprocessSettings(automaticThresholds = true).withInitialGrid(estimate(image)).copy(photographicSource = true).withInitialErrorLimits()
            val result = QuickAutoRecovery().run(image, settings, AutomaticScanBudget(clockMillis = { 0L }, trace = AutomaticScanTrace()))
            assertEquals("covered=$covered", text, result.selected?.text)
            assertFalse("covered=$covered", result.diagnosticReport!!.contains("ORIENTATION_CORRECTION"))
        }
    }

    /** Detailed repair makes its own estimate. Nothing here comes from quick repair. */
    @Test fun detailedRepairOffersTheFollowedGridForCurvedCorrection() {
        for (covered in FinderRole.entries) {
            val name = "covered=$covered"; val image = render(setOf(covered), false)
            val settings = PreprocessSettings(automaticThresholds = true).withInitialGrid(requireNotNull(
                InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.OUTLINES_FIRST)))
            assertEquals(name, requireNotNull(estimate(image)).moduleCenterQuad, settings.manualQuad)
            val followed = requireNotNull(settings.followedGrid()) { name }
            val quad = requireNotNull(settings.manualQuad)
            val base = GridGeometry(4, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, 6.0, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
            val profile = SamplingProfile(settings, false)
            assertTrue(name, followed in CurvedGridDetector(image, profile).candidates(base, followed = followed))
            val matrix = MatrixSampler(image, profile).sample(followed).first
            assertTrue(name, RecoveryEngine().recoverWithDiagnostics(matrix, RecoveryRequest.fromSettings(settings, 4)).candidates.any { it.text == text })
        }
    }

    /** Automatic thresholds may leave the alignment pattern between black and white, so a strict reading misses it. */
    @Test fun theFlatGridIsNotRepairedBesideABentGridOnTheAlignmentPattern() {
        var checked = 0
        for (covered in FinderRole.entries) for (confirmed in listOf(true, false)) {
            val name = "covered=$covered confirmed=$confirmed"; val image = render(setOf(covered), false)
            val estimated = PreprocessSettings().withInitialGrid(requireNotNull(
                InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.OUTLINES_FIRST)))
            val followed = requireNotNull(estimated.followedGrid())
            val settings = estimated.copy(automaticThresholds = false, blackMax = 25, whiteMin = 198, lmCorrectionEnabled = true,
                distortionCorrection = true, previewGeometry = if (confirmed) followed else followed.copy(
                    warp = ThinPlateWarp(followed.warp!!.landmarks.map { it.copy(displacement = it.displacement + PointD(4.0, 4.0)) })))
            val profile = SamplingProfile(settings, false)
            assertEquals(name, confirmed, showsAlignmentPattern(image, profile, settings.previewGeometry!!))
            val quad = settings.manualQuad!!
            val flat = GridGeometry(4, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, 6.0, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
            val doubtful = needsUncorrectedGridVerification(image, profile, flat)
            if (doubtful) checked++
            val result = AutoRecoveryEngine().run(image, profile = profile)
            assertEquals(name, if (doubtful && !confirmed) 2 else 1, result.testedHypotheses.size)
            assertEquals(name, settings.previewGeometry, result.testedHypotheses.first().geometry)
            if (confirmed) assertEquals(name, listOf(text), result.entries.map { it.candidate.text }.distinct())
        }
        assertTrue(checked > 0)
    }

    @Test fun theFollowedGridBelongsToTheCornersAndVersionOfTheEstimate() {
        val settings = PreprocessSettings().withInitialGrid(estimate(render(setOf(FinderRole.TOP_RIGHT), false)))
        assertNotNull(settings.followedGrid())
        val quad = requireNotNull(settings.manualQuad)
        assertNull(settings.followedGrid(quad.copy(bottomRight = quad.bottomRight + PointD(.5, 0.0))))
        assertNull(settings.copy(version = 5).followedGrid())
        assertNull(settings.copy(logicalGridAssigned = false).followedGrid())
        assertNull(settings.copy(initialGridEstimate = null).followedGrid())
    }

    @Test fun aSecondSymbolIsNeverIgnored() {
        val one = render(setOf(FinderRole.TOP_RIGHT), false)
        for (other in listOf(one, render(setOf(FinderRole.TOP_RIGHT), true))) {
            val both = LumaImage(2 * size, size, IntArray(2 * size * size) { val x = it % (2 * size); val y = it / (2 * size)
                if (x < size) one.pixels[y * size + x] else other.pixels[y * size + x - size] })
            var checks = 0
            assertNull(InitialGridEstimator.estimate(both, emptyList(), RecoveryCancellation { checks++; false }, order = GridSearchOrder.QUICK_REPAIR))
            // A search that ends early must not report the symbol that it happened to see first.
            for (share in listOf(.5, .8, .9, .95, .98)) {
                var left = (checks * share).toInt()
                val grid = try { InitialGridEstimator.estimate(both, emptyList(), RecoveryCancellation { left-- <= 0 }, order = GridSearchOrder.QUICK_REPAIR) }
                    catch (_: RecoveryCancelledException) { null }
                assertNull("share=$share", grid)
            }
        }
    }

    @Test fun oneFinderDoesNotSupplyAGrid() {
        assertNull(estimate(render(setOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT), false)))
    }
}
