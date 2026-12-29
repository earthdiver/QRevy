package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.floor

/** Surfaces that lift only the corner without a Finder, so Finder measurements cannot predict it. */
class CurvedCornerSearchTest {
    /** The default follows the free heap, which other tests in the same process change. */
    private val contourBytes = CurvedFinderContours.DEFAULT_WORKING_BYTES
    private val text = "QRevy corner"
    private val pitch = 9.0
    private val margin = 6
    private val shifts = listOf(PointD(2.5, .5), PointD(-1.5, -2.5), PointD(-3.0, 1.0))

    private fun encoded(version: Int) = Encoder.encode(text, ErrorCorrectionLevel.L,
        mapOf(EncodeHintType.QR_VERSION to version)).matrix
    private fun size(n: Int) = ((n + 2 * margin) * pitch).toInt()

    /** Displacement in modules; it vanishes along the top and left edges, where the Finders are. */
    private fun bend(n: Int, shift: PointD, x: Double, y: Double): PointD {
        val u = (x / (n - 1)).coerceIn(0.0, 1.1); val v = (y / (n - 1)).coerceIn(0.0, 1.1)
        return shift * (u * u * v * v)
    }
    private fun position(n: Int, shift: PointD, x: Double, y: Double): PointD {
        val d = bend(n, shift, x, y)
        return PointD((x + d.x + margin + .5) * pitch - .5, (y + d.y + margin + .5) * pitch - .5)
    }
    private fun render(version: Int, shift: PointD, inverted: Boolean = false): LumaImage {
        val code = encoded(version); val n = code.width; val side = size(n)
        fun black(px: Double, py: Double): Boolean {
            val tx = (px + .5) / pitch - margin - .5; val ty = (py + .5) / pitch - margin - .5
            var x = tx; var y = ty
            repeat(12) { val d = bend(n, shift, x, y); x = tx - d.x; y = ty - d.y }
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return mx in 0 until n && my in 0 until n && code[mx, my].toInt() == 1
        }
        return LumaImage(side, side, IntArray(side * side) { i ->
            val dark = listOf(-.33, 0.0, .33).sumOf { dy -> listOf(-.33, 0.0, .33).count { dx -> black(i % side + dx, i / side + dy) } }
            val value = 230 - 190 * dark / 9
            if (inverted) 255 - value else value
        })
    }
    private fun base(version: Int): GridGeometry {
        val n = 17 + 4 * version; val last = n - 1.0; val flat = PointD(0.0, 0.0)
        return GridGeometry(version, FinderRole.TOP_LEFT, 0.0, 0.0, pitch, 0.0, ImageQuad(
            position(n, flat, 0.0, 0.0), position(n, flat, last, 0.0), position(n, flat, last, last), position(n, flat, 0.0, last)),
            GeometryModel.MANUAL_PROJECTIVE).reanchored()
    }
    private fun profile(base: GridGeometry, inverted: Boolean = false, corners: Map<Int, PointD> = emptyMap()) =
        SamplingProfile(PreprocessSettings(version = base.version, manualQuad = base.imageQuad, manualCorners = corners,
            distortionCorrection = true, blackMax = 100, whiteMin = 155), inverted)
    private fun corner(geometry: GridGeometry) = (geometry.dimension - 1.0).let { geometry.moduleToImage(it, it) }
    private fun GridGeometry.cornerLandmarks() = warp!!.landmarks.filter { it.position == PointD(1.0, 1.0) }

