package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.Version

/** Wall-clock allowance shared by all stages of one preparation or repair pass. */
class AutomaticScanBudget(
    private val limitMillis: Long = REPAIR_MILLIS,
    private val stopRequested: () -> Boolean = { false },
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    val timeLimitsEnabled: Boolean = true,
    val trace: AutomaticScanTrace? = null,
    val firstRun: Boolean = false,
    /** Stop checks allowed in one decoding that is subject to a work limit, by QR version; null without a limit. */
    internal val decodeCheckLimit: ((version: Int) -> Long)? = null,
) {
    companion object {
        /** Image preparation, including initial-grid estimation. */
        const val PREPARATION_MILLIS = 5_000L
        /** Repair after image preparation, or the whole of a TXT automatic repair. */
        const val REPAIR_MILLIS = 5_000L
        /** Shared by any missing initial-grid estimation and repair in the bounded retry. */
        const val EXTENDED_RETRY_MILLIS = 20_000L
        private const val STARTUP_EXTRA_MILLIS = 1_500L
        /** Grid estimation and repair of the reduced copy after an unsuccessful first import. */
        const val REDUCED_COPY_MILLIS = 5_000L
        /**
         * Work allowed in one decoding while a new import is repaired, so that long unsuccessful searches
         * leave time for the other corrections. It counts stop checks instead of time, so the stopping point
         * does not depend on the device. Larger versions have more blocks and need more checks to succeed.
         * Retries have no such limit.
         */
        internal val IMPORT_DECODE_CHECKS: (Int) -> Long = { version -> maxOf(2_000L, 500L * version) }

        /** Image preparation. Called on the worker, so queueing does not consume processing time. */
        fun forImport(firstRun: Boolean, stopRequested: () -> Boolean = { false },
            clockMillis: () -> Long = { System.nanoTime() / 1_000_000 }, trace: AutomaticScanTrace? = null) =
            AutomaticScanBudget(PREPARATION_MILLIS + if (firstRun) STARTUP_EXTRA_MILLIS else 0L,
                stopRequested, clockMillis, trace = trace, firstRun = firstRun)

        /** A TXT matrix needs no preparation; its repair receives the ordinary repair allowance. */
        fun forTextImport(firstRun: Boolean, stopRequested: () -> Boolean = { false },
            clockMillis: () -> Long = { System.nanoTime() / 1_000_000 }, trace: AutomaticScanTrace? = null) =
            AutomaticScanBudget(REPAIR_MILLIS + if (firstRun) STARTUP_EXTRA_MILLIS else 0L,
                stopRequested, clockMillis, trace = trace, firstRun = firstRun)

        /** The bounded retry, or with [timeLimitsEnabled] false the retry without time limits. */
        fun forRetry(stopRequested: () -> Boolean = { false },
            clockMillis: () -> Long = { System.nanoTime() / 1_000_000 }, trace: AutomaticScanTrace? = null,
            timeLimitsEnabled: Boolean = true) =
            AutomaticScanBudget(EXTENDED_RETRY_MILLIS, stopRequested, clockMillis, timeLimitsEnabled, trace)
    }

    private val started = clockMillis()
    init {
        require(limitMillis >= 0)
        trace?.event("TIME_BUDGET", "limitMs=$limitMillis firstRun=$firstRun timeLimits=$timeLimitsEnabled")
    }
    private val elapsedMillis: Long get() = (clockMillis() - started).coerceAtLeast(0)
    internal val remainingMillis: Long get() =
        if (timeLimitsEnabled) (limitMillis - elapsedMillis).coerceAtLeast(0) else Long.MAX_VALUE

    /** Preparation and repair share only the startup bonus, not their normal allowances. */
    fun repairAfterPreparation(): AutomaticScanBudget {
        val repairMillis = if (firstRun) minOf(REPAIR_MILLIS + STARTUP_EXTRA_MILLIS,
            (PREPARATION_MILLIS + REPAIR_MILLIS + STARTUP_EXTRA_MILLIS - elapsedMillis).coerceAtLeast(0)) else REPAIR_MILLIS
        return AutomaticScanBudget(repairMillis, stopRequested, clockMillis, timeLimitsEnabled, trace, firstRun,
            decodeCheckLimit = IMPORT_DECODE_CHECKS.takeIf { timeLimitsEnabled })
    }

    /** A separate allowance for the reduced copy; an unlimited run stays unlimited. */
    fun reducedCopyAfterImport(): AutomaticScanBudget =
        AutomaticScanBudget(REDUCED_COPY_MILLIS, stopRequested, clockMillis, timeLimitsEnabled, trace,
            decodeCheckLimit = IMPORT_DECODE_CHECKS.takeIf { timeLimitsEnabled })

    fun stopReason(): String? = when {
        stopRequested() -> "STOP_REQUESTED"
        timeLimitsEnabled && clockMillis() - started >= limitMillis -> "TOTAL_TIME_LIMIT"
        else -> null
    }
    fun stopped(): Boolean = stopReason() != null
    /** Called only after a trial stopped: either the allowance ended or the user stopped. */
    internal fun stopIsTimeLimit(): Boolean = !stopRequested()

    /** Without [decodeCheckLimit], every trial runs until the shared allowance ends; list decoding has no separate time budget. */
    internal fun listDecodingBudget(): ListDecodingBudget =
        ListDecodingBudget(limitMillis = Long.MAX_VALUE, clockMillis = { 0L })
}

enum class AutomaticScanAssumption { NONE, UTF8, SINGLE_SEGMENT, EXACT_KNOWN_BITS, UTF8_SINGLE_SEGMENT }

data class QuickAutoRecoveryResult(
    val recovery: AutoRecoveryResult,
    val selected: RecoveryCandidate? = null,
    val assumption: AutomaticScanAssumption? = null,
    val diagnosticReport: String? = null,
    val failureReason: QuickAutoFailureReason? = null,
    /** Sampling origin for the selected candidate, separate from the original editor image. */
    val contrastGrid: InitialGridEstimate? = null,
    /**
     * The retry on locally contrast-adjusted pixels reached a time or work limit. [failureReason] still
     * describes the original attempt; the 20-second retry may finish it.
     */
    val correctedRetryTimedOut: Boolean = false,
    /** A time or work limit was reached before the reduced copy was tried or finished; a longer retry can still complete it. */
    val reducedCopyUnfinished: Boolean = false,
    /** Grid of a result read from the reduced copy, in the coordinates of the original image. */
    val reducedGrid: InitialGridEstimate? = null,
)

/** The trial that produced the selected candidate; null when automatic repair did not settle on one result. */
internal val QuickAutoRecoveryResult.selectedEntry: RecoveryResultEntry?
    get() = selected?.identity()?.let { identity -> recovery.entries.firstOrNull { it.candidate.identity() == identity } }

/**
 * Settings for detailed repair after a selected result, so that it starts where the selected trial ended:
 * the search conditions of that trial and, for images, the decoded grid, orientation and polarity and the
 * way its cells were read. Without a selection the settings are unchanged.
 */
