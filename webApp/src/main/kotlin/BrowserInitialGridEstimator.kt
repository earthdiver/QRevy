package qrevy.web

import io.github.earthdiver.qrrepair.core.*

internal object BrowserInitialGridEstimator {
    fun estimate(image: LumaImage, detected: GridBoundaries, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace? = null, unverifiedFallback: Boolean = false, boundedImport: Boolean = false,
        detectNormalized: ((LumaImage, RecoveryCancellation) -> GridBoundaries)? = null, outlinesFirst: Boolean = false): InitialGridEstimate? =
        estimate(image, detected.boundaries, cancellation, trace, unverifiedFallback, boundedImport, detectNormalized, detected.backend, outlinesFirst)

    fun estimate(
        image: LumaImage,
        boundaries: List<ImageQuad>,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        trace: GridEstimationTrace? = null,
        unverifiedFallback: Boolean = false, boundedImport: Boolean = false,
        detectNormalized: ((LumaImage, RecoveryCancellation) -> GridBoundaries)? = null,
        backend: GridDetectionBackend = GridDetectionBackend.UNKNOWN,
        outlinesFirst: Boolean = false,
    ): InitialGridEstimate? = InitialGridEstimator.estimate(image, boundaries, cancellation, trace,
        unverifiedFallback, if (boundedImport) InitialGridEstimator.importTripletDeadline() else null, outlinesFirst, detectNormalized)?.let { if (it.source == InitialGridSource.ZXING_CPP) it.copy(backend = backend) else it }

    fun normalizedBoundaries(local: LumaImage, stop: RecoveryCancellation): GridBoundaries {
        val pixels = LocalGridSearch.argbPixels(local, stop)
        stop.check()
        val request = Interop.grayRequest(local.width, local.height, pixels)
        stop.check()
        return ImageRecovery.boundaryDetection(request, local, stop)
    }
}
