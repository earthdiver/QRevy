package io.github.earthdiver.qrrepair.core

/** Geometry only: no decoded payload, ECC/mask selection or user edits are accepted here. */
data class InitialGridEstimate(
    val version: Int,
    val moduleCenterQuad: ImageQuad,
    val source: InitialGridSource,
    /** Image-verified positions in logical QR roles; empty unless the stricter assignment gate passes. */
    val autoAssignedFinders: Map<FinderRole, PointD> = emptyMap(),
    val confirmedPolarity: FinderPolarity = FinderPolarity.UNKNOWN,
    /**
     * Failed timing evidence retained for timing-based provisional grids. Other provisional
     * methods may have no timing mismatch; [validation] is authoritative for every method.
     */
    val unverifiedTimingMismatch: Double? = null,
    val validation: GridValidation = if (unverifiedTimingMismatch == null) GridValidation.VERIFIED else GridValidation.UNVERIFIED,
    val backend: GridDetectionBackend = if (source == InitialGridSource.ZXING_CPP || source == InitialGridSource.LOCAL_CONTRAST)
        GridDetectionBackend.UNKNOWN else GridDetectionBackend.INTERNAL,
    val preprocessing: GridPreprocessing = GridPreprocessing.ORIGINAL,
) {
    init {
        require(validation != GridValidation.MODIFIED)
        require(unverifiedTimingMismatch == null || validation == GridValidation.UNVERIFIED)
    }
    /** Stable method name independent of the legacy source identifier and actual detector. */
    val method: String get() = if (source == InitialGridSource.ZXING_CPP) "BOUNDARY" else source.name
    val isUnverified: Boolean get() = validation == GridValidation.UNVERIFIED
}

/** Verification means the route passed its geometry gate, never that a payload was decoded. */
enum class GridValidation { VERIFIED, UNVERIFIED, MODIFIED }
enum class GridDetectionBackend { UNKNOWN, ZXING_CPP, ZXING_JAVA, INTERNAL }
enum class GridPreprocessing { ORIGINAL, LOCAL_CONTRAST, ADAPTIVE_BINARY }
data class GridBoundaries(val boundaries: List<ImageQuad>, val backend: GridDetectionBackend)

// ZXING_CPP is retained as the legacy boundary-route identifier; backend records the actual reader.
enum class InitialGridSource { ZXING_CPP, PERIODICITY, TWO_FINDER, THREE_FINDER, LOCAL_CONTRAST, PARTIAL_FINDER }
