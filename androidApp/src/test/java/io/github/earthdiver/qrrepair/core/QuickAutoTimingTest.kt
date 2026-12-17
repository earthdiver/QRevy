package io.github.earthdiver.qrrepair.core

import org.junit.Assert.*
import org.junit.Test

class QuickAutoTimingTest {
    @Test fun preparationAndRepairShareOnlyOneStartupBonus() {
        for ((preparationMs, repairMs) in listOf(0L to 6500L, 4900L to 6500L,
            5000L to 6500L, 6000L to 5500L, 6500L to 5000L, 11_600L to 0L)) {
            var now = 10_000L
            val preparation = AutomaticScanBudget.forImport(true, clockMillis = { now })
            assertEquals(6500L, preparation.remainingMillis)
            now += preparationMs
            val repair = preparation.repairAfterPreparation()
            assertTrue(repair.firstRun)
            assertEquals(repairMs, repair.remainingMillis)
            if (repairMs > 0) {
                now += repairMs - 1
                assertFalse(repair.stopped())
                now++
            }
            assertEquals("TOTAL_TIME_LIMIT", repair.stopReason())
        }
    }

    @Test fun subsequentImportsKeepSeparatePreparationAndRepairAllowances() {
        var now = 0L
        val preparation = AutomaticScanBudget.forImport(false, clockMillis = { now })
        now = 4999
        assertFalse(preparation.stopped())
        now = 5000
        assertTrue(preparation.stopped())
        val repair = preparation.repairAfterPreparation()
        assertFalse(repair.firstRun)
        assertEquals(5000L, repair.remainingMillis)
    }

    @Test fun textImportsUseTheRepairAllowanceWithTheSameStartupBonus() {
        for (first in listOf(false, true)) {
            var now = 0L
            val budget = AutomaticScanBudget.forTextImport(first, clockMillis = { now })
            assertEquals(first, budget.firstRun)
            assertEquals(if (first) 6500L else 5000L, budget.remainingMillis)
            now = budget.remainingMillis
            assertTrue(budget.stopped())
        }
    }

    @Test fun boundedRetrySharesTwentySeconds() {
        var now = 0L
        val retry = AutomaticScanBudget.forRetry(clockMillis = { now })
        assertEquals(20_000L, retry.remainingMillis)
        now = 19_999
        assertFalse(retry.stopped())
        now = 20_000
        assertEquals("TOTAL_TIME_LIMIT", retry.stopReason())
    }

    @Test fun listDecodingHasNoSeparateClockAndEndsWithTheSharedAllowance() {
        for (first in listOf(false, true)) {
            var now = 0L
            val budget = AutomaticScanBudget.forImport(first, clockMillis = { now })
            val lists = budget.listDecodingBudget()
            assertEquals(Long.MAX_VALUE, lists.limitMillis)
            lists.measure {
                now = 4_999
                lists.check()
            }
            assertFalse(lists.exhausted)
            assertFalse(budget.stopped())
            now = if (first) 6_500 else 5_000
            assertTrue(budget.stopped())
        }
    }

    @Test fun userCancellationAndUnlimitedRetriesKeepTheirMeaning() {
        var now = 0L
        var stopped = false
        val preparation = AutomaticScanBudget.forImport(true, stopRequested = { stopped }, clockMillis = { now })
        val repair = preparation.repairAfterPreparation()
        val unlimited = AutomaticScanBudget(timeLimitsEnabled = false, clockMillis = { now }, stopRequested = { stopped })
        now = 100_000
        assertFalse(unlimited.stopped())
        stopped = true
        for (budget in listOf(preparation, repair, unlimited)) {
            assertEquals("STOP_REQUESTED", budget.stopReason())
            assertTrue(budget.stopped())
        }
    }
}
