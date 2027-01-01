package io.github.earthdiver.qrrepair.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.ceil
import kotlin.math.floor

class LumaImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    /** Optional packed 0xRRGGBB pixels retained for color-marker classification. */
    val rgbPixels: IntArray? = null,
) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height)
        require(rgbPixels == null || rgbPixels.size == pixels.size)
    }

    val threshold: Int by lazy { otsuThreshold() }

    fun inBounds(x: Double, y: Double, margin: Double = 0.0): Boolean =
        x >= margin && y >= margin && x < width - margin && y < height - margin

    fun luma(x: Int, y: Int): Int = pixels[y * width + x]

    fun colorFraction(cx: Double, cy: Double, radius: Double, matches: (Int) -> Boolean): Double {
        val rgb = rgbPixels ?: return 0.0
        if (!inBounds(cx, cy)) return 0.0
        val r = max(0, radius.nearestInt())
        val x0 = max(0, cx.nearestInt() - r)
        val x1 = min(width - 1, cx.nearestInt() + r)
        val y0 = max(0, cy.nearestInt() - r)
        val y1 = min(height - 1, cy.nearestInt() + r)
        var marked = 0
        var total = 0
        for (y in y0..y1) for (x in x0..x1) {
            if (matches(rgb[y * width + x])) marked++
            total++
        }
        return if (total == 0) 0.0 else marked.toDouble() / total
    }

    fun sampleMean(cx: Double, cy: Double, radius: Double): Double? {
        if (!inBounds(cx, cy)) return null
        val r = max(0, radius.nearestInt())
        val xCenter = cx.nearestInt()
        val yCenter = cy.nearestInt()
        val x0 = max(0, xCenter - r)
        val x1 = min(width - 1, xCenter + r)
        val y0 = max(0, yCenter - r)
        val y1 = min(height - 1, yCenter + r)
        if (x0 > x1 || y0 > y1) return null
        // Even 255 * Int.MAX_VALUE is below 2^53. A Double sums 8-bit luminance
        // exactly without a BigInt operation per sampled pixel in the browser.
        var sum = 0.0
        for (y in y0..y1) {
            val offset = y * width
            for (x in x0..x1) sum += pixels[offset + x]
        }
        return sum / ((x1 - x0 + 1) * (y1 - y0 + 1))
    }

    fun isBlack(x: Int, y: Int): Boolean = luma(x, y) <= threshold

    /** One threshold inside a clockwise convex boundary; pixels outside it provide no evidence. */
    internal fun thresholdInside(boundary: ImageQuad): Int? = histogramInside(boundary)?.let(::thresholdOf)

    /**
     * Luminance histogram of the pixels on the inner side of all four boundary edges. The pixels that
     * pass in one row form a single interval, because they are an intersection of half-planes; each
     * row counts that interval, with its ends confirmed by the same edge test.
     */
    internal fun histogramInside(boundary: ImageQuad): IntArray? {
        val points = boundary.asList()
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        val x0 = ceil(points.minOf { it.x }).coerceAtLeast(0.0).toInt()
        val x1 = floor(points.maxOf { it.x }).coerceAtMost((width - 1).toDouble()).toInt()
        val y0 = ceil(points.minOf { it.y }).coerceAtLeast(0.0).toInt()
        val y1 = floor(points.maxOf { it.y }).coerceAtMost((height - 1).toDouble()).toInt()
        val ax = DoubleArray(4) { points[it].x }; val ay = DoubleArray(4) { points[it].y }
        val ex = DoubleArray(4) { points[(it + 1) % 4].x - ax[it] }
        val ey = DoubleArray(4) { points[(it + 1) % 4].y - ay[it] }
        fun inside(x: Int, y: Int): Boolean {
            for (i in 0..3) if (ex[i] * (y - ay[i]) - ey[i] * (x - ax[i]) < 0.0) return false
            return true
        }
        val hist = IntArray(256)
        for (y in y0..y1) {
            var lo = x0.toDouble(); var hi = x1.toDouble(); var empty = false
            for (i in 0..3) {
                // ex*(y - ay) - ey*(x - ax) >= 0, solved for x.
                val c = ex[i] * (y - ay[i])
                if (ey[i] == 0.0) { if (c < 0.0) { empty = true; break } }
                else if (ey[i] > 0.0) hi = minOf(hi, ax[i] + c / ey[i])
                else lo = maxOf(lo, ax[i] + c / ey[i])
            }
            if (empty || !lo.isFinite() || !hi.isFinite() || lo > hi + 2) continue
            var xs = maxOf(x0, ceil(lo).toInt() - 1); var xe = minOf(x1, floor(hi).toInt() + 1)
            while (xs <= xe && !inside(xs, y)) xs++
            while (xe >= xs && !inside(xe, y)) xe--
            val row = y * width
            for (x in xs..xe) hist[pixels[row + x].coerceIn(0, 255)]++
        }
        return hist
    }

    fun thresholdOf(histogram: IntArray): Int? = if (histogram.count { it > 0 } < 2) null else otsuThreshold(histogram)

    /** Threshold of the inverted image (255 - luma) inside the same boundary, from this image's histogram. */
    internal fun invertedThresholdOf(histogram: IntArray): Int? = thresholdOf(IntArray(256) { histogram[255 - it] })

    private fun otsuThreshold(): Int {
        val hist = IntArray(256)
        pixels.forEach { hist[it.coerceIn(0, 255)]++ }
        return otsuThreshold(hist)
    }

    private fun otsuThreshold(hist: IntArray): Int {
        val total = hist.sum().toDouble()
        var sum = 0.0
        for (i in hist.indices) sum += i * hist[i].toDouble()
        var sumB = 0.0
        var wB = 0.0
        var maxVariance = -1.0
        var best = 127
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val d = mB - mF
            val between = wB * wF * d * d
            if (between > maxVariance) {
                maxVariance = between
                best = t
            }
        }
        return best
    }
}

/**
 * The integer that roundToInt gives for a finite value in the Int range. In the browser, roundToInt goes
 * through a BigInt, which took a quarter of the time of a grid estimate when used for every sampled point.
 */
internal fun Double.nearestInt(): Int {
    val below = floor(this)
    return if (this - below >= .5) below.toInt() + 1 else below.toInt()
}
