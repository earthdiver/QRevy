package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.Version
import kotlin.math.roundToInt

/**
 * Module observations for blur correction. The blur-aware model estimates module darkness; it is
 * reported on the polarity-normalized 0..255 brightness scale (fixed light cells near 255, fixed dark
 * cells near 0), so that the ordinary thresholds, previews and margins apply unchanged.
 */
internal object BlurCorrectedSampling {
    /** Automatic thresholds in blur correction: the middle unknown band of automatic repair. */
    val AUTOMATIC_THRESHOLDS = thresholds(.25)

    /** Thresholds whose unknown range is [band] around darkness 0.5. */
    fun thresholds(band: Double): ThresholdPair =
        ThresholdPair((255 * (.5 - band)).roundToInt(), (255 * (.5 + band)).roundToInt())

    fun observations(darkness: DoubleArray): Array<ModuleObservation?> = Array(darkness.size) {
        val v = (255.0 * (1.0 - darkness[it])).coerceIn(0.0, 255.0)
        ModuleObservation(v, v, v)
    }

    fun read(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
             stopRequested: () -> Boolean, bands: List<Double> = emptyList(),
             onStage: ((String, Long) -> Unit)? = null, clockMillis: () -> Long = { 0L }): BlurAwareReadoutResult? =
        BlurAwareReadout.read(image, geometry, Version.getVersionForNumber(geometry.version).alignmentPatternCenters,
            inverted, RecoveryCancellation { stopRequested() }, bands, onStage = onStage, clockMillis = clockMillis)

    /**
     * Blur-corrected observations, or unknown cells when the model cannot be applied (for example,
     * too few pixels per module). Image samples are never substituted silently.
     */
    fun observe(image: LumaImage, geometry: GridGeometry, inverted: Boolean,
                stopRequested: () -> Boolean): Array<ModuleObservation?> {
        val result = read(image, geometry, inverted, stopRequested)
            ?: return arrayOfNulls(geometry.dimension * geometry.dimension)
        return observations(result.darkness)
    }
}

/** Observations for [profile]: image samples, or blur-corrected estimates when blur correction is on. */
internal fun observeModules(image: LumaImage, geometry: GridGeometry, profile: SamplingProfile,
                            stopRequested: () -> Boolean = { false }): Array<ModuleObservation?> =
    if (profile.settings.blurCorrection)
        BlurCorrectedSampling.observe(image, geometry, profile.inverted, stopRequested)
    else GridThresholdEstimator.observe(image, geometry, profile.inverted, stopRequested)
