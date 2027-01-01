package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test

class QuickAutoCheckLimitTest {
    private enum class Module { KEEP, INVERT, HIDE }
    private data class Trial(val policy: String, val assumption: String, val unknown: Int, val stop: String)

    private fun image(version: Int, payload: String, edit: (x: Int, y: Int, n: Int) -> Module): Pair<LumaImage, PreprocessSettings> {
        val code = Encoder.encode(payload, ErrorCorrectionLevel.H,
            mapOf(EncodeHintType.QR_VERSION to version, EncodeHintType.QR_MASK_PATTERN to 3)).matrix
        val pitch = 8; val margin = 4 * pitch; val n = code.width; val size = n * pitch + margin * 2
        val edits = Array(n * n) { edit(it % n, it / n, n) }
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val px = i % size - margin; val py = i / size - margin
            val x = px / pitch; val y = py / pitch
            if (px < 0 || py < 0 || x >= n || y >= n) 255
            else if (edits[y * n + x] == Module.HIDE) 120
            else if ((code[x, y].toInt() == 1) != (edits[y * n + x] == Module.INVERT)) 0 else 255
        })
        val a = margin + (pitch - 1) / 2.0; val b = a + (n - 1) * pitch
        return image to PreprocessSettings(version = version, logicalGridAssigned = true,
            confirmedFinderPolarity = FinderPolarity.NORMAL,
            manualQuad = ImageQuad(PointD(a, a), PointD(b, a), PointD(b, b), PointD(a, b)),
            blackMax = 40, whiteMin = 210, automaticThresholds = false, photographicSource = true, lmCorrectionEnabled = false)
    }

    /** Inverted data modules make the code unreadable without adding unknown modules. */
    private fun damaged(): Pair<LumaImage, PreprocessSettings> {
        val data = QrCellRegions(2).codewordCoordinates
        return image(2, "check limit") { x, y, _ ->
            if (Coord(x, y) in data && (x * 7 + y * 3) % 5 < 2) Module.INVERT else Module.KEEP }
    }

    private fun budget(limit: ((Int) -> Long)?, trace: AutomaticScanTrace? = null) =
        AutomaticScanBudget(clockMillis = { 0L }, trace = trace, decodeCheckLimit = limit)

    private fun trials(report: String): List<Trial> = report.lines().let { lines ->
        lines.withIndex().filter { "DECODE: START" in it.value }.mapNotNull { (index, start) ->
            val end = lines.drop(index).firstOrNull { "DECODE: END" in it } ?: return@mapNotNull null
            fun value(line: String, key: String) = Regex("$key=(\\w+)").find(line)!!.groupValues[1]
            Trial(value(start, "policy"), value(start, "assumption"), value(start, "unknown").toInt(), value(end, "stop"))
        }
    }

    @Test fun onlyTheFirstRepairOfAnImportLimitsDecodings() {
        for (first in listOf(false, true)) {
            val preparation = AutomaticScanBudget.forImport(first, clockMillis = { 0L })
            for (budget in listOf(preparation.repairAfterPreparation(), preparation.reducedCopyAfterImport()))
                assertEquals(listOf(2_000L, 2_000L, 5_000L, 20_000L), listOf(1, 4, 10, 40).map(budget.decodeCheckLimit!!))
            assertNull(AutomaticScanBudget.forTextImport(first).decodeCheckLimit)
        }
        for (timeLimits in listOf(false, true))
            assertNull(AutomaticScanBudget.forRetry(timeLimitsEnabled = timeLimits).decodeCheckLimit)
        assertNull(AutomaticScanBudget(timeLimitsEnabled = false).repairAfterPreparation().decodeCheckLimit)
    }

    @Test fun anUnknownFormatIsRecoveredWithinTheFirstRepair() {
        // All 32 formats are tried, so this success needs more checks than the limit of other decodings.
        val payload = "UNKNOWN FORMAT ".repeat(6)
        val (image, settings) = image(10, payload) { x, y, n ->
            fun format(a: Int, b: Int) = a == 8 && b != 6 && (b < 9 || b >= n - 8)
            if (format(x, y) || format(y, x) || x in 20..37 && y in 20..37) Module.HIDE else Module.KEEP
        }
        val trace = AutomaticScanTrace { 0L }
        val result = QuickAutoRecovery().run(image, settings, budget(AutomaticScanBudget.IMPORT_DECODE_CHECKS, trace))
        assertEquals(payload, result.selected?.text)
        val checks = Regex("DECODE: END .*checks=(\\d+)").findAll(trace.report()).last().groupValues[1].toLong()
        assertTrue("$checks", checks > 2_000L)
    }

    @Test fun onlyAssumptionsAndMostlyUnknownReadingsAreLimited() {
        val (image, settings) = damaged()
        val trace = AutomaticScanTrace { 0L }
        val result = QuickAutoRecovery().run(image, settings, budget({ 0L }, trace))
        assertNull(result.selected)
        assertEquals(QuickAutoFailureReason.WORK_LIMIT, result.failureReason)
        // The stop is not reported as a time limit: no time has passed.
        val reasons = result.recovery.searchDiagnostic!!.incompleteReasons
        assertTrue(SearchIncompleteReason.WORK_LIMIT in reasons && SearchIncompleteReason.TIME_LIMIT !in reasons)
        val (limited, finished) = trials(trace.report()).partition { it.stop == "CHECK_LIMIT" }
        fun Trial.eligible() = unknown * 2 > 25 * 25 || policy == "AUTOMATIC_EXTENDED" && assumption != "NONE"
        assertTrue(limited.isNotEmpty() && limited.all { it.eligible() })
        assertTrue(finished.any { it.policy == "AUTOMATIC_EXTENDED" && it.assumption == "NONE" })
    }

    @Test fun aMostlyUnknownReadingStoppedByTheLimitIsLeftToTheRetry() {
        val payload = "MOSTLY UNKNOWN"
        val (image, settings) = image(5, payload) { x, y, n -> if (x in 9 until n - 1 && y in 9 until n - 1) Module.HIDE else Module.KEEP }
        val unknown = trials(AutomaticScanTrace { 0L }.also { QuickAutoRecovery().run(image, settings, budget(null, it)) }.report())
        assertTrue("$unknown", unknown.any { it.unknown * 2 > 37 * 37 })
        assertEquals(payload, QuickAutoRecovery().run(image, settings, budget(AutomaticScanBudget.IMPORT_DECODE_CHECKS)).selected?.text)
        val stopped = QuickAutoRecovery().run(image, settings, budget({ 5L }))
        assertNull(stopped.selected)
        assertEquals(QuickAutoFailureReason.WORK_LIMIT, stopped.failureReason)
        assertEquals(QuickAutoRetryMode.EXTENDED,
            QuickAutoCompletionPolicy.offeredRetry(QuickAutoRetryMode.EXTENDED, stopped.failureReason, false))
        assertEquals(payload, QuickAutoRecovery().run(image, settings, budget(null)).selected?.text)
    }

    @Test fun limitedWorkOnAdjustedOrReducedImagesOffersARetry() {
        val (image, settings) = damaged()
        val engine = QuickAutoRecovery()
        val missing = QuickAutoRecoveryResult(AutoRecoveryResult(emptyList(), emptyList()),
            failureReason = QuickAutoFailureReason.NO_CANDIDATE)
        val detect = { _: LumaImage, _: RecoveryCancellation -> GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA) }
        val contrast = engine.retryLocalContrast(missing, image, settings, budget({ 0L }), detect = detect)
        assertEquals(QuickAutoFailureReason.NO_CANDIDATE, contrast.failureReason)
        assertTrue(contrast.correctedRetryTimedOut)
        val reduced = engine.retryReducedCopy(missing, image, settings, budget({ 0L }), { copy, stop ->
            InitialGridEstimator.estimate(copy, emptyList(), stop)?.let(settings::withInitialGrid)
        }, detect)
        assertEquals(QuickAutoFailureReason.NO_CANDIDATE, reduced.failureReason)
        assertTrue(reduced.reducedCopyUnfinished)
    }
}
