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
            "darker" to { i, c -> gamma(i, 2.6, c) },
            "brighter" to { i, c -> gamma(i, .6, c) },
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

    /** A half-size copy keeps at least one pixel per module of the smallest symbol. */
    fun supportsHalfSize(image: LumaImage): Boolean =
        min((image.width * .5).roundToInt(), (image.height * .5).roundToInt()) >= 21

    fun halfSize(image: LumaImage, cancellation: RecoveryCancellation): LumaImage =
        downscaleColor(image, (image.width * .5).roundToInt(), (image.height * .5).roundToInt(), cancellation)

    /** [downscale] that also averages the color pixels, when the image has them. */
    private fun downscaleColor(image: LumaImage, width: Int, height: Int, cancellation: RecoveryCancellation): LumaImage {
        val copy = downscale(image, width, height, cancellation)
        val rgb = image.rgbPixels ?: return copy
        val channels = listOf(16, 8, 0).map { shift ->
            downscale(LumaImage(image.width, image.height, IntArray(rgb.size) { (rgb[it] shr shift) and 255 }), width, height, cancellation).pixels
        }
        return LumaImage(width, height, copy.pixels, IntArray(copy.pixels.size) {
            (channels[0][it] shl 16) or (channels[1][it] shl 8) or channels[2][it] })
    }

    fun gamma(image: LumaImage, exponent: Double, cancellation: RecoveryCancellation): LumaImage {
        cancellation.check()
        val table = IntArray(256) { (255 * (it / 255.0).pow(exponent)).roundToInt().coerceIn(0, 255) }
        return LumaImage(image.width, image.height, IntArray(image.pixels.size) { table[image.pixels[it]] })
    }
}
