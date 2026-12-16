package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import io.github.earthdiver.qrrepair.core.*

/**
 * Automatic corners for opening the detailed editor, grid re-estimation and the automatic crop
 * frame, matching image import: native boundaries first, verified Java geometry when the native
 * reader finds none, then the shared estimator with its periodicity and Finder fallbacks.
 */
internal object InitialGridDetection {
    /** [bitmap] and [image] are the same adjusted pixels. */
    fun estimate(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace? = null, unverifiedFallback: Boolean = false): InitialGridEstimate? {
        val detected = ZxingCppGridDetector.detectWithBackend(bitmap, image, cancellation)
        return estimate(image, detected.boundaries, cancellation, trace, unverifiedFallback, detected.backend)
    }

    fun estimate(image: LumaImage, boundaries: List<ImageQuad>,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?, unverifiedFallback: Boolean = false,
        backend: GridDetectionBackend = GridDetectionBackend.UNKNOWN, boundedImport: Boolean = false): InitialGridEstimate? =
        InitialGridEstimator.estimate(image, boundaries, cancellation, trace, unverifiedFallback,
            if (boundedImport) InitialGridEstimator.importTripletDeadline() else null, ::normalizedBoundaries)?.let { if (it.source == InitialGridSource.ZXING_CPP) it.copy(backend = backend) else it }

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
     * null when no single symbol is found. A validated native boundary ends the search early; the
     * estimator's fallbacks run only when it is missing or rejected, so the frame changes once.
     */
    fun cropFrame(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation): DoubleArray? =
        estimate(bitmap, image, cancellation, unverifiedFallback = false)?.let { SymbolExtent.gridCrop(it, image.width, image.height) }
}
