package io.github.earthdiver.qrrepair.core

import kotlin.math.*

/**
 * Finder position from its blurred brightness. Blur rounds and moves the outlines, but a blurred Finder is known
 * exactly: three nested squares, each the product of two smoothed steps. Position, shape and blur are fitted together.
 */
internal object BlurredFinderFit {
    class Result(val corners: List<PointD>, val sigma: Double, val correlation: Double)

    /** [corners] are the clockwise outer corners of a possible Finder; [sample] is dark-on-light brightness. */
    fun fit(corners: List<PointD>, sample: (Double, Double) -> Double?): Result? {
        val c = PointD(corners.sumOf { it.x } / 4, corners.sumOf { it.y } / 4)
        val ax = (corners[1] + corners[2] - corners[0] - corners[3]) * (1 / 14.0)
        val ay = (corners[2] + corners[3] - corners[0] - corners[1]) * (1 / 14.0)
        val p = doubleArrayOf(c.x, c.y, ax.x, ax.y, ay.x, ay.y, ln(.6), 0.0, 0.0)
        val pitch = sqrt(abs(ax.x * ay.y - ax.y * ay.x)); if (pitch < 1) return null
        fun image(q: DoubleArray): DoubleArray? {
            val out = DoubleArray(N * N)
            for (j in 0 until N) for (i in 0 until N) { val u = at(i); val v = at(j)
                out[j * N + i] = sample(q[0] + q[2] * u + q[4] * v, q[1] + q[3] * u + q[5] * v) ?: return null }
            return out
        }
        var seen = image(p) ?: return null
        var model = pattern(exp(p[6])); regress(model, seen).let { p[7] = it.first; p[8] = it.second }
        var error = error(model, seen, p); var damping = 1e-3
        for (round in 0 until 25) {
            // Residual seen - (light + scale * model) and its derivatives by position, shape, blur and tone.
            val rows = Array(9) { DoubleArray(N * N) }
            // Image differences would mostly be noise, so positions use the slope of the known pattern.
            val sigma = exp(p[6]); val det = p[2] * p[5] - p[3] * p[4]
            val alongU = pattern(sigma, SLOPE, 0.0); val beforeU = pattern(sigma, -SLOPE, 0.0)
            val alongV = pattern(sigma, 0.0, SLOPE); val beforeV = pattern(sigma, 0.0, -SLOPE)
            for (n in seen.indices) {
                val u = at(n % N); val v = at(n / N)
                val du = p[8] * (alongU[n] - beforeU[n]) / (2 * SLOPE); val dv = p[8] * (alongV[n] - beforeV[n]) / (2 * SLOPE)
                val x = (du * p[5] - dv * p[3]) / det; val y = (dv * p[2] - du * p[4]) / det
                rows[0][n] = x; rows[1][n] = y; rows[2][n] = x * u; rows[3][n] = y * u; rows[4][n] = x * v; rows[5][n] = y * v
            }
            val wider = pattern(exp(p[6] + .02))
            for (n in seen.indices) { rows[6][n] = -p[8] * (wider[n] - model[n]) / .02; rows[7][n] = -1.0; rows[8][n] = -model[n] }
            val normal = Array(9) { a -> DoubleArray(10) { b -> if (b < 9) rows[a].indices.sumOf { rows[a][it] * rows[b][it] }
                else -rows[a].indices.sumOf { rows[a][it] * (seen[it] - p[7] - p[8] * model[it]) } } }
            var improved = false
            for (attempt in 0..5) {
                val step = solve(Array(9) { a -> normal[a].copyOf().also { it[a] *= 1 + damping } }) ?: break
                val q = DoubleArray(9) { p[it] + step[it] }; q[6] = q[6].coerceIn(ln(.15), ln(1.4))
                val next = image(q); val shape = pattern(exp(q[6])); val e = next?.let { error(shape, it, q) } ?: Double.MAX_VALUE
                if (e < error) {
                    improved = error - e > 1e-5 * error
                    q.copyInto(p); seen = next!!; model = shape; error = e; damping = max(damping / 5, 1e-7); break
                }
                damping *= 6
            }
            if (!improved) break
        }
        val mean = seen.average(); val variance = seen.sumOf { (it - mean) * (it - mean) }
        val correlation = sqrt(max(0.0, 1 - error / max(variance, 1.0)))
        val area = abs(p[2] * p[5] - p[3] * p[4])
        if (p[8] > -8 || correlation < MINIMUM || sqrt(area) !in .6 * pitch..1.6 * pitch || hypot(p[0] - c.x, p[1] - c.y) > 2 * pitch) return null
        fun corner(u: Double, v: Double) = PointD(p[0] + p[2] * u + p[4] * v, p[1] + p[3] * u + p[5] * v)
        return Result(listOf(corner(-3.5, -3.5), corner(3.5, -3.5), corner(3.5, 3.5), corner(-3.5, 3.5)), exp(p[6]), correlation)
    }

    private const val MINIMUM = .85
    private const val N = 17
    private const val SLOPE = .05
    private fun at(i: Int) = (i - 8) * .46875

    /** Darkness of the blurred rings over the Finder and half of its light border. */
    private fun pattern(sigma: Double, shiftU: Double = 0.0, shiftV: Double = 0.0): DoubleArray {
        val widths = doubleArrayOf(3.5, 2.5, 1.5)
        fun lines(shift: Double) = Array(3) { w -> DoubleArray(N) { step((at(it) + shift + widths[w]) / sigma) - step((at(it) + shift - widths[w]) / sigma) } }
        val h = lines(shiftU); val g = lines(shiftV)
        return DoubleArray(N * N) { val i = it % N; val j = it / N; h[0][i] * g[0][j] - h[1][i] * g[1][j] + h[2][i] * g[2][j] }
    }
    /** Normal distribution function (Abramowitz and Stegun 26.2.17). */
    private fun step(x: Double): Double {
        val t = 1 / (1 + .2316419 * abs(x))
        val tail = exp(-x * x / 2) * .3989422804 * t * (.319381530 + t * (-.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
        return if (x >= 0) 1 - tail else tail
    }
    private fun regress(model: DoubleArray, seen: DoubleArray): Pair<Double, Double> {
        val m = model.average(); val s = seen.average()
        val scale = model.indices.sumOf { (model[it] - m) * (seen[it] - s) } / max(1e-9, model.sumOf { (it - m) * (it - m) })
        return s - scale * m to scale
    }
    private fun error(model: DoubleArray, seen: DoubleArray, p: DoubleArray) = seen.indices.sumOf { val d = seen[it] - p[7] - p[8] * model[it]; d * d }
    private fun solve(a: Array<DoubleArray>): DoubleArray? {
        val n = a.size
        for (k in 0 until n) {
            val pivot = (k until n).maxBy { abs(a[it][k]) }; if (abs(a[pivot][k]) < 1e-12) return null
            val row = a[k]; a[k] = a[pivot]; a[pivot] = row
            for (i in k + 1 until n) { val f = a[i][k] / a[k][k]; for (j in k..n) a[i][j] -= f * a[k][j] }
        }
        val x = DoubleArray(n)
        for (k in n - 1 downTo 0) x[k] = (a[k][n] - (k + 1 until n).sumOf { a[k][it] * x[it] }) / a[k][k]
        return x
    }
}
