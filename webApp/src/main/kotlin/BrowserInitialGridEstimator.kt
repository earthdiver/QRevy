package qrevy.web

import io.github.earthdiver.qrrepair.core.*

internal object BrowserInitialGridEstimator {
    fun estimate(
        image: LumaImage,
        boundaries: List<ImageQuad>,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        trace: GridEstimationTrace? = null,
        unverifiedFallback: Boolean = false,
        detectNormalized: ((LumaImage, RecoveryCancellation) -> List<ImageQuad>)? = null,
    ): InitialGridEstimate? = InitialGridEstimator.estimate(image, boundaries, cancellation, trace,
        unverifiedFallback, detectNormalized)

    fun normalizedBoundaries(local: LumaImage, stop: RecoveryCancellation): List<ImageQuad> {
        // Separate request and native cache. Never reuse adjusted pixels for ordinary reading.
        val request = Interop.grayRequest(local.width, local.height)
        for (i in local.pixels.indices) {
            if (i % local.width == 0) stop.check()
            Interop.grayPixel(request, i, local.pixels[i])
        }
        return ImageRecovery.boundaries(request, local, stop)
    }
}
