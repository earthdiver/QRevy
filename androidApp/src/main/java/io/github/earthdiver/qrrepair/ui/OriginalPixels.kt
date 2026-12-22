package io.github.earthdiver.qrrepair.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import java.io.InputStream
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Full-resolution pixels of an image that the editor shows reduced: editor pixel `i` covers upright
 * original pixels `[origin + i * sample, origin + (i + 1) * sample)` on each axis. A small crop is
 * read here instead of from the reduced copy, so a small symbol in a large photo keeps its detail.
 */
interface OriginalPixels {
    val sample: Int
    /** Upright original position of the reduced copy's first pixel edge; nonzero when sampling preceded a flip. */
    val originX: Int get() = 0
    val originY: Int get() = 0
    /** Upright size. */
    val width: Int
    val height: Int
    /** Upright pixels of [region] on white, or null when they cannot be decoded. */
    fun decode(region: Rect): Bitmap?
}

internal object OriginalCrop {
    /** Longest side read from the original; larger crops keep the reduced copy and its analysis scale. */
    const val MAX_DIMENSION = BitmapUtils.MAX_PREPARED_DIMENSION
    private const val EPSILON = 1e-6

    /**
     * Whole pixels inside the edges `[left, right) × [top, bottom)`, clipped to the image. Rounding
     * inward never adds pixels the selection does not cover; roundoff within [EPSILON] is ignored.
     */
    fun inward(left: Double, top: Double, right: Double, bottom: Double, width: Int, height: Int): Rect? {
        val l = ceil(left - EPSILON).coerceAtLeast(0.0).toInt()
        val t = ceil(top - EPSILON).coerceAtLeast(0.0).toInt()
        val r = floor(right + EPSILON).coerceAtMost(width.toDouble()).toInt()
        val b = floor(bottom + EPSILON).coerceAtMost(height.toDouble()).toInt()
        return if (r > l && b > t) Rect(l, t, r, b) else null
    }

    fun fits(region: Rect): Boolean = maxOf(region.width(), region.height()) <= MAX_DIMENSION
}

/** Maps an upright pixel to the stored (raw) pixel for an EXIF [orientation]. */
internal fun rawPixel(orientation: Int, width: Int, height: Int, x: Int, y: Int): Pair<Int, Int> = when (orientation) {
    2 -> width - 1 - x to y
    3 -> width - 1 - x to height - 1 - y
    4 -> x to height - 1 - y
    5 -> y to x
    6 -> y to height - 1 - x
    7 -> width - 1 - y to height - 1 - x
    8 -> width - 1 - y to x
    else -> x to y
}

/**
 * Original pixels read with a region codec from [open], which must return a fresh stream of the
 * stored image each time. [rawWidth] and [rawHeight] are the stored size before [orientation].
 */
internal class RegionOriginalPixels(
    private val open: () -> InputStream?,
    private val rawWidth: Int,
    private val rawHeight: Int,
    private val orientation: Int,
    override val sample: Int,
    override val originX: Int = 0,
    override val originY: Int = 0,
) : OriginalPixels {
    private val swapped = orientation in 5..8
    override val width = if (swapped) rawHeight else rawWidth
    override val height = if (swapped) rawWidth else rawHeight

    override fun decode(region: Rect): Bitmap? {
        if (region.isEmpty || region.left < 0 || region.top < 0 || region.right > width || region.bottom > height) return null
        val a = rawPixel(orientation, rawWidth, rawHeight, region.left, region.top)
        val b = rawPixel(orientation, rawWidth, rawHeight, region.right - 1, region.bottom - 1)
        val raw = Rect(minOf(a.first, b.first), minOf(a.second, b.second),
            maxOf(a.first, b.first) + 1, maxOf(a.second, b.second) + 1)
        @Suppress("DEPRECATION")
        val decoder = open()?.use { runCatching { BitmapRegionDecoder.newInstance(it, false) }.getOrNull() } ?: return null
        val stored = try {
            if (decoder.width != rawWidth || decoder.height != rawHeight) return null
            io.github.earthdiver.qrrepair.readImportedRegion(rawWidth, raw) { padded ->
                decoder.decodeRegion(padded, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            }
        } finally { decoder.recycle() }
        val upright = if (orientation in 2..8) {
            Bitmap.createBitmap(stored, 0, 0, stored.width, stored.height, Matrix().apply {
                val spec = io.github.earthdiver.qrrepair.imageOrientationTransform(orientation)
                setRotate(spec.rotationDegrees); postScale(spec.scaleX, spec.scaleY)
            }, false)
                .also { if (it !== stored) stored.recycle() }
        } else stored
        if (upright.width != region.width() || upright.height != region.height()) {
            upright.recycle()
            return null
        }
        val white = BitmapUtils.onWhiteBackground(upright)
        if (white !== upright) upright.recycle()
        return white
    }

    companion object {
        /**
         * Original pixels of a stored [rawWidth]×[rawHeight] image that was decoded with [sample] and then
         * turned upright to [shownWidth]×[shownHeight]. A flip after sampling moves the partial sample
         * block to the start of that axis. Null when no reduction was made or the shown size is not
         * the stored size reduced by [sample].
         */
        fun sampledThenOriented(open: () -> InputStream?, rawWidth: Int, rawHeight: Int, orientation: Int,
                                sample: Int, shownWidth: Int, shownHeight: Int): RegionOriginalPixels? {
            if (sample <= 1 || rawWidth <= 0 || rawHeight <= 0) return null
            val swapped = orientation in 5..8
            val width = if (swapped) rawHeight else rawWidth
            val height = if (swapped) rawWidth else rawHeight
            fun reduced(size: Int, shown: Int) = kotlin.math.abs(size - shown * sample) < sample
            if (!reduced(width, shownWidth) || !reduced(height, shownHeight)) return null
            val reversedX = orientation in listOf(2, 3, 6, 7)
            val reversedY = orientation in listOf(3, 4, 7, 8)
            return RegionOriginalPixels(open, rawWidth, rawHeight, orientation, sample,
                if (reversedX) width - shownWidth * sample else 0, if (reversedY) height - shownHeight * sample else 0)
        }
    }
}
