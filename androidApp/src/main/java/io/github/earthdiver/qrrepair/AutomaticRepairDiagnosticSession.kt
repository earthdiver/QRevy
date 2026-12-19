package io.github.earthdiver.qrrepair

import io.github.earthdiver.qrrepair.core.GridDetectionBackend
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.PreprocessSettings
import io.github.earthdiver.qrrepair.core.AutomaticScanTrace
import io.github.earthdiver.qrrepair.core.GridEstimationTrace
import io.github.earthdiver.qrrepair.core.ImageQuad
import io.github.earthdiver.qrrepair.core.InitialGridEstimate
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import io.github.earthdiver.qrrepair.core.RecoveryCancelledException
import io.github.earthdiver.qrrepair.core.AutomaticScanBudget
import io.github.earthdiver.qrrepair.core.QuickAutoRecovery
import io.github.earthdiver.qrrepair.core.QuickAutoRecoveryResult
import io.github.earthdiver.qrrepair.core.QuickAutoFailureReason
import io.github.earthdiver.qrrepair.core.AutoRecoveryResult

internal enum class QuickAutoRetryMode { EXTENDED, UNLIMITED }

/** Keeps the original automatic input, independent of later detailed-editor changes. */
internal class AutomaticRepairDiagnosticSession(
    val image: LumaImage,
    settings: PreprocessSettings,
    val baselineReport: String,
    boundaries: List<ImageQuad> = emptyList(),
    val textMatrix: Boolean = false,
    boundaryDetectionComplete: Boolean = boundaries.isNotEmpty(),
    private var boundaryBackend: GridDetectionBackend = GridDetectionBackend.UNKNOWN,
    private val detectFallback: (LumaImage, RecoveryCancellation) -> List<ImageQuad> =
        io.github.earthdiver.qrrepair.core.ZxingJavaGridDetector::detect,
) {
    val settings = settings.recoverySnapshot()
    private var boundaries = boundaries.takeIf { boundaryDetectionComplete || it.isNotEmpty() }?.toList()
    var extendedReport: String? = null
    var unlimitedRepairReport: String? = null
    @Volatile var nextRetry: QuickAutoRetryMode? = QuickAutoRetryMode.EXTENDED
        private set
    private var extendedSettings = this.settings

    data class Extension(val result: QuickAutoRecoveryResult, val settings: PreprocessSettings)

    /**
     * The retry to offer after a failure. A corrected-pixel retry that ran out of time merits only the
     * bounded retry: the retry without time limits does not repeat it.
     */
    fun offeredRetry(reason: QuickAutoFailureReason, correctedRetryTimedOut: Boolean): QuickAutoRetryMode? =
        nextRetry?.takeIf { reason == QuickAutoFailureReason.TIME_LIMIT ||
            correctedRetryTimedOut && it == QuickAutoRetryMode.EXTENDED }

    /** One bounded attempt, then one unlimited attempt; both reuse completed geometry. */
    fun extend(trace: AutomaticScanTrace, stopped: () -> Boolean,
        clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
        estimateGrid: (LumaImage, List<ImageQuad>, RecoveryCancellation, GridEstimationTrace?) -> InitialGridEstimate? =
            ::estimateForRepair,
        recover: (LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult = { input, saved, budget ->
            if (textMatrix) QuickAutoRecovery().runTextMatrix(input, saved, budget)
            else QuickAutoRecovery().run(input, saved, budget)
        },
        retryContrast: (QuickAutoRecoveryResult, LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult =
            { original, input, saved, budget ->
                QuickAutoRecovery().retryLocalContrast(original, input, saved, budget, InitialGridDetection::normalizedBoundaries)
            }): Extension {
        val mode = checkNotNull(nextRetry) { "Automatic retry sequence is complete" }
        nextRetry = if (mode == QuickAutoRetryMode.EXTENDED) QuickAutoRetryMode.UNLIMITED else null
        val bounded = mode == QuickAutoRetryMode.EXTENDED
        val budget = AutomaticScanBudget.forRetry(stopRequested = stopped, clockMillis = clockMillis,
            trace = trace, timeLimitsEnabled = bounded)
        trace.event("EXTENDED_RETRY", "START mode=$mode timeLimits=$bounded restart=true")
        val result = try {
            if (extendedSettings.manualQuad == null) extendedSettings = settingsForRetry(trace,
                RecoveryCancellation(budget::stopped), timeLimitsEnabled = bounded, estimateGrid = estimateGrid)
            else trace.event("INITIAL_GRID_RETRY", "REUSED")
            val original = recover(image, extendedSettings, budget)
            // A bounded retry may spend its remaining time on corrected pixels, as the import does.
            if (bounded && !textMatrix) retryContrast(original, image, extendedSettings, budget) else original
        } catch (_: RecoveryCancelledException) {
            QuickAutoRecoveryResult(AutoRecoveryResult(emptyList(), emptyList()), diagnosticReport = trace.report(),
                failureReason = if (stopped()) QuickAutoFailureReason.INTERRUPTED else QuickAutoFailureReason.TIME_LIMIT,
                unverifiedInitialGrid = QuickAutoRecovery.startsFromUnverifiedGrid(extendedSettings, textMatrix))
        }
        trace.event("EXTENDED_RETRY", "END failure=${result.failureReason} selected=${result.selected != null}")
        val report = trace.report()
        if (bounded) extendedReport = report else unlimitedRepairReport = report
        return Extension(result.copy(diagnosticReport = report), extendedSettings)
    }

    /** A missing grid is retried on the original input, without altering either editor or baseline. */
    fun settingsForRetry(trace: AutomaticScanTrace, cancellation: RecoveryCancellation,
        timeLimitsEnabled: Boolean = false,
        estimateGrid: (LumaImage, List<ImageQuad>, RecoveryCancellation, GridEstimationTrace?) -> InitialGridEstimate? =
            ::estimateForRepair): PreprocessSettings {
        if (settings.manualQuad != null) {
            trace.event("INITIAL_GRID_RETRY", "REUSED")
            return settings
        }
        trace.event("PREPARATION", "START timeLimits=$timeLimitsEnabled")
        val start = trace.elapsedMillis
        return try {
            cancellation.check()
            val detected = boundaries ?: detectFallback(image, cancellation).also {
                cancellation.check()
                boundaries = it.toList()
                boundaryBackend = GridDetectionBackend.ZXING_JAVA
            }
            val grid = estimateGrid(image, detected, cancellation, trace.gridObserver())
            cancellation.check()
            trace.event("INITIAL_GRID", "durationMs=${trace.elapsedMillis - start} result=$grid stop=NONE")
            if (grid == null) settings else settings.withInitialGrid(grid)
                .copy(lmCorrectionEnabled = settings.lmCorrectionEnabled).withInitialErrorLimits()
        } catch (e: RecoveryCancelledException) {
            trace.event("INITIAL_GRID", "durationMs=${trace.elapsedMillis - start} result=null stop=CANCELLED")
            throw e
        } finally {
            trace.event("PREPARATION", "END")
        }
    }

    /** Retries serve quick automatic repair, which may start from an unverified grid. */
    private fun estimateForRepair(image: LumaImage, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace?): InitialGridEstimate? =
        InitialGridDetection.estimate(image, boundaries, cancellation, trace, unverifiedFallback = true, backend = boundaryBackend, boundedImport = true)

    fun report(): String = "QRevy automatic repair diagnostic v1\n\n=== NORMAL LIMITS ===\n" + baselineReport +
        (extendedReport?.let { "\n\n=== EXTENDED RETRY (20 seconds) ===\n$it" } ?: "") +
        (unlimitedRepairReport?.let { "\n\n=== AUTOMATIC RETRY (no time limit) ===\n$it" } ?: "")
}
