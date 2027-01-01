package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.Version
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Grids from image landmarks, from user-placed corners that no Finder measures, and from the cells read from the image.
 * QR payload, repaired bits and cell edits are never fitting targets.
 */
internal class CurvedGridDetector(
    private val image: LumaImage,
    private val profile: SamplingProfile,
    private val cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
    private val stopRequested: () -> Boolean = { false },
    private val maxContourWorkingBytes: Long = minOf(CurvedFinderContours.DEFAULT_WORKING_BYTES,
        RecoveryMemoryPolicy.current().workingBytes),
    private val cachePatternSamples: Boolean = true,
    private val trackDeformation: Boolean = true,
) {
    private data class Sample(val x: Double, val y: Double, val black: Boolean)
    /** Best landmarks with a searched corner, which may define the grid only if [usable], and all that were [tried]. */
    private class CornerTrial(val landmarks: List<WarpLandmark>, val usable: Boolean,
        val tried: List<List<WarpLandmark>>)
    /** Module centers at one Finder with their image positions, which are only predicted unless [measured]. */
    private class FinderPlace(val points: List<Pair<PointD, PointD>>, val measured: Boolean)
    private data class Match(val point: PointD, val dx: Double, val dy: Double, val score: Double)

    private val contours = CurvedFinderContours(image, profile.inverted, maxContourWorkingBytes, stopped = ::stopped)
    private var laterMemoryLimited = false
    val contourMemoryLimited: Boolean get() = contours.memoryLimited || laterMemoryLimited

    /** The grid that the estimate already [followed], if any, and all grids generated from [base]. */
    fun candidates(base: GridGeometry, maxCandidates: Int = MAX_CANDIDATES, followed: GridGeometry? = null): List<GridGeometry> =
        (listOfNotNull(followed) + detailedCandidates(base, maxCandidates)).distinct()

    /** Same order and cap as detailed candidate collection; consumption may be interleaved with decoding. */
    fun detailedCandidates(base: GridGeometry, maxCandidates: Int = MAX_CANDIDATES): Sequence<GridGeometry> {
        require(maxCandidates >= 0)
        return stages(base, patchesFirst = false).take(maxCandidates)
    }

    /** Yield useful mappings before whole-image contours or later timing fits are evaluated. */
    fun progressiveCandidates(base: GridGeometry): Stages = stages(base, patchesFirst = true)

    /** All grids in order. [tracked] starts from what [landmarks] measured, so it is drawn after them. */
    class Stages(val landmarks: Sequence<GridGeometry>, val tracked: Sequence<GridGeometry>) : Sequence<GridGeometry> by landmarks + tracked

    private fun stages(base: GridGeometry, patchesFirst: Boolean): Stages {
        val references by lazy { cornerReferences(image, base, profile, ::stopped) }
        var corners: List<CurvedFinderContours.Observation>? = null
        val measured = LinkedHashSet<GridGeometry>()
        return Stages(sequence {
            if (base.warp != null || stopped()) return@sequence
            for (grid in landmarkSequence(base, references, patchesFirst) { corners = it }.take(MAX_LANDMARK_CANDIDATES)) { measured += grid; yield(grid) }
        }, sequence {
            if (!trackDeformation || base.warp != null || stopped()) return@sequence
            val counts = LinkedHashMap<GridGeometry, Int>()
            /** The grid with the fewest unknown cells; null without grids and after a stop request. */
            fun best(): GridGeometry? {
                for (grid in measured) if (grid !in counts) counts[grid] = unknownCount(grid) ?: return null
                return counts.minByOrNull { it.value }?.key
            }
            val finders = finderPlaces(base, corners)
            if (base.version <= MAX_TRACKED_VERSION) {
                val tracked = ArrayList<GridGeometry>()
                for (grid in trackedSequence(base, finders.values.flatMap { it.points }, ::best)) { tracked += grid; yield(grid) }
                measured += tracked
            }
            yieldAll(cellSequence(base, finders, measured, references, ::best))
        })
    }

    /**
     * Landmarks bend the grid only where a pattern lies. These grids follow all cells outward from the Finders: first
     * from the Finders alone, then from the [best] of the measured grids, which may be closer to a strongly bent symbol.
     *
     * One smooth formula needs support on all sides, so [finders] also hold the predicted place of a hidden Finder. That
     * place follows the corner if the user placed it.
     */
    private fun trackedSequence(base: GridGeometry, finders: List<Pair<PointD, PointD>>, best: () -> GridGeometry?): Sequence<GridGeometry> = sequence {
        if (DeformationTracker.workingBytes(image, base) > maxContourWorkingBytes) { laterMemoryLimited = true; return@sequence }
        val alignment = Version.getVersionForNumber(base.version).alignmentPatternCenters
        val tracker = DeformationTracker(image, profile.inverted, ::stopped)
        val first = tracker.track(base, finders, alignment)?.geometry
        if (first != null) yield(first)
        if (stopped()) return@sequence
        // Unknown cells choose the start only. A grid on neighboring cells may have none, so they do not end the search.
        val second = tracker.track(base, finders, alignment, best() ?: return@sequence)?.geometry ?: return@sequence
        if (first == null || !DeformationTracker.coincide(first, second)) yield(second)
    }

    /**
     * Grids that follow neighborhoods of cells instead of one smooth formula: from the [best] of all grids so far, and,
     * unless nearly all cells were reached from there, from the Finders alone. Each result is followed once more.
     *
     * User-placed corners shape the start through the earlier grids. The new grids pass through them only where no cell
     * nearby was reached: cells followed in the image show their place better than a hand can.
     */
    private fun cellSequence(base: GridGeometry, finders: Map<FinderRole, FinderPlace>, earlier: Set<GridGeometry>,
        references: Map<Int, PointD>, best: () -> GridGeometry?): Sequence<GridGeometry> = sequence {
        if (CellTracker.workingBytes(base.dimension) > maxContourWorkingBytes) { laterMemoryLimited = true; return@sequence }
        val last = base.dimension - 1.0; val alignment = Version.getVersionForNumber(base.version).alignmentPatternCenters
        val tracker = CellTracker(image, profile.inverted, ::stopped)
        val placed = references.map { (corner, point) -> PointD(if (corner == 1 || corner == 2) last else 0.0, if (corner >= 2) last else 0.0) to point }
        fun grid(points: List<Pair<PointD, PointD>>): GridGeometry? {
            // The other corners count as placed only while their Finders cannot be measured, so nothing replaces them.
            val kept = placed.filter { (at, _) -> at.x < last || at.y < last || points.none { (module, _) -> last - minOf(module.x, module.y) <= NEAR_CORNER } }
            return fitAnywhere(base, (points.filter { (module, _) -> kept.none { it.first == module } } + kept).map { (module, point) ->
                WarpLandmark(PointD(module.x / last, module.y / last), point - base.moduleToImage(module.x, module.y)) })
        }
        val offered = earlier.toMutableList(); var share = 0.0
        for (source in listOf(best, { grid(finders.values.flatMap { it.points }) })) {
            if (stopped()) return@sequence
            if (share >= ENOUGH_CELLS) break
            var start = source() ?: continue
            for (round in 0..1) {
                val result = tracker.track(start, alignment) ?: break
                // An even selection of the cells; more landmarks than a session can store are not needed.
                val selected = (0 until CELL_MESH * CELL_MESH).mapNotNull { i ->
                    val x = i % CELL_MESH * last / (CELL_MESH - 1); val y = i / CELL_MESH * last / (CELL_MESH - 1)
                    result.cells.minByOrNull { (cell, _) -> (cell.x - x) * (cell.x - x) + (cell.y - y) * (cell.y - y) }
                        ?.takeIf { (cell, _) -> max(abs(cell.x - x), abs(cell.y - y)) <= last / CELL_MESH }
                }.distinct()
                if (selected.size < 6) break
                // A prediction must not take back what the cells around a Finder have shown.
                val measured = finders.filter { (role, place) -> place.measured && role in result.finders }.values.flatMap { it.points }
                val next = grid(measured + selected) ?: break
                // Cells can settle on any image. Without the fixed patterns their places mean nothing.
                if (fixedPatternErrors(image, next, profile) > MAX_FIXED_PATTERN_ERRORS) break
                // Only cells that became a grid make another start unnecessary.
                share = max(share, result.share)
                if (offered.none { DeformationTracker.coincide(it, next) }) { offered += next; yield(next) }
                if (stopped()) return@sequence
                if (DeformationTracker.coincide(start, next)) break
                start = next
            }
        }
    }

    /**
     * The places of the Finders: from all three outlines, or else from the cells of each Finder. Where neither gives
     * them, as for a hidden Finder, [base] predicts them.
     */
    private fun finderPlaces(base: GridGeometry, corners: List<CurvedFinderContours.Observation>?): Map<FinderRole, FinderPlace> {
        val outlines = corners?.map { it.module to it.image }
        return FinderRole.entries.associateWith { role ->
            val center = base.finderModulePoint(role)
            fun ofRole(module: PointD) = max(abs(module.x - center.x), abs(module.y - center.y)) <= 3
            val measured = outlines?.filter { ofRole(it.first) } ?: finderPatches(base, role)?.takeIf { it.size >= MIN_FINDER_PATCHES }
            FinderPlace(measured ?: DeformationTracker.finderModules(base.dimension).filter(::ofRole).map { it to base.moduleToImage(it.x, it.y) }, measured != null)
        }
    }

    /** Up to four overlapping corner patches of one Finder, each with its white separator; null after a stop request. */
    private fun finderPatches(base: GridGeometry, role: FinderRole): List<Pair<PointD, PointD>>? {
        val center = base.finderModulePoint(role); val measured = ArrayList<Pair<PointD, PointD>>()
        for ((ox, oy) in listOf(-2 to -2, 2 to -2, 2 to 2, -2 to 2)) {
            if (stopped()) return null
            val x = center.x + ox; val y = center.y + oy
            val samples = patch(x, y) { dx, dy ->
                val ring = max(abs(ox + dx), abs(oy + dy))
                ring <= 1 || ring == 3
            }
            val match = match(base, x, y, samples, 1.5, 1.5) ?: continue
            measured += PointD(x, y) to match.point
        }
        return measured
    }

    /** Grids from landmarks at Finders, alignment patterns, timing patterns and corners. */
    private fun landmarkSequence(base: GridGeometry, references: Map<Int, PointD>, patchesFirst: Boolean,
        onCorners: (List<CurvedFinderContours.Observation>?) -> Unit): Sequence<GridGeometry> = sequence {
        val last = (base.dimension - 1).toDouble()
        if (patchesFirst) yieldAll(patchCandidates(base, references, preferredFirst = true))
        if (stopped()) return@sequence
        val contourSeeds = if (patchesFirst) contours.progressiveSeeds(base) else contours.seeds(base).asSequence()
        for (seed in contourSeeds.take(2)) {
            val anchors = seed.points.map { p -> WarpLandmark(
                PointD(p.module.x / last, p.module.y / last), p.image - seed.base.moduleToImage(p.module.x, p.module.y)) }
            yieldAll(refine(seed.base, anchors, references, centerAlignment = true, preferredFirst = patchesFirst))
            if (stopped()) return@sequence
        }
        if (!patchesFirst) yieldAll(patchCandidates(base, references))
        if (stopped()) return@sequence
        // Outlines measured again on the original pixels often give the best grid, and small crops may have no other.
        val outlines = ContourGridSearch(image, profile.inverted, maxContourWorkingBytes, ::stopped)
        val corners = outlines.finderCorners(base).also(onCorners)
        val anchors = corners?.map { p ->
            WarpLandmark(PointD(p.module.x / last, p.module.y / last), p.image - base.moduleToImage(p.module.x, p.module.y)) }
        laterMemoryLimited = laterMemoryLimited || outlines.memoryLimited
        if (anchors != null) yieldAll(refine(base, anchors, references, centerAlignment = true, preferredFirst = patchesFirst))
    }

    private fun patchCandidates(base: GridGeometry, references: Map<Int, PointD>, preferredFirst: Boolean = false): Sequence<GridGeometry> = sequence {
        if (base.warp != null || stopped()) return@sequence
        val last = (base.dimension - 1).toDouble()
        fun landmark(x: Double, y: Double, imagePoint: PointD, smoothing: Double = 1e-5): WarpLandmark =
            WarpLandmark(PointD(x / last, y / last), imagePoint - base.moduleToImage(x, y), smoothing)
        val anchors = ArrayList<WarpLandmark>()
        for (role in FinderRole.entries) {
            val measured = (finderPatches(base, role) ?: return@sequence).map { (module, point) -> landmark(module.x, module.y, point) }
            if (measured.size < MIN_FINDER_PATCHES) {
                // A user-placed corner stands in for a Finder that cannot be measured.
                if (cornerFinderRoles.indexOf(role) in references) continue
                return@sequence
            }
            anchors += measured
        }
        if (anchors.isEmpty()) return@sequence
        yieldAll(refine(base, anchors, references, preferredFirst = preferredFirst))
    }

    private fun refine(base: GridGeometry, measured: List<WarpLandmark>, references: Map<Int, PointD>,
        centerAlignment: Boolean = false,
        preferredFirst: Boolean = false): Sequence<GridGeometry> = sequence {
        val last = (base.dimension - 1).toDouble()
        fun landmark(x: Double, y: Double, imagePoint: PointD, smoothing: Double = 1e-5) =
            WarpLandmark(PointD(x / last, y / last), imagePoint - base.moduleToImage(x, y), smoothing)
        // User-placed corners complement the measurements where no Finder marks the corner.
        val placed = references.map { (corner, point) ->
            landmark(if (corner == 1 || corner == 2) last else 0.0, if (corner >= 2) last else 0.0, point)
        }
        val known = measured.filter { point -> placed.none { it.position == point.position } } + placed
        val first = fit(base, known) ?: return@sequence
        val aligned = known + alignmentLandmarks(base, known, centerAlignment)
        val alignedGrid = if (aligned.size > known.size) fit(base, aligned) else null
        if (!preferredFirst || alignedGrid == null) yield(first)
        alignedGrid?.let { yield(it) }
        if (stopped()) return@sequence
        val seeds = listOfNotNull(first to known, alignedGrid?.let { it to aligned })
        var measuredBest = aligned
        // Refine the aligned mapping before revisiting the finder-only fallback in progressive use.
        for ((seed, landmarks) in if (preferredFirst) seeds.asReversed() else seeds) {
            if (preferredFirst && alignedGrid != null && seed === first) yield(first)
            val timing = timingLandmarks(base, seed)
            if (timing.size >= 2) fit(base, landmarks + timing)?.let {
                if (seed === alignedGrid) measuredBest = landmarks + timing
                yield(it)
            }
            if (stopped()) return@sequence
        }
        // Grids that need a searched corner follow every measured grid, so they neither delay nor replace one.
        val counts = HashMap<List<WarpLandmark>, Int>()
        val extended = cornerLandmarks(base, known, aligned, centerAlignment, counts)
        val seed = extended?.let { fit(base, it) }
        if (seed != null) yield(seed)
        if (stopped() || 2 in references) return@sequence
        val timing = if (seed != null) timingLandmarks(base, seed).takeIf { it.size >= 2 } else null
        val landmarks = if (extended == null) measuredBest.takeIf { it.size > aligned.size } else timing?.let { extended + it }
        if (stopped() || landmarks == null) return@sequence
        val better = searchedCorner(base, landmarks, nearby = true, counts)?.takeIf { it.usable }?.landmarks
        if (better != null || extended != null) fit(base, better ?: landmarks)?.let { yield(it) }
    }

    /**
     * Landmarks that only the searched corner makes available, or null when they do not beat the measured ones: the
     * corner with the alignment patterns found from it, or else only the patterns to which an unreliable corner leads.
     */
    private fun cornerLandmarks(base: GridGeometry, known: List<WarpLandmark>, aligned: List<WarpLandmark>,
        centerAlignment: Boolean, counts: MutableMap<List<WarpLandmark>, Int>): List<WarpLandmark>? {
        val trial = searchedCorner(base, known, nearby = false, counts) ?: return null
        if (!trial.usable) {
            if (aligned.size > known.size) return null
            // An unreliable corner may still lead to an alignment pattern. The pattern is image evidence of its
            // own, so it is kept without that corner. Cell centers alone tolerate the bending around the pattern.
            val guided = trial.tried.map { known + alignmentLandmarks(base, it, centerAlignment = true) }.distinct()
                .filter { it.size > known.size }
            for (landmarks in guided + listOf(known)) unknownCount(base, landmarks, counts) ?: return null
            return guided.minByOrNull { counts.getValue(it) }?.takeIf { counts.getValue(it) < counts.getValue(known) }
        }
        val alternative = trial.landmarks + alignmentLandmarks(base, trial.landmarks, centerAlignment)
        return alternative.takeIf {
            (unknownCount(base, it, counts) ?: return null) < (unknownCount(base, aligned, counts) ?: return null) }
    }

    /** Up to 32 positions along both timing patterns, followed from the grid [seed]. */
    private fun timingLandmarks(base: GridGeometry, seed: GridGeometry): List<WarpLandmark> {
        val last = (base.dimension - 1).toDouble()
        val timing = ArrayList<WarpLandmark>()
        for (axis in 0..1) {
            var previous = PointD(0.0, 0.0)
            val modules = (10 until base.dimension - 10 step 2).toList()
            val selected = if (modules.size <= 16) modules else (0..15).map { modules[it * (modules.size - 1) / 15] }
            for (k in selected) {
                if (stopped()) return timing
                val x = if (axis == 0) k.toDouble() else 6.0
                val y = if (axis == 0) 6.0 else k.toDouble()
                val samples = buildList {
                    for (i in 0 until 40) for (cross in listOf(-.4, 0.0, .4)) {
                        val along = k - 2.5 + (i + .5) / 8.0
                        val black = ((k - 2 + i / 8) and 1) == 0
                        add(if (axis == 0) Sample(along, y + cross, black) else Sample(x + cross, along, black))
                    }
                }
                val match = match(seed, x, y, samples, if (axis == 0) .75 else .875,
                    if (axis == 0) .875 else .75, .125, previous, rejectAmbiguousPolarity = true) ?: continue
                previous = PointD(match.dx, match.dy)
                val point = WarpLandmark(PointD(x / last, y / last), match.point - base.moduleToImage(x, y), 1e-3)
                if (seed.warp!!.landmarks.none { it.position == point.position }) timing += point
            }
        }
        return timing
    }

    /** Up to eight alignment patterns found from the grid that [anchors] define. */
    private fun alignmentLandmarks(base: GridGeometry, anchors: List<WarpLandmark>, centerAlignment: Boolean): List<WarpLandmark> {
        val seed = fit(base, anchors) ?: return emptyList()
        val last = (base.dimension - 1).toDouble()
        val centers = Version.getVersionForNumber(base.version).alignmentPatternCenters
        val positions = centers.flatMap { x -> centers.map { y -> x to y } }.filter { (x, y) ->
            !((x <= 8 && y <= 8) || (x >= base.dimension - 9 && y <= 8) || (x <= 8 && y >= base.dimension - 9))
        }.sortedByDescending { (x, y) -> x + y }.take(8)
        val found = ArrayList<WarpLandmark>()
        for ((mx, my) in positions) {
            if (stopped()) return found
            val x = mx.toDouble(); val y = my.toDouble()
            val centerSamples = (-2..2).flatMap { dy -> (-2..2).map { dx ->
                val ring = max(abs(dx), abs(dy))
                Sample(x + dx, y + dy, ring == 0 || ring == 2)
            } }
            val centerMatch = if (centerAlignment) match(seed, x, y, centerSamples, 3.0, 3.0, minimumScore = .85) else null
            val match = centerMatch
                ?: match(seed, x, y, patch(x, y) { dx, dy ->
                    val ring = max(abs(dx), abs(dy)); ring == 0 || ring == 2
                }, 3.0, 3.0) ?: continue
            found += WarpLandmark(PointD(x / last, y / last), match.point - base.moduleToImage(x, y))
        }
        return found
    }

    /** Null after a stop request; a map that cannot be used counts as entirely unknown. */
    private fun unknownCount(base: GridGeometry, landmarks: List<WarpLandmark>, counts: MutableMap<List<WarpLandmark>, Int>): Int? =
        counts[landmarks] ?: (fit(base, landmarks).let { if (it == null) Int.MAX_VALUE else unknownCount(it) })?.also { counts[landmarks] = it }

    /** Null after a stop request. */
    private fun unknownCount(grid: GridGeometry): Int? = try { approximateUnknownCount(image, grid, profile, ::stopped) }
        catch (_: RecoveryCancelledException) {
            // A stop request keeps the candidates found so far; a cancellation must still end the search.
            cancellation.check()
            null
        }

    /**
     * Adds the searched bottom-right corner as if the user had placed it; null when there is nothing to search. A
     * wrong corner can also lower the number of unknown cells while cells settle on their neighbors' values, so a
     * new corner must halve the number and leave few unknown cells. Versions with alignment patterns have more
     * landmarks to fall back on and need an almost entirely clear grid.
     *
     * The search covers the full range around [base], or only positions [nearby] the corner that [landmarks] give.
     * In the latter case it can also improve a corner found earlier.
     */
    private fun searchedCorner(base: GridGeometry, landmarks: List<WarpLandmark>, nearby: Boolean,
        counts: MutableMap<List<WarpLandmark>, Int>): CornerTrial? {
        val others = landmarks.filter { it.position != BOTTOM_RIGHT }
        val improving = others.size < landmarks.size
        if (improving && !nearby) return null
        val before = unknownCount(base, landmarks, counts) ?: return null
        if (before == 0) return null
        val search = CurvedCornerSearch(image, ::stopped)
        val positions = try {
            if (!nearby) search.displacements(base, others) else fit(base, landmarks)?.let {
                search.displacements(base, others, it.warp!!.offset(1.0, 1.0), NEARBY_RANGE) }
        } catch (_: IllegalArgumentException) { null } ?: return null
        val share = if (base.version == 1) MAX_UNKNOWN_SHARE_WITHOUT_ALIGNMENT else MAX_UNKNOWN_SHARE
        val limit = minOf(if (improving) before else before / 2, (geometryRankingCells(base.version).size * share).toInt())
        // The search uses its own threshold. Its best position can fail under the sampling settings where the next
        // one succeeds, so the count under those settings decides.
        val tried = ArrayList<List<WarpLandmark>>()
        // A corner found earlier stays unless another position does better, and is then only polished.
        var best = landmarks.takeIf { improving }; var fewest = if (improving) before else Int.MAX_VALUE
        for (position in positions) {
            val extended = others + WarpLandmark(BOTTOM_RIGHT, position)
            val after = unknownCount(base, extended, counts) ?: return null
            tried += extended
            if (best == null || after < fewest) { best = extended; fewest = after }
            if (after <= limit && (!improving || after < before)) break
        }
        val usable = fewest <= limit
        // Without an alignment pattern to hold the grid, a lower number often comes with more wrong cells.
        if (best != null && usable && base.version > 1) best = polishedCorner(base, best, counts) ?: return null
        return best?.let { CornerTrial(it, usable, tried) }
    }

    /**
     * Moves an accepted corner in halving steps, by at most one module in all, while the number of unknown cells
     * falls. Large versions try fewer positions. Null after a stop request.
     */
    private fun polishedCorner(base: GridGeometry, accepted: List<WarpLandmark>,
        counts: MutableMap<List<WarpLandmark>, Int>): List<WarpLandmark>? {
        val last = base.dimension - 1.0
        val origin = base.moduleToImage(last, last)
        val axisX = origin - base.moduleToImage(last - 1, last); val axisY = origin - base.moduleToImage(last, last - 1)
        val others = accepted.filter { it.position != BOTTOM_RIGHT }
        val start = accepted.first { it.position == BOTTOM_RIGHT }.displacement
        var best = accepted; var fewest = unknownCount(base, accepted, counts) ?: return null
        var remaining = (POLISHING_CELLS / (base.dimension * base.dimension)).coerceAtMost(MAX_POLISHING_TRIALS)
        // Positions are whole eighths of a module from the accepted corner.
        var bestX = 0; var bestY = 0; var step = 4
        while (step > 0 && fewest > 0 && remaining > 0) {
            val centerX = bestX; val centerY = bestY
            for (dy in listOf(-step, 0, step)) for (dx in listOf(-step, 0, step)) {
                val x = centerX + dx; val y = centerY + dy
                if (x * x + y * y > 64 || remaining <= 0) continue
                val moved = others + WarpLandmark(BOTTOM_RIGHT, start + axisX * (x / 8.0) + axisY * (y / 8.0))
                if (moved in counts) continue
                remaining--
                val unknown = unknownCount(base, moved, counts) ?: return null
                if (unknown < fewest) { fewest = unknown; best = moved; bestX = x; bestY = y }
            }
            if (bestX == centerX && bestY == centerY) step /= 2
        }
        return best
    }

    private fun patch(x: Double, y: Double, black: (Int, Int) -> Boolean): List<Sample> = buildList {
        for (dy in -2..2) for (dx in -2..2) for (sy in listOf(-.4, 0.0, .4)) for (sx in listOf(-.4, 0.0, .4)) {
            add(Sample(x + dx + sx, y + dy + sy, black(dx, dy)))
        }
    }

    private fun stopped(): Boolean {
        cancellation.check()
        return stopRequested()
    }

    private fun fit(base: GridGeometry, anchors: List<WarpLandmark>): GridGeometry? = try {
        base.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(anchors))
            .takeIf { it.hasUsableWarp() }?.reanchored()
    } catch (_: IllegalArgumentException) { null }

    /** Like [fit], but the flat map may move to the bent corners when they lie too far from those of [base]. */
    private fun fitAnywhere(base: GridGeometry, landmarks: List<WarpLandmark>): GridGeometry? = fit(base, landmarks) ?: try {
        val last = base.dimension - 1.0; val warp = ThinPlateWarp(landmarks)
        fun corner(x: Double, y: Double) = base.moduleToImage(x * last, y * last) + warp.offset(x, y)
        val moved = base.copy(imageQuad = ImageQuad(corner(0.0, 0.0), corner(1.0, 0.0), corner(1.0, 1.0), corner(0.0, 1.0))).reanchored()
        fit(moved, landmarks.map { val x = it.position.x * last; val y = it.position.y * last
            it.copy(displacement = base.moduleToImage(x, y) + it.displacement - moved.moduleToImage(x, y)) })
    } catch (_: IllegalArgumentException) { null }

    private fun match(
        geometry: GridGeometry, x: Double, y: Double, samples: List<Sample>,
        rangeX: Double, rangeY: Double, step: Double = .25, previous: PointD? = null,
        minimumScore: Double = .8,
        rejectAmbiguousPolarity: Boolean = false,
    ): Match? {
        val targetMean = samples.count { !it.black }.toDouble() / samples.size
        val targetVariance = targetMean * (1 - targetMean)
        if (targetVariance <= 0) return null
        var best: Match? = null
        var bestObjective = Double.NEGATIVE_INFINITY
        var oppositeCorrelation = Double.NEGATIVE_INFINITY
        val nx = (rangeX / step).toInt(); val ny = (rangeY / step).toInt()
        val cache = if (cachePatternSamples) PatternSampleCache.create(
            DoubleArray(samples.size) { samples[it].x }, DoubleArray(samples.size) { samples[it].y }, nx, ny, step) else null
        val observe: (Double, Double) -> Double? = { mx, my ->
            val p = geometry.moduleToImage(mx, my)
            image.sampleMean(p.x, p.y, 0.0)?.let(profile::normalize)
        }
        for (iy in -ny..ny) {
            if (stopped()) return null
            for (ix in -nx..nx) {
                val dx = ix * step; val dy = iy * step
                var sum = 0.0; var squared = 0.0; var covariance = 0.0; var count = 0
                for (i in samples.indices) {
                    val s = samples[i]
                    val value = if (cache != null) cache.value(i, ix + nx, iy + ny, observe)
                        else observe(s.x + dx, s.y + dy) ?: Double.NaN
                    if (value.isNaN()) break
                    sum += value; squared += value * value
                    covariance += value * ((if (s.black) 0.0 else 1.0) - targetMean)
                    count++
                }
                if (count != samples.size) continue
                val variance = squared / count - (sum / count) * (sum / count)
                if (variance < 400.0) continue
                val correlation = covariance / count / sqrt(variance * targetVariance)
                // An alternating stripe can match a locally reversed pattern after a one-cell
                // phase shift. Compare image evidence before continuity/displacement priors:
                // those priors must not turn an ambiguous correspondence into an observation.
                if (rejectAmbiguousPolarity && abs(dx) < rangeX && abs(dy) < rangeY) {
                    oppositeCorrelation = max(oppositeCorrelation, -correlation)
                }
                val continuity = previous?.let { .15 * ((dx - it.x) * (dx - it.x) + (dy - it.y) * (dy - it.y)) } ?: 0.0
                val objective = correlation - .015 * (dx * dx + dy * dy) - continuity
                if (objective > bestObjective) {
                    bestObjective = objective
                    best = Match(geometry.moduleToImage(x + dx, y + dy), dx, dy, correlation)
                }
            }
        }
        // Keep the finder/alignment-only seeds when timing polarity cannot be distinguished.
        if (rejectAmbiguousPolarity && oppositeCorrelation >= minimumScore &&
            (best?.score ?: Double.NEGATIVE_INFINITY) - oppositeCorrelation < .05) return null
        return best?.takeIf { it.score >= minimumScore && abs(it.dx) < rangeX && abs(it.dy) < rangeY }
    }

    companion object {
        /** Four measured grids and at most two with a searched corner, from two contour seeds, the local patches and the outlines. */
        private const val MAX_LANDMARK_CANDIDATES = 24
        /** With two grids of one smooth formula and at most four that follow neighborhoods of cells. */
        const val MAX_CANDIDATES = MAX_LANDMARK_CANDIDATES + 6
        /** One formula cannot describe a large symbol well, and fitting it takes time in proportion to the number of cells. */
        private const val MAX_TRACKED_VERSION = 14
        /** A single ambiguous stripe must not displace an entire Finder. */
        private const val MIN_FINDER_PATCHES = 3
        /** Selected cells per side; with twelve Finder landmarks they stay below the limit of 64. */
        private const val CELL_MESH = 7
        /** Chance alone gives one half. Grids of photographs that could be decoded had up to a quarter. */
        private const val MAX_FIXED_PATTERN_ERRORS = 1.0 / 3
        /** Modules around the bottom-right corner within which a followed cell replaces a corner placed by hand. */
        private const val NEAR_CORNER = 4.0
        /** Share of all cells reached from the first start that makes another start unnecessary. */
        private const val ENOUGH_CELLS = .9
        private val BOTTOM_RIGHT = PointD(1.0, 1.0)
        private const val MAX_UNKNOWN_SHARE = .02
        private const val MAX_UNKNOWN_SHARE_WITHOUT_ALIGNMENT = .08
        /** Modules searched around a corner that measured patterns already predict. */
        private const val NEARBY_RANGE = 2.0
        /** Cells counted at most while polishing one corner, which bounds the time for large versions. */
        private const val POLISHING_CELLS = 120_000
        private const val MAX_POLISHING_TRIALS = 48
    }
}

