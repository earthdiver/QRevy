package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import io.github.earthdiver.qrrepair.core.GridEstimationTrace
import io.github.earthdiver.qrrepair.core.InitialGridEstimate
import io.github.earthdiver.qrrepair.core.InitialGridEstimator
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import io.github.earthdiver.qrrepair.core.SymbolExtent
import io.github.earthdiver.qrrepair.core.ZxingCppGridDetector

/**
 * Automatic corners for opening the detailed editor, grid re-estimation and the automatic crop
 * frame, matching image import: native boundaries first, verified Java geometry when the native
 * reader finds none, then the shared estimator with its periodicity and Finder fallbacks.
 */
internal object InitialGridDetection {
    /** [bitmap] and [image] are the same adjusted pixels. */
    fun estimate(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace? = null): InitialGridEstimate? =
        InitialGridEstimator.estimate(image, ZxingCppGridDetector.detect(bitmap, image, cancellation), cancellation, trace)

    /**
     * Crop frame around the detected symbol as fractions [left, top, right, bottom] of [image], or
     * null when no single symbol is found. A validated native boundary ends the search early; the
     * estimator's fallbacks run only when it is missing or rejected, so the frame changes once.
     */
    fun cropFrame(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation): DoubleArray? =
        estimate(bitmap, image, cancellation)?.let { SymbolExtent.gridCrop(it, image.width, image.height) }
}
