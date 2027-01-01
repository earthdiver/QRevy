package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Grids of bent symbols that show only two Finders. The pair gives the version and the side of the symbol through the
 * timing pattern between them. Cells are then followed from the pair into the symbol, and the timing pattern toward
 * the missing Finder tells which of the two is the top left one. Neither step expects a flat symbol.
 */
internal class CurvedPairSearch private constructor(private val image: LumaImage, private val inverted: Boolean,
    private val cancellation: RecoveryCancellation) {
    private class FinderPair(val roles: List<FinderRole>, val version: Int, val module: List<PointD>, val measured: List<PointD>, val between: Double, val doubt: Double) {
        val last = 16.0 + 4 * version
        val missing = (listOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT, FinderRole.BOTTOM_LEFT) - roles.toSet()).single()
    }
    private class Followed(val pair: FinderPair, val grid: GridGeometry, val quad: ImageQuad, val share: Double, val timing: List<Double>, val alignment: Double) {
        val score get() = timing.average() + .5 * share + .5 * alignment
        /** Wrong readings can follow most cells and one timing pattern, but do not show the alignment pattern as well. */
        val reliable get() = timing.min() >= MIN_TIMING && share >= MIN_SHARE && alignment >= MIN_ALIGNMENT ||
            timing.min() >= CLEAR && share >= CLEAR
        val decisive get() = timing.min() >= CLEAR && share >= CLEAR && alignment >= CLEAR
        fun describe() = "version=${pair.version} missing=${pair.missing} between=${diagnosticNumber(pair.between)} share=${diagnosticNumber(share)} " +
            "timing=${timing.map(::diagnosticNumber)} alignment=${diagnosticNumber(alignment)}"
    }

    private fun brightness(x: Double, y: Double): Double? =
        ContourGridSearch.interpolated(image, x, y)?.let { if (inverted) 255 - it else it }

    private fun followed(outlines: List<List<PointD>>, trace: GridEstimationTrace?): List<Followed> {
        val pairs = ArrayList<FinderPair>()
        val largest = outlines.sortedByDescending(::side).take(MAX_OUTLINES)
        for (a in largest) for (b in largest) if (a !== b) for (roles in ROLES) {
            cancellation.check()
            for (version in versions(a, b, roles)) pair(a, b, roles, version)?.let(pairs::add)
        }
        // Only pairs with a clear timing pattern between their Finders are worth following. Diagonal pairs have none.
        val chosen = pairs.filter { it.between >= MIN_BETWEEN }.sortedByDescending { it.between }.take(MAX_FOLLOWED) +
            pairs.filter { it.between.isNaN() }.sortedBy { it.doubt }.take(MAX_DIAGONAL)
        trace?.record("PAIR_CANDIDATES", "inverted=$inverted outlines=${outlines.size} pairs=${pairs.size} followed=${chosen.size} " +
            chosen.map { "${it.missing}/${it.version}/${diagnosticNumber(it.between)}" })
        val out = ArrayList<Followed>()
        for (pair in chosen) {
            val next = follow(pair)
            // An interrupted search has not shown that a pair leads nowhere.
            cancellation.check()
            if (next == null) continue
            trace?.record("PAIR_FOLLOWED", "inverted=$inverted ${next.describe()}")
            out += next
            // Both timing patterns, the alignment pattern and nearly all cells agree: no other reading can.
            if (next.decisive) break
        }
        return out
    }

    private fun side(q: List<PointD>) = (0..3).sumOf { q[it].distanceTo(q[(it + 1) % 4]) } / 4
    /** Steps of one module right and down when [a] and [b] have [roles] in a symbol that is not mirrored. */
    private fun axes(a: List<PointD>, b: List<PointD>, roles: List<FinderRole>, span: Double): Pair<PointD, PointD> {
        val d = (center(b) - center(a)) * (1 / span)
        fun turned(p: PointD) = PointD(-p.y, p.x) // A quarter turn from right to down.
        return when (roles) {
            listOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT) -> d to turned(d)
            listOf(FinderRole.TOP_LEFT, FinderRole.BOTTOM_LEFT) -> turned(d) * -1.0 to d
            // From the top right to the bottom left: (-1, 1) modules per step.
            else -> { val t = turned(d); (d + t) * -.5 to (d - t) * .5 }
        }
    }

    private fun guess(a: List<PointD>, b: List<PointD>, roles: List<FinderRole>) = (center(a).distanceTo(center(b)) * 14 /
        (side(a) + side(b)) / (if (FinderRole.TOP_LEFT in roles) 1.0 else sqrt(2.0)) - 10) / 4

    private fun versions(a: List<PointD>, b: List<PointD>, roles: List<FinderRole>): IntRange {
        val sa = side(a); val sb = side(b); val empty = 1..0
        if (max(sa, sb) > 1.6 * minOf(sa, sb)) return empty
        val guess = guess(a, b, roles)
        if (guess < 1.2 || guess > 42) return empty
        val reach = .7 + .12 * guess
        return (guess - reach).roundToInt().coerceAtLeast(2)..(guess + reach).roundToInt().coerceAtMost(40)
    }

    private fun pair(a: List<PointD>, b: List<PointD>, roles: List<FinderRole>, version: Int): FinderPair? {
        val span = 10.0 + 4 * version; val (right, down) = axes(a, b, roles, span)
        val module = ArrayList<PointD>(8); val measured = ArrayList<PointD>(8)
        for ((q, role) in listOf(a, b).zip(roles)) {
            val o = origin(role, span); val c = center(q)
            val expected = OUTER.map { c + right * (it.x - 3) + down * (it.y - 3) }
            val corners = (0..3).map { start -> List(4) { q[(start + it) % 4] } }.minBy { order -> (0..3).sumOf { order[it].distanceTo(expected[it]) } }
            // Outlines turned against the pair belong to other symbols.
            if ((0..3).any { corners[it].distanceTo(expected[it]) > .45 * side(q) }) return null
            val local = try { Homography.fromCorrespondences(OUTER, corners) } catch (_: IllegalArgumentException) { return null }
            for (p in INNER) { module += o + p; measured += local.map(p) }
        }
        val doubt = abs(version - guess(a, b, roles)); val draft = FinderPair(roles, version, module, measured, Double.NaN, doubt)
        if (FinderRole.TOP_LEFT !in roles) return draft
        val grid = grid(draft, emptyList()) ?: return null
        return FinderPair(roles, version, module, measured, timing(grid, vertical = FinderRole.BOTTOM_LEFT in roles), doubt)
    }

    /** A flat map through the pair and [cells], bent to pass through them. */
    private fun grid(pair: FinderPair, cells: List<Pair<PointD, PointD>>): GridGeometry? = try {
        val module = pair.module + cells.map { it.first }; val measured = pair.measured + cells.map { it.second }; val last = pair.last
        // Two Finders alone do not show the perspective.
        val flat: (PointD) -> PointD = (if (cells.size < PERSPECTIVE_CELLS) affine(module, measured)
            else FinderCornerFit.leastSquares(module, measured)?.let { h -> { p: PointD -> h.map(p) } }) ?: return null
        val quad = ImageQuad(flat(PointD(0.0, 0.0)), flat(PointD(last, 0.0)), flat(PointD(last, last)), flat(PointD(0.0, last)))
        val base = GridGeometry(pair.version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
            (quad.topLeft.distanceTo(quad.topRight) + quad.topLeft.distanceTo(quad.bottomLeft)) / (2 * last), 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        // An even selection of the cells: a bent map takes a limited number of points.
        val landmarks = pair.module.zip(pair.measured) + (0 until MESH * MESH).mapNotNull { i ->
            val x = i % MESH * last / (MESH - 1); val y = i / MESH * last / (MESH - 1)
            cells.minByOrNull { (m, _) -> (m.x - x) * (m.x - x) + (m.y - y) * (m.y - y) }
                ?.takeIf { (m, _) -> max(abs(m.x - x), abs(m.y - y)) <= last / MESH }
        }.distinct()
        base.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(landmarks.map { (m, p) ->
            WarpLandmark(PointD(m.x / last, m.y / last), p - base.moduleToImage(m.x, m.y), if (cells.isEmpty()) 1e-5 else 1e-4) }))
    } catch (_: IllegalArgumentException) { null }

    private fun affine(module: List<PointD>, measured: List<PointD>): ((PointD) -> PointD)? {
        val mx = module.sumOf { it.x } / module.size; val my = module.sumOf { it.y } / module.size
        val c = PointD(measured.sumOf { it.x } / module.size, measured.sumOf { it.y } / module.size)
        var xx = 0.0; var xy = 0.0; var yy = 0.0; var xp = PointD(0.0, 0.0); var yp = PointD(0.0, 0.0)
        for ((m, p) in module.zip(measured)) { val x = m.x - mx; val y = m.y - my; val d = p - c
            xx += x * x; xy += x * y; yy += y * y; xp += d * x; yp += d * y }
        val det = xx * yy - xy * xy; if (abs(det) < 1e-9) return null
        val u = (xp * yy - yp * xy) * (1 / det); val v = (yp * xx - xp * xy) * (1 / det)
        return { p -> c + u * (p.x - mx) + v * (p.y - my) }
    }

    private fun follow(pair: FinderPair): Followed? {
        val alignment = ContourGridSearch.alignmentCenters(pair.version).toIntArray()
        val tracker = CellTracker(image, inverted) { cancellation.isCancelled() }
        var grid = grid(pair, emptyList()) ?: return null; var share = 0.0; var cells = emptyList<Pair<PointD, PointD>>()
        // Bending beside the Finders misleads the far side at first. Every round starts from the cells of the one before.
        for (round in 0 until ROUNDS) {
            val result = tracker.track(grid, alignment, setOf(pair.missing)) ?: break
            if (round > 0 && result.share < share - .02) break
            val settled = result.share < share + .02
            val next = grid(pair, result.cells) ?: break
            grid = next; share = result.share; cells = result.cells
            if (settled || (round > 0 && share >= ENOUGH_CELLS)) break
            // Cells near the pair settle on any reading. The timing pattern toward the missing Finder exposes a wrong one early.
            if (listOf(false, true).minOf { timing(grid, it) } < HOPELESS_TIMING) break
        }
        if (cells.size < PERSPECTIVE_CELLS) return null
        val timing = listOf(false, true).map { timing(grid, it) }
        val last = pair.last
        fun corner(x: Double, y: Double) = grid.moduleToImage(x, y)
        val quad = ImageQuad(corner(0.0, 0.0), corner(last, 0.0), corner(last, last), corner(0.0, last))
        val center = alignment.last().toDouble()
        return Followed(pair, grid, quad, share, timing, alignmentMatch(grid, center))
    }

    private fun tone(grid: GridGeometry, x: Double, y: Double): Double? {
        var sum = 0.0
        for (j in -1..1) for (i in -1..1) { val p = grid.moduleToImage(x + i * .22, y + j * .22); sum += brightness(p.x, p.y) ?: return null }
        return sum / 9
    }

    /** How clearly black and white alternate along one timing pattern, 1 being perfect and 0 random. */
    private fun timing(grid: GridGeometry, vertical: Boolean): Double {
        val n = grid.dimension
        val line = (7..n - 8).map { if (vertical) tone(grid, 6.0, it.toDouble()) else tone(grid, it.toDouble(), 6.0) }
        var sum = 0.0
        for (k in 1 until line.size - 1) {
            val before = line[k - 1] ?: continue; val here = line[k] ?: continue; val after = line[k + 1] ?: continue
            val contrast = (before + after) / 2 - here
            sum += (if (k % 2 == 1) contrast else -contrast) / (abs(contrast) + 12)
        }
        return sum / (line.size - 2)
    }

    private fun alignmentMatch(grid: GridGeometry, c: Double): Double {
        val tones = DoubleArray(25) { tone(grid, c + it % 5 - 2, c + it / 5 - 2) ?: return 0.0 }
        val mean = tones.average(); var covariance = 0.0; var variance = 0.0
        for ((i, value) in tones.withIndex()) {
            val light = max(abs(i % 5 - 2), abs(i / 5 - 2)) == 1
            covariance += (value - mean) * ((if (light) 1.0 else 0.0) - .32); variance += (value - mean) * (value - mean)
        }
        return if (variance < 1500) 0.0 else (covariance / sqrt(variance * 25 * .32 * .68)).coerceAtLeast(0.0)
    }

    companion object {
        private val ROLES = listOf(listOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT), listOf(FinderRole.TOP_LEFT, FinderRole.BOTTOM_LEFT),
            listOf(FinderRole.TOP_RIGHT, FinderRole.BOTTOM_LEFT))
        private val OUTER = listOf(PointD(-.5, -.5), PointD(6.5, -.5), PointD(6.5, 6.5), PointD(-.5, 6.5))
        private val INNER = listOf(PointD(0.0, 0.0), PointD(6.0, 0.0), PointD(6.0, 6.0), PointD(0.0, 6.0))
        private fun center(q: List<PointD>) = PointD(q.sumOf { it.x } / 4, q.sumOf { it.y } / 4)
        private fun origin(role: FinderRole, span: Double) = PointD(if (role == FinderRole.TOP_RIGHT) span else 0.0, if (role == FinderRole.BOTTOM_LEFT) span else 0.0)
        private const val MAX_OUTLINES = 5
        private const val MAX_FOLLOWED = 4
        private const val ROUNDS = 5
        private const val MESH = 7
        private const val ENOUGH_CELLS = .95
        private const val HOPELESS_TIMING = .2
        private const val PERSPECTIVE_CELLS = 24
        private const val MIN_BETWEEN = .3
        private const val MIN_TIMING = .4
        private const val MIN_ALIGNMENT = .7
        private const val CLEAR = .9
        private const val MAX_DIAGONAL = 6
        private const val MIN_SHARE = .5
        /** Lead over every other reading of the pair. */
        private const val MARGIN = .15

        /** [outlines] are those of dark and of light symbols. Null unless one reading is clearly better than all others. */
        fun find(image: LumaImage, outlines: List<List<List<PointD>>>, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation,
            trace: GridEstimationTrace?): InitialGridEstimate? = trace.measure("CURVED_PAIR") {
            val found = outlines.flatMapIndexed { i, squares ->
                if (squares.size < 2) emptyList() else CurvedPairSearch(image, i == 1, cancellation).followed(squares, trace).map { (i == 1) to it } }
            val ranked = found.sortedByDescending { it.second.score }
            val (inverted, best) = ranked.firstOrNull { it.second.reliable } ?: return@measure null
            val rival = ranked.firstOrNull { it.second !== best && best.score - it.second.score < MARGIN }?.second
            val outside = !ContourGridSearch.encloses(best.quad, boundaries)
            trace?.record("CURVED_PAIR_GRID", "inverted=$inverted ${best.describe()} rival=${rival?.describe()} otherBoundary=$outside corners=${best.quad.asList()}")
            if (rival != null || outside) return@measure null
            // The search ends with the first decisive pair, so Finders elsewhere may still belong to another symbol.
            val another = outlines.withIndex().any { (i, squares) ->
                val elsewhere = squares.filterNot { ContourGridSearch.inside(best.quad, center(it)) }
                elsewhere.size > 1 && CurvedPairSearch(image, i == 1, cancellation).followed(elsewhere, trace).any { it.reliable }
            }
            if (another) { trace?.record("CURVED_PAIR_GRID", "rejected=ANOTHER_SYMBOL"); return@measure null }
            val finders = best.pair.roles.associateWith { role -> val o = origin(role, 10.0 + 4 * best.pair.version); best.grid.moduleToImage(o.x + 3, o.y + 3) }
            InitialGridEstimate(best.pair.version, best.quad, InitialGridSource.FINDER_OUTLINE, finders,
                if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL,
                curvedGrid = best.grid.takeIf { it.hasUsableWarp() }?.reanchored())
        }
    }
}
