package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.Version
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** A module's central mean and its range under small sampling displacements. */
internal data class ModuleObservation(val mean: Double, val low: Double, val high: Double) {
    val allowance: Double get() = max(.75, max(mean - low, high - mean))
}

data class ThresholdPair(val blackMax: Int, val whiteMin: Int) {
    init { require(blackMax in 0..254 && whiteMin in 1..255 && blackMax < whiteMin) }
}

/** No regional thresholds: regions only reject unsupported function-pattern evidence. */
internal object GridThresholdEstimator {
    private data class Pattern(val labels: IntArray, val sections: List<List<Int>>)
    private val patterns = Array(40) { knownPattern(it + 1) }
    private val offsets = doubleArrayOf(-.16, 0.0, .16)
    private val shifts = doubleArrayOf(-.1, 0.0, .1)

    fun observe(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
        stopRequested: () -> Boolean = { false }): Array<ModuleObservation?> =
        observe(image, geometry.dimension, inverted, stopRequested) { _, x, y -> geometry.moduleToImage(x, y) }

    /**
     * Approximates [observe] for comparing curved grids with one another. A curved mapping costs far more than
     * reading a pixel, so it is evaluated only at cell corners, which neighbors share, and cell centers. Other
     * positions are interpolated within the cell, where the mapping is almost flat.
     */
    fun observeInterpolated(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
        stopRequested: () -> Boolean = { false }): Array<ModuleObservation?> {
        val n = geometry.dimension; val stride = n + 1
        val cornerX = DoubleArray(stride * stride); val cornerY = DoubleArray(stride * stride)
        for (i in cornerX.indices) {
            if (i % stride == 0 && stopRequested()) throw RecoveryCancelledException()
            val p = geometry.moduleToImage(i % stride - .5, i / stride - .5)
            cornerX[i] = p.x; cornerY[i] = p.y
        }
        fun within(corners: DoubleArray, i: Int, u: Double, v: Double) =
            (corners[i] * (1 - u) + corners[i + 1] * u) * (1 - v) +
                (corners[i + stride] * (1 - u) + corners[i + stride + 1] * u) * v
        var current = -1; var offsetX = 0.0; var offsetY = 0.0
        return observe(image, n, inverted, stopRequested) { index, x, y ->
            val column = index % n; val row = index / n; val corner = row * stride + column
            if (index != current) {
                val center = geometry.moduleToImage(column.toDouble(), row.toDouble())
                offsetX = center.x - within(cornerX, corner, .5, .5); offsetY = center.y - within(cornerY, corner, .5, .5)
                current = index
            }
            val u = x - column + .5; val v = y - row + .5
            PointD(offsetX + within(cornerX, corner, u, v), offsetY + within(cornerY, corner, u, v))
        }
    }

    private inline fun observe(image: LumaImage, dimension: Int, inverted: Boolean, stopRequested: () -> Boolean,
        position: (index: Int, x: Double, y: Double) -> PointD): Array<ModuleObservation?> =
        Array(dimension * dimension) { index ->
            if (index % dimension == 0 && stopRequested()) throw RecoveryCancelledException()
            val x = index % dimension
            val y = index / dimension
            val center = position(index, x.toDouble(), y.toDouble())
            if (!image.inBounds(center.x, center.y)) return@Array null
            var central = 0.0
            var low = Double.POSITIVE_INFINITY
            var high = Double.NEGATIVE_INFINITY
            var valid = true
            for (sy in shifts) for (sx in shifts) {
                var sum = 0.0
                var count = 0
                for (dy in offsets) for (dx in offsets) {
                    val p = position(index, x + sx + dx, y + sy + dy)
                    val value = bilinear(image, p.x, p.y)
                    if (value != null) {
                        sum += if (inverted) 255.0 - value else value
                        count++
                    }
                }
                // Every shifted window needs a majority of its nine observations.
                // Missing samples contribute neither brightness nor weight to the mean.
                if (count < 5) valid = false
                val mean = if (count > 0) sum / count else 0.0
                if (sx == 0.0 && sy == 0.0) central = mean
                low = minOf(low, mean)
                high = maxOf(high, mean)
            }
            if (valid) ModuleObservation(central, low, high) else null
        }

