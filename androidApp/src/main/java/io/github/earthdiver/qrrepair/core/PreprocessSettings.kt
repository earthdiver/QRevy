package io.github.earthdiver.qrrepair.core

import io.github.earthdiver.qrrepair.localizedText
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.roundToInt

enum class PolarityMode { NORMAL, INVERTED, AUTO }

/** Version 40 has 3,706 total data/ECC codewords. */
const val MAX_QR_DATA_ECC_BITS = 3_706 * 8

/** User-selected parts of QR format information. Null fields remain automatic. */
data class QrFormatConstraint(
    val ecLevel: ErrorCorrectionLevel? = null,
    val dataMask: Int? = null,
) {
    init {
        require(ecLevel != null || dataMask != null)
        require(dataMask == null || dataMask in 0..7)
    }

    fun permits(ecLevel: ErrorCorrectionLevel, dataMask: Int): Boolean =
        (this.ecLevel == null || this.ecLevel == ecLevel) &&
            (this.dataMask == null || this.dataMask == dataMask)

    val candidateCount: Int
        get() = (if (ecLevel == null) 4 else 1) * (if (dataMask == null) 8 else 1)
}

data class PreprocessSettings(
    val imageAdjustment: ImageAdjustment = ImageAdjustment(),
    /** Add image-measured non-rigid sampling candidates while retaining ordinary geometry. */
    val distortionCorrection: Boolean = false,
    /** The displayed sampling map, retained for reproducible repair and session restore. */
    val previewGeometry: GridGeometry? = null,
    val lmGeometry: GridGeometry? = null,
    val lmCorrectionEnabled: Boolean = true,
    /** Rotation applied reproducibly to the persisted source image before sampling. */
    val rotationDegrees: Float = 0f,
    /** Logical axes are transposed in manualQuad and edits; source pixels are unchanged. */
    val mirroredInput: Boolean = false,
    val polarity: PolarityMode = PolarityMode.AUTO,
    val blackMax: Int = 96,
    val whiteMin: Int = 160,
    /** Estimate one pair per grid; slider edits keep the whole pair manual. */
    val automaticThresholds: Boolean = false,
    /** Image-wide fallback, independent of candidate order and manual slider values. */
    val provisionalBlackMax: Int = blackMax,
    val provisionalWhiteMin: Int = whiteMin,
    /** Finder-independent Lab clusters sampled as unknown before luminance classification. */
    val unknownColorClusters: List<UnknownColorCluster> = emptyList(),
    val useUnknownColorClusters: Boolean = false,
    /** Sample data-like modules inside large uniform 0/1 occlusions as unknown. */
    val useUniformRegionUnknowns: Boolean = false,
    /**
     * Classify a module whose reading changes under small sampling shifts by its central brightness
     * instead of leaving it unknown. These readings are image guesses, not confirmed observations.
     */
    val decideShiftSensitiveCells: Boolean = false,
    /** Analyze cells and grid corrections on a locally contrast-normalized copy of the image; the source stays unchanged. */
    val localContrastSampling: Boolean = false,
    /**
     * Read cells with the blur-aware model: module darkness is estimated by inverting a uniform blur,
     * and thresholds apply to that estimate on a 0..255 brightness scale. The blur shape (Gaussian or
     * motion) is estimated from the image. Readings are image estimates.
     */
    val blurCorrection: Boolean = false,
    val quietZoneCorrection: Boolean = true,
    val version: Int = 1,
    /** Whether the displayed image quad is used instead of deriving corners from finders. */
    val lockCorners: Boolean = true,
    /** Whether geometry candidates are restricted to [version]. */
    val lockVersion: Boolean = true,
    /** Explore the legacy 19-quad neighborhood; valid only when corners and version are fixed. */
    val searchQuadNeighborhood: Boolean = false,
    /** Trust a known or explicitly priority-assigned mode/count header and force its terminator/alignment/pad suffix. */
    val trustKnownPayloadCount: Boolean = false,
    /** Restrict recovery by ECC level, data mask, or both; null leaves both automatic. */
    val formatConstraint: QrFormatConstraint? = null,
    /** Remembered manual cap across both format copies; null is legacy manual Unlimited. */
    val formatMismatchLimit: Int? = null,
    /** Remembered manual cap against known data/ECC bits after correction; presets resolve separately. */
    val dataEccMismatchLimit: Int? = null,
    /** MANUAL with a null stored value preserves legacy Unlimited settings. */
    val formatMismatchLimitMode: ErrorLimitMode = ErrorLimitMode.MANUAL,
    val dataEccMismatchLimitMode: ErrorLimitMode = ErrorLimitMode.MANUAL,
    /** Protect fixed 0/1 edits unless the user enables correction of fixed cells. */
    val lockManualBits: Boolean = true,
    /** Quad in the immutable source image, rectified before rotation and grid correction. */
    val perspectiveCorrectionQuad: ImageQuad? = null,
    /** QRR <= 41 raster compatibility; a legacy perspective quad uses this fixed rotated coordinate system. */
    val legacyImageRotationDegrees: Float? = null,
    val manualQuad: ImageQuad? = null,
    /**
     * Image positions of corners the user moved, keyed by [ImageQuad] index. Unlike [manualQuad],
     * which also holds estimated corners, these are explicit placements.
     */
    val manualCorners: Map<Int, PointD> = emptyMap(),
    /** Assigned centers, set manually or by verified initialization; removable in the Finder UI. */
    val manualFinders: Map<FinderRole, PointD> = emptyMap(),
    /** False while [manualQuad] is only a physical boundary without QR corner roles. */
    val logicalGridAssigned: Boolean = true,
    /** Candidates already measured in the preprocessing screen; avoids an identical second scan. */
    val detectedFinders: List<FinderCandidate> = emptyList(),
    /** Polarity established by an image-verified candidate that the user confirmed. */
    val confirmedFinderPolarity: FinderPolarity = FinderPolarity.UNKNOWN,
    /** User 0/1/? overrides made before recovery, keyed by stable QR module coordinate. */
    val preRecoveryEdits: Map<Coord, ModuleValue> = emptyMap(),
    /** Editable observations, never hard pins; values and user provenance are retained. */
    val preRecoverySoftEdits: Set<Coord> = emptySet(),
    /** Erased data/ECC modules explicitly selected for the bounded priority 0/1 search. */
    val preRecoveryPrioritySearch: Set<Coord> = emptySet(),
    val prioritySearchLimit: Int = 4,
    val partialBitSearchLimit: Int = PartialBitSearchLimit.DEFAULT,
    val listDecodingAdditionalErrors: Int = ListDecodingLimit.DEFAULT,
    val knownBitErrorLimit: Int = 0,
    /** User-identified Finder role with no measured center. */
    val visibleFinderRole: FinderRole? = null,
    val assumeUtf8ByteSegments: Boolean = false,
    val photographicSource: Boolean = false,
    /**
     * Set by [withInitialGrid] for a provisional grid without verified roles. Quick automatic
     * repair reports it with its result; it is not stored in sessions and never relaxes selection.
     */
    val unverifiedInitialGrid: Boolean = false,
    /** Original image estimate, retained separately from the current editable geometry. */
    val initialGridEstimate: InitialGridEstimate? = null,
) {
    val effectiveFormatMismatchLimit: Int?
        get() = ErrorLimitPolicy.format(formatMismatchLimitMode, formatMismatchLimit)
    val effectiveDataEccMismatchLimit: Int?
        get() = ErrorLimitPolicy.data(version, dataEccMismatchLimitMode, dataEccMismatchLimit)

    /** New imports opt in; legacy sessions retain their stored manual/unlimited values. */
    fun withInitialErrorLimits() = copy(
        formatMismatchLimitMode = ErrorLimitMode.AUTOMATIC,
        dataEccMismatchLimitMode = ErrorLimitMode.AUTOMATIC,
    )

    /** An imported boundary has logical orientation only when Finder roles were assigned. */
    fun withInitialGrid(estimate: InitialGridEstimate?) = copy(
        previewGeometry = null,
        lmGeometry = null,
        lmCorrectionEnabled = true,
        version = estimate?.version ?: 1,
        manualQuad = estimate?.moduleCenterQuad,
        manualCorners = emptyMap(),
        visibleFinderRole = null,
        manualFinders = estimate?.autoAssignedFinders.orEmpty(),
        logicalGridAssigned = estimate?.autoAssignedFinders?.isNotEmpty() == true,
        confirmedFinderPolarity = estimate?.confirmedPolarity ?: FinderPolarity.UNKNOWN,
        unverifiedInitialGrid = estimate?.isUnverified == true,
        initialGridEstimate = estimate,
    )

    /** Editing a version or a corner invalidates verification without rewriting the origin. */
    val initialGridValidation: GridValidation? get() = initialGridEstimate?.let {
        if (version != it.version || manualQuad != it.moduleCenterQuad) GridValidation.MODIFIED else it.validation
    } ?: if (unverifiedInitialGrid) GridValidation.UNVERIFIED else null

    val startsFromUnverifiedGrid: Boolean get() = initialGridValidation == GridValidation.UNVERIFIED

    val logicalQuad: ImageQuad? get() = manualQuad.takeIf { logicalGridAssigned }

    /** Retain provisional geometry for manual adjustment, without committing to orientation. */
    fun forDetailedEditor(): PreprocessSettings = if (!startsFromUnverifiedGrid) this else copy(
        logicalGridAssigned = false, manualFinders = emptyMap(),
        confirmedFinderPolarity = FinderPolarity.UNKNOWN,
    )

    /** Detach collection inputs before submitting work to a background executor. */
    fun recoverySnapshot(): PreprocessSettings = copy(
        unknownColorClusters = unknownColorClusters.toList(),
        manualCorners = manualCorners.toMap(),
        manualFinders = manualFinders.toMap(),
        detectedFinders = detectedFinders.toList(),
        preRecoveryEdits = preRecoveryEdits.toMap(),
        preRecoverySoftEdits = preRecoverySoftEdits.toSet(),
        preRecoveryPrioritySearch = preRecoveryPrioritySearch.toSet(),
    )

    init {
        require(rotationDegrees.isFinite() && rotationDegrees in -360f..360f)
        require(legacyImageRotationDegrees == null || (
            legacyImageRotationDegrees.isFinite() && legacyImageRotationDegrees in -360f..360f))
        require(blackMax in 0..254 && whiteMin in 1..255 && blackMax < whiteMin)
        require(provisionalBlackMax in 0..254 && provisionalWhiteMin in 1..255 && provisionalBlackMax < provisionalWhiteMin)
        require(unknownColorClusters.size <= 4)
        require(version in 1..40)
        require(manualCorners.keys.all { it in 0..3 })
        require(preRecoverySoftEdits.all { it in preRecoveryEdits })
        require(prioritySearchLimit in 4..14)
        require(partialBitSearchLimit in PartialBitSearchLimit.supported)
        require(listDecodingAdditionalErrors in ListDecodingLimit.supported)
        require(knownBitErrorLimit in 0..2)
        require(preRecoveryPrioritySearch.size <= if (photographicSource) 14 else (17 + 4 * version) * (17 + 4 * version))
        require(preRecoveryPrioritySearch.all { preRecoveryEdits[it] == ModuleValue.ERASED })
        require(formatMismatchLimit == null || formatMismatchLimit in 0..30)
        require(dataEccMismatchLimit == null || dataEccMismatchLimit in 0..MAX_QR_DATA_ECC_BITS)
        require(!searchQuadNeighborhood || (lockCorners && lockVersion))
        require(preRecoveryPrioritySearch.isEmpty() || (lockCorners && lockVersion))
    }

    fun variants(): List<SamplingProfile> = when {
        confirmedFinderPolarity == FinderPolarity.NORMAL -> listOf(SamplingProfile(this, false))
        confirmedFinderPolarity == FinderPolarity.INVERTED -> listOf(SamplingProfile(this, true))
        else -> when (polarity) {
        PolarityMode.NORMAL -> listOf(SamplingProfile(this, false))
        PolarityMode.INVERTED -> listOf(SamplingProfile(this, true))
        PolarityMode.AUTO -> listOf(SamplingProfile(this, false), SamplingProfile(this, true))
        }
    }

    /** Unknown edits, including priority-search erasures, are always tentative. */
    val effectiveSoftEdits: Set<Coord> get() = preRecoverySoftEdits +
        preRecoveryEdits.filterValues { it == ModuleValue.ERASED }.keys

    // Explicit ECC/mask consistency remains enforced even when fixed-cell correction is allowed.
    val fixedPreRecoveryEdits: Map<Coord, ModuleValue> get() = preRecoveryEdits - effectiveSoftEdits

    fun sourceForPreRecoveryEdit(value: ModuleValue, coord: Coord? = null): ModuleSource = when {
        value == ModuleValue.ERASED || coord in preRecoverySoftEdits -> ModuleSource.USER_SOFT
        lockManualBits -> ModuleSource.USER
        else -> ModuleSource.USER_UNLOCKED
    }

}

