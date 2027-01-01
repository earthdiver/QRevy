package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import io.github.earthdiver.qrrepair.core.*

/**
 * Automatic corners for quick repair, the detailed editor and the automatic crop frame. All of them
 * use the same boundaries, the native reader's or else those of ZXing Java, and the shared estimator;
 * only the [GridSearchOrder] differs.
 */
internal object InitialGridDetection {
    /** [bitmap] and [image] are the same adjusted pixels. */
    fun estimate(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation,
        order: GridSearchOrder, trace: GridEstimationTrace? = null, steps: GridEstimationSteps = GridEstimationSteps()): InitialGridEstimate? {
        val detected = steps.once(GridEstimationStep.BOUNDARIES, cancellation) {
            ZxingCppGridDetector.detectWithBackend(bitmap, image, cancellation)
        }
        return estimate(image, detected, cancellation, order, trace, steps)
    }

    fun estimate(image: LumaImage, detected: GridBoundaries, cancellation: RecoveryCancellation, order: GridSearchOrder,
        trace: GridEstimationTrace? = null, steps: GridEstimationSteps = GridEstimationSteps()): InitialGridEstimate? =
        InitialGridEstimator.estimate(image, detected.boundaries, cancellation, trace, order, steps = steps,
            detectNormalized = ::normalizedBoundaries)?.let { if (it.source == InitialGridSource.ZXING_CPP) it.copy(backend = detected.backend) else it }
            .let { if (order.forDetailedRepair) CopyGridEstimator.estimate(it, image, detected.boundaries, cancellation, trace, steps, ::normalizedBoundaries) else it }

    /** Fresh tones and grid for a reduced copy, as for a new import of it; null without a grid. [steps] are those of [copy]. */
    fun reducedCopySettings(copy: LumaImage, settings: PreprocessSettings, stop: RecoveryCancellation,
        trace: GridEstimationTrace?, steps: GridEstimationSteps = GridEstimationSteps()): PreprocessSettings? {
        fun <T> bitmap(pixels: IntArray, use: (Bitmap) -> T): T {
            val created = Bitmap.createBitmap(pixels, copy.width, copy.height, Bitmap.Config.ARGB_8888)
            return try { use(created) } finally { created.recycle() }
        }
        // The luminance carries brightness, contrast and inversion; the colors are those of the source.
        val gray = LocalGridSearch.argbPixels(copy, stop)
        val tones = bitmap(gray) { InitialThresholdEstimator.estimate(it) }
        val colors = copy.rgbPixels?.let { rgb ->
            bitmap(IntArray(rgb.size) { rgb[it] or (255 shl 24) }) { InitialThresholdEstimator.estimate(it) }
        } ?: tones
        val detected = steps.once(GridEstimationStep.BOUNDARIES, stop) { normalizedBoundaries(copy, stop) }
        val grid = estimate(copy, detected, stop, GridSearchOrder.QUICK_REPAIR, trace, steps) ?: return null
        return settings.withInitialGrid(grid).copy(
            blackMax = tones?.blackMax ?: 96, whiteMin = tones?.whiteMin ?: 160,
            provisionalBlackMax = tones?.blackMax ?: 96, provisionalWhiteMin = tones?.whiteMin ?: 160,
            unknownColorClusters = colors?.unknownColorClusters.orEmpty(),
            lmCorrectionEnabled = settings.lmCorrectionEnabled).withInitialErrorLimits()
    }

    fun normalizedBoundaries(local: LumaImage, stop: RecoveryCancellation): GridBoundaries {
        stop.check()
        val pixels = LocalGridSearch.argbPixels(local, stop)
        val bitmap = Bitmap.createBitmap(pixels, local.width, local.height, Bitmap.Config.ARGB_8888)
        return try {
            ZxingCppGridDetector.detectWithBackend(bitmap, local, stop)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Crop frame around the detected symbol as fractions [left, top, right, bottom] of [image], or
     * null when no single symbol is found. A detected boundary that fits the QR patterns ends the search
     * early; the other methods run only without one, so the frame changes once.
     */
    fun cropFrame(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation): DoubleArray? =
        estimate(bitmap, image, cancellation, GridSearchOrder.CROP)?.let { SymbolExtent.gridCrop(it, image.width, image.height) }
}
