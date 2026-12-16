package io.github.earthdiver.qrrepair.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A fixed set of enhanced copies for standard QR readers, which verify their own decoding.
 * Copies are generated one at a time and never replace the source image.
 */
object EnhancedReadingCopies {
    class Copy(val label: String, val create: (RecoveryCancellation) -> LumaImage)

    fun copies(image: LumaImage): List<Copy> {
        val filters = listOf<Pair<String, ((LumaImage, RecoveryCancellation) -> LumaImage)?>>(
            "original" to null,
            "brighter" to { i, c -> gamma(i, .4, c) },
            "darker" to { i, c -> gamma(i, 2.2, c) },
            "sharpened" to { i, c -> unsharp(i, c) },
            "slightly brighter" to { i, c -> gamma(i, .6, c) },
            "slightly darker" to { i, c -> gamma(i, 1.6, c) },
        )
        val result = mutableListOf<Copy>()
        for (scale in listOf(1.0, .75, .5)) for ((name, filter) in filters) {
            if (scale == 1.0 && filter == null) continue
            val width = (image.width * scale).roundToInt(); val height = (image.height * scale).roundToInt()
            if (min(width, height) < 21) continue
            result += Copy(if (scale == 1.0) name else "$name ${(scale * 100).roundToInt()}%") { c ->
                val scaled = if (scale == 1.0) image else downscale(image, width, height, c)
                filter?.invoke(scaled, c) ?: scaled
            }
        }
        return result
    }

    /** Area-averaged reduction. */
    fun downscale(image: LumaImage, width: Int, height: Int, cancellation: RecoveryCancellation): LumaImage {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            cancellation.check()
            val y0 = y * image.height / height; val y1 = max(y0 + 1, (y + 1) * image.height / height)
            for (x in 0 until width) {
                val x0 = x * image.width / width; val x1 = max(x0 + 1, (x + 1) * image.width / width)
                var sum = 0; var count = 0
                for (sy in y0 until y1) for (sx in x0 until x1) { sum += image.pixels[sy * image.width + sx]; count++ }
                out[y * width + x] = (sum + count / 2) / count
            }
        }
        return LumaImage(width, height, out)
    }

    fun gamma(image: LumaImage, exponent: Double, cancellation: RecoveryCancellation): LumaImage {
        cancellation.check()
        val table = IntArray(256) { (255 * (it / 255.0).pow(exponent)).roundToInt().coerceIn(0, 255) }
        return LumaImage(image.width, image.height, IntArray(image.pixels.size) { table[image.pixels[it]] })
    }

    /** Unsharp mask with a box blur whose radius follows the image size. */
    fun unsharp(image: LumaImage, cancellation: RecoveryCancellation): LumaImage {
        val w = image.width; val h = image.height
        val radius = max(1, (min(w, h) / 150.0).roundToInt())
        val integral = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            cancellation.check()
            var row = 0L
            for (x in 0 until w) {
                row += image.pixels[y * w + x]
                integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + row
            }
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            cancellation.check()
            val y0 = max(0, y - radius); val y1 = min(h, y + radius + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - radius); val x1 = min(w, x + radius + 1)
                val n = (x1 - x0) * (y1 - y0)
                val sum = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1] - integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0]
                val v = image.pixels[y * w + x]
                out[y * w + x] = (v + 2.0 * (v - sum.toDouble() / n)).roundToInt().coerceIn(0, 255)
            }
        }
        return LumaImage(w, h, out)
    }
}