    private fun bilinear(image: LumaImage, x: Double, y: Double): Double? {
        // An observation outside the image has no evidence; do not invent edge pixels.
        if (!x.isFinite() || !y.isFinite() || x < 0 || y < 0 ||
            x > image.width - 1 || y > image.height - 1) return null
        val x0 = floor(x).toInt(); val y0 = floor(y).toInt()
        val x1 = minOf(x0 + 1, image.width - 1); val y1 = minOf(y0 + 1, image.height - 1)
        val fx = x - x0; val fy = y - y0
        return (image.luma(x0, y0) * (1 - fx) + image.luma(x1, y0) * fx) * (1 - fy) +
            (image.luma(x0, y1) * (1 - fx) + image.luma(x1, y1) * fx) * fy
    }

    fun estimate(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
        observations: Array<ModuleObservation?>): ThresholdPair? {
        val version = geometry.version
        val n = geometry.dimension
        require(observations.size == n * n)
        val pattern = patterns[version - 1]
        val labels = pattern.labels
        fun region(i: Int) = ((i / n) * 3 / n) * 3 + (i % n) * 3 / n
        val black = mutableListOf<Int>(); val white = mutableListOf<Int>()
        for (section in pattern.sections) {
            val b = section.filter { labels[it] == 1 && observations[it] != null }
            val w = section.filter { labels[it] == 0 && observations[it] != null }
            if (b.size < 4 || w.size < 4) continue
            val blackMedian = median(b.map { observations[it]!!.mean })
            val whiteMedian = median(w.map { observations[it]!!.mean })
            val gap = whiteMedian - blackMedian
            val allowance = median((b + w).map { observations[it]!!.allowance })
            val ordered = b.sumOf { bi -> w.count { wi -> observations[bi]!!.mean < observations[wi]!!.mean } }
            if (gap <= 2 * allowance || ordered.toDouble() / (b.size * w.size) < .8) continue
            // When sampling uncertainty is substantial, inward tails may be ordinary blur.
            // Keep that evidence so the shared unknown interval can still represent it.
            if (gap <= 8 * allowance) { black += b; white += w; continue }
            val keptBlack = consistentCells(b, true, blackMedian, whiteMedian, labels, n, observations) ?: continue
            val keptWhite = consistentCells(w, false, blackMedian, whiteMedian, labels, n, observations) ?: continue
            if (keptBlack.size < 4 || keptWhite.size < 4) continue
            // A well-separated section whose retained cells still overlap is partly covered, e.g. a
            // label across a Finder ring. It cannot bound the shared interval for the whole symbol.
            if (keptBlack.maxOf { observations[it]!!.let { o -> o.mean + o.allowance } } >=
                keptWhite.minOf { observations[it]!!.let { o -> o.mean - o.allowance } }) continue
            black += keptBlack; white += keptWhite
        }
        if (black.size < 8 || white.size < 8) return estimateGridHistogram(image, geometry, inverted, observations)
        val blackUpper = black.maxOf { observations[it]!!.let { o -> o.mean + o.allowance } }
        val whiteLower = white.minOf { observations[it]!!.let { o -> o.mean - o.allowance } }
        var low = if (blackUpper < whiteLower) (blackUpper + whiteLower) / 2 else whiteLower
        var high = if (blackUpper < whiteLower) low else blackUpper
        middleInterval(observations)?.let { (left, right) ->
            fun inside(i: Int) = observations[i]!!.mean > left && observations[i]!!.mean < right
            val b = black.filter(::inside); val w = white.filter(::inside)
            val supportedBlack = b.size >= 8 && w.isEmpty() && b.map(::region).distinct().size >= 2
            val supportedWhite = w.size >= 8 && b.isEmpty() && w.map(::region).distinct().size >= 2
            if (!supportedBlack && !supportedWhite) { low = minOf(low, left.toDouble()); high = maxOf(high, right.toDouble()) }
        }
        // Classification rounds luminance once. Quantize both boundaries conservatively;
        // a separated pair has adjacent integers and therefore no artificial unknown bin.
        if (low == high) {
            val boundary = (low - .5).roundToInt().coerceIn(0, 254)
            return ThresholdPair(boundary, boundary + 1)
        }
        val blackMax = floor(low - .5).toInt().coerceIn(0, 254)
        return ThresholdPair(blackMax, ceil(high + .5).toInt().coerceIn(blackMax + 1, 255))
    }

