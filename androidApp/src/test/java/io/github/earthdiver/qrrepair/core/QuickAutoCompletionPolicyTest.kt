package io.github.earthdiver.qrrepair.core

import org.junit.Assert.*
import org.junit.Test

class QuickAutoCompletionPolicyTest {
    private fun result(reason: QuickAutoFailureReason? = null) = QuickAutoRecoveryResult(
        AutoRecoveryResult(emptyList(), emptyList()), failureReason = reason,
        diagnosticReport = "original report", unverifiedInitialGrid = true, correctedRetryTimedOut = true)

    @Test fun ordinaryTimeoutsOfferOneBoundedAndOneUnlimitedRetry() {
        var next: QuickAutoRetryMode? = QuickAutoRetryMode.EXTENDED
        for (expected in listOf(QuickAutoRetryMode.EXTENDED, QuickAutoRetryMode.UNLIMITED, null)) {
            assertEquals(expected, QuickAutoCompletionPolicy.offeredRetry(next, QuickAutoFailureReason.TIME_LIMIT, false))
            next = next?.next
        }
    }

    @Test fun aCorrectedImageTimeoutOffersEitherRetry() {
        for (reason in listOf(null) + QuickAutoFailureReason.entries.filter { it != QuickAutoFailureReason.TIME_LIMIT }) {
            assertEquals(QuickAutoRetryMode.EXTENDED,
                QuickAutoCompletionPolicy.offeredRetry(QuickAutoRetryMode.EXTENDED, reason, true))
            assertEquals(QuickAutoRetryMode.UNLIMITED,
                QuickAutoCompletionPolicy.offeredRetry(QuickAutoRetryMode.UNLIMITED, reason, true))
            assertNull(QuickAutoCompletionPolicy.offeredRetry(QuickAutoRetryMode.UNLIMITED, reason, false))
            assertNull(QuickAutoCompletionPolicy.offeredRetry(null, reason, true))
            assertEquals(QuickAutoRetryMode.EXTENDED.takeIf { reason == QuickAutoFailureReason.WORK_LIMIT },
                QuickAutoCompletionPolicy.offeredRetry(QuickAutoRetryMode.EXTENDED, reason, false))
        }
    }

    @Test fun preparationTimeoutRetainsEvidenceAndRecordsTheOriginalStage() {
        for (tracing in listOf(false, true)) {
            var now = 0L
            val trace = if (tracing) AutomaticScanTrace { now } else null
            val budget = AutomaticScanBudget.forImport(false, clockMillis = { now }, trace = trace)
            now = AutomaticScanBudget.PREPARATION_MILLIS
            assertFalse(budget.repairAfterPreparation().stopped())
            for (reason in listOf(null, QuickAutoFailureReason.NO_INITIAL_GRID, QuickAutoFailureReason.TIME_LIMIT)) {
                val original = result(reason)
                val completed = QuickAutoCompletionPolicy.completePreparation(original, false, budget)
                assertEquals(QuickAutoFailureReason.TIME_LIMIT, completed.failureReason)
                assertSame(original.recovery, completed.recovery)
                assertTrue(completed.unverifiedInitialGrid)
                assertTrue(completed.correctedRetryTimedOut)
                if (tracing) assertTrue(completed.diagnosticReport!!.contains("IMPORT_FINISH: failure=TIME_LIMIT stage=INITIAL_GRID"))
                else assertNull(completed.diagnosticReport)
            }
        }
    }

    @Test fun preparationDoesNotReplaceOtherFailuresOrAnAvailableGrid() {
        val budget = AutomaticScanBudget(0, clockMillis = { 0L })
        for (reason in QuickAutoFailureReason.entries.filter {
            it != QuickAutoFailureReason.NO_INITIAL_GRID && it != QuickAutoFailureReason.TIME_LIMIT
        }) {
            val original = result(reason)
            assertSame(original, QuickAutoCompletionPolicy.completePreparation(original, false, budget))
        }
        val original = result(QuickAutoFailureReason.NO_INITIAL_GRID)
        assertSame(original, QuickAutoCompletionPolicy.completePreparation(original, true, budget))
    }

    @Test fun cancellationAndUnlimitedOrUnexpiredBudgetsAreNotPreparationTimeouts() {
        val original = result(QuickAutoFailureReason.NO_INITIAL_GRID)
        for (budget in listOf(AutomaticScanBudget(0, stopRequested = { true }, clockMillis = { 0L }),
            AutomaticScanBudget(0, timeLimitsEnabled = false, clockMillis = { 0L }),
            AutomaticScanBudget(1, clockMillis = { 0L }))) {
            assertSame(original, QuickAutoCompletionPolicy.completePreparation(original, false, budget))
        }
    }
}