    @Test fun findsACornerThatFinderMeasurementsCannotPredict() {
        for (version in listOf(1, 3)) for (shift in shifts) for (inverted in listOf(false, true)) {
            val label = "version=$version shift=$shift inverted=$inverted"
            val image = render(version, shift, inverted); val base = base(version); val profile = profile(base, inverted)
            val truth = position(base.dimension, shift, base.dimension - 1.0, base.dimension - 1.0)
            assertTrue(label, corner(base).distanceTo(truth) / pitch > 2)
            val best = CurvedGridDetector(image, profile, trackDeformation = false).candidates(base)
                .minBy { geometryRankingUnknownCount(image, it, profile) { false } }
            assertTrue("$label error=${corner(best).distanceTo(truth) / pitch}", corner(best).distanceTo(truth) / pitch < 1)
            assertEquals(label, 1, best.cornerLandmarks().size)
            val withoutCorner = best.copy(warp = ThinPlateWarp(best.warp!!.landmarks - best.cornerLandmarks().toSet())).reanchored()
            assertTrue(label, geometryRankingUnknownCount(image, best, profile) { false } <
                geometryRankingUnknownCount(image, withoutCorner, profile) { false })
            assertTrue(label, RecoveryEngine().recover(MatrixSampler(image, profile).sample(best).first,
                listDecodingBudget = ListDecodingBudget(0)).any { it.payloadParsed && it.text == text })
        }
    }

    @Test fun theCandidateLimitLeavesOutNoMeasurement() {
        for ((version, shift) in listOf(7 to PointD(-3.0, 1.0), 10 to PointD(-3.0, 1.0), 15 to PointD(-1.0, 3.5))) {
            val label = "version=$version shift=$shift"
            val image = render(version, shift); val base = base(version); val profile = profile(base)
            val candidates = CurvedGridDetector(image, profile, maxContourWorkingBytes = contourBytes).candidates(base)
            assertEquals(label, CurvedGridDetector(image, profile, maxContourWorkingBytes = contourBytes).candidates(base, Int.MAX_VALUE), candidates)
            assertEquals(label, 0, candidates.minOf { geometryRankingUnknownCount(image, it, profile) { false } })
        }
    }

    /** Cells read as the opposite color; unknown cells are not counted. */
    private fun wrongCells(image: LumaImage, geometry: GridGeometry, profile: SamplingProfile): Int {
        val matrix = MatrixSampler(image, profile).sample(geometry).first; val code = encoded(geometry.version)
        return geometryRankingCells(geometry.version).count { (x, y) ->
            matrix[x, y].value.bitOrNull()?.let { it != code[x, y].toInt() } ?: false
        }
    }

    @Test fun triesTheNextPositionWhenTheBestSearchedOneIsUnreliable() {
        for ((version, shift) in listOf(7 to PointD(-2.0, -3.0), 4 to PointD(1.0, -3.0))) {
            val label = "version=$version shift=$shift"
            val image = render(version, shift); val base = base(version); val profile = profile(base)
            fun unknown(geometry: GridGeometry) = geometryRankingUnknownCount(image, geometry, profile) { false }
            val candidates = CurvedGridDetector(image, profile, maxContourWorkingBytes = 0).candidates(base)
            val finders = candidates.first().warp!!.landmarks
            val counts = CurvedCornerSearch(image) { false }.displacements(base, finders)!!.map {
                unknown(base.copy(model = GeometryModel.THIN_PLATE_SPLINE,
                    warp = ThinPlateWarp(finders + WarpLandmark(PointD(1.0, 1.0), it))).reanchored()) }
            val limit = geometryRankingCells(version).size * .02
            assertTrue("$label counts=$counts", counts.first() > limit && counts.any { it <= limit })
            val (searched, measured) = candidates.partition { it.cornerLandmarks().isNotEmpty() }
            assertTrue(label, searched.isNotEmpty())
            val best = searched.minBy(::unknown); val before = measured.minBy(::unknown)
            assertTrue(label, unknown(best) <= limit && unknown(best) < unknown(before))
            assertTrue(label, wrongCells(image, best, profile) <= wrongCells(image, before, profile))
            assertTrue(label, RecoveryEngine().recover(MatrixSampler(image, profile).sample(best).first,
                listDecodingBudget = ListDecodingBudget(0)).any { it.payloadParsed && it.text == text })
        }
    }