    /** Reject damaged calibration sections, never alter the observations used to classify cells. */
    private fun consistentCells(cells: List<Int>, black: Boolean, blackMedian: Double, whiteMedian: Double,
        labels: IntArray, n: Int, observations: Array<ModuleObservation?>): List<Int>? {
        fun isolated(i: Int): Boolean {
            val x = i % n; val y = i / n
            return (x == 0 || labels[i - 1] != labels[i]) &&
                (x == n - 1 || labels[i + 1] != labels[i]) &&
                (y == 0 || labels[i - n] != labels[i]) &&
                (y == n - 1 || labels[i + n] != labels[i])
        }
        fun edge(i: Int) = observations[i]!!.let { if (black) it.mean + it.allowance else it.mean - it.allowance }
        val kept = mutableListOf<Int>()
        val (isolatedCells, connectedCells) = cells.partition(::isolated)
        // Blur legitimately pulls isolated cells toward the opposite color; compare like with like.
        for (group in listOf(isolatedCells, connectedCells)) {
            if (group.isEmpty()) continue
            if (group.size < 4) {
                // No reliable peer spread, e.g. a single alignment center. Reject the section only
                // when the entire observed range reaches the opposite color's median.
                if (group.any { i -> observations[i]!!.let {
                        if (black) it.low >= whiteMedian else it.high <= blackMedian
                    } }) return null
                kept += group
                continue
            }
            val center = median(group.map(::edge))
            val spread = max(1.4826 * median(group.map { abs(edge(it) - center) }), (whiteMedian - blackMedian) / 8)
            val outliers = group.filter { i ->
                val observation = observations[i]!!
                val departure = if (black) edge(i) - center else center - edge(i)
                // An intermediate tone can be illumination, even when few cells share it.
                // Require the opposite tone within one peer spread plus sampling uncertainty.
                val contradictsColor = if (black) observation.mean + 2 * observation.allowance >= whiteMedian - spread
                    else observation.mean - 2 * observation.allowance <= blackMedian + spread
                departure > 4 * spread && contradictsColor
            }.toSet()
            // Widespread departures cannot calibrate the global range safely. Discard this
            // section instead of allowing a damaged timing segment to dominate all other cells.
            if (outliers.size * 4 > group.size) return null
            kept += group.filterNot { it in outliers }
        }
        return kept
    }

    private fun estimateGridHistogram(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
        observations: Array<ModuleObservation?>): ThresholdPair? {
        if (observations.count { it != null } < 64) return null
        val histogram = IntArray(256)
        // Fit original pixel tones inside the current sampling windows. Averaging across a
        // black/white edge invents gray peaks when a trial grid is displaced; those peaks
        // must not widen the global unknown interval as if the image contained gray damage.
        observations.forEachIndexed { index, observation ->
            if (observation != null) for (dy in offsets) for (dx in offsets) {
                val point = geometry.moduleToImage(index % geometry.dimension + dx,
                    index / geometry.dimension + dy)
                if (point.x >= 0 && point.y >= 0 && point.x <= image.width - 1 && point.y <= image.height - 1) {
                    val tone = image.luma(point.x.roundToInt(), point.y.roundToInt()).coerceIn(0, 255)
                    histogram[if (inverted) 255 - tone else tone]++
                }
            }
        }
        return InitialThresholdEstimator.estimateLuminanceHistogram(histogram)?.let {
            ThresholdPair(it.blackMax, it.whiteMin)
        }
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }

