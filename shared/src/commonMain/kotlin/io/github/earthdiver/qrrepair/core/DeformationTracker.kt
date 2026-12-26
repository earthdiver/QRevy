package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Follows a smooth deformation from the Finders across the symbol. The cells read so far are drawn as an ideal symbol,
 * and the grid moves to where this drawing fits the image best. The area grows from the Finders, so each part starts
 * close to its place. Only the image decides the cells: neither the payload nor cell edits take part.
 */
class DeformationTracker(private val image: LumaImage, private val inverted: Boolean, private val stopped: () -> Boolean) {
    /** [knownError] is the share of wrong colors among the readable cells whose color the standard fixes. */
    class Result(val geometry: GridGeometry, val knownError: Double)

    /**
     * [finders] are module centers at Finder corners with their image positions; [alignment] the alignment pattern
     * centers. The grid starts from the bending that the Finders show, or else from [start].
     */
    fun track(base: GridGeometry, finders: List<Pair<PointD, PointD>>, alignment: IntArray, start: GridGeometry? = null): Result? {
        if (base.warp != null || finders.size < 8 || stopped()) return null
        // Degenerate positions have no usable projective map.
        return try { Tracking(base.version, finders, alignment).run(base, start) } catch (_: IllegalArgumentException) { null }
    }

