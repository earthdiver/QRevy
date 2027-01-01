package io.github.earthdiver.qrrepair

import io.github.earthdiver.qrrepair.core.GridBoundaries
import io.github.earthdiver.qrrepair.core.GridDetectionBackend
import io.github.earthdiver.qrrepair.core.GridEstimationMemory
import io.github.earthdiver.qrrepair.core.GridImageCopy
import io.github.earthdiver.qrrepair.core.GridSearchOrder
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
import io.github.earthdiver.qrrepair.core.QuickAutoRetryMode
import io.github.earthdiver.qrrepair.core.QuickAutoCompletionPolicy

/** Keeps the original automatic input, independent of later detailed-editor changes. */
internal class AutomaticRepairDiagnosticSession(
    val image: LumaImage,
    settings: PreprocessSettings,
    val baselineReport: String,
    /** Null when the detection of boundaries is not complete. */
    private var boundaries: GridBoundaries? = null,
    val textMatrix: Boolean = false,
    private val memory: GridEstimationMemory = GridEstimationMemory(),
    private val detectFallback: (LumaImage, RecoveryCancellation) -> List<ImageQuad> =
        io.github.earthdiver.qrrepair.core.ZxingJavaGridDetector::detect,
) {
    val settings = settings.recoverySnapshot()
    var extendedReport: String? = null
    var unlimitedRepairReport: String? = null
    @Volatile var nextRetry: QuickAutoRetryMode? = QuickAutoRetryMode.EXTENDED
        private set
    private var extendedSettings = this.settings

    data class Extension(val result: QuickAutoRecoveryResult, val settings: PreprocessSettings)

    /** The retry to offer after a failure; see [QuickAutoCompletionPolicy.offeredRetry]. */
    fun offeredRetry(reason: QuickAutoFailureReason, correctedRetryTimedOut: Boolean,
        reducedCopyUnfinished: Boolean = false): QuickAutoRetryMode? =
        QuickAutoCompletionPolicy.offeredRetry(nextRetry, reason, correctedRetryTimedOut, reducedCopyUnfinished)

    /** One bounded attempt, then one unlimited attempt; both reuse completed geometry. */
    fun extend(trace: AutomaticScanTrace, stopped: () -> Boolean,
        clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
        estimateGrid: (LumaImage, GridBoundaries, RecoveryCancellation, GridEstimationTrace?) -> InitialGridEstimate? =
            ::estimateForRepair,
        recover: (LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult = { input, saved, budget ->
            if (textMatrix) QuickAutoRecovery().runTextMatrix(input, saved, budget)
            else QuickAutoRecovery().run(input, saved, budget)
        },
        retryContrast: (QuickAutoRecoveryResult, LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult =
            { original, input, saved, budget ->
                QuickAutoRecovery().retryLocalContrast(original, input, saved, budget, memory.of(input),
                    detect = InitialGridDetection::normalizedBoundaries)
            },
        retryReduced: (QuickAutoRecoveryResult, LumaImage, PreprocessSettings, AutomaticScanBudget) -> QuickAutoRecoveryResult =
            { original, input, saved, budget ->
                val steps = memory.of(input)
                QuickAutoRecovery().retryReducedCopy(original, input, saved, budget, { copy, stop ->
                    InitialGridDetection.reducedCopySettings(copy, saved, stop, trace.gridObserver(), steps.ofCopy(GridImageCopy.HALF_SIZE))
                }, InitialGridDetection::normalizedBoundaries, steps)
            }): Extension {
        val mode = checkNotNull(nextRetry) { "Automatic retry sequence is complete" }
        nextRetry = mode.next
        val bounded = mode == QuickAutoRetryMode.EXTENDED
        val budget = AutomaticScanBudget.forRetry(stopRequested = stopped, clockMillis = clockMillis,
            trace = trace, timeLimitsEnabled = bounded)
        trace.event("EXTENDED_RETRY", "START mode=$mode timeLimits=$bounded restart=true")
        val result = try {
            if (extendedSettings.manualQuad == null) extendedSettings = settingsForRetry(trace,
                RecoveryCancellation(budget::stopped), timeLimitsEnabled = bounded, estimateGrid = estimateGrid)
            else trace.event("INITIAL_GRID_RETRY", "REUSED")
            when {
                textMatrix -> recover(image, extendedSettings, budget)
                // A bounded retry may spend its remaining time on corrected pixels and a reduced copy, as the import does.
                bounded -> retryReduced(retryContrast(recover(image, extendedSettings, budget), image, extendedSettings, budget),
                    image, extendedSettings, budget)
                else -> QuickAutoRecovery().runCopyFirst({ retryReduced(it, image, extendedSettings, budget) },
                    { recover(image, extendedSettings, budget) }) { retryContrast(it, image, extendedSettings, budget) }
            }
        } catch (_: RecoveryCancelledException) {
            QuickAutoRecoveryResult(AutoRecoveryResult(emptyList(), emptyList()), diagnosticReport = trace.report(),
                failureReason = if (stopped()) QuickAutoFailureReason.INTERRUPTED else QuickAutoFailureReason.TIME_LIMIT)
        }
        trace.event("EXTENDED_RETRY", "END failure=${result.failureReason} selected=${result.selected != null}")
        val report = trace.report()
        if (bounded) extendedReport = report else unlimitedRepairReport = report
        return Extension(result.copy(diagnosticReport = report), extendedSettings)
    }

    /** A missing grid is retried on the original input, without altering either editor or baseline. */
    fun settingsForRetry(trace: AutomaticScanTrace, cancellation: RecoveryCancellation,
        timeLimitsEnabled: Boolean = false,
        estimateGrid: (LumaImage, GridBoundaries, RecoveryCancellation, GridEstimationTrace?) -> InitialGridEstimate? =
            ::estimateForRepair): PreprocessSettings {
        if (settings.manualQuad != null) {
            trace.event("INITIAL_GRID_RETRY", "REUSED")
            return settings
        }
        trace.event("PREPARATION", "START timeLimits=$timeLimitsEnabled")
        val start = trace.elapsedMillis
        return try {
            cancellation.check()
            val detected = boundaries ?: GridBoundaries(detectFallback(image, cancellation), GridDetectionBackend.ZXING_JAVA).also {
                cancellation.check()
                boundaries = it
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

    /** A retry keeps the order of quick repair and repeats only what the first attempt did not finish. */
    private fun estimateForRepair(image: LumaImage, boundaries: GridBoundaries, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace?): InitialGridEstimate? =
        InitialGridDetection.estimate(image, boundaries, cancellation, GridSearchOrder.QUICK_REPAIR, trace, memory.of(image))

    fun report(): String = "QRevy automatic repair diagnostic v1\n\n=== NORMAL LIMITS ===\n" + baselineReport +
        (extendedReport?.let { "\n\n=== EXTENDED RETRY (20 seconds) ===\n$it" } ?: "") +
        (unlimitedRepairReport?.let { "\n\n=== AUTOMATIC RETRY (no time limit) ===\n$it" } ?: "")
}