internal fun PreprocessSettings.withSelectedReading(result: QuickAutoRecoveryResult): PreprocessSettings {
    val entry = result.selectedEntry ?: return this
    val profile = entry.profile ?: return this
    val reading = profile.settings
    val conditions = copy(
        formatMismatchLimitMode = reading.formatMismatchLimitMode, formatMismatchLimit = reading.formatMismatchLimit,
        dataEccMismatchLimitMode = if (reading.effectiveDataEccMismatchLimit == 0) ErrorLimitMode.EXACT
            else reading.dataEccMismatchLimitMode,
        dataEccMismatchLimit = reading.dataEccMismatchLimit,
        listDecodingAdditionalErrors = reading.listDecodingAdditionalErrors, knownBitErrorLimit = reading.knownBitErrorLimit,
        assumeUtf8ByteSegments = reading.assumeUtf8ByteSegments, trustKnownPayloadCount = reading.trustKnownPayloadCount,
    )
    if (!photographicSource) return conditions
    val geometry = entry.attempt.hypothesis.geometry
    val curved = geometry.warp != null
    val quad = geometry.moduleCenterQuad()
    val across = quad.topRight - quad.topLeft; val down = quad.bottomLeft - quad.topLeft
    return conditions.copy(
        version = geometry.version, manualQuad = quad, manualCorners = emptyMap(),
        mirroredInput = across.x * down.y - across.y * down.x < 0,
        logicalGridAssigned = true, visibleFinderRole = null, manualFinders = emptyMap(),
        confirmedFinderPolarity = if (profile.inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL,
        lmGeometry = null, previewGeometry = geometry.takeIf { curved },
        distortionCorrection = distortionCorrection || curved,
        initialGridEstimate = reading.initialGridEstimate ?: initialGridEstimate,
        useUniformRegionUnknowns = useUniformRegionUnknowns || reading.useUniformRegionUnknowns,
        decideShiftSensitiveCells = decideShiftSensitiveCells || reading.decideShiftSensitiveCells,
        localContrastSampling = localContrastSampling || reading.localContrastSampling,
        blackMax = reading.blackMax, whiteMin = reading.whiteMin,
        // The image-wide estimate belongs to the pixels that were read.
        provisionalBlackMax = if (reading.localContrastSampling) reading.provisionalBlackMax else provisionalBlackMax,
        provisionalWhiteMin = if (reading.localContrastSampling) reading.provisionalWhiteMin else provisionalWhiteMin,
    ).let {
        if (reading.blurCorrection) it.withBlurReading(reading)
        // Automatic thresholds cannot repeat a reading at thresholds of its own.
        else it.copy(automaticThresholds = it.automaticThresholds && reading.automaticThresholds)
    }
}

/** The result of a reduced copy in coordinates of the image it was averaged from. */
internal fun ReducedCopyMap.result(r: AutoRecoveryResult): AutoRecoveryResult {
    fun settings(s: PreprocessSettings) = s.copy(manualQuad = s.manualQuad?.let(::quad),
        manualFinders = s.manualFinders.mapValues { point(it.value) }, initialGridEstimate = s.initialGridEstimate?.let(::grid))
    fun hypothesis(h: GeometryHypothesis) = h.copy(geometry = geometry(h.geometry), alignment = null)
    fun attempt(a: GeometryAttempt) = a.copy(hypothesis = hypothesis(a.hypothesis))
    fun profile(p: SamplingProfile?) = p?.copy(settings = settings(p.settings))
    return r.copy(finders = emptyList(), attempts = r.attempts.map(::attempt), profile = profile(r.profile),
        entries = r.entries.map { it.copy(attempt = attempt(it.attempt), profile = profile(it.profile)) },
        testedHypotheses = r.testedHypotheses.map(::hypothesis))
}

internal data class AutomaticScanSample(val hypothesis: GeometryHypothesis, val profile: SamplingProfile,
    val matrix: QrMatrix, val stats: MatrixSampler.SamplingStats) {
    /** Shift-sensitive modules were classified from their center brightness rather than left unknown. */
    val decided: Boolean get() = profile.settings.decideShiftSensitiveCells
    val rankingUnknownCount = imageUnknownCountForGeometryRanking(matrix, hypothesis.geometry.version)
    val unknownCount = (0 until matrix.dimension).sumOf { y ->
        (0 until matrix.dimension).count { x -> matrix[x, y].value == ModuleValue.ERASED }
    }
    // A scheduling heuristic, not a claim that this matrix cannot be recovered.
    val prefersImageCorrection = unknownCount * 2 > matrix.dimension * matrix.dimension
    var basicStarted = false
}

/** Imported text marks only erase cells; fixed 0/1 edits and image edits are never bypassed. */
internal fun PreprocessSettings.hasOnlyErasedTextEdits(): Boolean = !photographicSource &&
    preRecoverySoftEdits.isEmpty() && preRecoveryEdits.values.all { it == ModuleValue.ERASED }

/** Short, independent trials. The original settings and sampled observations remain immutable. */
class QuickAutoRecovery(private val engine: RecoveryEngine = RecoveryEngine()) {
    /** [blurImage] is the photograph for blur-corrected readings when [image] is a corrected copy of it. */
    fun run(image: LumaImage, settings: PreprocessSettings,
        budget: AutomaticScanBudget = AutomaticScanBudget(),
        onPartialResult: ((AutoRecoveryResult) -> Unit)? = null,
        blurImage: LumaImage? = null): QuickAutoRecoveryResult =
        runInternal(image, settings.copy(useUniformRegionUnknowns = true, manualCorners = emptyMap()), budget, textMatrix = false,
            onPartialResult = onPartialResult, blurImage = blurImage)

    /** A fresh import may spend unused repair time on corrected pixels. Never replace evidence
     * from the original pass or apply corrected thresholds to the editable image. [steps] are those of [image]; [others]
     * are boundaries that [image] itself does not show but the picture behind it does. */
    internal fun retryLocalContrast(original: QuickAutoRecoveryResult, image: LumaImage,
        settings: PreprocessSettings, budget: AutomaticScanBudget, steps: GridEstimationSteps = GridEstimationSteps(),
        others: List<ImageQuad> = emptyList(),
        detect: (LumaImage, RecoveryCancellation) -> GridBoundaries): QuickAutoRecoveryResult {
        if (original.selected != null ||
            original.failureReason == QuickAutoFailureReason.INTERNAL_ERROR ||
            original.failureReason == QuickAutoFailureReason.INTERRUPTED ||
            budget.stopped() || !LocalGridSearch.supports(image) ||
            settings.preRecoveryEdits.isNotEmpty() || settings.preRecoveryPrioritySearch.isNotEmpty()) return original
        val stop = RecoveryCancellation { budget.stopped() }
        val trace = budget.trace
        trace?.event("CONTRAST_RETRY", "START remainingMs=${budget.remainingMillis}")
        var trialLimited = false
        fun keepOriginal(): QuickAutoRecoveryResult {
            // An unfinished retry keeps the original reason, so that a missing grid is not reported as a limit.
            val timedOut = trialLimited || budget.stopReason() == "TOTAL_TIME_LIMIT"
            val failure = if (budget.stopReason() == "STOP_REQUESTED") QuickAutoFailureReason.INTERRUPTED else original.failureReason
            trace?.event("CONTRAST_RETRY", "END selected=false failure=$failure timedOut=$timedOut")
            return original.copy(failureReason = failure, diagnosticReport = trace?.report(), correctedRetryTimedOut = timedOut)
        }
        try {
            val corrected = LocalGridSearch.normalize(image, false, stop)
            stop.check()
            val boundaries = steps.once(GridEstimationStep.BOUNDARIES, stop) { detect(image, stop) }.boundaries
            stop.check()
            val grid = CopyGridEstimator.contrast(corrected, boundaries + others, stop, trace?.gridObserver(), steps, detect) ?: return keepOriginal()
            val histogram = IntArray(256)
            for (y in 0 until corrected.height) {
                stop.check()
                for (x in 0 until corrected.width) histogram[corrected.pixels[y * corrected.width + x]]++
            }
            val tones = InitialThresholdEstimator.estimateLuminanceHistogram(histogram)
            val trial = settings.withInitialGrid(grid)
                .copy(blackMax = tones?.blackMax ?: 96, whiteMin = tones?.whiteMin ?: 160,
                    provisionalBlackMax = tones?.blackMax ?: 96, provisionalWhiteMin = tones?.whiteMin ?: 160,
                    unknownColorClusters = emptyList(), lmCorrectionEnabled = settings.lmCorrectionEnabled)
                .withInitialErrorLimits()
            trace?.event("CONTRAST_RETRY", "sampling=LOCAL_CONTRAST grid=${trial.initialGridEstimate}")
            // Corrected pixels separate local tones; classify shift-sensitive modules from them as well.
            // Record the corrected reading so detailed repair analyzes the same pixels.
            val result = run(corrected, trial.copy(decideShiftSensitiveCells = true, localContrastSampling = true), budget,
                blurImage = image)
            if (result.selected != null) return result.copy(contrastGrid = trial.initialGridEstimate)
            trialLimited = result.failureReason == QuickAutoFailureReason.WORK_LIMIT
        } catch (_: RecoveryCancelledException) {
            // The original result is still available.
        }
        return keepOriginal()
    }

    /** One plain reading of locally corrected pixels on the same grid, before costlier corrections of the original. */
    private fun firstContrastReading(image: LumaImage, settings: PreprocessSettings, budget: AutomaticScanBudget): QuickAutoRecoveryResult? {
        val grid = settings.initialGridEstimate ?: return null
        if (settings.localContrastSampling || !LocalGridSearch.supports(image) || budget.stopped() ||
            settings.preRecoveryEdits.isNotEmpty() || settings.preRecoveryPrioritySearch.isNotEmpty()) return null
        val corrected = try { LocalGridSearch.normalize(image, false, RecoveryCancellation { budget.stopped() }) }
            catch (_: RecoveryCancelledException) { return null }
        val histogram = IntArray(256)
        for (value in corrected.pixels) histogram[value]++
        val tones = InitialThresholdEstimator.estimateLuminanceHistogram(histogram)
        val trial = settings.withInitialGrid(grid.copy(preprocessing = GridPreprocessing.LOCAL_CONTRAST))
            .copy(blackMax = tones?.blackMax ?: 96, whiteMin = tones?.whiteMin ?: 160,
                provisionalBlackMax = tones?.blackMax ?: 96, provisionalWhiteMin = tones?.whiteMin ?: 160,
                unknownColorClusters = emptyList(), lmCorrectionEnabled = settings.lmCorrectionEnabled,
                decideShiftSensitiveCells = true, localContrastSampling = true).withInitialErrorLimits()
        budget.trace?.event("CONTRAST_FIRST", "START")
        val result = runInternal(corrected, trial, budget, textMatrix = false, blurImage = image, firstReadingsOnly = true)
        budget.trace?.event("CONTRAST_FIRST", "END selected=${result.selected != null}")
        return result.takeIf { it.selected != null }?.copy(contrastGrid = trial.initialGridEstimate)
    }

    /**
     * After an unsuccessful pass, repeats grid estimation and repair on a half-size copy. Selection
     * rules are unchanged, and a selected result is returned in the original image's coordinates.
     * [steps] are those of [image].
     */
    internal fun retryReducedCopy(original: QuickAutoRecoveryResult, image: LumaImage, settings: PreprocessSettings,
        budget: AutomaticScanBudget, prepare: (LumaImage, RecoveryCancellation) -> PreprocessSettings?,
        detect: (LumaImage, RecoveryCancellation) -> GridBoundaries,
        steps: GridEstimationSteps = GridEstimationSteps()): QuickAutoRecoveryResult {
        if (original.selected != null || original.failureReason == QuickAutoFailureReason.INTERNAL_ERROR ||
            original.failureReason == QuickAutoFailureReason.INTERRUPTED || !EnhancedReadingCopies.supportsHalfSize(image) ||
            settings.preRecoveryEdits.isNotEmpty() || settings.preRecoveryPrioritySearch.isNotEmpty()) return original
        // On a slow device the earlier passes can use the whole allowance.
        if (budget.stopped()) return if (budget.stopIsTimeLimit()) original.copy(reducedCopyUnfinished = true) else original
        val trace = budget.trace
        val stop = RecoveryCancellation { budget.stopped() }
        trace?.event("REDUCED_COPY", "START remainingMs=${budget.remainingMillis}")
        var trialLimited = false
        try {
            val copy = EnhancedReadingCopies.halfSize(image, stop)
            val map = ReducedCopyMap(image, copy)
            val trial = prepare(copy, stop)
            // The copy may have lost one of several symbols of the image.
            val boundaries = if (trial == null) emptyList() else
                steps.once(GridEstimationStep.BOUNDARIES, stop) { detect(image, stop) }.boundaries
            stop.check()
            if (trial != null && trial.manualQuad.let { it == null || CopyGridEstimator.containsAll(map.quad(it), boundaries, trace?.gridObserver()) }) {
                val first = run(copy, trial, budget)
                val result = retryLocalContrast(first, copy, trial, budget, steps.ofCopy(GridImageCopy.HALF_SIZE),
                    boundaries.map(map::copyQuad), detect)
                if (result.selected != null) {
                    trace?.event("REDUCED_COPY", "END selected=true")
                    return result.copy(recovery = map.result(result.recovery), contrastGrid = result.contrastGrid?.let(map::grid),
                        reducedGrid = (result.contrastGrid ?: trial.initialGridEstimate)?.let(map::grid),
                        diagnosticReport = trace?.report())
                }
                trialLimited = result.failureReason == QuickAutoFailureReason.WORK_LIMIT || result.correctedRetryTimedOut
            }
        } catch (_: RecoveryCancelledException) {
            // The original result is still available.
        } catch (error: Exception) {
            trace?.event("REDUCED_COPY", "ERROR ${error.javaClass.simpleName}")
        } catch (_: OutOfMemoryError) {
            trace?.event("REDUCED_COPY", "ERROR OutOfMemoryError")
        }
        val timedOut = trialLimited || budget.stopReason() == "TOTAL_TIME_LIMIT"
        trace?.event("REDUCED_COPY", "END selected=false timedOut=$timedOut")
        return original.copy(failureReason = if (budget.stopReason() == "STOP_REQUESTED") QuickAutoFailureReason.INTERRUPTED
            else original.failureReason, diagnosticReport = trace?.report(),
            correctedRetryTimedOut = original.correctedRetryTimedOut || timedOut, reducedCopyUnfinished = timedOut)
    }

    /**
     * The retry without time limits: the half-size copy first, because it finishes sooner on the images
     * that reach this retry, then the original image and last its local contrast correction. A slow
     * device can spend the bounded retry before that correction, and some images are read only by it.
     */
    internal fun runCopyFirst(copy: (QuickAutoRecoveryResult) -> QuickAutoRecoveryResult,
        original: () -> QuickAutoRecoveryResult,
        contrast: (QuickAutoRecoveryResult) -> QuickAutoRecoveryResult): QuickAutoRecoveryResult =
        copy(QuickAutoRecoveryResult(AutoRecoveryResult(emptyList(), emptyList()))).takeIf { it.selected != null }
            ?: contrast(original())

    /** The rendered TXT grid has exact cell positions; only explicit stars authorize assignments. */
    fun runTextMatrix(image: LumaImage, settings: PreprocessSettings,
        budget: AutomaticScanBudget = AutomaticScanBudget(),
        onPartialResult: ((AutoRecoveryResult) -> Unit)? = null): QuickAutoRecoveryResult {
        require(settings.hasOnlyErasedTextEdits())
        require(settings.manualQuad != null && !settings.automaticThresholds)
        return runInternal(image, settings.copy(preRecoveryEdits = emptyMap(), preRecoverySoftEdits = emptySet(),
            preRecoveryPrioritySearch = emptySet(), manualCorners = emptyMap()), budget, textMatrix = true,
            textPriority = settings.preRecoveryPrioritySearch, onPartialResult = onPartialResult)
    }

    private fun runInternal(image: LumaImage, settings: PreprocessSettings,
        budget: AutomaticScanBudget, textMatrix: Boolean, textPriority: Set<Coord> = emptySet(),
        onPartialResult: ((AutoRecoveryResult) -> Unit)? = null, blurImage: LumaImage? = null,
        firstReadingsOnly: Boolean = false): QuickAutoRecoveryResult {
        require(blurImage == null || (blurImage.width == image.width && blurImage.height == image.height))
        // Quick automatic repair is an import operation, never a way around existing manual constraints.
        require(settings.preRecoveryEdits.isEmpty() && settings.preRecoveryPrioritySearch.isEmpty())
        val trace = budget.trace
        val repairStarted = trace?.elapsedMillis ?: 0L
        trace?.event("REPAIR", "START")
        if (textMatrix) trace?.event("INPUT_MODE", "TEXT_MATRIX fixedSampling=true priorityMarks=${textPriority.size} priorityCountLimit=false")
        trace?.event("INPUT", "size=${image.width}x${image.height} version=${settings.version} " +
            "logicalAssigned=${settings.logicalGridAssigned} polarity=${settings.confirmedFinderPolarity} " +
            "quad=${settings.manualQuad} uniformRegions=${settings.useUniformRegionUnknowns} timeLimits=${budget.timeLimitsEnabled}")
        settings.initialGridEstimate?.takeIf { !textMatrix }?.let {
            trace?.event("INITIAL_GRID", "method=${it.method} backend=${it.backend} preprocessing=${it.preprocessing} timing=${it.timingMismatch}")
        }
        val memory = RecoveryMemoryPolicy.current()
        val retention = RecoveryRetentionBudget(minOf(memory.retainedBytes, 8L * 1024 * 1024),
            maxCandidates = 32, workingLimitBytes = minOf(memory.workingBytes, 16L * 1024 * 1024))
        val accumulator = RecoveryResultAccumulator(retention)
        val partialSpacing = PartialResultSpacing()
        val counters = AutomaticScanAssumption.entries.associateWith { RecoveryDiscoveryCounter() }
        val allDiscovered = RecoveryDiscoveryCounter()
        var countingIncomplete = false
        // List decoding stops with the shared allowance, not after its own time budget.
        val listBudget = budget.listDecodingBudget()
        val sampled = mutableListOf<AutomaticScanSample>()
        // Only identical grids (and their transposes) reuse blur results in this run.
        val blurDecoded = BlurGridCache<Boolean>()
        val blurReadouts = BlurGridCache<BlurAwareReadoutResult?>()
        val blurEvidence = BlurGridCache<BlurAwareReadout.BlurEvidence?>()
        val blurFits = BlurGridCache<Double?>()
        val blurPreviews = BlurGridCache<Double?>()
        var internalError = false
        var timeLimited = false
        trace?.event("MEMORY", "retainedLimitBytes=${retention.limitBytes} workingLimitBytes=${retention.workingLimitBytes}")

        fun result(selected: RecoveryResultEntry? = null, assumption: AutomaticScanAssumption? = null): QuickAutoRecoveryResult {
            val retained = accumulator.result()
            val entries = retained.entries.map { entry ->
                if (selected != null && entry.candidate.identity() == selected.candidate.identity()) selected else entry
            }
            val count = if (countingIncomplete) RecoveryDiscoveryCount.AtLeast(maxOf(allDiscovered.snapshot.value,
                counters.values.maxOf { it.snapshot.value })) else allDiscovered.snapshot
            val end = when {
                selected != null -> "UNIQUE_VERIFIED_CANDIDATE"
                internalError -> "INTERNAL_ERROR"
                settings.manualQuad == null -> "NO_INITIAL_GRID"
                budget.stopReason() != null -> budget.stopReason()
                else -> "NO_UNIQUE_REPORTABLE_CANDIDATE"
            }
            val recovery = retained.copy(entries = entries,
                attempts = (entries.map { it.attempt } + retained.attempts.filter { it.recoveries.isEmpty() }).distinct(),
                discoveredCandidates = count, interrupted = budget.stopped())
            val failureReason = if (selected != null) null else QuickAutoFailureReason.classify(recovery,
                settings.manualQuad != null, budget.stopReason(), timeLimited, internalError)
            trace?.event("FINISH", "reason=$end repairMs=${trace.elapsedMillis - repairStarted} discovered=$count attempts=${retained.attemptedGeometries} " +
                "incomplete=${retained.searchDiagnostic?.incompleteReasons} failure=$failureReason")
            return QuickAutoRecoveryResult(recovery, selected?.candidate, assumption, trace?.report(), failureReason)
        }

        /** One decoding of [sample]; the candidate is set only when it alone is reportable and the trial was not stopped. */
        class Decoded(val attempt: GeometryAttempt, val profile: SamplingProfile, val candidate: RecoveryCandidate?,
            val finished: Boolean)

        /** With [onlySelected], a decoding that sets no candidate leaves nothing in the results. */
        fun decode(sample: AutomaticScanSample, policy: RecoveryExecutionPolicy, assumption: AutomaticScanAssumption,
            workLimited: Boolean = true, onlySelected: Boolean = false): Decoded {
            val reading = sample.profile.settings
            val request = executionSettings(settings, assumption).let {
                if (textMatrix) it.copy(lmCorrectionEnabled = false, distortionCorrection = false) else it
            }.let { if (sample.decided) it.copy(decideShiftSensitiveCells = true) else it }
                .let { if (reading.localContrastSampling) it.copy(localContrastSampling = true) else it }
                // A blur-corrected reading records its own thresholds for detailed repair.
                .let { if (reading.blurCorrection) it.copy(blurCorrection = true,
                    automaticThresholds = reading.automaticThresholds, localContrastSampling = reading.localContrastSampling) else it }
                // So does a reading at one threshold.
                .let { if (sample.decided && !reading.automaticThresholds) it.copy(automaticThresholds = false) else it }
            val trialStarted = trace?.elapsedMillis ?: 0L
            val exactTrial = policy == RecoveryExecutionPolicy.AUTOMATIC_EXACT
            val discoveryCounter = if (exactTrial || onlySelected) RecoveryDiscoveryCounter() else counters.getValue(assumption)
            // Mostly unknown readings and extended trials with an added assumption take most of the time of
            // unsuccessful imports. Other trials may need many checks to succeed, for example when the format
            // is unknown and all 32 are tried.
            val limit = budget.decodeCheckLimit?.takeIf { workLimited && (sample.prefersImageCorrection ||
                policy == RecoveryExecutionPolicy.AUTOMATIC_EXTENDED && assumption != AutomaticScanAssumption.NONE) }
                ?.invoke(sample.hypothesis.geometry.version)
            var checks = 0L
            var limited = false
            val stop = {
                checks++
                if (limit != null && checks > limit) limited = true
                limited || budget.stopped()
            }
            trace?.event("DECODE", "START policy=$policy assumption=$assumption curved=${sample.hypothesis.geometry.warp != null} " +
                "inverted=${sample.profile.inverted} thresholds=${sample.stats.thresholds} " +
                "unknown=${sample.unknownCount} dataEccLimit=${request.effectiveDataEccMismatchLimit} " +
                "tentativeBitLimit=0 exactSpaceBitLimit=${policy.exactSpaceBitLimit(0)} " +
                "listExtension=${request.listDecodingAdditionalErrors}")
            val outcome = engine.recoverWithDiagnostics(sample.matrix,
                request = RecoveryRequest(
                    trustKnownPayloadCount = request.trustKnownPayloadCount,
                    assumeUtf8ByteSegments = request.assumeUtf8ByteSegments,
                    formatConstraint = request.formatConstraint,
                    maxFormatMismatches = 5,
                    maxKnownDataEccMismatches = request.effectiveDataEccMismatchLimit,
                    listDecodingAdditionalErrors = request.listDecodingAdditionalErrors,
                    knownBitErrorLimit = request.knownBitErrorLimit,
                    executionPolicy = policy,
                    allowAutomaticPrioritySearch = textMatrix,
                ),
                execution = RecoveryExecutionControls(
                    retentionBudget = retention.fresh(),
                    stopRequested = stop,
                    stopIsTimeLimit = budget::stopIsTimeLimit,
                    stopIsWorkLimit = { limited && !budget.stopped() },
                    listDecodingBudget = listBudget,
                    discoveryCounter = discoveryCounter,
                    onPartialResult = onPartialResult?.takeUnless { onlySelected }?.let { publish -> { outcome ->
                        val profile = sample.profile.copy(settings = request.copy(
                            blackMax = sample.stats.thresholds?.blackMax ?: request.blackMax,
                            whiteMin = sample.stats.thresholds?.whiteMin ?: request.whiteMin))
                        publish(accumulator.includingPending(GeometryAttempt(sample.hypothesis, sample.matrix,
                            sample.stats, outcome.candidates, outcome.failure, outcome.searchDiagnostic), profile))
                    } },
                    partialResultSpacing = partialSpacing,
                ),
            )
            val stoppedAtLimit = limited && !budget.stopped()
            val trialStopped = stoppedAtLimit || budget.stopped()
            val reportable = canReport(outcome)
            val profile = sample.profile.copy(settings = request.copy(
                blackMax = sample.stats.thresholds?.blackMax ?: request.blackMax,
                whiteMin = sample.stats.thresholds?.whiteMin ?: request.whiteMin))
            val attempt = GeometryAttempt(sample.hypothesis, sample.matrix, sample.stats,
                outcome.candidates, outcome.failure, outcome.searchDiagnostic)
            if (!onlySelected || (reportable && !trialStopped)) {
                if (exactTrial || onlySelected) outcome.candidates.forEach(counters.getValue(assumption)::record)
                outcome.candidates.forEach(allDiscovered::record)
                countingIncomplete = countingIncomplete || outcome.searchDiagnostic.candidatesOmitted ||
                    outcome.discoveredCandidates is RecoveryDiscoveryCount.AtLeast
                accumulator.add(attempt, profile)
                // The trial's own snapshots end with it; present a withheld change from the accumulated results.
                if (onPartialResult != null) partialSpacing.continueWith { onPartialResult(accumulator.interruptedSnapshot()) }
            }
            if (budget.stopped() && budget.stopIsTimeLimit()) timeLimited = true
            trace?.event("DECODE", "END durationMs=${(trace.elapsedMillis - trialStarted)} " +
                "stop=${if (stoppedAtLimit) "CHECK_LIMIT" else budget.stopReason() ?: "NONE"} checks=$checks " +
                "candidates=${outcome.discoveredCandidates} retainedCandidates=${outcome.candidates.size} reportable=$reportable failure=${outcome.failure?.reason} " +
                "incomplete=${outcome.searchDiagnostic.incompleteReasons} unresolved=${outcome.searchDiagnostic.unresolvedCalculations} " +
                "rejected=${outcome.searchDiagnostic.candidateRejections} " +
                "list=${outcome.searchDiagnostic.listDecodingExecution}")
            trace?.event("FORMATS", outcome.searchDiagnostic.formatOutcomes.joinToString(" ") {
                "${it.ecLevel}/${it.dataMask}=${it.state}(candidate=${it.hasCandidate},reason=${it.reason})"
            })
            return Decoded(attempt, profile,
                if (!trialStopped && reportable) outcome.candidates.single { it.isSelectableRecovery } else null, !trialStopped)
        }

        /** A representative must survive the outer retention stage as well. */
        fun select(decoded: Decoded, assumption: AutomaticScanAssumption): QuickAutoRecoveryResult? {
            val candidate = decoded.candidate ?: return null
            if (accumulator.result().entries.any { it.candidate.identity() == candidate.identity() })
                return result(RecoveryResultEntry(decoded.attempt, candidate, decoded.profile), assumption)
            trace?.event("SELECTION", "Candidate omitted by outer retention")
            return null
        }

        fun trial(sample: AutomaticScanSample, policy: RecoveryExecutionPolicy,
            assumptions: List<AutomaticScanAssumption> = payloadAssumptions): QuickAutoRecoveryResult? {
            for (assumption in assumptions) {
                if (budget.stopped()) return null
                partialSpacing.deliverWithheld()
                if (policy == RecoveryExecutionPolicy.AUTOMATIC_BASIC && assumption == AutomaticScanAssumption.NONE &&
                    needsExactFormatTrial(sample.matrix, settings.formatConstraint)) {
                    trial(sample, RecoveryExecutionPolicy.AUTOMATIC_EXACT,
                        listOf(AutomaticScanAssumption.EXACT_KNOWN_BITS))?.let { return it }
                    if (budget.stopped()) return null
                }
                if (policy == RecoveryExecutionPolicy.AUTOMATIC_BASIC && assumption == AutomaticScanAssumption.NONE)
                    sample.basicStarted = true
                if (assumption in listOf(AutomaticScanAssumption.SINGLE_SEGMENT, AutomaticScanAssumption.UTF8_SINGLE_SEGMENT) &&
                    !engine.hasTrustablePayloadHeader(sample.matrix, settings.formatConstraint, 6)) continue
                select(decode(sample, policy, assumption), assumption)?.let { return it }
            }
            return null
        }

        /**
         * Blurred photographs: read modules with blur correction at several unknown bands. A candidate
         * is accepted when it is the sole reportable candidate of at least one band and no band reports
         * a different one. Each band is recorded as blur correction with its thresholds, so detailed
         * repair reproduces the reading.
         */
        fun blurTrial(input: AutomaticScanSample): QuickAutoRecoveryResult? {
            if (textMatrix || budget.stopped() || input.profile.settings.blurCorrection) return null
            val geometry = input.hypothesis.geometry
            // A curved grid has no single projective mapping for the uniform blur model.
            if (geometry.warp != null) return null
            val inverted = input.profile.inverted
            // Blur is estimated on the photograph itself; a locally contrast-adjusted copy distorts it.
            val source = blurImage ?: image
            val stop = RecoveryCancellation { budget.stopped() }
            val centers = Version.getVersionForNumber(geometry.version).alignmentPatternCenters
            fun grid(quad: ImageQuad) = GridGeometry(geometry.version, FinderRole.TOP_LEFT, quad.topLeft.x,
                quad.topLeft.y, geometry.modulePitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
            fun evidenceFor(q: ImageQuad): BlurAwareReadout.BlurEvidence? =
                // Fixed patterns are symmetric under transposition, and blur shapes are in image coordinates.
                blurEvidence.getOrPut(q, geometry.dimension, inverted, transposed = true) {
                    BlurAwareReadout.blurEvidence(source, grid(q), centers, inverted, stop)
                }
            // Other orientations are compared with the selected blur only: one convolution each.
            fun fitFor(q: ImageQuad, blur: BlurShape): Double? =
                blurFits.getOrPut(q, geometry.dimension, inverted to blur, transposed = true) {
                    BlurAwareReadout.knownResidual(source, grid(q), centers, inverted, blur, stop)
                }
            val started = trace?.elapsedMillis ?: 0L
            val inputQuad = geometry.moduleCenterQuad()
            val inputEvidence = evidenceFor(inputQuad)
            val applies = inputEvidence != null && blurAwareReadingApplies(inputEvidence)
            // A full reading costs far more than the coarse fit, so read only the orientation whose fixed
            // patterns fit best (its transpose fits them equally). When this input is not that orientation,
            // read the best one now instead of waiting for its turn among the orientations.
            val fits = if (applies) orientations(inputQuad).associateWith { other ->
                if (other == inputQuad) inputEvidence!!.residual else fitFor(other, inputEvidence!!.blur) ?: Double.POSITIVE_INFINITY } else emptyMap()
            val best = fits.values.minOrNull()
            val quad = if (inputEvidence != null && best != null && inputEvidence.residual > best * 1.05)
                fits.minByOrNull { it.value }!!.key else inputQuad
            val target = if (quad == inputQuad) geometry else grid(quad)
            val evidence = if (quad == inputQuad) inputEvidence else evidenceFor(quad)
            trace?.event("BLUR_READOUT", "EVIDENCE blur=${inputEvidence?.blur} ratio=${inputEvidence?.residualRatio} " +
                "residual=${inputEvidence?.residual} best=$best pitch=${inputEvidence?.sourcePitch} applies=$applies " +
                "redirected=${quad != inputQuad} originalImage=${blurImage != null} durationMs=${(trace.elapsedMillis - started)}")
            if (!applies || evidence == null || !evidence.indicatesBlur) return null
            // Refined grids get fresh evidence even when the corner movement is small.
            if (blurDecoded.contains(quad, geometry.dimension, inverted)) return null
            // A short coarse reading with one corner refinement predicts whether the full reading can
            // fit the fixed patterns; most unsuccessful full readings are skipped.
            val previewStarted = trace?.elapsedMillis ?: 0L
            val preview = blurPreviews.getOrPut(quad, geometry.dimension, inverted to evidence.blur, transposed = true) {
                BlurAwareReadout.previewKnownError(source, target, centers, inverted, evidence.blur,
                    refineCorners = true, cancellation = stop)
            }
            val promising = preview != null && preview < BLUR_PREVIEW_KNOWN_ERROR_LIMIT
            trace?.event("BLUR_READOUT", "PREVIEW knownError=$preview promising=$promising " +
                "durationMs=${(trace.elapsedMillis - previewStarted)}")
            if (!promising) return null
            blurDecoded.put(quad, inverted, true)
            // A transposed grid reads the same module darkness, transposed; only decoding differs.
            val reused = blurReadouts.find(quad, geometry.dimension, inverted, transposed = true)
            val readout = if (reused != null) reused.value?.let { if (reused.transposed) it.transposed() else it }
            else BlurCorrectedSampling.read(source, target, inverted, budget::stopped,
                onStage = trace?.let { t -> { stage, ms -> t.event("BLUR_READOUT", "STAGE $stage durationMs=$ms") } },
                clockMillis = { trace?.elapsedMillis ?: 0L }).also { blurReadouts.put(quad, inverted, it) }
            if (reused != null) trace?.event("BLUR_READOUT", "REUSED transposed=${reused.transposed}")
            trace?.event("BLUR_READOUT", "READ blur=${readout?.blur} knownError=${readout?.knownCellError} " +
                "pitch=${readout?.workingPitch} quad=${readout?.geometry?.imageQuad}")
            if (readout == null) return null
            val observations = BlurCorrectedSampling.observations(readout.darkness)
            val hypothesis = GeometryHypothesis(emptyList(), readout.geometry, quickGeometryScore(source, readout.geometry, input.profile))
            val reportable = mutableListOf<Decoded>()
            var unfinishedBand = false
            for (band in BlurAwareReadout.DEFAULT_BANDS) {
                if (budget.stopped()) return null
                partialSpacing.deliverWithheld()
                val pair = BlurCorrectedSampling.thresholds(band)
                // The reading comes from the photograph, so detailed repair must not apply local contrast.
                val profile = input.profile.copy(settings = input.profile.settings.copy(blurCorrection = true,
                    automaticThresholds = false, blackMax = pair.blackMax, whiteMin = pair.whiteMin,
                    decideShiftSensitiveCells = false, localContrastSampling = false))
                val (matrix, stats) = MatrixSampler(source, profile).sampleObserved(readout.geometry, profile, observations)
                val sample = AutomaticScanSample(hypothesis, profile, matrix, stats)
                trace?.event("BLUR_READOUT", "BAND $band thresholds=$pair unknown=${sample.unknownCount}")
                // Once a band is reportable, the others must finish: a stopped one could hide a contradiction.
                val decoded = decode(sample, RecoveryExecutionPolicy.AUTOMATIC_BASIC, AutomaticScanAssumption.NONE,
                    workLimited = reportable.isEmpty())
                if (decoded.candidate != null) reportable += decoded
                // A work or time limit or the user can stop any band, including the last one.
                unfinishedBand = unfinishedBand || !decoded.finished
            }
            val chosen = blurBandChoice(reportable.map { it.candidate!!.identity() },
                reportable.map { it.attempt.samplingStats.thresholds == BlurCorrectedSampling.AUTOMATIC_THRESHOLDS }, unfinishedBand)
            trace?.event("BLUR_READOUT", "END selected=${chosen != null} reportableBands=${reportable.size} unfinishedBand=$unfinishedBand " +
                "distinctCandidates=${reportable.map { it.candidate!!.identity() }.distinct().size}")
            return chosen?.let { select(reportable[it], AutomaticScanAssumption.NONE) }
        }

        fun earlyTrial(input: AutomaticScanSample): QuickAutoRecoveryResult? {
            if (input.prefersImageCorrection) {
                trace?.event("DECODE", "DEFER reason=IMAGE_CORRECTION_FIRST unknown=${input.unknownCount}")
                return null
            }
            return trial(input, RecoveryExecutionPolicy.AUTOMATIC_BASIC, listOf(AutomaticScanAssumption.NONE))
        }

        fun sample(hypothesis: GeometryHypothesis, profile: SamplingProfile): AutomaticScanSample {
            val start = trace?.elapsedMillis ?: 0L
            trace?.event("SAMPLE", "START")
            val observations = observeModules(image, hypothesis.geometry, profile, budget::stopped)
            val (matrix, stats) = MatrixSampler(image, profile).sampleObserved(hypothesis.geometry, profile, observations)
            if (textPriority.isNotEmpty()) {
                val orientation = orientations(requireNotNull(settings.manualQuad)).indexOf(hypothesis.geometry.imageQuad)
                require(orientation >= 0)
                val allowed = QrCellRegions(settings.version).codewordCoordinates
                textPriority.forEach { coord ->
                    var x = coord.x; var y = coord.y
                    repeat(orientation / 2) { val previous = x; x = y; y = matrix.dimension - 1 - previous }
                    if (orientation % 2 == 1) { val previous = x; x = y; y = previous }
                    if (Coord(x, y) in allowed && matrix[x, y].value == ModuleValue.ERASED)
                        matrix.setPrioritySearch(x, y, true)
                }
            }
            trace?.event("SAMPLE", "durationMs=${trace.elapsedMillis - start} stop=${budget.stopReason() ?: "NONE"}")
            return AutomaticScanSample(hypothesis, profile, matrix, stats)
        }

        var contrastPixels: LumaImage? = null

        /**
         * One reading of a curved grid without unknown cells: locally corrected pixels, and each cell decided by its
         * center brightness at one threshold. RS correction then has to find every wrong cell itself. Only a selected
         * candidate enters the results, because the decided cells are guesses that look better than an honest reading.
         */
        fun decidedTrial(input: AutomaticScanSample): QuickAutoRecoveryResult? {
            val geometry = input.hypothesis.geometry
            if (textMatrix || budget.stopped() || geometry.warp == null || !LocalGridSearch.supports(image)) return null
            // The same pixels were already read without unknown cells.
            if (settings.localContrastSampling && input.decided && input.unknownCount == 0) return null
            val started = trace?.elapsedMillis ?: 0L
            val pixels = contrastPixels ?: (if (settings.localContrastSampling) image else
                LocalGridSearch.normalize(image, false, RecoveryCancellation { budget.stopped() }).let {
                    LumaImage(it.width, it.height, it.pixels, image.rgbPixels)
                }).also { contrastPixels = it }
            // The thresholds of the photograph do not apply to corrected pixels.
            val automatic = input.profile.copy(settings = input.profile.settings.copy(automaticThresholds = true,
                provisionalBlackMax = 96, provisionalWhiteMin = 160, decideShiftSensitiveCells = true, localContrastSampling = true))
            val observations = observeModules(pixels, geometry, automatic, budget::stopped)
            val pair = MatrixSampler(pixels, automatic).sampleObserved(geometry, automatic, observations).second.thresholds ?: return null
            val middle = (pair.blackMax + pair.whiteMin) / 2
            val profile = automatic.copy(settings = automatic.settings.copy(automaticThresholds = false,
                blackMax = middle, whiteMin = middle + 1))
            val (matrix, stats) = MatrixSampler(pixels, profile).sampleObserved(geometry, profile, observations)
            val decoded = decode(AutomaticScanSample(input.hypothesis, profile, matrix, stats),
                RecoveryExecutionPolicy.AUTOMATIC_BASIC, AutomaticScanAssumption.NONE, onlySelected = true)
            trace?.event("DECIDED_READING", "END threshold=$middle selected=${decoded.candidate != null} " +
                "durationMs=${trace.elapsedMillis - started}")
            return select(decoded, AutomaticScanAssumption.NONE)
        }

        fun curvedTrial(input: AutomaticScanSample): QuickAutoRecoveryResult? = earlyTrial(input) ?: decidedTrial(input)

        try {
            val quad = settings.manualQuad ?: return result()
            trace?.event("ORIENTATIONS", "START")
            val seeds = orientations(quad).flatMapIndexed { index, oriented ->
                val pitch = oriented.topLeft.distanceTo(oriented.topRight) / (16 + 4 * settings.version)
                val geometry = GridGeometry(settings.version, FinderRole.TOP_LEFT,
                    oriented.topLeft.x, oriented.topLeft.y, pitch, 0.0, oriented, GeometryModel.MANUAL_PROJECTIVE).reanchored()
                settings.variants().map { profile ->
                    Triple(index, GeometryHypothesis(emptyList(), geometry, quickGeometryScore(image, geometry, profile)), profile)
                }
            }.sortedWith(compareBy<Triple<Int, GeometryHypothesis, SamplingProfile>> {
                if (settings.logicalGridAssigned && it.first == 0) 0 else 1
            }.thenBy { it.second.quickScore })
            trace?.event("ORIENTATIONS", "END ranked=${seeds.map { "${it.first}/${it.third.inverted}/${it.second.quickScore}" }}")
            // The estimate already followed the cells of a bent symbol: read that grid before any flat one. Following
            // does not show whether the symbol is mirrored.
            val followed = if (textMatrix) null else settings.followedGrid(quad)
            val followedSamples = mutableListOf<AutomaticScanSample>()
            for (geometry in listOfNotNull(followed, followed?.transposed())) for (profile in settings.variants()) {
                if (budget.stopped()) break
                trace?.event("FOLLOWED_GRID", "START inverted=${profile.inverted} mirrored=${geometry !== followed}")
                val sample = sample(GeometryHypothesis(emptyList(), geometry, quickGeometryScore(image, geometry, profile)), profile)
                curvedTrial(sample)?.let { return it }
                followedSamples += sample
            }
            // The later trials take longer, so a readable format decides which reading is worth them.
            val keptFollowed = followedSamples.filter { FormatSolver.trustedCandidate(it.matrix) != null }.ifEmpty { followedSamples }
            // The image-ranked orientations get correction time before unrelated rotations
            // and payload assumptions can spend the shared allowance.
            for ((order, seed) in seeds.take(2).withIndex()) {
                val (_, hypothesis, profile) = seed
                if (budget.stopped()) break
                val input = sample(hypothesis, profile)
                sampled += input
                earlyTrial(input)?.let { return it }
                if (firstReadingsOnly) continue
                if (order == 0 && !textMatrix) firstContrastReading(image, settings, budget)?.let { return it }
                blurTrial(input)?.let { return it }
            }
            if (firstReadingsOnly) return result()
            // Correct the image before trying additional payload assumptions. Stream useful
            // curved mappings and keep only two sampled candidates for later extended trials. The order above
            // is kept: bending or blur can make the fixed patterns fit another orientation better than a known one.
            val lastTracking = mutableListOf<() -> QuickAutoRecoveryResult?>()
            for ((order, input) in sampled.withIndex()) {
                if (budget.stopped()) break
                trace?.event("ORIENTATION_CORRECTION", "START orientation=${seeds[order].first} inverted=${input.profile.inverted}")
                if (textMatrix) {
                    trial(input, RecoveryExecutionPolicy.AUTOMATIC_BASIC,
                        if (input.basicStarted) payloadAssumptions.drop(1) else payloadAssumptions)?.let { return it }
                    trial(input, RecoveryExecutionPolicy.AUTOMATIC_EXTENDED)?.let { return it }
                    continue
                }
                var refinedInput: AutomaticScanSample? = null
                fun tryLm(): QuickAutoRecoveryResult? {
                    if (budget.stopped()) return null
                    val lmStarted = trace?.elapsedMillis ?: 0L
                    trace?.event("LM", "START")
                    val refined = projectivePatternHypothesis(image, input.profile, listOf(input.hypothesis), budget::stopped)
                    if (budget.stopped() && budget.stopIsTimeLimit()) timeLimited = true
                    trace?.event("LM", "END durationMs=${trace.elapsedMillis - lmStarted} candidate=${refined != null} " +
                        "stop=${budget.stopReason() ?: "NONE"}")
                    refinedInput = if (refined != null && !budget.stopped()) sample(refined, input.profile) else null
                    return refinedInput?.let { earlyTrial(it) ?: blurTrial(it) }
                }
                if (!input.prefersImageCorrection) tryLm()?.let { return it }
                else trace?.event("LM", "DEFER reason=CURVED_CORRECTION_FIRST")
                val ranked = mutableListOf<AutomaticScanSample>()
                val seenCurves = mutableSetOf<GridGeometry>()
                fun retained(geometry: GridGeometry): AutomaticScanSample? {
                    if (!seenCurves.add(geometry)) return null
                    val candidate = sample(GeometryHypothesis(emptyList(), geometry,
                        quickGeometryScore(image, geometry, input.profile)), input.profile)
                    ranked += candidate
                    ranked.sortWith(compareBy<AutomaticScanSample> { it.rankingUnknownCount }.thenBy { it.hypothesis.quickScore })
                    if (ranked.size > 2) ranked.removeAt(ranked.lastIndex)
                    trace?.event("CURVE_RANKING", "unknown=${candidate.rankingUnknownCount} retained=${candidate in ranked}")
                    return candidate.takeIf { it in ranked }
                }
                // Tracking takes long and rarely helps a grid without usable landmarks, for example in a wrong
                // orientation. Such grids wait until the end; the others wait for the trials that need no tracking.
                val tracking = mutableListOf<Sequence<GridGeometry>>()
                val withoutLandmarks = mutableListOf<Sequence<GridGeometry>>()
                fun track(sources: List<Sequence<GridGeometry>>, last: Boolean): QuickAutoRecoveryResult? {
                    for (source in sources) {
                        if (budget.stopped()) return null
                        trace?.event("CURVE_TRACKING", "START last=$last")
                        for (geometry in source) {
                            if (budget.stopped()) return null
                            val candidate = retained(geometry) ?: continue
                            curvedTrial(candidate)?.let { return it }
                            trial(candidate, RecoveryExecutionPolicy.AUTOMATIC_BASIC,
                                if (candidate.basicStarted) payloadAssumptions.drop(1)
                                else payloadAssumptions)?.let { return it }
                            trial(candidate, RecoveryExecutionPolicy.AUTOMATIC_EXTENDED)?.let { return it }
                        }
                        trace?.event("CURVE_TRACKING", "END stop=${budget.stopReason() ?: "NONE"}")
                    }
                    return null
                }
                // A projective LM fit must not displace the original curved-grid seed.
                val curveSeeds = listOfNotNull(input.hypothesis.geometry, refinedInput?.hypothesis?.geometry).distinct().toMutableList()
                var seedIndex = 0
                while (seedIndex < curveSeeds.size) {
                    val seed = curveSeeds[seedIndex++]
                    if (budget.stopped()) break
                    trace?.event("CURVE_GENERATION", "START progressive=true")
                    val detector = CurvedGridDetector(image, input.profile, stopRequested = budget::stopped)
                    val stages = detector.progressiveCandidates(seed)
                    val iterator = stages.landmarks.iterator()
                    var generated = 0
                    while (!budget.stopped()) {
                        val generationStarted = trace?.elapsedMillis ?: 0L
                        if (!iterator.hasNext()) break
                        val geometry = iterator.next()
                        generated++
                        trace?.event("CURVE_GENERATION", "CANDIDATE index=$generated durationMs=${trace.elapsedMillis - generationStarted} " +
                            "memoryLimited=${detector.contourMemoryLimited} stop=${budget.stopReason() ?: "NONE"}")
                        if (budget.stopped()) break
                        retained(geometry)?.let(::curvedTrial)?.let { return it }
                    }
                    // With assigned Finders and a known polarity the grid is no guess, and a hidden Finder alone explains missing landmarks.
                    val assigned = settings.logicalGridAssigned && settings.confirmedFinderPolarity != FinderPolarity.UNKNOWN && seeds[order].first == 0
                    (if (generated > 0 || assigned) tracking else withoutLandmarks).add(stages.tracked)
                    trace?.event("CURVE_GENERATION", "END candidates=$generated memoryLimited=${detector.contourMemoryLimited} " +
                        "stop=${budget.stopReason() ?: "NONE"}")
                    if (input.prefersImageCorrection && seedIndex == 1) {
                        tryLm()?.let { return it }
                        refinedInput?.hypothesis?.geometry?.takeIf { it !in curveSeeds }?.let(curveSeeds::add)
                    }
                }
                val laterTrials = (if (order == 0) keptFollowed else emptyList()) + ranked + listOfNotNull(refinedInput) + input
                for (candidate in laterTrials) {
                    if (budget.stopped()) break
                    trial(candidate, RecoveryExecutionPolicy.AUTOMATIC_BASIC,
                        if (candidate.basicStarted) payloadAssumptions.drop(1)
                        else payloadAssumptions)?.let { return it }
                }
                for (candidate in laterTrials) {
                    if (budget.stopped()) break
                    trial(candidate, RecoveryExecutionPolicy.AUTOMATIC_EXTENDED)?.let { return it }
                }
                track(tracking, last = false)?.let { return it }
                if (withoutLandmarks.isNotEmpty()) lastTracking += { track(withoutLandmarks, last = true) }
            }
            for ((_, hypothesis, profile) in seeds.drop(2)) {
                if (budget.stopped()) break
                val input = sample(hypothesis, profile)
                trial(input, RecoveryExecutionPolicy.AUTOMATIC_BASIC)?.let { return it }
                if (textMatrix) trial(input, RecoveryExecutionPolicy.AUTOMATIC_EXTENDED)?.let { return it }
                else blurTrial(input)?.let { return it }
            }
            for (track in lastTracking) track()?.let { return it }
        } catch (_: RecoveryCancelledException) {
            trace?.event("CANCELLED", "stop=${budget.stopReason() ?: "CANCELLATION"}")
            // Keep completed trials and the initial grid for the detailed workflow.
        } catch (error: Exception) {
            internalError = true
            trace?.event("ERROR", error.javaClass.simpleName)
            accumulator.markIncomplete(SearchIncompleteReason.INTERNAL_ERROR)
        }
        return result()
    }

    companion object {
        private val payloadAssumptions = listOf(AutomaticScanAssumption.NONE, AutomaticScanAssumption.UTF8,
            AutomaticScanAssumption.SINGLE_SEGMENT, AutomaticScanAssumption.UTF8_SINGLE_SEGMENT)

        // Confirmed or explicitly selected formats already use the ordinary single-format path.
        internal fun needsExactFormatTrial(matrix: QrMatrix, constraint: QrFormatConstraint?): Boolean =
            constraint?.candidateCount != 1 && FormatSolver.trustedCandidate(matrix) == null

        fun executionSettings(saved: PreprocessSettings, assumption: AutomaticScanAssumption,
            listExtension: Int = 1): PreprocessSettings {
            require(listExtension in 1..2)
            val input = if (saved.hasOnlyErasedTextEdits()) saved.copy(preRecoveryEdits = emptyMap(),
                preRecoverySoftEdits = emptySet(), preRecoveryPrioritySearch = emptySet()) else saved
            return input.copy(
                distortionCorrection = true, lmCorrectionEnabled = true,
                knownBitErrorLimit = 0,
                listDecodingAdditionalErrors = if (assumption == AutomaticScanAssumption.EXACT_KNOWN_BITS) 0 else listExtension,
                formatMismatchLimitMode = ErrorLimitMode.MANUAL, formatMismatchLimit = 5,
                dataEccMismatchLimitMode = ErrorLimitMode.MANUAL,
                dataEccMismatchLimit = if (assumption == AutomaticScanAssumption.EXACT_KNOWN_BITS) 0 else ErrorLimitPolicy.automaticScanData(saved.version),
                assumeUtf8ByteSegments = assumption in listOf(AutomaticScanAssumption.UTF8, AutomaticScanAssumption.UTF8_SINGLE_SEGMENT),
                trustKnownPayloadCount = assumption in listOf(AutomaticScanAssumption.SINGLE_SEGMENT, AutomaticScanAssumption.UTF8_SINGLE_SEGMENT),
            )
        }

        internal fun orientations(quad: ImageQuad): List<ImageQuad> = (0..3).flatMap { turn ->
            val p = quad.asList()
            val rotated = ImageQuad(p[turn], p[(turn + 1) % 4], p[(turn + 2) % 4], p[(turn + 3) % 4])
            listOf(rotated, rotated.transposed())
        }

        /**
         * Index of the band to adopt among bands with a sole reportable candidate, or null when there
         * is none, bands report different candidates, or an unfinished band could still do so. The band that automatic blur-correction
         * thresholds reproduce is preferred.
         */
        internal fun blurBandChoice(identities: List<Any>, automaticThresholds: List<Boolean>, unfinishedBand: Boolean = false): Int? {
            require(identities.size == automaticThresholds.size)
            if (unfinishedBand || identities.isEmpty() || identities.distinct().size != 1) return null
            return automaticThresholds.indexOf(true).takeIf { it >= 0 } ?: 0
        }

        /**
         * Known-cell error of the coarse preview below which the full blur-corrected reading runs.
         * Passing this screening condition does not establish successful decoding.
         */
        internal const val BLUR_PREVIEW_KNOWN_ERROR_LIMIT = .10

        internal fun blurAwareReadingApplies(evidence: BlurAwareReadout.BlurEvidence): Boolean = evidence.indicatesBlur

        internal fun canReport(outcome: RecoveryOutcome): Boolean {
            val diagnostic = outcome.searchDiagnostic
            if (outcome.discoveredCandidates != RecoveryDiscoveryCount.Exact(1) ||
                !diagnostic.coverageComplete || diagnostic.unsearched || diagnostic.incompleteReasons.isNotEmpty() ||
                diagnostic.unresolvedCalculations || diagnostic.candidatesOmitted) return false
            val candidate = outcome.candidates.singleOrNull { it.isSelectableRecovery } ?: return false
            if (candidate.hasNonCanonicalTail) return false
            // With zero bit enumeration, SUCCESS_WINDOW in a list pass means its complete
            // current root lists were checked; later decoder parameter trials were skipped.
            val stops = candidate.combinationSearch.stops
            return stops.isEmpty() || (stops == setOf(CombinationSearchStop.SUCCESS_WINDOW) &&
                diagnostic.listDecodingExecution?.newTrials?.get(ListDecodingStage.WITHOUT_ASSIGNMENTS)?.let { it > 0 } == true)
        }
    }
}

/**
 * Results for identical grids examined in one automatic run. Small corner changes can cross the
 * preview gate and must be evaluated again. With `transposed` allowed, the exact transpose also
 * matches; the caller adapts its value.
 */
internal class BlurGridCache<V> {
    class Hit<V>(val value: V, val transposed: Boolean)
    private class Entry<V>(val quad: ImageQuad, val key: Any?, val value: V)
    private val entries = mutableListOf<Entry<V>>()

    fun find(quad: ImageQuad, dimension: Int, key: Any?, transposed: Boolean = false): Hit<V>? {
        require(dimension >= 21)
        entries.firstOrNull { it.key == key && it.quad == quad }?.let { return Hit(it.value, false) }
        if (!transposed) return null
        val flipped = quad.transposed()
        return entries.firstOrNull { it.key == key && it.quad == flipped }?.let { Hit(it.value, true) }
    }

    fun contains(quad: ImageQuad, dimension: Int, key: Any?): Boolean = find(quad, dimension, key) != null

    fun put(quad: ImageQuad, key: Any?, value: V) { entries += Entry(quad, key, value) }

    /**
     * A stored null is a result too. A cancelled [compute] stores nothing. With [transposed], the
     * value must not depend on which of the two transposed grids produced it.
     */
    fun getOrPut(quad: ImageQuad, dimension: Int, key: Any?, transposed: Boolean = false, compute: () -> V): V {
        find(quad, dimension, key, transposed)?.let { return it.value }
        return compute().also { put(quad, key, it) }
    }
}
