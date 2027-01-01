package qrevy.web

import io.github.earthdiver.qrrepair.core.*
import org.teavm.jso.JSObject

internal object BrowserInitialGridEstimator {
    fun estimate(image: LumaImage, detected: GridBoundaries, cancellation: RecoveryCancellation, order: GridSearchOrder,
        trace: GridEstimationTrace? = null, steps: GridEstimationSteps = GridEstimationSteps(),
        detectNormalized: ((LumaImage, RecoveryCancellation) -> GridBoundaries)? = ::normalizedBoundaries): InitialGridEstimate? =
        InitialGridEstimator.estimate(image, detected.boundaries, cancellation, trace, order, steps = steps,
            detectNormalized = detectNormalized)?.let { if (it.source == InitialGridSource.ZXING_CPP) it.copy(backend = detected.backend) else it }
            .let { if (order.forDetailedRepair && detectNormalized != null)
                CopyGridEstimator.estimate(it, image, detected.boundaries, cancellation, trace, steps, detectNormalized) else it }

    /** Detects the boundaries of [image], the picture of request [o], unless [steps] already holds them. */
    fun estimate(o: JSObject, image: LumaImage, cancellation: RecoveryCancellation, order: GridSearchOrder,
        trace: GridEstimationTrace? = null, steps: GridEstimationSteps = GridEstimationSteps()): InitialGridEstimate? =
        estimate(image, steps.once(GridEstimationStep.BOUNDARIES, cancellation) { ImageRecovery.boundaryDetection(o, image, cancellation) },
            cancellation, order, trace, steps)

    fun thresholds(o: JSObject, cancellation: RecoveryCancellation, steps: GridEstimationSteps): InitialThresholdEstimate? =
        steps.once(GridEstimationStep.THRESHOLDS, cancellation) { InitialThresholdEstimator.estimate(adjustedBitmap(o)) }

    /** Colors come from the pixels before tone adjustments. */
    fun colors(image: LumaImage, cancellation: RecoveryCancellation, steps: GridEstimationSteps): InitialThresholdEstimate? =
        steps.once(GridEstimationStep.COLORS, cancellation) {
            InitialThresholdEstimator.estimate(android.graphics.Bitmap(image.width, image.height, requireNotNull(image.rgbPixels)))
        }

    fun normalizedBoundaries(local: LumaImage, stop: RecoveryCancellation): GridBoundaries {
        val pixels = LocalGridSearch.argbPixels(local, stop)
        stop.check()
        val request = Interop.grayRequest(local.width, local.height, pixels)
        stop.check()
        return ImageRecovery.boundaryDetection(request, local, stop)
    }
}
