package qrevy.web

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import io.github.earthdiver.qrrepair.core.*
import org.junit.Test
import kotlin.test.*

class QuickRecoveryPreparationTest {
    private val blank = LumaImage(1, 1, intArrayOf(255))
    private val noGrid = PreprocessSettings(photographicSource = true)

    @Test fun thresholdsArePreparedBeforeAGridTimeoutAndFinderRolesRemainUnknown() {
        val events=mutableListOf<String>()
        var stopped=false
        val result=QuickRecovery.prepareImageSettings(noGrid,RecoveryCancellation{stopped},
            thresholds={events+="tones";InitialThresholdEstimate(30,210,emptyList(),false)},
            colors={events+="colors";null},
            estimateGrid={cancellation->events+="grid";stopped=true;cancellation.check();null})
        assertEquals(listOf("tones","colors","grid"),events)
        assertEquals(30,result.blackMax)
        assertEquals(210,result.whiteMin)
        assertNull(result.manualQuad)
        assertFalse(result.logicalGridAssigned)
        assertEquals(FinderPolarity.UNKNOWN,result.confirmedFinderPolarity)
    }

    @Test fun aMissingGridRetryKeepsPreparedTonesAndDoesNotRepeatThresholdWork() {
        val saved=noGrid.copy(blackMax=30,whiteMin=210)
        var gridCalls=0
        val result=QuickRecovery.prepareImageSettings(saved,RecoveryCancellation.NONE,retry=true,
            thresholds={error("Prepared tones must be reused")},colors={error("Prepared colors must be reused")},
            estimateGrid={gridCalls++;null})
        assertEquals(1,gridCalls)
        assertEquals(saved,result)
    }

    @Test fun stoppingBeforePreparationDoesNotRunThresholdOrGridWork() {
        val result=QuickRecovery.prepareImageSettings(noGrid,RecoveryCancellation{true},
            thresholds={error("Thresholds must not run")},colors={error("Colors must not run")},
            estimateGrid={error("Grid must not run")})
        assertNull(result.manualQuad)
        assertFalse(result.logicalGridAssigned)
        assertEquals(noGrid.blackMax,result.blackMax)
    }

    @Test fun preparationTimeoutSurvivesTheFreshRepairAllowanceWithOrWithoutTracing() {
        for (firstRun in listOf(false, true)) for (diagnostics in listOf(false, true)) {
            var now = 0L
            val trace = if (diagnostics) AutomaticScanTrace { now } else null
            val budget = AutomaticScanBudget.forImport(firstRun, clockMillis = { now }, trace = trace)
            now = if (firstRun) 6500 else 5000
            assertTrue(budget.stopped())
            assertFalse(budget.repairAfterPreparation().stopped())

            val result = QuickRecovery.runPreparedImage(blank, noGrid, budget, separateRepairBudget = true)
            assertEquals(QuickAutoFailureReason.TIME_LIMIT, result.failureReason)
            assertNull(result.selected)
            if (diagnostics) assertContains(result.diagnosticReport!!, "IMPORT_FINISH: failure=TIME_LIMIT stage=INITIAL_GRID")
            else assertNull(result.diagnosticReport)
        }
    }

    @Test fun boundedRetryPreparationTimeoutRemainsATimeLimit() {
        var now = 0L
        val budget = AutomaticScanBudget.forRetry(clockMillis = { now })
        now = AutomaticScanBudget.EXTENDED_RETRY_MILLIS
        val result = QuickRecovery.runPreparedImage(blank, noGrid, budget, separateRepairBudget = false)
        assertEquals(QuickAutoFailureReason.TIME_LIMIT, result.failureReason)
        assertNull(result.selected)
    }

    @Test fun completedPreparationWithoutAGridIsNotATimeout() {
        var now = 0L
        val budget = AutomaticScanBudget.forImport(false, clockMillis = { now })
        now = AutomaticScanBudget.PREPARATION_MILLIS - 1
        val result = QuickRecovery.runPreparedImage(blank, noGrid, budget, separateRepairBudget = true)
        assertEquals(QuickAutoFailureReason.NO_INITIAL_GRID, result.failureReason)
    }

    @Test fun unlimitedPreparationDoesNotBecomeATimeout() {
        var now = 0L
        val budget = AutomaticScanBudget(clockMillis = { now }, timeLimitsEnabled = false)
        now = 100_000
        val result = QuickRecovery.runPreparedImage(blank, noGrid, budget, separateRepairBudget = false)
        assertEquals(QuickAutoFailureReason.NO_INITIAL_GRID, result.failureReason)
    }

    @Test fun userStopTakesPrecedenceOverPreparationTimeout() {
        for (separate in listOf(false, true)) {
            var now = 0L
            var stop = false
            val budget = AutomaticScanBudget(clockMillis = { now }, stopRequested = { stop })
            now = 10_000
            stop = true
            val result = QuickRecovery.runPreparedImage(blank, noGrid, budget, separateRepairBudget = separate)
            assertEquals(QuickAutoFailureReason.INTERRUPTED, result.failureReason)
            assertNull(result.selected)
        }
    }

    @Test fun anAvailableGridCanStillRecoverWithTheFreshRepairAllowance() {
        val code = Encoder.encode("prepared grid", ErrorCorrectionLevel.L).matrix
        val size = (code.width + 8) * 4
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / 4 - 4
            val y = i / size / 4 - 4
            if (x in 0 until code.width && y in 0 until code.height && code[x, y].toInt() == 1) 0 else 255
        })
        val end = 17.5 + (code.width - 1) * 4
        val settings = noGrid.copy(version = (code.width - 17) / 4,
            manualQuad = ImageQuad(PointD(17.5,17.5), PointD(end,17.5), PointD(end,end), PointD(17.5,end)),
            automaticThresholds = true, lmCorrectionEnabled = false)
        var now = 0L
        val budget = AutomaticScanBudget.forImport(false, clockMillis = { now })
        now = AutomaticScanBudget.PREPARATION_MILLIS
        val result = QuickRecovery.runPreparedImage(image, settings, budget, separateRepairBudget = true)
        assertEquals("prepared grid", result.selected?.text)
        assertNull(result.failureReason)
    }
}
