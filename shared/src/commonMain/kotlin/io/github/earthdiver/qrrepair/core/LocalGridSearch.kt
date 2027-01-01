package io.github.earthdiver.qrrepair.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Grid estimation transfers geometry only. A separate repair trial may sample normalized pixels.
 * The caller has already tried detecting boundaries on the original image.
 */
object LocalGridSearch {
    fun supports(image: LumaImage): Boolean {
        val side = min(image.width, image.height)
        return side >= 21 && max(image.width, image.height) <= side * 4 && image.pixels.size <= 8_000_000
    }

    /** [boundaries] are those found on each adjusted copy; [proposal] is a grid whose timing fits poorly. */
    class Outcome(val grid: InitialGridEstimate?, val proposal: InitialGridEstimate?, val boundaries: List<List<ImageQuad>>)

    /** [detect] receives whether the copy is binary; it need not create the copy when its boundaries are known. */
    fun estimate(image: LumaImage, cancellation: RecoveryCancellation, trace: GridEstimationTrace?, proposing: Boolean = false,
        detect: (binary: Boolean, adjusted: Lazy<LumaImage>) -> GridBoundaries): Outcome {
        cancellation.check()
        val found = mutableListOf<List<ImageQuad>>()
        if (!supports(image)) return Outcome(null, null, found)
        val pending = mutableListOf<InitialGridEstimate>()
        for (binary in listOf(false, true)) {
            cancellation.check()
            val adjusted = lazy { normalize(image, binary, cancellation).also { cancellation.check() } }
            val detected = detect(binary, adjusted)
            val boundaries = detected.boundaries
            cancellation.check()
            found += boundaries
            fun origin(grid: InitialGridEstimate) = grid.copy(source = InitialGridSource.LOCAL_CONTRAST,
                backend = detected.backend,
                preprocessing = if (binary) GridPreprocessing.ADAPTIVE_BINARY else GridPreprocessing.LOCAL_CONTRAST,
                autoAssignedFinders = emptyMap(), confirmedPolarity = FinderPolarity.UNKNOWN)
            val grid = boundaries.singleOrNull()?.let {
                InitialGridEstimator.fromBoundary(adjusted.value, it, cancellation,
                    proposals = if (proposing) ({ candidate, _ -> pending += origin(candidate) }) else null)
            }
            trace?.record("LOCAL_CONTRAST", "binary=$binary backend=${detected.backend} boundaries=${boundaries.size} version=${grid?.version}")
            if (boundaries.size > 1) return Outcome(null, null, found)
            // A polarity or role confirmed on a transformed image is not a manual constraint.
            if (grid != null) return Outcome(origin(grid), null, found)
        }
        // Scores measured on different corrected pixels are not directly comparable.
        // Retain an uncontested proposal only after neither corrected pass has given a grid.
        return Outcome(null, pending.firstOrNull()?.takeIf { first -> pending.all { GridProposals.sameGrid(first, it) } }, found)
    }

    fun argbPixels(image: LumaImage, cancellation: RecoveryCancellation): IntArray {
        val pixels = IntArray(image.pixels.size)
        for (y in 0 until image.height) {
            cancellation.check()
            for (x in 0 until image.width) {
                val i = y * image.width + x
                pixels[i] = (image.pixels[i] * 0x010101) or (0xff shl 24)
            }
        }
        return pixels
    }

    /** Sliding box statistics keep scratch space proportional to the row width. */
    fun normalize(image: LumaImage, binary: Boolean, cancellation: RecoveryCancellation): LumaImage {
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
