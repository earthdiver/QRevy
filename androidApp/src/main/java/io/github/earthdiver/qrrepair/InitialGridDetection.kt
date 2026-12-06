package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import io.github.earthdiver.qrrepair.core.GridEstimationTrace
import io.github.earthdiver.qrrepair.core.InitialGridEstimate
import io.github.earthdiver.qrrepair.core.InitialGridEstimator
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import io.github.earthdiver.qrrepair.core.ZxingCppGridDetector

/**
 * Automatic corners for opening the detailed editor and for grid re-estimation, matching image
 * import: native boundaries first, verified Java geometry when the native reader finds none, then
 * the shared estimator with its periodicity and Finder fallbacks.
 */
internal object InitialGridDetection {
    /** [bitmap] and [image] are the same adjusted pixels. */
    fun estimate(bitmap: Bitmap, image: LumaImage, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace? = null): InitialGridEstimate? =
        InitialGridEstimator.estimate(image, ZxingCppGridDetector.detect(bitmap, image, cancellation), cancellation, trace)
}