    private fun middleInterval(observations: Array<ModuleObservation?>): Pair<Int, Int>? {
        val histogram = DoubleArray(256)
        observations.forEach { it?.let { o -> histogram[o.mean.roundToInt().coerceIn(0, 255)]++ } }
        val counts = DoubleArray(257); val sums = DoubleArray(257); val squares = DoubleArray(257)
        for (i in 0..255) {
            counts[i + 1] = counts[i] + histogram[i]
            sums[i + 1] = sums[i] + histogram[i] * i
            squares[i + 1] = squares[i] + histogram[i] * i * i
        }
        fun cost(start: Int, end: Int): Double {
            val count = counts[end] - counts[start]
            if (count <= 0) return Double.POSITIVE_INFINITY
            val sum = sums[end] - sums[start]
            return squares[end] - squares[start] - sum * sum / count
        }
        var best = Double.POSITIVE_INFINITY; var a = 0; var b = 0
        for (first in 0..253) for (second in first + 1..254) {
            val score = cost(0, first + 1) + cost(first + 1, second + 1) + cost(second + 1, 256)
            if (score < best) { best = score; a = first; b = second }
        }
        // All cuts inside an empty histogram gap have identical SSE. Center the cuts so
        // smoothing tails from a stronger adjacent peak cannot masquerade as the middle peak.
        fun centeredCut(cut: Int): Int {
            var next = cut + 1
            while (next < 256 && histogram[next] == 0.0) next++
            return if (next < 256) (cut + next - 1) / 2 else cut
        }
        a = centeredCut(a); b = centeredCut(b)
        val minimum = max(6.0, .02 * counts[256])
        if (!best.isFinite() || counts[a + 1] < minimum || counts[b + 1] - counts[a + 1] < minimum ||
            counts[256] - counts[b + 1] < minimum) return null
        var left = 255; var right = 0; var minPeak = 255; var maxPeak = 0
        for (sigma in listOf(1, 2, 4)) {
            val sm = smooth(histogram, sigma)
            val p0 = (0..a).maxBy { sm[it] }; val p1 = (a + 1..b).maxBy { sm[it] }
            val p2 = (b + 1..255).maxBy { sm[it] }
            if (p0 + 2 >= p1 || p1 + 2 >= p2) return null
            val l = (p0..p1).minBy { sm[it] }; val r = (p1..p2).minBy { sm[it] }
            if (l >= p1 || r <= p1 || sm[l] > .5 * minOf(sm[p0], sm[p1]) || sm[r] > .5 * minOf(sm[p1], sm[p2])) return null
            left = minOf(left, l); right = maxOf(right, r)
            minPeak = minOf(minPeak, p1); maxPeak = maxOf(maxPeak, p1)
        }
        return if (maxPeak - minPeak <= 6) left to right else null
    }

    private fun smooth(histogram: DoubleArray, sigma: Int): DoubleArray {
        val radius = 4 * sigma
        val kernel = DoubleArray(radius * 2 + 1) { exp(-((it - radius) * (it - radius)).toDouble() / (2 * sigma * sigma)) }
        val sum = kernel.sum()
        return DoubleArray(256) { i ->
            kernel.indices.sumOf { k ->
                val j = i + k - radius
                val reflected = when { j < 0 -> -j; j > 255 -> 510 - j; else -> j }
                histogram[reflected] * kernel[k] / sum
            }
        }
    }

    /** Only fixed function cells; no format/version information, payload or user edits. */
    private fun knownPattern(version: Int): Pattern {
        val n = 17 + 4 * version
        val labels = IntArray(n * n) { -1 }
        val owners = IntArray(n * n) { -1 }
        var owner = 0
        for ((ox, oy) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
            for (dy in -1..7) for (dx in -1..7) {
                val x = ox + dx; val y = oy + dy
                if (x !in 0 until n || y !in 0 until n) continue
                owners[y * n + x] = owner
                labels[y * n + x] = if ((dx in 0..6 && (dy == 0 || dy == 6)) ||
                    (dy in 0..6 && (dx == 0 || dx == 6)) || (dx in 2..4 && dy in 2..4)) 1 else 0
            }
            owner++
        }
        val centers = Version.getVersionForNumber(version).alignmentPatternCenters
        for (cy in centers) for (cx in centers) {
            if (labels[cy * n + cx] != -1) continue
            for (dy in -2..2) for (dx in -2..2) {
                val i = (cy + dy) * n + cx + dx
                owners[i] = owner
                labels[i] = if (abs(dx) == 2 || abs(dy) == 2 || (dx == 0 && dy == 0)) 1 else 0
            }
            owner++
        }
        for (i in 8 until n - 8) {
            if (labels[6 * n + i] == -1) {
                owners[6 * n + i] = owner
                labels[6 * n + i] = if (i % 2 == 0) 1 else 0
            }
            if (labels[i * n + 6] == -1) {
                owners[i * n + 6] = owner + 1
                labels[i * n + 6] = if (i % 2 == 0) 1 else 0
            }
        }
        // Keep structures separate and retain the spatial split for illumination gradients.
        val sections = labels.indices.filter { labels[it] >= 0 }.groupBy {
            owners[it] * 9 + ((it / n) * 3 / n) * 3 + (it % n) * 3 / n
        }.values.toList()
        return Pattern(labels, sections)
    }
}
