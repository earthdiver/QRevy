package io.github.earthdiver.qrrepair.core

enum class QuickAutoRetryMode {
    EXTENDED, UNLIMITED;

    val next: QuickAutoRetryMode? get() = if (this == EXTENDED) UNLIMITED else null
}

/** Completion and retry presentation shared by Android and the browser. */
object QuickAutoCompletionPolicy {
    /**
     * Offer the next retry when a time or work limit stopped a pass that it repeats: either retry repeats the original
     * image, its local contrast correction and the reduced copy.
     */
    fun offeredRetry(next: QuickAutoRetryMode?, reason: QuickAutoFailureReason?,
        correctedRetryTimedOut: Boolean, reducedCopyUnfinished: Boolean = false): QuickAutoRetryMode? =
        next?.takeIf { reason == QuickAutoFailureReason.TIME_LIMIT || correctedRetryTimedOut || reducedCopyUnfinished ||
            // Only the first run has a work limit, so the bounded retry already removes it.
            reason == QuickAutoFailureReason.WORK_LIMIT && it == QuickAutoRetryMode.EXTENDED }

    /** Preserve a missing grid's preparation timeout across the separate repair allowance. */
    fun completePreparation(result: QuickAutoRecoveryResult, hasGrid: Boolean,
        budget: AutomaticScanBudget): QuickAutoRecoveryResult {
        if (result.selected != null || hasGrid || budget.stopReason() != "TOTAL_TIME_LIMIT" ||
            result.failureReason !in setOf(null, QuickAutoFailureReason.NO_INITIAL_GRID, QuickAutoFailureReason.TIME_LIMIT))
            return result
        budget.trace?.event("IMPORT_FINISH", "failure=TIME_LIMIT stage=INITIAL_GRID")
        return result.copy(failureReason = QuickAutoFailureReason.TIME_LIMIT, diagnosticReport = budget.trace?.report())
    }
}
