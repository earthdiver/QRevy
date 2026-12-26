package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Projective boundary for a three-Finder hypothesis under strong perspective. The affine fit through
 * three Finder centers cannot represent foreshortening, so the outer square of each Finder is measured
 * and a homography is fitted to their twelve corners. The result is only a proposal: it must pass the
 * same structural checks as any other boundary.
 */
internal object FinderCornerFit {
    /** Outer symbol boundary from the measured Finder corners, or null when a Finder edge is not found. */
    fun boundary(image: LumaImage, g: GridGeometry): ImageQuad? {
        val d = g.dimension
        val origins = listOf(PointD(0.0, 0.0), PointD((d - 7).toDouble(), 0.0), PointD(0.0, (d - 7).toDouble()))
        val modulePoints = ArrayList<PointD>(12); val imagePoints = ArrayList<PointD>(12)
        for (o in origins) {
            val module = listOf(PointD(o.x - .5, o.y - .5), PointD(o.x + 6.5, o.y - .5),
                PointD(o.x + 6.5, o.y + 6.5), PointD(o.x - .5, o.y + 6.5))
            val center = try { g.moduleToImage(o.x + 3, o.y + 3) } catch (_: Exception) { return null }
            val predicted = try { module.map { g.moduleToImage(it.x, it.y) } } catch (_: Exception) { return null }
            modulePoints += module
            imagePoints += corners(center, predicted) { x, y -> sample(image, x, y) } ?: return null
        }
        val h = leastSquares(modulePoints, imagePoints) ?: return null
        val last = d - .5
        return try {
            ImageQuad(h.map(-.5, -.5), h.map(last, -.5), h.map(last, last), h.map(-.5, last))
        } catch (_: Exception) { null }
    }

