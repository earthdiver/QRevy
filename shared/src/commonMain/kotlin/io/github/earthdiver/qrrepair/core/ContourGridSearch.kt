package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Grids from the nested outlines of three Finders. Their twelve corners give a curved map, along which the timing
 * patterns are read, so a bent symbol can be confirmed although no flat grid fits it.
 */
class ContourGridSearch private constructor(private val image: LumaImage, private val inverted: Boolean,
    private val maxWorkingBytes: Long, private val scales: Scales, private val shared: CurvedFinderContours.Shared?, private val stopped: () -> Boolean) {
    constructor(image: LumaImage, inverted: Boolean, maxWorkingBytes: Long = CurvedFinderContours.DEFAULT_WORKING_BYTES, stopped: () -> Boolean) :
        this(image, inverted, maxWorkingBytes, Scales(image), null, stopped)
    /** A binarization was skipped because it needed more than [maxWorkingBytes]. */
    var memoryLimited = false
        private set
    /** One arrangement of three outlines. [confirmed] means that both version information blocks gave its version. */
    internal class Proposal(val geometry: GridGeometry, private val residual: Double, val timing: Double, private val weakest: Double,
        val confirmed: Boolean, val fit: Fit) {
        val reliable get() = confirmed || timing >= .5 && weakest >= .1
        val score get() = timing - .15 * residual + if (confirmed) 1 else 0
        /** The outlines show which corner has no Finder, so the orientation is known. */
        fun finders(): Map<FinderRole, PointD> =
            listOf(FinderRole.TOP_LEFT, FinderRole.TOP_RIGHT, FinderRole.BOTTOM_LEFT).withIndex().associate { (i, role) ->
                val module = fit.module.subList(4 * i, 4 * i + 4)
                role to Homography.fromCorrespondences(module, fit.measured.subList(4 * i, 4 * i + 4))
                    .map(module.sumOf { it.x } / 4, module.sumOf { it.y } / 4)
            }
        fun with(geometry: GridGeometry, axes: List<Double>?) =
            Proposal(geometry, residual, axes?.average() ?: timing, axes?.min() ?: weakest, confirmed, fit)
        fun describe() = "version=${geometry.version} timing=${diagnosticNumber(timing)} weakest=${diagnosticNumber(weakest)} " +
            "residual=${diagnosticNumber(residual)} confirmed=$confirmed"
    }
    /** Outer Finder corners in modules and in the image, the flat map fitted to them, and the bending that remains. */
    internal class Fit(val version: Int, val module: List<PointD>, val measured: List<PointD>, val flat: Homography, val pitch: Double,
        val landmarks: List<WarpLandmark>) {
        val last = 16.0 + 4 * version
        fun landmark(module: PointD, at: PointD) = WarpLandmark(PointD(module.x / last, module.y / last), at - flat.map(module), 1e-5)
    }
    private class Square(val corners: List<PointD>) {
        val center = PointD(corners.sumOf { it.x } / 4, corners.sumOf { it.y } / 4)
        val side = (0..3).sumOf { corners[it].distanceTo(corners[(it + 1) % 4]) } / 4
    }

    /** The searched copy of the image, which does not depend on the polarity. */
    private class Scales(private val image: LumaImage) {
        // Small images are enlarged: thin rings vanish between their pixels.
        val factor = (640.0 / max(image.width, image.height)).coerceIn(1.0, 4.0)
        /** Every binarization needs a pixel at least four levels darker than the mean around it. */
        val flat by lazy {
            var low = 255; var high = 0
            for (value in image.pixels) { if (value < low) low = value; if (value > high) high = value }
            high - low < 5
        }
        val source by lazy { if (factor > 1) enlarged() else image }
        val sourceBytes = if (factor > 1) 4L * (image.width * factor).roundToInt() * (image.height * factor).roundToInt() else 0L

        private fun enlarged(): LumaImage {
            val w = (image.width * factor).roundToInt(); val h = (image.height * factor).roundToInt()
            return LumaImage(w, h, IntArray(w * h) {
                val x = ((it % w + .5) / factor - .5).coerceIn(0.0, image.width - 1.002)
                val y = ((it / w + .5) / factor - .5).coerceIn(0.0, image.height - 1.002)
                (interpolated(image, x, y) ?: 255.0).roundToInt()
            })
        }
    }

    private val squares = ArrayList<Square>()
    private val factor get() = scales.factor
    /** Blurred Finders that the last [run] accepted, for diagnostics. */
    private var blurredFinders = emptyList<String>()

    /** Binarizations that the last [run] needed. */
    private var used = 0
    /** No stage of [run] was left out. */
    private var exhausted = false
    /** Symbol whose outlines [add] ignores. */
    private var excluded: ImageQuad? = null

    /** Adds the squares of one binarization to those found before. False when it finds nothing new. */
    private fun add(limit: Int, box: Int, squareness: Double = .80): Boolean {
        if (min(image.width, image.height) < 21 || scales.flat) return false
        if (scales.sourceBytes > maxWorkingBytes) { memoryLimited = true; return false }
        val contours = CurvedFinderContours(scales.source, inverted, maxWorkingBytes - scales.sourceBytes, scaleLimits = listOf(limit), fastConvolution = true,
            boxDivisor = box, minimumSquareness = squareness, shared = shared, stopped = stopped)
        val found = contours.squares().flatten()
        memoryLimited = memoryLimited || contours.memoryLimited
        var added = false
        for (q in found) {
            val outline = if (factor > 1) q.map { PointD((it.x + .5) / factor - .5, (it.y + .5) / factor - .5) } else q
            val square = Square(clockwise(outline))
            if (excluded?.let { inside(it, square.center) } == true) continue
            if (squares.any { it.center.distanceTo(square.center) < .3 * it.side && square.side in .7 * it.side..1.4 * it.side }) continue
            // Outlines join pixel centers of a reduced image. Measure the edges again on the image itself.
            val measured = FinderCornerFit.corners(square.center, square.corners, ::brightness)?.let(::Square)
                ?.takeIf { it.side in .8 * square.side..1.4 * square.side && it.center.distanceTo(square.center) < .15 * square.side }
            val pixel = max(image.width, image.height) / limit.toDouble()
            squares += measured ?: Square(square.corners.map { square.center + (it - square.center) * (1 + pixel / square.side) })
            added = true
        }
        return added
    }

    /** Proposals of the first binarization that makes one of them reliable, best first. */
    internal fun run(passes: Int = PASSES.size): List<Proposal> {
        var all = emptyList<Proposal>()
        for ((limit, box) in PASSES.take(passes)) {
            used++
            if (stopped()) return emptyList()
            if (!add(limit, box)) continue
            all = proposals()
            if (all.any { it.reliable }) return all
        }
        if (passes < PASSES.size) return all
        exhausted = true
        return blurred() ?: all
    }

    /** Whether the stages that [run] left out give a reliable grid outside [found]. */
    private fun showsAnother(found: ImageQuad): Boolean {
        if (exhausted) return false
        excluded = found
        squares.removeAll { inside(found, it.center) }
        for ((limit, box) in PASSES.drop(used)) {
            if (stopped()) return false
            if (add(limit, box) && proposals().any { it.reliable }) return true
        }
        return blurred().orEmpty().any { it.reliable }
    }

    /** Blur moves the outlines, so their squares are fitted again as blurred Finders. */
    private fun blurred(): List<Proposal>? {
        val fitted = ArrayList<Square>(); val notes = ArrayList<String>(); var examined = 0
        fun fitNew() {
            while (examined < squares.size && !stopped()) {
                val fit = BlurredFinderFit.fit(squares[examined++].corners) { x, y -> brightness(x, y) } ?: continue
                val next = Square(fit.corners)
                if (fitted.any { it.center.distanceTo(next.center) < .3 * it.side }) continue
                fitted += next
                notes += "${next.center.x.toInt()},${next.center.y.toInt()} blur=${diagnosticNumber(fit.sigma)} fit=${diagnosticNumber(fit.correlation)}"
            }
        }
        fitNew()
        // With two Finders confirmed, rounder outlines may show the third. The fit rejects the others.
        if (fitted.size == 2) for ((limit, box) in PASSES) {
            if (stopped()) return null
            if (add(limit, box, .5)) fitNew()
            if (fitted.size > 2) break
        }
        blurredFinders = notes
        if (stopped() || fitted.size < 3) return null
        squares.clear(); squares += fitted
        // Blur leaves an error of some tenths of a module, which alignment patterns beside the timing patterns correct.
        return proposals().take(6).map { proposal ->
            if (proposal.confirmed || proposal.geometry.version < 7) proposal
            else aligned(proposal, remeasure = true).takeIf { it.timing > proposal.timing } ?: proposal
        }.sortedByDescending { it.score }
    }

    private fun proposals(): List<Proposal> {
        val out = ArrayList<Proposal>()
        val largest = squares.sortedByDescending { it.side }.take(14)
        for (a in largest) for (b in largest) for (c in largest) {
            if (a === b || b === c || a === c || stopped()) continue
            val u = b.center - a.center; val v = c.center - a.center
            val du = hypot(u.x, u.y); val dv = hypot(v.x, v.y)
            if ((u.x * v.y - u.y * v.x) / (du * dv) < .3 || max(du, dv) > 3.5 * min(du, dv)) continue
            if (maxOf(a.side, b.side, c.side) > 2.5 * minOf(a.side, b.side, c.side)) continue
            val guess = (sqrt(14 * du / (a.side + b.side) * (14 * dv / (a.side + c.side))) - 10) / 4
            if (guess < .2 || guess > 44) continue
            val corner = listOf(a, b, c)
            if (guess >= 5) {
                // Version information lies beside the Finders and does not depend on the distant parts of the grid.
                val read = fit(corner, guess.roundToInt().coerceIn(7, 40), 4.0)?.let(::versionInformation)
                if (read != null) { proposal(corner, read, confirmed = true)?.let(out::add); continue }
            }
            val reach = 1 + guess * .25
            for (version in (guess - reach).roundToInt().coerceAtLeast(1)..(guess + reach).roundToInt().coerceAtMost(40))
                proposal(corner, version, confirmed = false)?.let(out::add)
        }
        return out.sortedByDescending { it.score }
    }

    /** Module centers at the corners of the three Finders that [base] predicts, or null unless all are found. */
    fun finderCorners(base: GridGeometry): List<CurvedFinderContours.Observation>? {
        val span = base.dimension - 7.0
        for ((limit, box) in PASSES) {
            if (stopped()) return null
            if (!add(limit, box)) continue
            val chosen = origins(span).map { origin ->
                val center = base.moduleToImage(origin.x + 3, origin.y + 3)
                val expected = 7 * base.localModulePitch(origin.x + 3, origin.y + 3)
                val reach = max(1.2 * expected, .1 * base.dimension * expected / 7)
                val near = squares.filter { it.side in .6 * expected..1.6 * expected && it.center.distanceTo(center) < reach }
                    .sortedBy { it.center.distanceTo(center) }
                // Two outlines at similar distances do not establish the Finder.
                near.firstOrNull()?.takeIf { near.size < 2 || near[1].center.distanceTo(center) - it.center.distanceTo(center) > .1 * expected }
            }
            if (chosen.any { it == null } || chosen.distinct().size < 3) continue
            val maps = chosen.zip(origins(span)).map { (found, origin) ->
                val square = found!!
                val center = base.moduleToImage(origin.x + 3, origin.y + 3)
                val corners = ordered(square, OUTER.map { square.center + base.moduleToImage(origin.x + it.x, origin.y + it.y) - center })
                try { Homography.fromCorrespondences(OUTER, corners) } catch (_: IllegalArgumentException) { null }
            }
            // Dirt or a fold can distort an outline, so its square must also show the pattern of a Finder.
            if (maps.any { it == null || finderMatch(it) < MINIMUM_MATCH }) continue
            return maps.zip(origins(span)).flatMap { (local, origin) -> INNER.map { CurvedFinderContours.Observation(origin + it, local!!.map(it)) } }
        }
        return null
    }

    /** Clockwise outlines found so far that also show the pattern of a Finder. */
    internal fun finderOutlines(): List<List<PointD>> = squares.map { it.corners }.filter { corners ->
        val map = try { Homography.fromCorrespondences(OUTER, corners) } catch (_: IllegalArgumentException) { null }
        map != null && finderMatch(map) >= PAIR_MATCH }

    /** Correlation of the 7 x 7 modules that [map] places with those of a Finder. */
    private fun finderMatch(map: Homography): Double {
        val values = DoubleArray(49) { val p = map.map((it % 7).toDouble(), (it / 7).toDouble()); brightness(p.x, p.y) ?: return -1.0 }
        val mean = values.average(); var covariance = 0.0; var variance = 0.0
        // Sixteen of the 49 modules are light.
        for ((i, value) in values.withIndex()) {
            val light = max(abs(i % 7 - 3), abs(i / 7 - 3)) == 2
            covariance += (value - mean) * ((if (light) 1.0 else 0.0) - 16.0 / 49); variance += (value - mean) * (value - mean)
        }
        return if (variance < 49) -1.0 else covariance / sqrt(variance * 16 * 33 / 49)
    }

    private fun origins(span: Double) = listOf(PointD(0.0, 0.0), PointD(span, 0.0), PointD(0.0, span))
    /** The corners of [square] in the order that fits [expected], which runs counterclockwise on a mirrored grid. */
    private fun ordered(square: Square, expected: List<PointD>): List<PointD> {
        val orders = (0..3).flatMap { start -> listOf(1, 3).map { step -> List(4) { square.corners[(start + step * it) % 4] } } }
        return orders.minBy { order -> (0..3).sumOf { order[it].distanceTo(expected[it]) } }
    }

    /** [corner] holds the squares at the top left, top right and bottom left. */
    private fun fit(corner: List<Square>, version: Int, tolerance: Double): Fit? {
        val span = 10.0 + 4 * version
        val ux = (corner[1].center - corner[0].center) * (1 / span); val uy = (corner[2].center - corner[0].center) * (1 / span)
        val module = ArrayList<PointD>(12); val measured = ArrayList<PointD>(12)
        for ((square, origin) in corner.zip(origins(span))) {
            module += OUTER.map { it + origin }
            measured += ordered(square, OUTER.map { square.center + ux * (it.x - 3) + uy * (it.y - 3) })
        }
        val flat = FinderCornerFit.leastSquares(module, measured) ?: return null
        val pitch = corner.sumOf { it.side } / 21
        val residual = residual(module, measured, flat, pitch)
        if (!residual.isFinite() || residual > tolerance) return null
        val landmarks = ArrayList<WarpLandmark>(12)
        val fit = Fit(version, module, measured, flat, pitch, landmarks)
        // Landmarks lie on module centers: map each corner half a module inward along its own square.
        for ((k, origin) in origins(span).withIndex()) {
            val local = try { Homography.fromCorrespondences(module.subList(4 * k, 4 * k + 4), measured.subList(4 * k, 4 * k + 4)) }
                catch (_: IllegalArgumentException) { return null }
            for (p in INNER) landmarks += fit.landmark(origin + p, local.map(origin + p))
        }
        return fit
    }
    private fun residual(module: List<PointD>, measured: List<PointD>, flat: Homography, pitch: Double) =
        sqrt(module.indices.sumOf { val d = flat.map(module[it]).distanceTo(measured[it]); d * d } / module.size) / pitch

    private fun proposal(corner: List<Square>, version: Int, confirmed: Boolean): Proposal? {
        val fit = fit(corner, version, if (confirmed) 4.0 else 1.6) ?: return null
        val geometry = geometry(fit.flat, version, fit.pitch) ?: return null
        val warp = warp(fit.landmarks) ?: return null
        val axes = timing(fit, warp)
        return Proposal(geometry, residual(fit.module, fit.measured, fit.flat, fit.pitch), axes.average(), axes.min(), confirmed, fit)
    }

    /** The version that both information blocks give, with at most four wrong modules in all. */
    private fun versionInformation(fit: Fit): Int? {
        if (geometry(fit.flat, fit.version, fit.pitch) == null) return null
        val warp = warp(fit.landmarks) ?: return null
        val reads = listOf(false, true).map { transposed ->
            val values = (0..17).map { k ->
                val u = fit.last - 10 + k % 3; val v = (k / 3).toDouble()
                (if (transposed) module(fit, warp, v, u) else module(fit, warp, u, v)) ?: return null
            }
            val sorted = values.sorted(); val cut = (sorted[1] + sorted[16]) / 2
            nearestVersion(values.foldIndexed(0) { k, bits, value -> if (value < cut) bits or (1 shl k) else bits }) ?: return null
        }
        return reads[0].first.takeIf { it == reads[1].first && reads[0].second + reads[1].second <= 4 }
    }

    /** Mean dark-on-light brightness of the middle of one module on the curved map. */
    private fun module(fit: Fit, warp: ThinPlateWarp, x: Double, y: Double): Double? {
        var sum = 0.0
        for (j in -1..1) for (i in -1..1) {
            val mx = x + i * .22; val my = y + j * .22
            val p = fit.flat.map(mx, my) + warp.offset(mx / fit.last, my / fit.last)
            sum += brightness(p.x, p.y) ?: return null
        }
        return sum / 9
    }

    /** How clearly black and white alternate along each timing pattern, 1 being perfect and 0 random. */
    private fun timing(fit: Fit, warp: ThinPlateWarp): List<Double> = listOf(false, true).map { vertical ->
        val line = (6..4 * fit.version + 10).map { if (vertical) module(fit, warp, 6.0, it.toDouble()) else module(fit, warp, it.toDouble(), 6.0) }
        var sum = 0.0
        for (k in 1 until line.size - 1) {
            val before = line[k - 1] ?: continue; val here = line[k] ?: continue; val after = line[k + 1] ?: continue
            val contrast = (before + after) / 2 - here
            // Module 6 + k is black when k is even.
            sum += (if (k % 2 == 0) contrast else -contrast) / (abs(contrast) + 6)
        }
        sum / (line.size - 2)
    }

    private fun geometry(flat: Homography, version: Int, pitch: Double): GridGeometry? = try {
        val last = 16.0 + 4 * version
        val quad = ImageQuad(flat.map(0.0, 0.0), flat.map(last, 0.0), flat.map(last, last), flat.map(0.0, last))
        val p = quad.asList()
        if ((0..3).any { cross(p[(it + 1) % 4] - p[it], p[(it + 2) % 4] - p[(it + 1) % 4]) <= 0 }) null
        else GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
    } catch (_: IllegalArgumentException) { null }
    private fun warp(landmarks: List<WarpLandmark>) = try { ThinPlateWarp(landmarks) } catch (_: IllegalArgumentException) { null }

    /** [proposal] fitted also to the alignment patterns, which lie closest to the corner without a Finder. */
    private fun aligned(proposal: Proposal, remeasure: Boolean = false, found: (Int) -> Unit = {}): Proposal {
        val fit = proposal.fit
        val centers = alignmentCenters(fit.version); val far = fit.last - 8
        val remaining = centers.flatMap { x -> centers.map { y -> PointD(x.toDouble(), y.toDouble()) } }
            .filterNot { (it.x <= 8 && it.y <= 8) || (it.x >= far && it.y <= 8) || (it.x <= 8 && it.y >= far) }.toMutableList()
        val patterns = ArrayList<Pair<PointD, PointD>>(); val known = fit.module.toMutableList()
        var warp = warp(fit.landmarks) ?: return proposal
        // Follow the patterns outward from the Finders: each one improves the prediction of the next.
        while (remaining.isNotEmpty() && !stopped()) {
            val next = remaining.minBy { p -> known.minOf { it.distanceTo(p) } }; remaining -= next
            val current = warp
            val at = alignmentNear(next) { x, y -> fit.flat.map(x, y) + current.offset(x / fit.last, y / fit.last) } ?: continue
            warp = warp(fit.landmarks + (patterns + (next to at)).map { (m, p) -> fit.landmark(m, p) }) ?: continue
            known += next; patterns += next to at
        }
        found(patterns.size)
        if (patterns.isEmpty()) return proposal
        // One pattern counts as much as one Finder.
        val points = patterns.flatMap { pattern -> List(if (patterns.size < 4) 4 else 1) { pattern } }
        val flat = FinderCornerFit.leastSquares(fit.module + points.map { it.first }, fit.measured + points.map { it.second }) ?: return proposal
        return proposal.with(geometry(flat, fit.version, fit.pitch) ?: return proposal, if (remeasure) timing(fit, warp) else null)
    }

    /** Center of the alignment pattern up to three modules from [at], by correlation with its 5 x 5 modules. */
    private fun alignmentNear(at: PointD, map: (Double, Double) -> PointD): PointD? {
        val o = map(at.x, at.y)
        val ax = (map(at.x + 2, at.y) - map(at.x - 2, at.y)) * .25; val ay = (map(at.x, at.y + 2) - map(at.x, at.y - 2)) * .25
        fun score(dx: Double, dy: Double, sub: DoubleArray): Double {
            var sum = 0.0; var squared = 0.0; var covariance = 0.0; var count = 0
            for (j in -2..2) for (i in -2..2) {
                val light = max(abs(i), abs(j)) == 1
                for (v in sub) for (u in sub) {
                    val x = i + dx + u; val y = j + dy + v
                    val value = brightness(o.x + ax.x * x + ay.x * y, o.y + ax.y * x + ay.y * y) ?: return -1.0
                    sum += value; squared += value * value; count++
                    // Eight of the 25 modules are light.
                    covariance += value * ((if (light) 1.0 else 0.0) - .32)
                }
            }
            val variance = squared / count - (sum / count) * (sum / count)
            return if (variance < 60) -1.0 else covariance / count / sqrt(variance * .32 * .68)
        }
        var bx = 0.0; var by = 0.0; var best = -1.0
        val middle = doubleArrayOf(0.0); val spread = doubleArrayOf(-.3, 0.0, .3)
        for (j in -9..9) for (i in -9..9) {
            val s = score(i / 3.0, j / 3.0, middle) - .01 * (i * i + j * j) / 9
            if (s > best) { best = s; bx = i / 3.0; by = j / 3.0 }
        }
        var step = .2; best = score(bx, by, spread)
        while (step > .04) {
            var mx = bx; var my = by
            for (j in -1..1) for (i in -1..1) {
                val s = score(bx + i * step, by + j * step, spread)
                if (s > best) { best = s; mx = bx + i * step; my = by + j * step }
            }
            if (mx == bx && my == by) step /= 2 else { bx = mx; by = my }
        }
        return if (best < .72) null else PointD(o.x + ax.x * bx + ay.x * by, o.y + ax.y * bx + ay.y * by)
    }

    /** Luminance with dark modules low for either polarity. */
    private fun brightness(x: Double, y: Double): Double? = interpolated(image, x, y)?.let { if (inverted) 255 - it else it }

    companion object {
        /** Longer image side and window divisor of each binarization; 0 selects the Gaussian window. */
        private val PASSES = listOf(640 to 14, 640 to 0, 640 to 7, 384 to 0, 960 to 28)
        private const val MINIMUM_MATCH = .7
        private const val PAIR_MATCH = .85
        /** Outer corners of a Finder and the centers of its corner modules, clockwise from the top left. */
        private val OUTER = listOf(PointD(-.5, -.5), PointD(6.5, -.5), PointD(6.5, 6.5), PointD(-.5, 6.5))
        private val INNER = listOf(PointD(0.0, 0.0), PointD(6.0, 0.0), PointD(6.0, 6.0), PointD(0.0, 6.0))

        /**
         * The best grid whose timing patterns or version information confirm it, or null. A comparable rival, or one of
         * [boundaries] around another symbol, makes the choice ambiguous. Without any such grid, [onOutlines] receives the
         * outlines of single Finders, first of dark and then of light symbols.
         */
        internal fun find(image: LumaImage, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation,
            trace: GridEstimationTrace? = null, onOutlines: (List<List<List<PointD>>>) -> Unit = {}): InitialGridEstimate? {
            val scales = Scales(image); val shared = CurvedFinderContours.Shared()
            val searches = listOf(false, true).map {
                ContourGridSearch(image, it, CurvedFinderContours.DEFAULT_WORKING_BYTES, scales, shared) { cancellation.isCancelled() }
            }
            val found = ArrayList<Pair<ContourGridSearch, Proposal>>()
            for (search in searches) {
                // Once one polarity gives a grid, the other needs only the same effort to show a second symbol.
                val all = if (found.isEmpty()) search.run() else search.run(found[0].first.used); cancellation.check()
                if (search.blurredFinders.isNotEmpty()) trace?.record("CONTOUR_BLURRED", "inverted=${search.inverted} ${search.blurredFinders}")
                all.filter { it.reliable }.mapTo(found) { search to it }
            }
            val (search, best) = found.maxByOrNull { it.second.score }
                ?: run { onOutlines(searches.map { it.finderOutlines() }); return null }
            // A symbol at another place is a rival however well it scores, a different grid here only with a similar score.
            val rival = found.map { it.second }.firstOrNull { apart(best.geometry, it.geometry) ||
                best.score - it.score < .15 && !same(best.geometry, it.geometry) }
            val outside = !encloses(best.geometry.imageQuad!!, boundaries)
            trace?.record("CONTOUR_GRID", "inverted=${search.inverted} outlines=${search.squares.size} proposals=${found.size} ${best.describe()} " +
                "rival=${rival?.geometry?.version} otherBoundary=$outside corners=${best.geometry.imageQuad?.asList()}")
            if (rival != null || outside) return null
            // A second symbol may need stages that the first one did not, whatever its polarity.
            val other = searches.firstOrNull { it.showsAnother(best.geometry.imageQuad!!) }; cancellation.check()
            if (other != null) { trace?.record("CONTOUR_GRID", "rejected=ANOTHER_SYMBOL inverted=${other.inverted}"); return null }
            val grid = search.aligned(best) { trace?.record("CONTOUR_ALIGNMENT", "patterns=$it") }
            cancellation.check()
            return InitialGridEstimate(grid.geometry.version, grid.geometry.imageQuad!!, InitialGridSource.FINDER_OUTLINE, grid.finders(),
                if (search.inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL)
        }

        internal fun interpolated(image: LumaImage, x: Double, y: Double): Double? {
            if (x < 0 || y < 0 || x > image.width - 1.001 || y > image.height - 1.001) return null
            val i = x.toInt(); val j = y.toInt(); val f = x - i; val g = y - j
            return (image.luma(i, j) * (1 - f) + image.luma(i + 1, j) * f) * (1 - g) +
                (image.luma(i, j + 1) * (1 - f) + image.luma(i + 1, j + 1) * f) * g
        }

        /** Whether the middle of each of [boundaries] lies within [grid]. */
        internal fun encloses(grid: ImageQuad, boundaries: List<ImageQuad>) = boundaries.all { inside(grid, middle(it)) }
        private fun middle(q: ImageQuad) = q.asList().let { c -> PointD(c.sumOf { it.x } / 4, c.sumOf { it.y } / 4) }
        private fun apart(a: GridGeometry, b: GridGeometry) =
            !inside(a.imageQuad!!, middle(b.imageQuad!!)) && !inside(b.imageQuad, middle(a.imageQuad))
        internal fun alignmentCenters(version: Int): List<Int> {
            if (version == 1) return emptyList()
            val count = version / 7 + 2
            val step = if (version == 32) 26 else (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2
            return listOf(6) + (count - 2 downTo 0).map { 4 * version + 10 - it * step }
        }
        /** Nearest version codeword and its distance, or null beyond the three errors that the code can correct. */
        private fun nearestVersion(bits: Int): Pair<Int, Int>? = (7..40).map { version ->
            var remainder = version shl 12
            for (k in 17 downTo 12) if (remainder shr k and 1 == 1) remainder = remainder xor (0x1f25 shl (k - 12))
            version to ((version shl 12 or remainder) xor bits).countOneBits()
        }.minBy { it.second }.takeIf { it.second <= 3 }
        private fun same(a: GridGeometry, b: GridGeometry): Boolean {
            if (a.version != b.version) return false
            val p = a.imageQuad!!.asList(); val q = b.imageQuad!!.asList()
            return listOf(0, 1, 3).all { p[it].distanceTo(q[it]) < 1.5 * p[0].distanceTo(p[1]) / (a.dimension - 1) }
        }
        internal fun inside(q: ImageQuad, p: PointD): Boolean =
            q.asList().let { c -> (0..3).all { cross(c[(it + 1) % 4] - c[it], p - c[it]) > 0 } }
        private fun cross(a: PointD, b: PointD) = a.x * b.y - a.y * b.x
        private fun clockwise(q: List<PointD>) = if (q.indices.sumOf { cross(q[it], q[(it + 1) % 4]) } >= 0) q else q.reversed()
    }
}
