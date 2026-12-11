package io.github.earthdiver.qrrepair.core

/** Reproducible search conditions, independent of mutable execution budgets and callbacks. */
data class RecoveryRequest(
    val maxFormatCandidates: Int = 32,
    val trustKnownPayloadCount: Boolean = false,
    val formatConstraint: QrFormatConstraint? = null,
    val maxFormatMismatches: Int? = null,
    val maxKnownDataEccMismatches: Int? = null,
    val manualEdits: Map<Coord, ModuleValue> = emptyMap(),
    val displayLockManualBits: Boolean? = null,
    val partialBitSearchLimit: Int = PartialBitSearchLimit.DEFAULT,
    val listDecodingAdditionalErrors: Int = ListDecodingLimit.DEFAULT,
    val knownBitErrorLimit: Int = 0,
    val assumeUtf8ByteSegments: Boolean = false,
    val executionPolicy: RecoveryExecutionPolicy = RecoveryExecutionPolicy.DETAILED,
    val allowAutomaticPrioritySearch: Boolean = false,
) {
    companion object {
        /** Resolve presets for the actual geometry and snapshot manual evidence for this request. */
        fun fromSettings(settings: PreprocessSettings, version: Int = settings.version): RecoveryRequest = RecoveryRequest(
            trustKnownPayloadCount = settings.trustKnownPayloadCount,
            assumeUtf8ByteSegments = settings.assumeUtf8ByteSegments,
            partialBitSearchLimit = settings.partialBitSearchLimit,
            listDecodingAdditionalErrors = settings.listDecodingAdditionalErrors,
            knownBitErrorLimit = settings.knownBitErrorLimit,
            formatConstraint = settings.formatConstraint,
            maxFormatMismatches = settings.effectiveFormatMismatchLimit,
            maxKnownDataEccMismatches = ErrorLimitPolicy.data(version, settings.dataEccMismatchLimitMode, settings.dataEccMismatchLimit),
            manualEdits = settings.fixedPreRecoveryEdits.toMap(),
            displayLockManualBits = settings.lockManualBits,
        )
    }
}

/** Budgets are fresh by default; callers may explicitly share them across related trials. */
class RecoveryExecutionControls(
    val retentionBudget: RecoveryRetentionBudget = RecoveryRetentionBudget(),
    val cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
    val stopRequested: () -> Boolean = { false },
    val listDecodingBudget: ListDecodingBudget = ListDecodingBudget(),
    val knownBitErrorBudget: KnownBitErrorBudget = KnownBitErrorBudget(),
    val discoveryCounter: RecoveryDiscoveryCounter = RecoveryDiscoveryCounter(),
    /** Classifies an already requested stop; never decides whether to stop. */
    val stopIsTimeLimit: () -> Boolean = { false },
    val onPriorityProgress: ((done: Int, total: Int) -> Unit)? = null,
    /** Validated retained candidates, published before further search; not a completed result. */
    val onPartialResult: ((RecoveryOutcome) -> Unit)? = null,
    /** Share one instance across related trials so their snapshots are spaced together. */
    val partialResultSpacing: PartialResultSpacing = PartialResultSpacing(),
)

/**
 * Spaces interruption snapshots by their measured cost.
 *
 * Building and presenting a snapshot takes time proportional to the retained candidates, so a search
 * that keeps finding candidates would otherwise spend most of its time on snapshots. The first
 * snapshot is delivered at once; each later one waits until [SPACING] times the previous delivery's
 * duration has elapsed, and a change inside that wait is included in the next delivered snapshot.
 */
class PartialResultSpacing(private val clockNanos: () -> Long = { System.nanoTime() }) {
    private var nextDeliveryNanos: Long? = null

    /** Runs [deliver] unless the previous delivery's spacing has not elapsed; returns whether it ran. */
    fun deliver(deliver: () -> Unit): Boolean {
        val started = clockNanos()
        if (nextDeliveryNanos?.let { started < it } == true) return false
        deliver()
        val finished = clockNanos()
        nextDeliveryNanos = finished + (finished - started).coerceAtLeast(0L) * SPACING
        return true
    }

    private companion object {
        /** Snapshots take at most about one fifth of the elapsed search time. */
        const val SPACING = 4L
    }
}
