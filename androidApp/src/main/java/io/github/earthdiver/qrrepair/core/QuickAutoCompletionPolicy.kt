package io.github.earthdiver.qrrepair.core

enum class QuickAutoRetryMode {
    EXTENDED, UNLIMITED;

    val next: QuickAutoRetryMode? get() = if (this == EXTENDED) UNLIMITED else null
}

/** Completion and retry presentation shared by Android and the browser. */
object QuickAutoCompletionPolicy {
    /** A corrected-image timeout merits only the bounded retry, which repeats that route. */
    fun offeredRetry(next: QuickAutoRetryMode?, reason: QuickAutoFailureReason?,
        correctedRetryTimedOut: Boolean): QuickAutoRetryMode? =
        next?.takeIf { reason == QuickAutoFailureReason.TIME_LIMIT ||
            correctedRetryTimedOut && it == QuickAutoRetryMode.EXTENDED }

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