    @Test fun acceptedCornersEndWhereNoSmallMoveHelps() {
        for ((version, shift) in listOf(4 to PointD(1.0, -3.0), 5 to PointD(-2.0, -3.0), 7 to PointD(-2.0, -3.0), 7 to PointD(3.0, 2.0))) {
            val label = "version=$version shift=$shift"
            val image = render(version, shift); val base = base(version); val profile = profile(base); val last = base.dimension - 1.0
            fun unknown(geometry: GridGeometry) = approximateUnknownCount(image, geometry, profile) { false }
            val truth = position(base.dimension, shift, last, last)
            val searched = CurvedGridDetector(image, profile, maxContourWorkingBytes = 0).candidates(base)
                .filter { it.cornerLandmarks().isNotEmpty() }
            assertTrue(label, searched.isNotEmpty())
            // Landmarks added to an earlier corner may favor another position; the last grid has all of them.
            searched.last().let { geometry ->
                val others = geometry.warp!!.landmarks - geometry.cornerLandmarks().toSet()
                val corner = geometry.cornerLandmarks().single()
                val moves = (-1..1).flatMap { y -> (-1..1).map { x -> PointD(x * pitch / 8, y * pitch / 8) } }
                val nearby = moves.map { unknown(geometry.copy(
                    warp = ThinPlateWarp(others + corner.copy(displacement = corner.displacement + it))).reanchored()) }
                assertTrue("$label unknown=${unknown(geometry)} nearby=$nearby", unknown(geometry) <= nearby.min())
                assertTrue(label, corner(geometry).distanceTo(truth) / pitch < 1.5)
            }
        }
    }

    @Test fun searchedCornersNeitherReplaceNorDelayMeasuredGrids() {
        for ((version, shift) in listOf(1 to PointD(.5, .5), 3 to shifts[0], 7 to PointD(1.0, 1.0), 10 to PointD(-2.0, -3.0))) {
            val label = "version=$version shift=$shift"
            val image = render(version, shift); val base = base(version); val profile = profile(base)
            var checks = 0
            fun detector(limit: Int = Int.MAX_VALUE) = CurvedGridDetector(image, profile,
                stopRequested = { ++checks > limit }, maxContourWorkingBytes = 0)
            // Finder and alignment landmarks, each with and without timing; version 1 has no alignment pattern.
            val measuredCount = if (version == 1) 2 else 4
            val found = ArrayList<GridGeometry>(); val checksAt = ArrayList<Int>()
            for (geometry in detector().progressiveCandidates(base)) { found += geometry; checksAt += checks }
            val measured = found.take(measuredCount)
            assertTrue(label, measured.all { it.cornerLandmarks().isEmpty() })
            assertTrue(label, found.size > measuredCount && found.drop(measuredCount).all { it.cornerLandmarks().isNotEmpty() })
            assertEquals(label, found.toSet(), detector().candidates(base).toSet())
            // A time limit during the corner search costs only the grids that need it.
            for (limit in listOf(checksAt[measuredCount - 1] + 1, (checksAt[measuredCount - 1] + checksAt[measuredCount]) / 2)) {
                checks = 0
                assertEquals("$label limit=$limit", measured, detector(limit).progressiveCandidates(base).toList())
            }
        }
    }

    @Test fun interpolatedObservationsFollowTheCurvedGrid() {
        for (version in listOf(1, 7, 14)) for (inverted in listOf(false, true)) {
            val image = render(version, shifts[0], inverted); val base = base(version); val profile = profile(base, inverted)
            for (geometry in CurvedGridDetector(image, profile, maxContourWorkingBytes = 0).candidates(base)) {
                val label = "version=$version inverted=$inverted landmarks=${geometry.warp!!.landmarks.size}"
                val exact = GridThresholdEstimator.observe(image, geometry, inverted)
                val fast = GridThresholdEstimator.observeInterpolated(image, geometry, inverted)
                for (i in exact.indices) {
                    val a = exact[i]; val b = fast[i]
                    assertEquals(label, a == null, b == null)
                    if (a != null && b != null) for ((x, y) in listOf(a.mean to b.mean, a.low to b.low, a.high to b.high))
                        assertEquals("$label cell=$i", x, y, 3.0)
                }
                assertEquals(label, geometryRankingUnknownCount(image, geometry, profile) { false }.toDouble(),
                    approximateUnknownCount(image, geometry, profile) { false }.toDouble(), 2.0)
            }
        }
        val image = render(1, shifts[0]); val base = base(1)
        val geometry = CurvedGridDetector(image, profile(base)).candidates(base).first()
        assertThrows(RecoveryCancelledException::class.java) {
            GridThresholdEstimator.observeInterpolated(image, geometry, false) { true } }
    }