data class SamplingProfile(val settings: PreprocessSettings, val inverted: Boolean) {
    val label: String get() = if (inverted) localizedText("反転", "inverted") else localizedText("通常", "normal")

    fun normalize(luma: Double): Double = if (inverted) 255.0 - luma else luma

    /** Import estimates use source-image luminance, unlike fitted/manual logical thresholds. */
    val provisionalThresholds: ThresholdPair get() = if (inverted)
        ThresholdPair(255 - settings.provisionalWhiteMin, 255 - settings.provisionalBlackMax)
    else ThresholdPair(settings.provisionalBlackMax, settings.provisionalWhiteMin)

    val threshold: Double get() = (settings.blackMax + settings.whiteMin) / 2.0

    fun classifyLuminance(normalized: Double): ModuleValue {
        val value = normalized.roundToInt().coerceIn(0, 255)
        return when {
            value <= settings.blackMax -> ModuleValue.ONE
            value >= settings.whiteMin -> ModuleValue.ZERO
            else -> ModuleValue.ERASED
        }
    }

    fun classify(image: LumaImage, luma: Double, x: Double, y: Double, radius: Double): ModuleValue {
        if (settings.useUnknownColorClusters && settings.unknownColorClusters.isNotEmpty() &&
            image.colorFraction(x, y, maxOf(1.0, radius)) { rgb -> settings.unknownColorClusters.any { it.contains(rgb) } } >= 0.50
        ) {
            return ModuleValue.ERASED
        }
        return classifyLuminance(normalize(luma))
    }
}

