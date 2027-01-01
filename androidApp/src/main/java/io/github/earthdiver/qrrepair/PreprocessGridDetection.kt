package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import io.github.earthdiver.qrrepair.core.*

/** Repeats the import's image-only detection without changing the editable draft. */
internal object PreprocessGridDetection {
    data class Result(
        val settings: PreprocessSettings,
        val thresholds: InitialThresholdEstimate?,
        val geometry: GridGeometry,
        val lm: DistortionPreviewState.Calculation?,
    )

    fun detect(image: LumaImage, bitmap: Bitmap, previous: PreprocessSettings,
               cancellation: RecoveryCancellation, outlinesFirst: Boolean = false,
               steps: GridEstimationSteps = GridEstimationSteps(),
               estimate: (LumaImage, RecoveryCancellation) -> InitialGridEstimate? = { input, stop ->
                   InitialGridDetection.estimate(bitmap, input, stop,
                       if (outlinesFirst) GridSearchOrder.OUTLINES_FIRST else GridSearchOrder.OUTLINES_LAST, steps = steps)
               }): Result? {
        val grid = estimate(image, cancellation)
        cancellation.check()
        if (grid == null) return null
        val thresholds = steps.once(GridEstimationStep.THRESHOLDS, cancellation) { InitialThresholdEstimator.estimate(bitmap) }
        val original = image.rgbPixels?.let { pixels ->
            steps.once(GridEstimationStep.COLORS, cancellation) {
                val colors = Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
                try { InitialThresholdEstimator.estimate(colors) } finally { colors.recycle() }
            }
        } ?: thresholds
        var settings = previous.copy(
            manualFinders = emptyMap(), visibleFinderRole = null, lmGeometry = null, previewGeometry = null,
            provisionalBlackMax = thresholds?.blackMax ?: 96,
            provisionalWhiteMin = thresholds?.whiteMin ?: 160,
            unknownColorClusters = original?.unknownColorClusters.orEmpty(),
        )
        settings = settings.withInitialGrid(grid).copy(
            lmCorrectionEnabled = previous.lmCorrectionEnabled,
            polarity = when (grid.confirmedPolarity) {
                FinderPolarity.NORMAL -> PolarityMode.NORMAL
                FinderPolarity.INVERTED -> PolarityMode.INVERTED
                else -> PolarityMode.AUTO
            },
        )
        val quad = requireNotNull(settings.manualQuad)
        val pitch = (quad.topLeft.distanceTo(quad.topRight) + quad.topLeft.distanceTo(quad.bottomLeft)) /
            (2 * (16 + 4 * settings.version))
        val base = GridGeometry(settings.version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
            pitch.coerceAtLeast(.25), 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        val inverted = when (settings.confirmedFinderPolarity) {
            FinderPolarity.NORMAL -> false
            FinderPolarity.INVERTED -> true
            else -> settings.polarity == PolarityMode.INVERTED
        }
        val initialProfile = SamplingProfile(settings, inverted)
        val profile = if (settings.automaticThresholds) initialProfile.copy(settings = settings.copy(
            blackMax = initialProfile.provisionalThresholds.blackMax,
            whiteMin = initialProfile.provisionalThresholds.whiteMin)) else initialProfile
        val lm = if (settings.lmCorrectionEnabled && settings.logicalGridAssigned) {
            val state = DistortionPreviewState(lmOnly = true)
            val request = requireNotNull(state.request(DistortionPreviewState.Input(image, base, profile)))
            runCatching { state.calculate(request) }.getOrDefault(DistortionPreviewState.Calculation(emptyList()))
        } else null
        cancellation.check()
        return Result(settings, thresholds, lm?.candidates?.firstOrNull() ?: base, lm)
    }
}
