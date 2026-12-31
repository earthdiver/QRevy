package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin

/** Waves between the fixed patterns, which landmarks at those patterns cannot show. */
class TrackedGridTest {
    /** The default follows the free heap, which other tests in the same process change. */
    private val contourBytes = CurvedFinderContours.DEFAULT_WORKING_BYTES
    private val text = "TRACKED GRID"
    private val pitch = 8.0
    private class Scene(val image: LumaImage, val base: GridGeometry, val position: (Double, Double) -> PointD)

    private fun scene(version: Int, inverted: Boolean, wave: Double = 1.1, readable: Boolean = true): Scene {
        val code = Encoder.encode(text, ErrorCorrectionLevel.L, mapOf(EncodeHintType.QR_VERSION to version)).matrix
        if (!readable) for (coord in QrCellRegions(version).codewordCoordinates) if ((coord.x * 5 + coord.y * 3) % 7 < 3) code[coord.x, coord.y] = 1 - code[coord.x, coord.y]
        val n = code.width; val last = n - 1.0; val side = ((n + 12) * pitch).toInt()
        // Zero at the top and left edges and strongest right of and below the middle.
        fun lift(x: Double, y: Double): Double {
            val u = ((x + .5) / n).coerceIn(0.0, 1.0); val v = ((y + .5) / n).coerceIn(0.0, 1.0)
            return wave * sin(PI * u) * sin(PI * v) * (.4 + 1.2 * u * v)
        }
        fun position(x: Double, y: Double) = PointD((x + lift(x, y) + 6.5) * pitch - .5, (y - lift(x, y) + 6.5) * pitch - .5)
        fun black(px: Double, py: Double): Boolean {
            val tx = (px + .5) / pitch - 6.5; val ty = (py + .5) / pitch - 6.5; var x = tx; var y = ty
            repeat(12) { val s = lift(x, y); x = tx - s; y = ty + s }
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return mx in 0 until n && my in 0 until n && code[mx, my].toInt() == 1
        }
        val image = LumaImage(side, side, IntArray(side * side) { i ->
            val value = 220 - 180 * listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).count { dx -> black(i % side + dx, i / side + dy) } } / 4
            if (inverted) 255 - value else value
        })
        val quad = ImageQuad(position(0.0, 0.0), position(last, 0.0), position(last, last), position(0.0, last))
        return Scene(image, GridGeometry(version, FinderRole.TOP_LEFT, 0.0, 0.0, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored(), ::position)
    }
    private fun profile(scene: Scene, inverted: Boolean, corners: Map<Int, PointD> = emptyMap()) = SamplingProfile(PreprocessSettings(
        version = scene.base.version, manualQuad = scene.base.imageQuad, distortionCorrection = true, blackMax = 100, whiteMin = 155,
        manualCorners = corners), inverted)
    private fun error(scene: Scene, grid: GridGeometry): Double {
        val n = grid.dimension
        return (0 until n * n).maxOf { val x = it % n + 0.0; val y = it / n + 0.0; grid.moduleToImage(x, y).distanceTo(scene.position(x, y)) } / pitch
    }

    @Test fun trackedGridsFollowWavesBetweenTheLandmarks() {
        for (version in listOf(3, 5, 7)) for (inverted in listOf(false, true)) {
            val label = "version=$version inverted=$inverted"
            val scene = scene(version, inverted); val profile = profile(scene, inverted)
            for (progressive in listOf(false, true)) {
                fun grids(track: Boolean) = CurvedGridDetector(scene.image, profile, trackDeformation = track, maxContourWorkingBytes = contourBytes).let {
                    if (progressive) it.progressiveCandidates(scene.base).toList() else it.candidates(scene.base) }
                val grids = grids(true); val measured = grids(false)
                assertEquals("Tracked grids come last", measured, grids.take(measured.size))
                val tracked = grids.drop(measured.size)
                assertTrue("$label tracked=${tracked.size}", tracked.size in 1..6)
                assertTrue(label, tracked.minOf { error(scene, it) } < .15)
                assertTrue(label, measured.all { error(scene, it) > .2 })
                val best = tracked.minBy { geometryRankingUnknownCount(scene.image, it, profile) { false } }
                assertEquals(label, 0, geometryRankingUnknownCount(scene.image, best, profile) { false })
                assertTrue(label, RecoveryEngine().recover(MatrixSampler(scene.image, profile).sample(best).first,
                    listDecodingBudget = ListDecodingBudget(0)).any { it.payloadParsed && it.text == text })
            }
        }
    }

    @Test fun aGridWithoutUnknownCellsDoesNotEndTracking() {
        val scene = scene(3, false); val profile = profile(scene, false); var checks = 0
        val stages = CurvedGridDetector(scene.image, profile, stopRequested = { checks++; false }, maxContourWorkingBytes = contourBytes).progressiveCandidates(scene.base)
        assertTrue(stages.landmarks.count() > 0)
        val before = checks; val tracked = stages.tracked.iterator(); val first = tracked.next(); val firstTrack = checks - before
        assertEquals(0, geometryRankingUnknownCount(scene.image, first, profile) { false })
        // Every later track finds the same grid here, which is not offered again.
        assertFalse(tracked.hasNext())
        assertTrue("first=$firstTrack all=${checks - before}", checks - before > 1.5 * firstTrack)
    }

    private fun quickRepair(scene: Scene, clock: (AutomaticScanTrace) -> Long = { 0L }): QuickAutoRecoveryResult {
        val settings = PreprocessSettings(version = scene.base.version, manualQuad = scene.base.imageQuad, photographicSource = true)
        // The clock depends on the trials only, so that the order does not depend on the speed of the machine.
        val trace = AutomaticScanTrace { 0L }
        return QuickAutoRecovery().run(scene.image, settings, AutomaticScanBudget.forImport(false, trace = trace, clockMillis = { clock(trace) }))
    }

    @Test fun quickRepairTracksAfterTheOtherTrials() {
        // Altered cells keep every trial from succeeding, so that all of them run.
        val report = quickRepair(scene(2, false, readable = false)).also { assertNull(it.selected) }.diagnosticReport!!.lines()
        fun positions(vararg parts: String) = report.indices.filter { i -> parts.all { it in report[i] } }
        val own = positions("CURVE_TRACKING: START last=false"); val last = positions("CURVE_TRACKING: START last=true")
        // The upright grid gives landmark grids, so tracking follows the trials of its own grids.
        assertTrue(own.isNotEmpty())
        assertTrue(positions("DECODE: START policy=AUTOMATIC_EXTENDED", "curved=false").any { it < own.first() })
        val ownEnd = positions("CURVE_TRACKING: END").first { it > own.first() }
        assertTrue(positions("DECODE: START", "curved=true").any { it in own.first()..ownEnd })
        // The other polarity gives none, so tracking waits until every other trial has ended.
        assertTrue(last.isNotEmpty())
        assertTrue(positions("CURVE_GENERATION: END candidates=0").isNotEmpty())
        assertTrue(last.first() > (own + positions("CURVE_GENERATION") + positions("DECODE: START", "curved=false")).max())
    }

    @Test fun timeThatEndsDuringTrackingLeavesTheEarlierTrialsUnchanged() {
        fun decodings(result: QuickAutoRecoveryResult) = result.diagnosticReport!!.lines()
            .takeWhile { "CURVE_TRACKING" !in it }.filter { "DECODE: START" in it }
        val scene = scene(2, false, readable = false); val whole = quickRepair(scene)
        val limited = quickRepair(scene) { if ("CURVE_TRACKING: START" in it.report()) 60_000L else 0L }
        assertNull(limited.selected)
        assertEquals(decodings(whole), decodings(limited))
        assertTrue(decodings(limited).any { "policy=AUTOMATIC_EXTENDED" in it })
        val report = limited.diagnosticReport!!
        assertTrue(report.contains("TOTAL_TIME_LIMIT"))
        assertEquals(1, report.lines().count { "CURVE_TRACKING: START" in it })
        assertFalse(report.substringAfter("CURVE_TRACKING: START").contains("DECODE: START"))
    }

    @Test fun quickRepairReadsATrackedGrid() {
        val result = quickRepair(scene(5, false, wave = 2.4))
        assertEquals(text, result.selected?.text)
        assertTrue(result.diagnosticReport!!.contains("CURVE_TRACKING: START last=false"))
    }

    @Test fun largeVersionsAreTrackedCellByCell() {
        val scene = scene(15, false, wave = 1.6); val profile = profile(scene, false)
        fun grids(track: Boolean) = CurvedGridDetector(scene.image, profile, trackDeformation = track, maxContourWorkingBytes = contourBytes).candidates(scene.base)
        val measured = grids(false); val tracked = grids(true).drop(measured.size)
        assertTrue("tracked=${tracked.size}", tracked.size in 1..4)
        fun unknown(grid: GridGeometry) = geometryRankingUnknownCount(scene.image, grid, profile) { false }
        val best = tracked.minBy(::unknown)
        assertTrue("error=${error(scene, best)} measured=${measured.minOf { error(scene, it) }}", error(scene, best) < .3 && error(scene, best) < measured.minOf { error(scene, it) })
        assertTrue(measured.all { unknown(it) > unknown(best) })
        // Such a grid fits into a saved session.
        assertTrue(tracked.all { it.warp!!.landmarks.size <= 64 })
    }

    @Test fun gridsThatMissTheFixedPatternsAreNotOffered() {
        for (version in listOf(2, 7, 15)) for (inverted in listOf(false, true)) {
            val label = "version=$version inverted=$inverted"
            val scene = scene(version, inverted, wave = 0.0); val profile = profile(scene, inverted)
            assertEquals(label, 0.0, fixedPatternErrors(scene.image, scene.base, profile), 0.0)
            // The corners are right, but the grid has more cells than the symbol.
            val other = scene.base.copy(version = version + 1).reanchored()
            assertTrue("$label ${fixedPatternErrors(scene.image, other, profile)}", fixedPatternErrors(scene.image, other, profile) > 1.0 / 3)
            // From version 15 on, all tracked grids come from the search that uses this check.
            if (version < 15) continue
            val otherProfile = SamplingProfile(profile.settings.copy(version = version + 1), inverted)
            fun grids(track: Boolean) = CurvedGridDetector(scene.image, otherProfile, trackDeformation = track, maxContourWorkingBytes = contourBytes).candidates(other)
            for (grid in grids(true).drop(grids(false).size)) assertTrue(label, fixedPatternErrors(scene.image, grid, otherProfile) <= 1.0 / 3)
        }
    }

    /** All grids of the image, and those that only tracking adds, with the bottom-right corner placed at [corner]. */
    private fun withPlacedCorner(scene: Scene, image: LumaImage, corner: PointD): Pair<List<GridGeometry>, List<GridGeometry>> {
        val base = scene.base.copy(imageQuad = scene.base.imageQuad!!.withCorner(2, corner)).reanchored()
        val settings = profile(scene, false, mapOf(2 to corner)).settings.copy(manualQuad = base.imageQuad)
        fun grids(track: Boolean) = CurvedGridDetector(image, SamplingProfile(settings, false), trackDeformation = track, maxContourWorkingBytes = contourBytes).candidates(base)
        val all = grids(true); val measured = grids(false)
        assertEquals(measured, all.take(measured.size))
        return all to all.drop(measured.size)
    }

    @Test fun cellsAreFollowedAlthoughACornerWasPlacedInaccurately() {
        for (version in listOf(3, 5, 7)) for (shift in listOf(PointD(0.0, 0.0), PointD(1.0, -.7), PointD(-1.2, -1.2))) {
            val label = "version=$version shift=$shift"; val scene = scene(version, false, wave = 1.6); val last = scene.base.dimension - 1.0
            val (all, tracked) = withPlacedCorner(scene, scene.image, scene.position(last, last) + shift * pitch)
            fun unknown(grid: GridGeometry) = geometryRankingUnknownCount(scene.image, grid, profile(scene, false)) { false }
            // The image shows the cells beside the corner, so the best grid follows them instead of the hand.
            val best = all.minBy(::unknown)
            assertTrue(label, best in tracked)
            assertTrue("$label error=${error(scene, best)}", error(scene, best) < .35)
        }
    }

    @Test fun aPlacedCornerFillsInWhereNoCellIsVisible() {
        for (version in listOf(5, 7)) {
            val scene = scene(version, false, wave = 1.2); val n = scene.base.dimension; val last = n - 1.0
            // Everything near the corner is covered evenly, so no cell can be followed there.
            val covered = LumaImage(scene.image.width, scene.image.height, IntArray(scene.image.pixels.size) { i ->
                val x = (i % scene.image.width + .5) / pitch - 6; val y = (i / scene.image.width + .5) / pitch - 6
                if (x > n - 11 && y > n - 11 && x < n + 5 && y < n + 5) 128 else scene.image.pixels[i] })
            val corner = scene.position(last, last); val (_, tracked) = withPlacedCorner(scene, covered, corner)
            // One smooth formula continues what the visible cells show; the grids that follow single cells need the corner.
            val followed = tracked.filterNot(::isSmooth)
            assertTrue("version=$version", followed.isNotEmpty())
            assertTrue("version=$version", followed.all { it.moduleToImage(last, last).distanceTo(corner) < .05 * pitch })
        }
    }

    /** The scene with the Finders at the [hidden] corners covered evenly. */
    private fun covered(scene: Scene, hidden: Set<Int>): LumaImage {
        val n = scene.base.dimension; val width = scene.image.width
        return LumaImage(width, scene.image.height, IntArray(scene.image.pixels.size) { i ->
            val x = (i % width + .5) / pitch - 6; val y = (i / width + .5) / pitch - 6
            if (hidden.any { corner -> val u = if (corner == 1) n - x else x; val v = if (corner == 3) n - y else y; u > -1.5 && u < 8 && v > -1.5 && v < 8 }) 128 else scene.image.pixels[i] })
    }

    @Test fun cellsAreFollowedFromTheVisibleFinders() {
        for (version in listOf(3, 7, 15)) for (hidden in listOf(setOf(0), setOf(1), setOf(3), setOf(1, 3))) for (placed in listOf(false, true)) {
            val label = "version=$version hidden=$hidden placed=$placed"; val scene = scene(version, false); val image = covered(scene, hidden); val last = scene.base.dimension - 1.0
            // The corners at the hidden Finders are off by more than one cell, whether estimated or placed by hand.
            val corners = hidden.associateWith { corner -> scene.position(if (corner == 1) last else 0.0, if (corner == 3) last else 0.0) + PointD(.9, -.8) * pitch }
            val base = scene.base.copy(imageQuad = corners.entries.fold(scene.base.imageQuad!!) { quad, (corner, point) -> quad.withCorner(corner, point) }).reanchored()
            val settings = SamplingProfile(profile(scene, false, if (placed) corners else emptyMap()).settings.copy(manualQuad = base.imageQuad), false)
            fun grids(track: Boolean) = CurvedGridDetector(image, settings, trackDeformation = track, maxContourWorkingBytes = contourBytes).candidates(base)
            val all = grids(true); val measured = grids(false); val tracked = all.drop(measured.size)
            assertEquals(label, measured, all.take(measured.size))
            assertTrue("$label tracked=${tracked.size}", tracked.size in 1..6)
            val best = all.minBy { geometryRankingUnknownCount(image, it, settings) { false } }
            assertTrue(label, best in tracked)
            // Cells outside the covered Finders; a corner placed by hand is kept within its Finder.
            val worst = (0 until scene.base.dimension * scene.base.dimension).maxOf { val x = it % scene.base.dimension; val y = it / scene.base.dimension
                if (hidden.any { corner -> (if (corner == 1) last - x else x + 0.0) <= 9 && (if (corner == 3) last - y else y + 0.0) <= 9 }) 0.0
                else best.moduleToImage(x + 0.0, y + 0.0).distanceTo(scene.position(x + 0.0, y + 0.0)) / pitch }
            assertTrue("$label error=$worst", worst < .5)
            assertEquals(label, listOf(text), RecoveryEngine().recover(MatrixSampler(image, settings).sample(best).first,
                listDecodingBudget = ListDecodingBudget(0)).filter { it.payloadParsed }.map { it.text }.distinct())
        }
    }

    @Test fun aPredictedFinderDoesNotTakeBackWhatTheCellsShow() {
        for (version in listOf(3, 5, 7, 15)) for (corner in listOf(1, 3)) for (hidden in listOf(0, 4 - corner)) for (off in listOf(2.2, -2.8)) {
            // One Finder is covered, so there are no outlines. Another is visible, but too far from the expected place to be measured there.
            val label = "version=$version corner=$corner hidden=$hidden off=$off"; val scene = scene(version, false); val last = scene.base.dimension - 1.0
            val x = if (corner == 1) last else 0.0; val y = if (corner == 3) last else 0.0
            val base = scene.base.copy(imageQuad = scene.base.imageQuad!!.withCorner(corner, scene.position(x, y) + PointD(off, -off) * pitch)).reanchored()
            val settings = SamplingProfile(profile(scene, false).settings.copy(manualQuad = base.imageQuad), false)
            val grids = CurvedGridDetector(covered(scene, setOf(hidden)), settings, maxContourWorkingBytes = contourBytes).candidates(base)
            fun distance(grid: GridGeometry): Double { val u = if (corner == 1) last - 3 else 3.0; val v = if (corner == 3) last - 3 else 3.0
                return grid.moduleToImage(u, v).distanceTo(scene.position(u, v)) / pitch }
            val reached = grids.indexOfFirst { distance(it) < .3 }
            assertTrue(label, reached >= 0)
            // No grid that follows single cells gives the place up again.
            assertTrue("$label ${grids.map(::distance)}", grids.drop(reached).filterNot(::isSmooth).all { distance(it) < .6 })
        }
    }

    /** Only grids of one smooth formula have an even mesh of 7 x 7 landmarks. */
    private fun isSmooth(grid: GridGeometry): Boolean {
        fun even(value: Double) = abs(value * 6 - round(value * 6)) < 1e-9
        return grid.warp!!.landmarks.let { all -> all.size == 49 && all.all { even(it.position.x) && even(it.position.y) } }
    }

    @Test fun aSmoothGridIsAlsoTrackedWithAPlacedCorner() {
        val scene = scene(5, false); val last = scene.base.dimension - 1.0; val corner = scene.position(last, last) + PointD(1.0, -.7) * pitch
        val base = scene.base.copy(imageQuad = scene.base.imageQuad!!.withCorner(2, corner)).reanchored()
        val settings = SamplingProfile(profile(scene, false, mapOf(2 to corner)).settings.copy(manualQuad = base.imageQuad), false)
        fun grids(track: Boolean) = CurvedGridDetector(scene.image, settings, trackDeformation = track, maxContourWorkingBytes = contourBytes).candidates(base)
        val smooth = grids(true).drop(grids(false).size).filter(::isSmooth)
        assertTrue(smooth.isNotEmpty())
        assertTrue("error=${smooth.minOf { error(scene, it) }}", smooth.minOf { error(scene, it) } < .2)
    }

    @Test fun aStopKeepsEarlierGridsAndACancellationEndsTheSearch() {
        val scene = scene(3, false); val profile = profile(scene, false)
        val measured = CurvedGridDetector(scene.image, profile, trackDeformation = false, maxContourWorkingBytes = contourBytes).candidates(scene.base)
        var stop = false; val found = ArrayList<GridGeometry>()
        for (grid in CurvedGridDetector(scene.image, profile, stopRequested = { stop }, maxContourWorkingBytes = contourBytes).detailedCandidates(scene.base)) {
            found += grid; if (found.size == measured.size) stop = true
        }
        assertEquals(measured, found)
        var cancel = false
        assertThrows(RecoveryCancelledException::class.java) {
            var count = 0
            for (grid in CurvedGridDetector(scene.image, profile, RecoveryCancellation { cancel }, maxContourWorkingBytes = contourBytes).detailedCandidates(scene.base))
                if (++count == measured.size) cancel = true
        }
    }

    @Test fun trackingRespectsTheMemoryLimit() {
        val scene = scene(3, false); val profile = profile(scene, false)
        val smooth = DeformationTracker.workingBytes(scene.image, scene.base); val cells = CellTracker.workingBytes(scene.base.dimension)
        val needed = minOf(smooth, cells)
        fun detector(bytes: Long, track: Boolean) = CurvedGridDetector(scene.image, profile, maxContourWorkingBytes = bytes, trackDeformation = track)
        val limited = detector(needed - 1, true)
        assertEquals(detector(needed - 1, false).candidates(scene.base), limited.candidates(scene.base))
        assertTrue(limited.contourMemoryLimited)
        assertTrue(detector(maxOf(smooth, cells), true).candidates(scene.base).size > detector(maxOf(smooth, cells), false).candidates(scene.base).size)
        assertFalse(detector(contourBytes, true).also { it.candidates(scene.base) }.contourMemoryLimited)
    }
}
