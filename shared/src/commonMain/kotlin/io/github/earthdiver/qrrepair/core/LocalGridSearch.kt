package io.github.earthdiver.qrrepair.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Geometry only. Never use the contrast-adjusted image for decoding, threshold selection or editing.
 * The caller has already tried detecting boundaries on the original image.
 */
internal object LocalGridSearch {
    fun estimate(image: LumaImage, cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        detect: (LumaImage, RecoveryCancellation) -> List<ImageQuad>): InitialGridEstimate? {
        val side = min(image.width, image.height)
        // Avoid spending the preparation budget on tiny or extremely elongated images.
        if (side < 21 || max(image.width, image.height) > side * 4 || image.pixels.size > 8_000_000) return null
        for (binary in listOf(false, true)) {
            cancellation.check()
            val adjusted = normalize(image, binary, cancellation)
            val boundaries = detect(adjusted, cancellation)
            cancellation.check()
            val grid = boundaries.singleOrNull()?.let {
                InitialGridEstimator.fromBoundary(adjusted, it, cancellation)
            }
            trace?.record("LOCAL_CONTRAST", "binary=$binary boundaries=${boundaries.size} version=${grid?.version}")
            if (boundaries.size > 1) return null
            // A polarity or role confirmed on a transformed image is not a manual constraint.
            if (grid != null) return grid.copy(autoAssignedFinders = emptyMap(), confirmedPolarity = FinderPolarity.UNKNOWN)
        }
        return trace.measure("PARTIAL_FINDERS") {
            PartialFinderSearch(image, cancellation).estimate(trace)
        }
    }

    /** Sliding box statistics keep scratch space proportional to the row width. */
    internal fun normalize(image: LumaImage, binary: Boolean, cancellation: RecoveryCancellation): LumaImage {
        val w = image.width
        val h = image.height
        val radius = max(4, (min(w, h) / 18.0).roundToInt())
        val sums = IntArray(w)
        val squares = IntArray(w)
        val output = IntArray(w * h)
        fun update(row: Int, sign: Int) {
            if (row !in 0 until h) return
            for (x in 0 until w) {
                val value = image.pixels[row * w + x]
                sums[x] += sign * value
                if (!binary) squares[x] += sign * value * value
            }
        }
        for (row in 0 until radius) update(row, 1)
        for (y in 0 until h) {
            cancellation.check()
            update(y - radius - 1, -1)
            update(y + radius, 1)
            val rows = min(h, y + radius + 1) - max(0, y - radius)
            var sum = 0
            var square = 0.0
            for (x in -radius until w) {
                if (x + radius < w) {
                    sum += sums[x + radius]
                    square += squares[x + radius]
                }
                if (x < 0) continue
                if (x > radius) {
                    sum -= sums[x - radius - 1]
                    square -= squares[x - radius - 1]
                }
                val count = rows * (min(w, x + radius + 1) - max(0, x - radius))
                val mean = sum.toDouble() / count
                val delta = image.pixels[y * w + x] - mean
                output[y * w + x] = if (binary) {
                    if (delta < -2) 0 else 255
                } else {
                    val deviation = sqrt(max(0.0, square / count - mean * mean))
                    // Limit amplification in flat regions and bias the background toward white.
                    (145 + 100 * delta / (deviation + 5)).roundToInt().coerceIn(0, 255)
                }
            }
        }
        return LumaImage(w, h, output)
    }
}