internal fun PreprocessSettings.searchSummary(): String {
    val polarityLabel = when (confirmedFinderPolarity) {
        FinderPolarity.NORMAL -> localizedText("通常極性（確定Finder）", "normal polarity (confirmed Finder)")
        FinderPolarity.INVERTED -> localizedText("反転極性（確定Finder）", "inverted polarity (confirmed Finder)")
        FinderPolarity.UNKNOWN -> when (polarity) {
            PolarityMode.NORMAL -> localizedText("通常極性", "normal polarity")
            PolarityMode.INVERTED -> localizedText("反転極性", "inverted polarity")
            PolarityMode.AUTO -> localizedText("通常・反転の両方を比較", "compare normal and inverted")
        }
    }
    return "$polarityLabel / " +
        localizedText("表示中のQR格子 / V$version", "displayed QR grid / Version $version") +
        (if (distortionCorrection) localizedText(" / 曲面補正あり", " / distortion correction enabled") else "") +
        (if (mirroredInput) localizedText(" / 鏡像補正あり", " / mirrored input") else "") +
        (if (useUniformRegionUnknowns) localizedText(" / 0/1の連続領域を不明扱い", " / uniform 0/1 regions as unknown") else "") +
        (if (decideShiftSensitiveCells) localizedText(" / 位置で白黒が変わるセルを中心の明るさで推定", " / cells that change with position estimated from center brightness") else "") +
        (if (localContrastSampling) localizedText(" / 局所コントラスト補正した画像から読み取り", " / read from a locally contrast-adjusted image") else "") +
        (if (blurCorrection) localizedText(" / ぼけ補正", " / blur correction") else "") +
        formatConstraint?.let {
            val ec = it.ecLevel?.toString() ?: localizedText("自動", "auto")
            val mask = it.dataMask?.toString() ?: localizedText("自動", "auto")
            localizedText(" / 形式指定 ECC=$ec, mask=$mask", " / format constraint ECC=$ec, mask=$mask")
        }.orEmpty() +
        effectiveFormatMismatchLimit?.takeIf { formatConstraint?.candidateCount != 1 }?.let {
            localizedText(" / 形式情報の誤り上限=$it", " / format-information error limit=$it")
        }.orEmpty() +
        effectiveDataEccMismatchLimit?.let {
            localizedText(" / データ・ECCの誤り上限=${it}bit", " / data/ECC error limit=$it bits")
        }.orEmpty() +
        if (searchQuadNeighborhood) localizedText(" / サンプリング微調整あり", " / sampling fine-tuning") else ""
}