    private inner class Tracking(version: Int, private val finders: List<Pair<PointD, PointD>>, alignment: IntArray) {
        private val n = 17 + 4 * version
        /** Cells of the drawing: the symbol and one light cell around it. */
        private val cells = n + 2
        private val side = cells * SCALE
        private val known = UniformRegionDetector.fixedPatternTemplate(n, alignment)
        private val dark = BooleanArray(cells * cells); private val weight = DoubleArray(cells * cells)
        /** How far the tones around each cell tell its color: 0 on a flat area, 1 from [MIN_CONTRAST] on. */
        private val clear = DoubleArray(cells * cells)
        private val coefficients = Array(2) { DoubleArray(TERMS.size) }
        /** Terms at the center of each cell, and Chebyshev polynomials at each sample column, which are the same for rows. */
        private val centers = Array(cells * cells) { terms(it % cells - 1.0, it / cells - 1.0) }
        private val samples = Array(side) { chebyshev(2 * ((it + .5) / SCALE - 1) / n - 1) }
        private lateinit var flat: Homography
        private lateinit var source: LumaImage
        private var reduction = 1

        fun run(base: GridGeometry, start: GridGeometry?): Result? {
            flat = FinderCornerFit.leastSquares(finders.map { it.first }, finders.map { it.second }) ?: return null
            val back = flat.inverse()
            reduction = reduction(base); source = reduced(reduction)
            val at = finders.map { terms(it.first.x, it.first.y) }
            val shift = finders.map { (module, point) -> back.map(point) - module }
            if (start == null) solveStart(at, shift, TERMS.indices.filter { TERMS[it].first <= 1 && TERMS[it].second <= 1 }, .05) else {
                val mesh = (0 until 81).map { PointD(it % 9 * (n - 1) / 8.0, it / 9 * (n - 1) / 8.0) }
                solveStart(mesh.map { terms(it.x, it.y) }, mesh.map { back.map(start.moduleToImage(it.x, it.y)) - it }, TERMS.indices.toList(), 1e-4)
            }
            for (step in 0 until GROWTH) {
                val degree = min(DEGREE, 1 + step * DEGREE / (GROWTH - 1))
                val front = 2 + (n + 2.0) * step / (GROWTH - 1)
                repeat(3) { if (!improve(degree, front, at, shift)) return null }
            }
            for (round in 0 until 6) { if (!improve(DEGREE, null, at, shift)) return null; if (moved < .01) break }
            read(normalized(sampled() ?: return null), final = true)
            var wrong = 0; var total = 0; var fixed = 0
            for (y in 0 until n) for (x in 0 until n) {
                val expected = known[y * n + x]
                if (expected != UniformRegionDetector.DARK && expected != UniformRegionDetector.LIGHT) continue
                fixed++; if (clear[(y + 1) * cells + x + 1] < .5) continue
                total++
                if (dark[(y + 1) * cells + x + 1] != (expected == UniformRegionDetector.DARK)) wrong++
            }
            // The drawing settles somewhere on any image. Without the fixed patterns that place means nothing.
            if (2 * total <= fixed || wrong > MAX_KNOWN_ERROR * total) return null
            return Result(geometry(base) ?: return null, wrong.toDouble() / total)
        }

        private fun position(x: Double, y: Double): PointD {
            val b = terms(x, y); var u = x; var v = y
            for (k in b.indices) { u += coefficients[0][k] * b[k]; v += coefficients[1][k] * b[k] }
            return flat.map(u, v)
        }

        /** The polynomial map as a projective map and the bending that remains on a coarse mesh. */
        private fun geometry(base: GridGeometry): GridGeometry? {
            val last = n - 1.0
            val quad = ImageQuad(position(0.0, 0.0), position(last, 0.0), position(last, last), position(0.0, last))
            val straight = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)), quad.asList())
            val landmarks = (0 until MESH * MESH).map { i ->
                val u = (i % MESH) / (MESH - 1.0); val v = (i / MESH) / (MESH - 1.0)
                WarpLandmark(PointD(u, v), position(u * last, v * last) - straight.map(u * last, v * last), 1e-6)
            }
            return base.copy(imageQuad = quad, model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(landmarks)).reanchored().takeIf { it.hasUsableWarp() }
        }

        private fun terms(x: Double, y: Double): DoubleArray {
            val tx = chebyshev((2 * x + 1) / n - 1); val ty = chebyshev((2 * y + 1) / n - 1)
            return DoubleArray(TERMS.size) { tx[TERMS[it].first] * ty[TERMS[it].second] }
        }
        private fun chebyshev(t: Double) = doubleArrayOf(1.0, t, 2 * t * t - 1, (4 * t * t - 3) * t, 8 * t * t * (t * t - 1) + 1)

        /** Least squares with little [stiffness] against bending. */
        private fun solveStart(at: List<DoubleArray>, shift: List<PointD>, use: List<Int>, stiffness: Double) {
            val a = Array(use.size) { i -> DoubleArray(use.size + 2) { j ->
                if (j < use.size) at.sumOf { it[use[i]] * it[use[j]] } + if (i == j) 1e-3 + stiffness * bend(use[i]) else 0.0
                else at.indices.sumOf { at[it][use[i]] * if (j == use.size) shift[it].x else shift[it].y } } }
            if (eliminate(a)) for ((i, k) in use.withIndex()) { coefficients[0][k] = a[i][use.size]; coefficients[1][k] = a[i][use.size + 1] }
        }

        private var moved = 0.0
        /** One damped step of the drawing toward the image within [front] modules from the Finders. False when stopped. */
        private fun improve(degree: Int, front: Double?, at: List<DoubleArray>, shift: List<PointD>): Boolean {
            if (stopped()) return false
            val seen = normalized(sampled() ?: return false)
            read(seen, final = false)
            val drawn = blurred(drawing(), .22 * SCALE)
            val smooth = blurred(seen, .18 * SCALE)
            val use = TERMS.indices.filter { TERMS[it].first <= degree && TERMS[it].second <= degree && TERMS[it].first + TERMS[it].second <= degree + 1 }
            val m = use.size
            val system = Array(2 * m) { DoubleArray(2 * m + 1) }
            for (cy in 0 until cells) for (cx in 0 until cells) {
                val cell = cy * cells + cx
                val b = centers[cell]
                val fade = if (front == null) 1.0 else exp(-max(0.0, max(0.0, min(cx, cy) - 8.0) - front) / 2)
                if (fade < 1e-4) continue
                var xx = 0.0; var xy = 0.0; var yy = 0.0; var ex = 0.0; var ey = 0.0
                for (y in cy * SCALE until (cy + 1) * SCALE) for (x in cx * SCALE until (cx + 1) * SCALE) {
                    val e = (drawn[y * side + x] - smooth[y * side + x]).toDouble(); val r = e / .35
                    val w = 1 / (1 + r * r)
                    val x0 = max(0, x - 1); val x1 = min(side - 1, x + 1); val y0 = max(0, y - 1); val y1 = min(side - 1, y + 1)
                    // Mean slope of the image and the drawing, in modules.
                    val gx = (smooth[y * side + x1] - smooth[y * side + x0] + drawn[y * side + x1] - drawn[y * side + x0]) * (SCALE / 4.0)
                    val gy = (smooth[y1 * side + x] - smooth[y0 * side + x] + drawn[y1 * side + x] - drawn[y0 * side + x]) * (SCALE / 4.0)
                    xx += w * gx * gx; xy += w * gx * gy; yy += w * gy * gy; ex += w * gx * e; ey += w * gy * e
                }
                val f = fade * weight[cell]
                for (i in 0 until m) {
                    val bi = b[use[i]] * f
                    system[i][2 * m] += bi * ex; system[m + i][2 * m] += bi * ey
                    for (j in 0 until m) {
                        val bij = bi * b[use[j]]
                        system[i][j] += bij * xx; system[i][m + j] += bij * xy; system[m + i][m + j] += bij * yy
                    }
                }
            }
            for (i in 0 until m) for (j in 0 until m) system[m + i][j] = system[j][m + i]
            val mean = (0 until 2 * m).sumOf { system[it][it] } / (2 * m)
            for (part in 0..1) for (i in 0 until m) {
                val row = system[part * m + i]; val stiffness = .002 * bend(use[i]) * mean; val c = coefficients[part]
                row[part * m + i] += stiffness + 1e-6
                row[2 * m] -= stiffness * c[use[i]]
                for ((b, d) in at.zip(shift)) {
                    // The Finder corners stay where they were measured. All terms place them, also those that rest in this step.
                    val held = b.indices.sumOf { b[it] * c[it] }
                    row[2 * m] += HOLD * b[use[i]] * ((if (part == 0) d.x else d.y) - held)
                    for (j in 0 until m) row[part * m + j] += HOLD * b[use[i]] * b[use[j]]
                }
            }
            if (!eliminate(system)) return false
            moved = 0.0
            for (cell in 0 until cells * cells) for (part in 0..1) {
                var d = 0.0; for (i in 0 until m) d += centers[cell][use[i]] * system[part * m + i][2 * m]
                moved = max(moved, abs(d))
            }
            val scale = min(1.0, .6 / max(moved, 1e-9))
            for (part in 0..1) for (i in 0 until m) coefficients[part][use[i]] += scale * system[part * m + i][2 * m]
            return true
        }

        private fun drawing(): FloatArray {
            val out = FloatArray(side * side)
            for (y in 0 until side) for (cx in 0 until cells) if (!dark[y / SCALE * cells + cx])
                for (x in cx * SCALE until (cx + 1) * SCALE) out[y * side + x] = 1f
            return out
        }

        /** The image along the current map, [SCALE] samples per cell. */
        private fun sampled(): FloatArray? {
            val out = FloatArray(side * side)
            for (y in 0 until side) {
                if (y % 32 == 0 && stopped()) return null
                val v = (y + .5) / SCALE - 1.5; val ty = samples[y]
                val du = DoubleArray(DEGREE + 1); val dv = DoubleArray(DEGREE + 1)
                for ((k, t) in TERMS.withIndex()) { du[t.first] += coefficients[0][k] * ty[t.second]; dv[t.first] += coefficients[1][k] * ty[t.second] }
                for (x in 0 until side) {
                    val tx = samples[x]; var u = (x + .5) / SCALE - 1.5; var w = v
                    for (i in 0..DEGREE) { u += du[i] * tx[i]; w += dv[i] * tx[i] }
                    val z = flat.h31 * u + flat.h32 * w + 1
                    if (abs(z) < 1e-9) return null
                    out[y * side + x] = brightness((flat.h11 * u + flat.h12 * w + flat.h13) / z, (flat.h21 * u + flat.h22 * w + flat.h23) / z)
                }
            }
            return out
        }
        private fun brightness(px: Double, py: Double): Float {
            val x = ((px + .5) / reduction - .5).coerceIn(0.0, source.width - 1.001); val y = ((py + .5) / reduction - .5).coerceIn(0.0, source.height - 1.001)
            val i = x.toInt(); val j = y.toInt(); val f = x - i; val g = y - j
            val value = (source.luma(i, j) * (1 - f) + source.luma(i + 1, j) * f) * (1 - g) + (source.luma(i, j + 1) * (1 - f) + source.luma(i + 1, j + 1) * f) * g
            return (if (inverted) 255 - value else value).toFloat()
        }

        /** Brightness between the darkest and the lightest tones of the nine cells around, 0 to about 1. */
        private fun normalized(values: FloatArray): FloatArray {
            val soft = blurred(values, .25 * SCALE)
            val low = FloatArray(cells * cells) { Float.MAX_VALUE }; val high = FloatArray(cells * cells) { -Float.MAX_VALUE }
            for (y in 0 until side) for (x in 0 until side) {
                val c = y / SCALE * cells + x / SCALE; val v = soft[y * side + x]
                if (v < low[c]) low[c] = v; if (v > high[c]) high[c] = v
            }
            val lo = around(around(low) { a, b -> min(a, b) }, null); val hi = around(around(high) { a, b -> max(a, b) }, null)
            for (cell in clear.indices) clear[cell] = ((hi[cell] - lo[cell]) / MIN_CONTRAST).toDouble().coerceIn(0.0, 1.0)
            val out = FloatArray(side * side)
            for (y in 0 until side) {
                val v = ((y + .5) / SCALE - .5).coerceIn(0.0, cells - 1.001); val j = v.toInt(); val g = (v - j).toFloat()
                for (x in 0 until side) {
                    val u = ((x + .5) / SCALE - .5).coerceIn(0.0, cells - 1.001); val i = u.toInt(); val f = (u - i).toFloat(); val c = j * cells + i
                    fun mix(a: FloatArray) = (a[c] * (1 - f) + a[c + 1] * f) * (1 - g) + (a[c + cells] * (1 - f) + a[c + cells + 1] * f) * g
                    val l = mix(lo)
                    out[y * side + x] = ((values[y * side + x] - l) / max(mix(hi) - l, MIN_CONTRAST)).coerceIn(0f, 1.2f)
                }
            }
            return out
        }
        /** Extreme, or mean without [pick], of the 9 x 9 cells around each cell. */
        private fun around(values: FloatArray, pick: ((Float, Float) -> Float)?): FloatArray {
            var current = values
            for (vertical in listOf(false, true)) current = FloatArray(cells * cells).also { out ->
                for (y in 0 until cells) for (x in 0 until cells) {
                    val p = if (vertical) y else x; val from = max(0, p - 4); val to = min(cells - 1, p + 4)
                    var value = 0f
                    for (q in from..to) { val next = current[if (vertical) q * cells + x else y * cells + q]
                        value = if (q == from) next else if (pick != null) pick(value, next) else value + next }
                    out[y * cells + x] = if (pick != null) value else value / (to - from + 1)
                }
            }
            return current
        }

        /** Colors and weights of the cells after [normalized]. Fixed patterns keep their known colors unless [final]. */
        private fun read(values: FloatArray, final: Boolean) {
            for (cy in 0 until cells) for (cx in 0 until cells) {
                val cell = cy * cells + cx; val x = cx - 1; val y = cy - 1
                if (x !in 0 until n || y !in 0 until n) { dark[cell] = false; weight[cell] = .5 * clear[cell]; continue }
                val c = SCALE / 2; val row = (cy * SCALE + c) * side + cx * SCALE + c
                val mean = (values[row] + values[row - 1] + values[row - side] + values[row - side - 1]) / 4
                val fixed = known[y * n + x]
                if (!final && (fixed == UniformRegionDetector.DARK || fixed == UniformRegionDetector.LIGHT)) {
                    dark[cell] = fixed == UniformRegionDetector.DARK; weight[cell] = 1.5 * clear[cell]
                } else { dark[cell] = mean < .5; weight[cell] = min(1.0, abs(mean - .5) * 2.0) * clear[cell] }
            }
        }

        private fun blurred(values: FloatArray, sigma: Double): FloatArray {
            val radius = max(1, (3 * sigma).roundToInt())
            val kernel = FloatArray(2 * radius + 1) { exp(-(it - radius) * (it - radius) / (2 * sigma * sigma)).toFloat() }
            val sum = kernel.sum(); for (i in kernel.indices) kernel[i] /= sum
            val across = FloatArray(values.size); val out = FloatArray(values.size)
            for (y in 0 until side) {
                val row = y * side
                for (k in -radius..radius) {
                    val w = kernel[k + radius]; val from = max(0, -k); val to = min(side, side - k)
                    for (x in 0 until from) across[row + x] += w * values[row]
                    for (x in from until to) across[row + x] += w * values[row + x + k]
                    for (x in to until side) across[row + x] += w * values[row + side - 1]
                }
            }
            for (y in 0 until side) for (k in -radius..radius) {
                val row = (y + k).coerceIn(0, side - 1) * side; val w = kernel[k + radius]
                for (x in 0 until side) out[y * side + x] += w * across[row + x]
            }
            return out
        }
    }

    /** Mean of blocks of [factor] x [factor] pixels, so that few samples per cell see all of them. */
    private fun reduced(factor: Int): LumaImage {
        if (factor == 1) return image
        val w = image.width / factor; val h = image.height / factor
        return LumaImage(w, h, IntArray(w * h) { i ->
            var sum = 0
            for (y in 0 until factor) for (x in 0 until factor) sum += image.luma(i % w * factor + x, i / w * factor + y)
            sum / (factor * factor)
        })
    }

    companion object {
        /** Eight sample arrays of four bytes, the terms at the cells and samples, and the reduced image. */
        fun workingBytes(image: LumaImage, base: GridGeometry): Long {
            val cells = base.dimension + 2L; val side = cells * SCALE; val factor = reduction(base).toLong()
            return side * side * 32 + cells * cells * 208 + side * 80 + 65536 + if (factor > 1) image.pixels.size * 4L / (factor * factor) else 0
        }
        /** Keeps at least one and a half image pixels per sample. */
        private fun reduction(base: GridGeometry) = max(1, (base.localModulePitch() / (1.5 * SCALE)).toInt())

        /** Whether two grids of one version place no module more than a tenth of a module apart. */
        fun coincide(a: GridGeometry, b: GridGeometry): Boolean {
            val last = a.dimension - 1.0; val limit = .1 * a.localModulePitch()
            return a.version == b.version && (0 until 81).all { i ->
                val x = i % 9 * last / 8; val y = i / 9 * last / 8
                a.moduleToImage(x, y).distanceTo(b.moduleToImage(x, y)) <= limit
            }
        }

        /** Module centers at the corners of the three Finders. */
        fun finderModules(dimension: Int): List<PointD> = listOf(0 to 0, dimension - 7 to 0, 0 to dimension - 7).flatMap { (x, y) ->
            listOf(0 to 0, 6 to 0, 6 to 6, 0 to 6).map { (u, v) -> PointD((x + u).toDouble(), (y + v).toDouble()) } }

        private const val SCALE = 6
        private const val DEGREE = 4
        private const val GROWTH = 12
        private const val HOLD = 30.0
        private const val MESH = 7
        private const val MAX_KNOWN_ERROR = .15
        private const val MIN_CONTRAST = 12f
        /** Degrees by column and row of each Chebyshev product. */
        private val TERMS = (0..DEGREE).flatMap { i -> (0..DEGREE).filter { i + it <= DEGREE + 1 }.map { i to it } }
        private fun bend(term: Int): Double = max(0, TERMS[term].first + TERMS[term].second - 1).let { (it * it).toDouble() }

        /** Gauss-Jordan elimination of a square system with its right sides in the remaining columns. */
        private fun eliminate(a: Array<DoubleArray>): Boolean {
            val n = a.size; val width = a[0].size
            for (k in 0 until n) {
                val pivot = (k until n).maxBy { abs(a[it][k]) }; if (!(abs(a[pivot][k]) > 1e-12)) return false
                val row = a[pivot]; a[pivot] = a[k]; a[k] = row
                val d = row[k]; for (j in k until width) row[j] /= d
                for (i in 0 until n) if (i != k) { val f = a[i][k]; if (f != 0.0) for (j in k until width) a[i][j] -= f * row[j] }
            }
            return true
        }
    }
}