    private fun sample(image: LumaImage, x: Double, y: Double): Double? {
        if (x < 0 || y < 0 || x > image.width - 1.001 || y > image.height - 1.001) return null
        val x0 = x.toInt(); val y0 = y.toInt(); val fx = x - x0; val fy = y - y0
        val a = image.luma(x0, y0); val b = image.luma(x0 + 1, y0)
        val c = image.luma(x0, y0 + 1); val e = image.luma(x0 + 1, y0 + 1)
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + e * fx) * fy
    }

    /**
     * Corners of one Finder's outer square. Rays from the dark core toward each predicted side cross
     * the light ring and the dark outer ring; the second dark-to-light transition is the outer edge.
     * Lines fitted to each side intersect at the corners. The predicted sides only aim the rays, so
     * the measured square may differ from them under perspective. [sample] gives dark-on-light brightness, or null outside the image.
     */
    fun corners(center: PointD, predicted: List<PointD>, sample: (Double, Double) -> Double?): List<PointD>? {
        val dark = sample(center.x, center.y) ?: return null
        val lines = ArrayList<DoubleArray>(4)
        for (side in 0 until 4) {
            val a = predicted[side]; val b = predicted[(side + 1) % 4]
            val points = ArrayList<PointD>()
            for (k in 1..9) {
                val s = .1 * k
                val q = PointD(a.x + (b.x - a.x) * s, a.y + (b.y - a.y) * s)
                val len = center.distanceTo(q); if (len < 3) continue
                val ux = (q.x - center.x) / len; val uy = (q.y - center.y) / len
                var light = dark
                var t = .4 * len
                while (t <= 1.6 * len) {
                    sample(center.x + ux * t, center.y + uy * t)?.let { if (it > light) light = it }
                    t += .5
                }
                if (light - dark < 30) continue
                val threshold = (dark + light) / 2
                var position = 0.0; var previous = dark; var crossings = 0; var found: Double? = null
                while (position < 2.5 * len) {
                    val next = position + .25
                    val value = sample(center.x + ux * next, center.y + uy * next) ?: break
                    if (previous < threshold && value >= threshold && ++crossings == 2) {
                        found = position + .25 * (threshold - previous) / (value - previous).coerceAtLeast(1e-9)
                        break
                    }
                    previous = value; position = next
                }
                found?.let { points += PointD(center.x + ux * it, center.y + uy * it) }
            }
            if (points.size < 4) return null
            lines += fitLine(points)
        }
        val out = (0 until 4).map { i -> intersect(lines[(i + 3) % 4], lines[i]) ?: return null }
        val size = predicted[0].distanceTo(predicted[2])
        if (out.zip(predicted).any { (p, q) -> p.distanceTo(q) > .5 * size }) return null
        return out
    }

    /** Line a*x + b*y = c through the points (total least squares). */
    private fun fitLine(p: List<PointD>): DoubleArray {
        val mx = p.sumOf { it.x } / p.size; val my = p.sumOf { it.y } / p.size
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0
        for (q in p) { val dx = q.x - mx; val dy = q.y - my; sxx += dx * dx; sxy += dx * dy; syy += dy * dy }
        val angle = .5 * atan2(2 * sxy, sxx - syy)
        val nx = -sin(angle); val ny = cos(angle)
        return doubleArrayOf(nx, ny, nx * mx + ny * my)
    }

    private fun intersect(l: DoubleArray, m: DoubleArray): PointD? {
        val det = l[0] * m[1] - l[1] * m[0]
        if (abs(det) < 1e-9) return null
        return PointD((l[2] * m[1] - l[1] * m[2]) / det, (l[0] * m[2] - l[2] * m[0]) / det)
    }

    /** Least-squares homography (h33 = 1) over normalized coordinates. */
    fun leastSquares(src: List<PointD>, dst: List<PointD>): Homography? {
        fun normalization(p: List<PointD>): DoubleArray {
            val mx = p.sumOf { it.x } / p.size; val my = p.sumOf { it.y } / p.size
            val s = p.sumOf { hypot(it.x - mx, it.y - my) } / p.size
            return doubleArrayOf(mx, my, if (s > 1e-9) sqrt(2.0) / s else 1.0)
        }
        val ns = normalization(src); val nd = normalization(dst)
        val a = Array(8) { DoubleArray(9) }
        for (k in src.indices) {
            val x = (src[k].x - ns[0]) * ns[2]; val y = (src[k].y - ns[1]) * ns[2]
            val u = (dst[k].x - nd[0]) * nd[2]; val v = (dst[k].y - nd[1]) * nd[2]
            val rows = listOf(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u),
                doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v))
            for (r in rows) for (i in 0 until 8) {
                for (j in 0 until 8) a[i][j] += r[i] * r[j]
                a[i][8] += r[i] * r[8]
            }
        }
        for (col in 0 until 8) {
            var pivot = col
            for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-12) return null
            val tmp = a[pivot]; a[pivot] = a[col]; a[col] = tmp
            for (r in 0 until 8) if (r != col) {
                val f = a[r][col] / a[col][col]
                for (j in col until 9) a[r][j] -= f * a[col][j]
            }
        }
        val h = DoubleArray(8) { a[it][8] / a[it][it] }
        // Undo the normalization: H = Td^-1 * Hn * Ts.
        val hn = arrayOf(doubleArrayOf(h[0], h[1], h[2]), doubleArrayOf(h[3], h[4], h[5]), doubleArrayOf(h[6], h[7], 1.0))
        val ts = arrayOf(doubleArrayOf(ns[2], 0.0, -ns[2] * ns[0]), doubleArrayOf(0.0, ns[2], -ns[2] * ns[1]), doubleArrayOf(0.0, 0.0, 1.0))
        val tdInverse = arrayOf(doubleArrayOf(1 / nd[2], 0.0, nd[0]), doubleArrayOf(0.0, 1 / nd[2], nd[1]), doubleArrayOf(0.0, 0.0, 1.0))
        fun multiply(p: Array<DoubleArray>, q: Array<DoubleArray>) =
            Array(3) { i -> DoubleArray(3) { j -> (0 until 3).sumOf { p[i][it] * q[it][j] } } }
        val m = multiply(tdInverse, multiply(hn, ts))
        val w = m[2][2]
        if (abs(w) < 1e-12) return null
        return Homography(m[0][0] / w, m[0][1] / w, m[0][2] / w, m[1][0] / w, m[1][1] / w, m[1][2] / w, m[2][0] / w, m[2][1] / w)
    }
}
