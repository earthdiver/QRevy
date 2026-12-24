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
    /** Like [stopIsTimeLimit], for a stop at the work limit of one decoding; takes precedence over it. */
    val stopIsWorkLimit: () -> Boolean = { false },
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
 * duration has elapsed. A change inside that wait is withheld, not dropped: the search delivers it
 * at its next safe point after the wait, even if it finds nothing else.
 *
 * A snapshot source presents the state of one running trial. When that trial ends, its caller
 * hands a withheld change over to a source that presents the state which absorbed the trial.
 */
class PartialResultSpacing(private val clockNanos: () -> Long = { System.nanoTime() }) {
    private var nextDeliveryNanos: Long? = null
    private var withheld = false
    private var source: (() -> Unit)? = null

    /**
     * Records a change that [snapshot] presents and delivers it unless the previous delivery's
     * spacing has not elapsed; returns whether it was delivered now.
     */
    fun deliver(snapshot: () -> Unit): Boolean {
        source = snapshot
        withheld = true
        return deliverWithheld()
    }

    /** Delivers a withheld change once its spacing has elapsed; call at safe points of the search. */
    fun deliverWithheld(): Boolean {
        if (!withheld) return false
        val snapshot = source ?: return false
        val started = clockNanos()
        if (nextDeliveryNanos?.let { started < it } == true) return false
        // Clear first: building the snapshot may reach another safe point.
        withheld = false
        snapshot()
        val finished = clockNanos()
        nextDeliveryNanos = finished + (finished - started).coerceAtLeast(0L) * SPACING
        return true
    }

    /** Stops using [snapshot], whose trial has ended; a withheld change waits for [continueWith]. */
    fun release(snapshot: () -> Unit) {
        if (source === snapshot) source = null
    }

    /** Presents a withheld change with [snapshot] from now on, without recording a change. */
    fun continueWith(snapshot: () -> Unit) {
        source = snapshot
    }

    private companion object {
        /** Snapshots take at most about one fifth of the elapsed search time. */
        const val SPACING = 4L
    }
}