/**
 * Share of wrong colors among the cells of the timing and alignment patterns that contrast with their neighbors; 0 when
 * none does. The tones around each cell decide its color, so uneven light and the sampling thresholds do not matter.
 */
internal fun fixedPatternErrors(image: LumaImage, grid: GridGeometry, profile: SamplingProfile): Double {
    val n = grid.dimension; val template = UniformRegionDetector.fixedPatternTemplate(n, Version.getVersionForNumber(grid.version).alignmentPatternCenters)
    val tones = arrayOfNulls<Double>(n * n)
    fun tone(x: Int, y: Int): Double = tones[y * n + x] ?: run {
        val point = grid.moduleToImage(x.toDouble(), y.toDouble())
        (image.sampleMean(point.x, point.y, grid.modulePitch * .15)?.let(profile::normalize) ?: Double.NaN).also { tones[y * n + x] = it }
    }
    var wrong = 0; var total = 0
    for (y in 0 until n) for (x in 0 until n) {
        val expected = template[y * n + x]; if (expected != UniformRegionDetector.DARK && expected != UniformRegionDetector.LIGHT) continue
        if ((x < 8 && y < 8) || (x >= n - 8 && y < 8) || (x < 8 && y >= n - 8)) continue // The Finders are where the grid starts.
        val own = tone(x, y); if (own.isNaN()) continue
        var low = own; var high = own
        for (v in max(0, y - 1)..minOf(n - 1, y + 1)) for (u in max(0, x - 1)..minOf(n - 1, x + 1)) { val other = tone(u, v); if (!other.isNaN()) { low = minOf(low, other); high = max(high, other) } }
        if (high - low < 16) continue
        total++; if ((own < (low + high) / 2) != (expected == UniformRegionDetector.DARK)) wrong++
    }
    return if (total == 0) 0.0 else wrong.toDouble() / total
}