/** Last normalized copy; recomputing it for every preview of the same image would repeat full-image passes. */
private object LocalContrastImageCache {
    // One immutable pair, so concurrent readers see a matching source and copy.
    @Volatile private var entry: Pair<LumaImage, LumaImage>? = null

    fun get(image: LumaImage, cancellation: RecoveryCancellation): LumaImage {
        entry?.let { (source, normalized) ->
            if (source === image) return normalized
            if (source.width == image.width && source.height == image.height &&
                source.pixels.contentEquals(image.pixels)) {
                // The normalized tones depend on luminance alone; color markers need this image's colors.
                if (source.rgbPixels.contentEquals(image.rgbPixels)) return normalized
                return LumaImage(normalized.width, normalized.height, normalized.pixels, image.rgbPixels)
                    .also { entry = image to it }
            }
        }
        // Color-marker classification still uses the source colors.
        val normalized = LocalGridSearch.normalize(image, false, cancellation)
        return LumaImage(normalized.width, normalized.height, normalized.pixels, image.rgbPixels).also { entry = image to it }
    }
}

/** The image analyzed for these settings. The local-contrast copy never replaces the displayed or saved image. */
fun PreprocessSettings.analysisImage(image: LumaImage, cancellation: RecoveryCancellation = RecoveryCancellation.NONE): LumaImage =
    if (localContrastSampling && LocalGridSearch.supports(image)) LocalContrastImageCache.get(image, cancellation) else image

/**
 * Adopt the blur-corrected reading of a selected automatic trial. Its thresholds stay manual unless
 * automatic blur-correction thresholds reproduce them.
 */
fun PreprocessSettings.withBlurReading(reading: PreprocessSettings): PreprocessSettings = copy(
    blurCorrection = true, blackMax = reading.blackMax, whiteMin = reading.whiteMin,
    automaticThresholds = automaticThresholds && ThresholdPair(reading.blackMax, reading.whiteMin) ==
        BlurCorrectedSampling.AUTOMATIC_THRESHOLDS,
)