    @Test fun keepsTheMeasuredGridWhenNoCellIsUnknown() {
        for (version in listOf(1, 3)) {
            val image = render(version, PointD(0.0, 0.0)); val base = base(version)
            val candidates = CurvedGridDetector(image, profile(base), trackDeformation = false).candidates(base)
            assertTrue(candidates.isNotEmpty())
            assertTrue(candidates.all { it.cornerLandmarks().isEmpty() })
        }
    }

    /** Makes four rows of data cells unreadable, so that no corner can leave an almost clear grid. */
    private fun withUnreadableRows(image: LumaImage, n: Int, gray: Int) = LumaImage(image.width, image.height, IntArray(image.pixels.size) { i ->
        val x = (i % image.width + .5) / pitch - margin; val y = (i / image.width + .5) / pitch - margin
        if (x >= 9 && x < n - 9 && y >= 9 && y < 13) gray else image.pixels[i]
    })

    @Test fun unreliableCornerOnlyGuidesTheAlignmentSearch() {
        for ((version, shift) in listOf(3 to PointD(3.5, 1.0), 3 to PointD(-3.5, 1.0), 4 to PointD(-2.5, 2.5), 5 to PointD(-3.0, -2.0)))
            for (inverted in listOf(false, true)) for (gray in listOf(120, 135)) {
                val label = "version=$version shift=$shift inverted=$inverted gray=$gray"
                val base = base(version); val n = base.dimension; val profile = profile(base, inverted)
                val image = withUnreadableRows(render(version, shift, inverted), n, gray)
                // Without contours, only the Finder patches lead to the alignment pattern.
                val candidates = CurvedGridDetector(image, profile, maxContourWorkingBytes = 0).candidates(base)
                val center = n - 7.0; val position = PointD(center / (n - 1), center / (n - 1))
                val truth = position(n, shift, center, center)
                fun error(geometry: GridGeometry) = geometry.moduleToImage(center, center).distanceTo(truth) / pitch
                val (aligned, others) = candidates.partition { g -> g.warp!!.landmarks.any { it.position.distanceTo(position) < 1e-9 } }
                assertTrue(label, others.isNotEmpty() && others.all { error(it) > 1 })
                assertTrue(label, aligned.isNotEmpty() && aligned.all { error(it) < .5 })
                assertTrue(label, candidates.all { it.cornerLandmarks().isEmpty() })
                fun unknown(geometry: GridGeometry) = geometryRankingUnknownCount(image, geometry, profile) { false }
                assertTrue(label, aligned.maxOf(::unknown) < others.minOf(::unknown))
            }
    }

    @Test fun userPlacedCornerIsNotSearched() {
        val shift = shifts[0]; val image = render(1, shift); val base = base(1)
        val placed = position(21, shift, 20.0, 20.0) + PointD(pitch, 0.0)
        // Cells followed in the image may still show another place; TrackedGridTest covers them.
        val candidates = CurvedGridDetector(image, profile(base, corners = mapOf(2 to placed)), trackDeformation = false).candidates(base)
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { corner(it).distanceTo(placed) / pitch < .05 })
    }

    @Test fun stoppingTheSearchLeavesNoCornerAndDoesNotFail() {
        val image = render(1, shifts[0]); val base = base(1)
        val anchors = CurvedGridDetector(image, profile(base)).candidates(base).first().let { found ->
            found.warp!!.landmarks - found.cornerLandmarks().toSet() }
        assertNotNull(CurvedCornerSearch(image) { false }.displacements(base, anchors))
        var checks = 0
        assertNull(CurvedCornerSearch(image) { ++checks > 20 }.displacements(base, anchors))
        assertTrue(checks > 20)
    }
}
