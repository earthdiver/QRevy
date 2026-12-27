package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.PriorityQueue

data class CodewordRepairInfo(
    val rawIndex: Int,
    val blockIndex: Int,
    val localIndex: Int,
    val originalUnknownMask: Int,
    val postConstraintUnknownMask: Int,
    val rsErrata: Boolean,
    val partialEnumerated: Boolean,
    /** bit index is 0=MSB .. 7=LSB */
    val constraintKindsByBit: Map<Int, PayloadConstraintSolver.ConstraintKind> = emptyMap(),
    val bitConstraintSolved: Boolean = false,
    val knownBitSearch: Boolean = false,
    val knownBitErrorBits: Set<Int> = emptySet(),
    val listDecoding: ListDecodingDerivation? = null,
    /** Unmasked values assigned by structure constraints, before any later RS correction. */
    val constraintValuesByBit: Map<Int, Int> = emptyMap(),
    val temporaryImageErasure: Boolean = false,
)

data class RecoveryCandidate(
    val version: Int,
    val ecLevel: ErrorCorrectionLevel,
    val dataMask: Int,
    val text: String?,
    val dataBytes: ByteArray,
    val formatMatches: Int,
    val formatMismatches: Int,
    val originalErasedCodewords: Int,
    val erasedCodewords: Int,
    val correctedErrataSymbols: Int,
    val knownBitMismatchesAfterCorrection: Int,
    val knownBitsCompared: Int,
    val correctedInterleaved: IntArray,
    val extraction: CodewordExtraction,
    val constraintFilledBits: Int = 0,
    val constraintPlans: Int = 0,
    val constraintEvidenceBits: Int = 0,
    val inferredMode: Int? = null,
    val inferredCount: Int? = null,
    val partialGuessedBits: Int = 0,
    val minRsMargin: Int = 0,
    val repairInfo: List<CodewordRepairInfo> = emptyList(),
    val constraintForcedByUserSetting: Boolean = false,
    val singleSegmentStatus: SingleSegmentStatus? = null,
    val rsBitDiagnostic: RsBitDiagnostic? = null,
    /** Explicit priority guesses, never original observations or permanent manual pins. */
    val priorityAssignments: Map<Coord, ModuleValue> = emptyMap(),
    /** Other derivations of exactly the same QR; each retains its own metrics and provenance. */
    val alternativeDerivations: List<RecoveryCandidate> = emptyList(),
    /** Only blocks with equivalent routes; route 1 is the representative used by repairInfo. */
    val blockDerivations: Map<Int, List<PartialCodewordSolver.Derivation>> = emptyMap(),
    val combinationSearch: CombinationSearchSummary = CombinationSearchSummary(),
    val formatSelection: FormatSelection? = null,
    val formatRoute: FormatSelectionReason? = null,
    val fnc1ApplicationIndicator: Int? = null,
    val structuredAppend: StructuredAppendInfo? = null,
    val displayConditions: RecoveryDisplayConditions? = null,
    val manualDataEccMismatches: Int? = null,
    val manualDataEccCompared: Int? = null,
    val conventionalRsDiagnostic: ConventionalRsDiagnostic? = null,
    val actualBlockMethods: List<RecoveryBlockMethod> = emptyList(),
    val searchDiagnostic: RecoverySearchDiagnostic? = null,
    val derivationsOmitted: Boolean = false,
    val listDecodingMismatchLimit: Int? = null,
    val utf8AssumptionApplied: Boolean = false,
) {
    /** Derived from retained bytes, so saved sessions need no new trusted validation flag. */
    val hasNonCanonicalTail: Boolean by lazy {
        StrictQrPayloadValidator.checkRecoveryData(dataBytes, version, false, false, allowNonCanonicalTail = true) &&
            !StrictQrPayloadValidator.isValid(dataBytes, version)
    }
    val priorityGuessedBits: Int get() = priorityAssignments.size
    val payloadParsed: Boolean get() = text != null
    val knownAgreementScore: Int get() = knownBitsCompared - knownBitMismatchesAfterCorrection
    val knownAgreementRatio: Double get() = if (knownBitsCompared == 0) 0.0 else knownAgreementScore.toDouble() / knownBitsCompared
    val score: Int
        get() = (if (payloadParsed) -200_000 else 0) +
            formatMismatches * 500 - formatMatches * 6 +
            knownBitMismatchesAfterCorrection * 300 - (knownBitsCompared / 12) +
            correctedErrataSymbols * 5 + erasedCodewords * 2 +
            partialGuessedBits * 2 - constraintFilledBits * 3 - minRsMargin * 12
}

enum class RecoveryFailureStage { EXTRACTION, DEINTERLEAVE, REED_SOLOMON, PAYLOAD_VALIDATION }

enum class RecoveryFailureReason {
    ERASURE_CAPACITY_EXCEEDED,
    BOUNDED_BIT_SEARCH_LIMIT,
    ERROR_ERASURE_CAPACITY_EXCEEDED,
    NO_RS_CONSISTENT_ASSIGNMENT,
    RS_CORRECTION_FAILED,
    QR_COMBINATION_SEARCH_LIMIT,
    KNOWN_DATA_ECC_MISMATCH_LIMIT,
    KNOWN_BIT_CONSTRAINT_CONFLICT,
    RS_BIT_SPACE_LIMIT,
    FORMAT_EDIT_CONFLICT,
    FORMAT_MISMATCH_LIMIT,
    MANUAL_PIN_CONFLICT,
    SINGLE_SEGMENT_CONDITION_UNAVAILABLE,
}

internal fun classifyRsFailure(reason: RsFailureReason?, erasureShortfallBits: Int): RecoveryFailureReason = when (reason) {
    RsFailureReason.KNOWN_BIT_CONSTRAINT_CONFLICT -> RecoveryFailureReason.KNOWN_BIT_CONSTRAINT_CONFLICT
    RsFailureReason.BIT_SPACE_LIMIT -> RecoveryFailureReason.RS_BIT_SPACE_LIMIT
    RsFailureReason.BOUNDED_BIT_SEARCH_LIMIT -> RecoveryFailureReason.BOUNDED_BIT_SEARCH_LIMIT
    RsFailureReason.NO_CONSISTENT_ASSIGNMENT -> RecoveryFailureReason.NO_RS_CONSISTENT_ASSIGNMENT
    RsFailureReason.ERROR_ERASURE_CAPACITY_EXCEEDED -> RecoveryFailureReason.ERROR_ERASURE_CAPACITY_EXCEEDED
    RsFailureReason.ERASURE_CAPACITY_EXCEEDED -> RecoveryFailureReason.ERASURE_CAPACITY_EXCEEDED
    RsFailureReason.CORRECTION_FAILED, null -> if (erasureShortfallBits > 0)
        RecoveryFailureReason.ERASURE_CAPACITY_EXCEEDED else RecoveryFailureReason.RS_CORRECTION_FAILED
}

/** Best diagnostic from attempts that did not produce an RS-consistent candidate. */
data class RecoveryFailure(
    val ecLevel: ErrorCorrectionLevel,
    val dataMask: Int,
    val formatMatches: Int,
    val formatMismatches: Int,
    val formatKnownBits: Int,
    val stage: RecoveryFailureStage,
    val reason: RecoveryFailureReason? = null,
    val failedBlockIndex: Int? = null,
    val rsBlockCount: Int? = null,
    val failedBlockErasures: Int? = null,
    val ecSymbolsPerBlock: Int? = null,
    val originalErasedCodewords: Int = 0,
    val erasedCodewords: Int = 0,
    val rsShortfallBits: Int? = null,
    val constraintFilledBits: Int = 0,
    val partialGuessedBits: Int = 0,
    val knownBitMismatches: Int? = null,
    val knownBitsCompared: Int? = null,
    val knownBitMismatchLimit: Int? = null,
    val formatMismatchLimit: Int? = null,
    val rsBitDiagnostic: RsBitDiagnostic? = null,
    val manualConflicts: List<ManualCellConflict> = emptyList(),
    val combinationSearch: CombinationSearchSummary = CombinationSearchSummary(),
    val displayConditions: RecoveryDisplayConditions? = null,
    val conventionalRsDiagnostic: ConventionalRsDiagnostic? = null,
    val searchDiagnostic: RecoverySearchDiagnostic? = null,
)

class RecoveryEngine(private val rs: ReedSolomonErasures = ReedSolomonErasures()) {
    private val blockSearch = BlockQrSearch(rs)

    /** General diagnostic recognition includes control prefixes and Hanzi. */
    fun hasCompletePayloadHeader(
        matrix: QrMatrix,
        formatConstraint: QrFormatConstraint? = null,
        maxFormatMismatches: Int? = null,
        manualEdits: Map<Coord, ModuleValue> = emptyMap(),
    ): Boolean = hasPayloadHeader(matrix, formatConstraint, maxFormatMismatches, manualEdits, trustOnly = false)

    /** Eligibility for suffix forcing; not proof that an erased second segment is absent. */
    fun hasTrustablePayloadHeader(
        matrix: QrMatrix,
        formatConstraint: QrFormatConstraint? = null,
        maxFormatMismatches: Int? = null,
        manualEdits: Map<Coord, ModuleValue> = emptyMap(),
    ): Boolean = hasPayloadHeader(matrix, formatConstraint, maxFormatMismatches, manualEdits, trustOnly = true)

    private fun hasPayloadHeader(
        matrix: QrMatrix,
        formatConstraint: QrFormatConstraint?,
        maxFormatMismatches: Int?,
        manualEdits: Map<Coord, ModuleValue>,
        trustOnly: Boolean,
    ): Boolean {
        require(maxFormatMismatches == null || maxFormatMismatches in 0..30)
        val version = (matrix.dimension - 17) / 4
        val effectiveLimit = maxFormatMismatches
        val ignored = FormatEditPolicy.ignoredComparisonCoords(version, formatConstraint,
            FormatEditPolicy.manualValues(matrix) + manualEdits)
        var formats = FormatSolver.ranked(matrix, ignored)
            .filter { formatConstraint?.permits(it.ecLevel, it.dataMask) != false }
            .filter { effectiveLimit == null || it.mismatches <= effectiveLimit }
        if (trustOnly) {
            if (FormatEditPolicy.conflict(version, formatConstraint,
                    FormatEditPolicy.manualValues(matrix) + manualEdits) != null) return false
            // Match recovery's automatic BCH confirmation; unrelated masks must not enable the option.
            if (formatConstraint == null) {
                FormatSolver.trustedCandidate(matrix)?.takeIf {
                    nonRsManualConflicts(matrix, version, it.ecLevel, it.dataMask).isEmpty()
                }?.let { trusted -> formats = formats.filter { it.maskedCodeword == trusted.maskedCodeword } }
            }
        }
        val assignedPriority = if (trustOnly && matrix.prioritySearchCoordinates().isNotEmpty()) matrix.copy().apply {
            matrix.prioritySearchCoordinates().forEach { (x, y) -> set(x, y, ModuleValue.ZERO, 1f, ModuleSource.USER) }
        } else matrix
        for (format in formats) {
            val extraction = runCatching { CodewordExtractor.extract(matrix, version, format.dataMask) }.getOrNull() ?: continue
            val de = runCatching { QrBlockInterleaver.deinterleave(extraction, version, format.ecLevel) }.getOrNull() ?: continue
            val dataBytes = de.blocks.flatMap { block ->
                (0 until block.numDataCodewords).map { block.codewords[it] }
            }.toIntArray()
            val unknownMasks = de.blocks.flatMap { block ->
                (0 until block.numDataCodewords).map { block.unknownMasks[it] }
            }.toIntArray()
            val priorityMasks = if (assignedPriority !== matrix) {
                val assigned = QrBlockInterleaver.deinterleave(
                    CodewordExtractor.extract(assignedPriority, version, format.dataMask), version, format.ecLevel)
                val assignedUnknown = assigned.blocks.flatMap { it.unknownMasks.take(it.numDataCodewords) }
                IntArray(unknownMasks.size) { unknownMasks[it] and assignedUnknown[it].inv() }
            } else IntArray(unknownMasks.size)
            if (if (trustOnly) possibleSingleSegmentHeader(dataBytes, unknownMasks, priorityMasks, version)
                else completePayloadHeaderAvailable(dataBytes, unknownMasks, version)) return true
        }
        return false
    }

    /** Candidate-only convenience for callers that do not display search diagnostics. */
    fun recover(
        matrix: QrMatrix,
        maxFormatCandidates: Int = 32,
        trustKnownPayloadCount: Boolean = false,
        formatConstraint: QrFormatConstraint? = null,
        maxFormatMismatches: Int? = null,
        maxKnownDataEccMismatches: Int? = null,
        manualEdits: Map<Coord, ModuleValue> = emptyMap(),
        retentionBudget: RecoveryRetentionBudget = RecoveryRetentionBudget(),
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        displayLockManualBits: Boolean? = null,
        partialBitSearchLimit: Int = PartialBitSearchLimit.DEFAULT,
        listDecodingAdditionalErrors: Int = ListDecodingLimit.DEFAULT,
        knownBitErrorLimit: Int = 0,
        listDecodingBudget: ListDecodingBudget = ListDecodingBudget(),
        knownBitErrorBudget: KnownBitErrorBudget = KnownBitErrorBudget(),
        assumeUtf8ByteSegments: Boolean = false,
        onPriorityProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): List<RecoveryCandidate> = recoverWithDiagnostics(
        matrix, maxFormatCandidates, trustKnownPayloadCount, formatConstraint, maxFormatMismatches,
        maxKnownDataEccMismatches, manualEdits, retentionBudget, cancellation, displayLockManualBits, partialBitSearchLimit = partialBitSearchLimit, listDecodingAdditionalErrors = listDecodingAdditionalErrors, knownBitErrorLimit = knownBitErrorLimit, listDecodingBudget = listDecodingBudget, knownBitErrorBudget = knownBitErrorBudget, assumeUtf8ByteSegments = assumeUtf8ByteSegments, onPriorityProgress = onPriorityProgress,
    ).candidates

    /** Compatibility entry point for callers passing individual search conditions. */
    fun recoverWithDiagnostics(
        matrix: QrMatrix,
        maxFormatCandidates: Int = 32,
        trustKnownPayloadCount: Boolean = false,
        formatConstraint: QrFormatConstraint? = null,
        maxFormatMismatches: Int? = null,
        maxKnownDataEccMismatches: Int? = null,
        manualEdits: Map<Coord, ModuleValue> = emptyMap(),
        retentionBudget: RecoveryRetentionBudget = RecoveryRetentionBudget(),
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        displayLockManualBits: Boolean? = null,
        stopRequested: () -> Boolean = { false },
        partialBitSearchLimit: Int = PartialBitSearchLimit.DEFAULT,
        listDecodingAdditionalErrors: Int = ListDecodingLimit.DEFAULT,
        knownBitErrorLimit: Int = 0,
        listDecodingBudget: ListDecodingBudget = ListDecodingBudget(),
        knownBitErrorBudget: KnownBitErrorBudget = KnownBitErrorBudget(),
        discoveryCounter: RecoveryDiscoveryCounter = RecoveryDiscoveryCounter(),
        assumeUtf8ByteSegments: Boolean = false,
        executionPolicy: RecoveryExecutionPolicy = RecoveryExecutionPolicy.DETAILED,
        allowAutomaticPrioritySearch: Boolean = false,
        // Classifies an already requested stop; never decides whether to stop.
        stopIsTimeLimit: () -> Boolean = { false },
        onPartialResult: ((RecoveryOutcome) -> Unit)? = null,
        onPriorityProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): RecoveryOutcome = recoverWithDiagnostics(
        matrix,
        request = RecoveryRequest(
            maxFormatCandidates = maxFormatCandidates,
            trustKnownPayloadCount = trustKnownPayloadCount,
            formatConstraint = formatConstraint,
            maxFormatMismatches = maxFormatMismatches,
            maxKnownDataEccMismatches = maxKnownDataEccMismatches,
            manualEdits = manualEdits,
            displayLockManualBits = displayLockManualBits,
            partialBitSearchLimit = partialBitSearchLimit,
            listDecodingAdditionalErrors = listDecodingAdditionalErrors,
            knownBitErrorLimit = knownBitErrorLimit,
            assumeUtf8ByteSegments = assumeUtf8ByteSegments,
            executionPolicy = executionPolicy,
            allowAutomaticPrioritySearch = allowAutomaticPrioritySearch,
        ),
        execution = RecoveryExecutionControls(
            retentionBudget = retentionBudget,
            cancellation = cancellation,
            stopRequested = stopRequested,
            listDecodingBudget = listDecodingBudget,
            knownBitErrorBudget = knownBitErrorBudget,
            discoveryCounter = discoveryCounter,
            stopIsTimeLimit = stopIsTimeLimit,
            onPriorityProgress = onPriorityProgress,
            onPartialResult = onPartialResult,
        ),
    )

    /** Returns candidates and diagnostics using explicit conditions and per-execution controls. */
    fun recoverWithDiagnostics(
        matrix: QrMatrix,
        request: RecoveryRequest,
        execution: RecoveryExecutionControls = RecoveryExecutionControls(),
    ): RecoveryOutcome = with(request) {
        with(execution) {
            require(partialBitSearchLimit in PartialBitSearchLimit.supported)
            require(listDecodingAdditionalErrors in ListDecodingLimit.supported)
            require(knownBitErrorLimit in 0..2)
            require(maxFormatMismatches == null || maxFormatMismatches in 0..30)
            require(maxKnownDataEccMismatches == null || maxKnownDataEccMismatches in 0..MAX_QR_DATA_ECC_BITS)
            require(executionPolicy != RecoveryExecutionPolicy.AUTOMATIC_EXACT || maxKnownDataEccMismatches == 0)
            require(executionPolicy != RecoveryExecutionPolicy.AUTOMATIC_EXACT || maxFormatCandidates == 32)
            val priority = matrix.prioritySearchCoordinates()
            require(priority.size <= 14 || (allowAutomaticPrioritySearch && executionPolicy != RecoveryExecutionPolicy.DETAILED)) {
                "Priority search is limited to fourteen modules in detailed analysis"
            }
            require(executionPolicy == RecoveryExecutionPolicy.DETAILED || priority.isEmpty() || allowAutomaticPrioritySearch) {
                "Automatic priority assignments require explicit TXT marks"
            }
            if (priority.isNotEmpty()) {
                val codewordCoords = CodewordExtractor.extract(matrix, (matrix.dimension - 17) / 4, 0).codewords
                    .flatMapTo(hashSetOf()) { word -> word.coordinates.map { it.x to it.y } }
                require(priority.all { it in codewordCoords }) { "Priority search is only valid for data/ECC modules" }
            }
            val options = RecoverySearchOptions(
                maxFormatCandidates = maxFormatCandidates,
                trustKnownPayloadCount = trustKnownPayloadCount,
                assumeUtf8ByteSegments = assumeUtf8ByteSegments,
                formatConstraint = formatConstraint,
                maxFormatMismatches = maxFormatMismatches,
                maxKnownDataEccMismatches = maxKnownDataEccMismatches,
                manualEdits = manualEdits,
                allowNonCanonicalTail = executionPolicy == RecoveryExecutionPolicy.DETAILED && !trustKnownPayloadCount,
            )
            val effectivePartialLimit = if (executionPolicy == RecoveryExecutionPolicy.DETAILED) partialBitSearchLimit else 0
            val run = RecoveryRunState(matrix, retentionBudget, RecoveryCancellation {
                cancellation.check()
                // A requested stop returns every retained candidate, so no snapshot is needed then.
                stopRequested().also { stop -> if (!stop) partialResultSpacing.deliverWithheld() }
            }, effectivePartialLimit, listDecodingBudget, listDecodingAdditionalErrors, discoveryCounter, knownBitErrorLimit, knownBitErrorBudget,
                exactFormatProof = executionPolicy == RecoveryExecutionPolicy.AUTOMATIC_EXACT,
                exactSpaceBitLimit = executionPolicy.exactSpaceBitLimit(effectivePartialLimit))
            val conditions = RecoveryDisplayConditions(trustKnownPayloadCount, displayLockManualBits,
                formatConstraint, maxFormatMismatches, maxKnownDataEccMismatches, effectivePartialLimit, listDecodingAdditionalErrors, knownBitErrorLimit, assumeUtf8ByteSegments,
                exactSpaceBitLimit = run.exactSpaceBitLimit)
            val publisher = RecoveryOutcomePublisher(matrix, manualEdits, conditions, cancellation)
            val snapshot = onPartialResult?.let { publish -> {
                publish(publisher.publish(run.candidates.results(), run, discoveryCounter, interruptedSnapshot = true))
            } }
            if (snapshot != null) run.onCandidatesChanged = { partialResultSpacing.deliver(snapshot) }
            val found = try {
                RecoveryPhaseRunner(
                    run = run,
                    maxKnownDataEccMismatches = options.maxKnownDataEccMismatches,
                    cancellation = cancellation,
                    stopRequested = stopRequested,
                    searchPhase = { recoverRun(run, matrix, options, onPriorityProgress) },
                    finish = { finish(run, it) },
                    executionPolicy = executionPolicy,
                    stopIsTimeLimit = stopIsTimeLimit,
                    stopIsWorkLimit = stopIsWorkLimit,
                ).execute()
            } finally {
                // The completed outcome supersedes this trial's snapshots; callers hand over a withheld change.
                snapshot?.let(partialResultSpacing::release)
            }
            publisher.publish(found, run, discoveryCounter)
        }
    }

    private fun recoverRun(
        run: RecoveryRunState,
        matrix: QrMatrix,
        options: RecoverySearchOptions,
        onPriorityProgress: ((done: Int, total: Int) -> Unit)?,
    ): List<RecoveryCandidate> {
        val maxFormatCandidates = options.maxFormatCandidates
        val formatConstraint = options.formatConstraint
        val maxFormatMismatches = options.maxFormatMismatches
        val manualEdits = options.manualEdits
        val inputVersion = (matrix.dimension - 17) / 4
        val manual = FormatEditPolicy.manualValues(matrix) + manualEdits
        run.ignoredFormatCoords = FormatEditPolicy.ignoredComparisonCoords(inputVersion, formatConstraint, manual)
        FormatEditPolicy.conflict(inputVersion, formatConstraint, manual)?.let { conflict ->
            run.earlyBlocker = RecoveryInputBlocker.FORMAT_SELECTION
            val format = FormatSolver.ranked(matrix, run.ignoredFormatCoords)
                .first { formatConstraint!!.permits(it.ecLevel, it.dataMask) }
            considerFailure(run, format, RecoveryFailureStage.PAYLOAD_VALIDATION,
                reason = RecoveryFailureReason.FORMAT_EDIT_CONFLICT, manualConflicts = conflict.cells)
            return emptyList()
        }
        val effectiveLimit = maxFormatMismatches
        val permittedFormats = FormatSolver.ranked(matrix, run.ignoredFormatCoords)
            .filter { formatConstraint?.permits(it.ecLevel, it.dataMask) != false }
        if (effectiveLimit != null && permittedFormats.none { it.mismatches <= effectiveLimit }) {
            run.earlyBlocker = RecoveryInputBlocker.FORMAT_LIMIT
            permittedFormats.firstOrNull()?.let { format ->
                considerFailure(run, format, RecoveryFailureStage.EXTRACTION,
                    reason = RecoveryFailureReason.FORMAT_MISMATCH_LIMIT, formatMismatchLimit = effectiveLimit)
            }
            return emptyList()
        }
        run.expectedFormats = permittedFormats.filter { effectiveLimit == null || it.mismatches <= effectiveLimit }
            .mapTo(linkedSetOf()) { it.ecLevel to it.dataMask }
        val priority = matrix.prioritySearchCoordinates()
        val forcedFormats = formatConstraint?.let { constraint ->
            FormatSolver.ranked(matrix, run.ignoredFormatCoords)
                .filter { constraint.permits(it.ecLevel, it.dataMask) }
                .filter { effectiveLimit == null || it.mismatches <= effectiveLimit }
                .take(maxFormatCandidates)
        }
        if (priority.isEmpty() || !run.phase.usesAssignments) {
            recoverInternal(run, matrix, options, forcedFormats, allowBitEnumeration = run.phase.usesAssignments)
            return finish(run, run.candidates.results())
        }
        // First preserve ordinary QR behavior: every priority bit is still an erasure.
        val ordinaryParsed = recoverInternal(run, matrix, options, forcedFormats, allowBitEnumeration = false)
        if (ordinaryParsed) {
            return finish(run, run.candidates.results())
        }

        // Then try only the explicitly authorized bits. Ordinary '?' modules remain erasures.
        var priorityParsed = false
        // A bit vector avoids overflow for TXT imports with more than 30 explicit marks.
        // Zero means that the progress total cannot be represented by the callback's Int.
        val totalAssignments = if (priority.size < 31) 1 shl priority.size else 0
        val assignment = BooleanArray(priority.size)
        var completedAssignments = 0
        var priorityPassCompleted = false
        run.formatProgress.beginPriorityPass(run.expectedFormats)
        try {
            onPriorityProgress?.invoke(0, totalAssignments)
            do {
                run.cancellation.check()
                val guessed = matrix.copy()
                priority.forEachIndexed { index, coord ->
                    val value = if (assignment[index]) ModuleValue.ONE else ModuleValue.ZERO
                    guessed.set(coord.first, coord.second, value, 1f, ModuleSource.USER)
                }
                // Priority cells are exact 0/1 values in this copy, so the ordinary bounded solver can
                // safely handle other partial codewords at the same time. Keeping it disabled here
                // leaves a gap where neither the priority pass nor the final pass can combine both
                // kinds of authorized search.
                val guessedForcedFormats = formatConstraint?.let { constraint ->
                    FormatSolver.ranked(guessed, run.ignoredFormatCoords)
                        .filter { constraint.permits(it.ecLevel, it.dataMask) }
                        .filter { effectiveLimit == null || it.mismatches <= effectiveLimit }
                        .take(maxFormatCandidates)
                }
                val assignments = priority.associate { (x, y) -> Coord(x, y) to guessed[x, y].value }
                priorityParsed = recoverInternal(run, guessed, options, guessedForcedFormats,
                    allowBitEnumeration = true, priorityAssignments = assignments) || priorityParsed
                run.formatProgress.finishPriorityAssignment()
                if (completedAssignments < Int.MAX_VALUE) completedAssignments++
                onPriorityProgress?.invoke(completedAssignments, totalAssignments)
                var bit = 0
                while (bit < assignment.size && assignment[bit]) { assignment[bit] = false; bit++ }
                if (bit == assignment.size) break
                assignment[bit] = true
            } while (true)
            priorityPassCompleted = true
        } finally {
            run.formatProgress.finishPriorityPass(priorityPassCompleted)
        }
        if (priorityParsed) {
            return finish(run, run.candidates.results())
        }

        // No priority assignment produced a validated payload; retain the existing bounded '?'
        // search as the final fallback.
        onPriorityProgress?.invoke(0, 0)
        recoverInternal(run, matrix, options, forcedFormats, allowBitEnumeration = true)
        return finish(run, run.candidates.results())
    }

    /** A format-consistent near miss is more useful than an unparsed RS coincidence. */
    private fun finish(run: RecoveryRunState, candidates: List<RecoveryCandidate>): List<RecoveryCandidate> {
        if (candidates.any { it.isSelectableRecovery }) return candidates
        val bestCandidate = candidates.firstOrNull() ?: return candidates
        val failure = run.failure ?: return candidates
        val failureHasStrongerFormatEvidence =
            failure.formatMismatches < bestCandidate.formatMismatches ||
                (failure.formatMismatches == bestCandidate.formatMismatches && failure.formatMatches > bestCandidate.formatMatches)
        return if (failureHasStrongerFormatEvidence) {
            run.candidates.clear()
            emptyList()
        } else candidates
    }

    private fun recoverInternal(
        run: RecoveryRunState,
        matrix: QrMatrix,
        options: RecoverySearchOptions,
        forcedFormats: List<FormatCandidate>?,
        allowBitEnumeration: Boolean,
        formatRoute: FormatSelectionReason = FormatSelectionReason.SEARCH,
        priorityAssignments: Map<Coord, ModuleValue> = emptyMap(),
    ): Boolean {
        run.cancellation.check()
        val maxFormatCandidates = options.maxFormatCandidates
        val trustKnownPayloadCount = options.trustKnownPayloadCount
        // Conventional RS yields at most one result per format. Searches that try many corrections rely
        // on canonical padding to reject false combinations, so they never relax the tail.
        val payloadChecks = RecoveryPayloadChecks(options.assumeUtf8ByteSegments, run.candidateRejections::add,
            allowNonCanonicalTail = options.allowNonCanonicalTail && run.phase == RecoveryPhase.ORIGINAL_RS,
            requirePayload = options.allowNonCanonicalTail)
        val conventionalChecks = RecoveryPayloadChecks(options.assumeUtf8ByteSegments,
            allowNonCanonicalTail = options.allowNonCanonicalTail)
        val maxFormatMismatches = options.maxFormatMismatches
        val maxKnownDataEccMismatches = options.maxKnownDataEccMismatches
        val version = (matrix.dimension - 17) / 4
        val rankedFormats = FormatSolver.ranked(matrix, run.ignoredFormatCoords)
            .filter { maxFormatMismatches == null || it.mismatches <= maxFormatMismatches }
            .take(maxFormatCandidates)
        var formats = forcedFormats ?: rankedFormats
        var parsedFound = false

        if (forcedFormats == null && maxFormatCandidates > 1) {
            // With manual-value exclusion enabled, conflicting non-codeword pins prevent
            // BCH confirmation; other formats remain eligible. This is distinct from an
            // RS/payload failure after confirmation, which must not expand the format search.
            val trusted = FormatSolver.trustedCandidate(matrix)?.let { trusted ->
                rankedFormats.firstOrNull { it.maskedCodeword == trusted.maskedCodeword }
            }?.takeIf { nonRsManualConflicts(matrix, version, it.ecLevel, it.dataMask).isEmpty() }
            if (trusted != null) {
                // BCH confirmation is a hard format constraint for this input, including retries.
                run.expectedFormats = setOf(trusted.ecLevel to trusted.dataMask)
                val fastResult = recoverInternal(run, matrix, options.copy(maxFormatCandidates = 1),
                    forcedFormats = listOf(trusted), allowBitEnumeration = allowBitEnumeration,
                    formatRoute = FormatSelectionReason.OBSERVED, priorityAssignments = priorityAssignments)
                // A BCH-trusted format is a hard constraint for this geometry. RS or payload
                // failure must not cause unrelated ECC-level/mask combinations to be tried.
                return fastResult
            } else {
                val provisional = FormatSolver.matchingInformationCandidate(matrix)?.takeUnless { run.exactFormatProof }?.let { provisional ->
                    rankedFormats.firstOrNull { it.maskedCodeword == provisional.maskedCodeword }
                }?.takeIf { nonRsManualConflicts(matrix, version, it.ecLevel, it.dataMask).isEmpty() }
                if (provisional != null) {
                    val fastResult = recoverInternal(run, matrix, options.copy(maxFormatCandidates = 1),
                        forcedFormats = listOf(provisional), allowBitEnumeration = allowBitEnumeration,
                        formatRoute = FormatSelectionReason.OBSERVED, priorityAssignments = priorityAssignments)
                    // Matching information bits are weaker than BCH agreement. They only provide
                    // ordering; an invalid payload must always fall back to the other 31 formats.
                    if (fastResult) return true
                    formats = rankedFormats.filterNot { it.maskedCodeword == provisional.maskedCodeword }
                }
            }
        }

        for (format in formats) {
            run.cancellation.check()
            run.formatAttempts++
            val formatKey = format.ecLevel to format.dataMask
            val formatTrial = RecoveryFormatTrial(formatKey, priorityAssignments.isNotEmpty())
            run.activeFormatTrial = formatTrial
            try {
                run.inputBlockers.putIfAbsent(formatKey, null)
                val pinConflicts = nonRsManualConflicts(matrix, version, format.ecLevel, format.dataMask)
                if (pinConflicts.isNotEmpty()) {
                    run.inputBlockers[formatKey] = RecoveryInputBlocker.STRUCTURAL_FIXED_CELLS
                    formatTrial.exclude("FIXED_CONSTRAINT_CONFLICT")
                    considerFailure(run, format, RecoveryFailureStage.PAYLOAD_VALIDATION,
                        reason = RecoveryFailureReason.MANUAL_PIN_CONFLICT, manualConflicts = pinConflicts)
                    continue
                }
                val extraction = try {
                    CodewordExtractor.extract(matrix, version, format.dataMask)
                } catch (_: Exception) {
                    run.markUnresolved("INTERNAL_ERROR")
                    run.incompleteReasons += SearchIncompleteReason.INTERNAL_ERROR
                    considerFailure(run, format, RecoveryFailureStage.EXTRACTION)
                    continue
                }
                val de = try {
                    QrBlockInterleaver.deinterleave(extraction, version, format.ecLevel)
                } catch (_: Exception) {
                    run.markUnresolved("INTERNAL_ERROR")
                    run.incompleteReasons += SearchIncompleteReason.INTERNAL_ERROR
                    considerFailure(run, format, RecoveryFailureStage.DEINTERLEAVE)
                    continue
                }
                run.completedSteps++
                // Preserve the pre-trial observation for metrics and Before/provenance views.
                // The trial extraction and blocks still drive RS and enforce temporary guesses.
                val evidenceExtraction = if (matrix === run.diagnosticInput) extraction else
                    CodewordExtractor.extract(run.diagnosticInput, version, format.dataMask)
                val conventionalDiagnostic = run.conventionalDiagnostics.getOrPut(format.ecLevel to format.dataMask) {
                    val inputBlocks = QrBlockInterleaver.deinterleave(evidenceExtraction, version, format.ecLevel)
                    val diagnosis = ConventionalRsDiagnostic.analyze(inputBlocks, rs, run.cancellation) { index, result ->
                        if (run.phase == RecoveryPhase.ORIGINAL_RS && matrix.hasImageMargins && maxKnownDataEccMismatches != 0) {
                            val bytes = 192L + (result.corrected.size + result.errataPositions.size) * 4L
                            if (run.originalBlockBytes + bytes <= run.retentionBudget.workingLimitBytes / 16) {
                                run.originalBlocks[Triple(format.ecLevel, format.dataMask, index)] = result
                                run.originalBlockBytes += bytes
                            }
                        }
                    }
                    val raw = diagnosis.correctedInterleaved
                    diagnosis.copy(
                        knownBitMismatches = raw?.let { RecoveryCandidateEvidence.countKnownBitMismatches(run.diagnosticInput, evidenceExtraction, it, format.dataMask).second },
                        knownBitMismatchLimit = maxKnownDataEccMismatches,
                        manualConflicts = raw?.let { RecoveryCandidateEvidence.userPinConflicts(run.diagnosticInput, evidenceExtraction, it, format.dataMask) }.orEmpty(),
                        qrStructureValid = raw?.let {
                            val restored = inputBlocks.blocks.map { IntArray(it.codewords.size) }
                            inputBlocks.rawLocations.forEachIndexed { position, location ->
                                val loc = requireNotNull(location)
                                restored[loc.blockIndex][loc.localIndex] = raw[position]
                            }
                            val data = inputBlocks.blocks.indices.flatMap { block ->
                                restored[block].take(inputBlocks.blocks[block].numDataCodewords).map { it.toByte() }
                            }.toByteArray()
                            conventionalChecks.rejection(data, version) == null
                        },
                    )
                }
                val originalErasures = evidenceExtraction.codewords.count { it.unknownBits != 0 }
                val priorityCoordinates = matrix.prioritySearchCoordinates().toSet()
                val priorityRawIndices = extraction.codewords.indices.filterTo(hashSetOf()) { raw ->
                    extraction.codewords[raw].coordinates.any { (it.x to it.y) in priorityCoordinates }
                }

                val originalSpaces by lazy { de.blocks.map { run.bitSolver.analyze(it, de.ecSymbolsPerBlock, run.cancellation) } }
                val bitDiagnostic = run.bitDiagnostics.getOrPut(format.ecLevel to format.dataMask) {
                    if (matrix === run.diagnosticInput) RsBitDiagnostic.build(matrix, extraction, de, originalSpaces, run.cancellation)
                    else {
                        // Priority trials contain temporary 0/1 guesses. Never describe those as
                        // originally observed evidence in the diagnostic or confirmation guidance.
                        val originalExtraction = CodewordExtractor.extract(run.diagnosticInput, version, format.dataMask)
                        val originalDe = QrBlockInterleaver.deinterleave(originalExtraction, version, format.ecLevel)
                        RsBitDiagnostic.build(run.diagnosticInput, originalExtraction, originalDe,
                            originalDe.blocks.map { run.bitSolver.analyze(it, originalDe.ecSymbolsPerBlock, run.cancellation) }, run.cancellation)
                    }
                }
                // This proof uses the original observation, never forced suffixes or priority guesses.
                if (maxKnownDataEccMismatches == 0 && bitDiagnostic.dimension == null) {
                    run.inputBlockers[formatKey] = RecoveryInputBlocker.ZERO_MISMATCH
                }
                // One inconsistent block proves that this zero-error input has no solution,
                // regardless of other blocks' freedom or enumeration limits. Shared by all
                // policies, and by observed inputs and inputs with inferred constraints.
                fun excludeExactConflict(blocks: DeinterleavedQr, spaces: List<RsBitConstraintSolver.Space?>,
                    filledBits: Int = 0): Boolean {
                    val conflict = spaces.indexOfFirst { it == null }
                    if (conflict < 0) return false
                    formatTrial.exclusion = "NO_EXACT_SOLUTION"
                    considerFailure(run, format, RecoveryFailureStage.REED_SOLOMON,
                        originalErasedCodewords = originalErasures,
                        erasedCodewords = blocks.blocks.sumOf { block -> block.unknownMasks.count { it != 0 } },
                        constraintFilledBits = filledBits,
                        reason = RecoveryFailureReason.KNOWN_BIT_CONSTRAINT_CONFLICT,
                        failedBlockIndex = conflict, rsBlockCount = blocks.blocks.size,
                        failedBlockErasures = blocks.blocks[conflict].unknownMasks.count { it != 0 },
                        ecSymbolsPerBlock = blocks.ecSymbolsPerBlock, rsBitDiagnostic = bitDiagnostic)
                    return true
                }
                val trackSingleSegment = trustKnownPayloadCount
                val headerData = if (trackSingleSegment) de.blocks.flatMap { it.codewords.take(it.numDataCodewords) }.toIntArray() else intArrayOf()
                val headerUnknown = if (trackSingleSegment) de.blocks.flatMap { it.unknownMasks.take(it.numDataCodewords) }.toIntArray() else intArrayOf()
                val preserveObservations = !run.phase.usesAssignments
                val inferred = de.copyDeep()
                val constraints = if (!preserveObservations || trackSingleSegment) {
                    // The first RS/list passes validate the assumption without changing observations.
                    val result = PayloadConstraintSolver.apply(inferred, version, trustKnownCount = trustKnownPayloadCount,
                        cancellation = run.cancellation, maxSuffixMismatches = maxKnownDataEccMismatches,
                        evidenceInput = if (priorityAssignments.isEmpty()) null
                            else QrBlockInterleaver.deinterleave(evidenceExtraction, version, format.ecLevel))
                    if (preserveObservations) result.copy(filledBits = 0, filled = emptyList()) else result
                } else {
                    PayloadConstraintSolver.Result(0, 0, null, null)
                }
                if (run.partialBitSearchLimit > 0 && !trackSingleSegment && run.phase == RecoveryPhase.BIT_CONSTRAINTS &&
                    constraints.suffixBlocked && !run.singleSegmentRetryAvailable) {
                    run.singleSegmentRetryAvailable = SingleSegmentRetryProbe.canDecode(
                        de, version, format, matrix, run.diagnosticInput, extraction, evidenceExtraction,
                        maxKnownDataEccMismatches, run.cancellation, payloadChecks)
                }
                val singleSegmentStatus = if (trackSingleSegment) {
                    val originalDe = if (priorityAssignments.isNotEmpty())
                        QrBlockInterleaver.deinterleave(evidenceExtraction, version, format.ecLevel) else null
                    val originalUnknown = originalDe?.blocks?.flatMap { it.unknownMasks.take(it.numDataCodewords) }?.toIntArray()
                    val hypothesis = originalUnknown?.let { priorityHeaderHypothesis(headerData, headerUnknown, it, version) }
                    if (hypothesis != null && run.priorityHeaderHypotheses.size < 2) run.priorityHeaderHypotheses += hypothesis
                    val originalHeaderKnown = hypothesis == null
                    singleSegmentStatus(headerData, headerUnknown, version, constraints, !originalHeaderKnown)
                        .also { run.singleSegmentStatuses += it }
                } else null
                // Keep the requested assumption and priority-header provenance in diagnostics
                // even when the observed RS constraints already prove this input impossible.
                if (maxKnownDataEccMismatches == 0 && excludeExactConflict(de, originalSpaces)) {
                    formatTrial.completed = true
                    continue
                }
                if (trackSingleSegment && constraints.trustedStructure == null) {
                    // Keep the user's condition in force even when the header cannot establish it.
                    when (singleSegmentStatus) {
                        SingleSegmentStatus.UNSUPPORTED_MODE, SingleSegmentStatus.COUNT_EXCEEDS_CAPACITY ->
                            formatTrial.exclude("SINGLE_SEGMENT_CONDITION_CONFLICT")
                        else -> {
                            run.markUnresolved("SINGLE_SEGMENT_HEADER_UNRESOLVED")
                            formatTrial.completed = true
                        }
                    }
                    considerFailure(run, format, RecoveryFailureStage.PAYLOAD_VALIDATION,
                        originalErasedCodewords = originalErasures,
                        erasedCodewords = extraction.codewords.count { it.unknownBits != 0 },
                        reason = RecoveryFailureReason.SINGLE_SEGMENT_CONDITION_UNAVAILABLE,
                        rsBitDiagnostic = bitDiagnostic)
                    continue
                }
                val inputs = PayloadRecoveryInput.variants(de, inferred, constraints,
                    preserveObservations, trustKnownPayloadCount)
                val observedBlocks = de.blocks
                // Give each input its basic RS/list attempts before expanding partial-bit searches.
                val passes = if (inputs.size > 1 && run.phase in setOf(RecoveryPhase.PARTIAL_RS, RecoveryPhase.ADDITIONAL_LIST))
                    inputs.map { it to true } + inputs.map { it to false }
                else inputs.map { it to false }
                for ((input, basicOnly) in passes) {
                    run.cancellation.check()
                    val de = input.blocks
                    val constraints = input.constraints
                    val trialBitEnumeration = allowBitEnumeration && !basicOnly
                    val constrainedErasures = de.blocks.sumOf { block -> block.unknownMasks.count { it != 0 } }
                    val rsShortfallBits = minimumRsShortfallBits(de.blocks, de.ecSymbolsPerBlock)

                    val listDecodingLimit = if (run.listDecodingPhase) minOf(maxKnownDataEccMismatches ?: Int.MAX_VALUE,
                        ErrorLimitPolicy.listDecodingData(version)) else null
                    val evaluator = RecoveryCandidateEvaluator(
                        version = version,
                        format = format,
                        formatRoute = formatRoute,
                        matrix = matrix,
                        diagnosticInput = run.diagnosticInput,
                        extraction = extraction,
                        evidenceExtraction = evidenceExtraction,
                        de = de,
                        constraints = constraints,
                        trackSingleSegment = trackSingleSegment,
                        payloadChecks = payloadChecks,
                        singleSegmentStatus = singleSegmentStatus,
                        priorityAssignments = priorityAssignments,
                        conventionalDiagnostic = conventionalDiagnostic,
                        bitDiagnostic = bitDiagnostic,
                        originalErasures = originalErasures,
                        constrainedErasures = constrainedErasures,
                        rsShortfallBits = rsShortfallBits,
                        maxKnownDataEccMismatches = listDecodingLimit ?: maxKnownDataEccMismatches,
                        maxAlternativeDerivations = run.retentionBudget.maxAlternativeDerivations,
                        listDecodingMismatchLimit = listDecodingLimit,
                    )

                    var inputLimited = false
                    fun recordStops(stops: Set<CombinationSearchStop>) {
                        // Zero-enumeration list passes can finish their current root lists while
                        // skipping later decoder parameters; preserve that existing completion rule.
                        val pending = if (run.listDecodingPhase && run.partialBitSearchLimit == 0)
                            stops - CombinationSearchStop.SUCCESS_WINDOW else stops
                        if (pending.isNotEmpty()) {
                            inputLimited = true
                            // Keep the concrete boundary without changing completion or acceptance.
                            run.markUnresolved(pending.singleOrNull()?.name ?: "SEARCH_LIMIT")
                        }
                        run.combinationSearch = run.combinationSearch.afterPass(stops)
                    }
                    fun recordCompleteness(completeness: SearchCompleteness) {
                        if (completeness != SearchCompleteness.COMPLETE) {
                            inputLimited = true
                            run.markUnresolved("SEARCH_INCOMPLETE")
                        }
                        run.solverCompleteness = run.solverCompleteness.combine(completeness)
                    }

                    if (run.phase == RecoveryPhase.KNOWN_BIT_ERRORS) {
                        val pins = de.blocks.map { mutableSetOf<RsBitConstraintSolver.Bit>() }
                        extraction.codewords.forEachIndexed { raw, word ->
                            val loc = requireNotNull(de.rawLocations[raw])
                            word.coordinates.forEachIndexed { bit, coord ->
                                if (matrix[coord.x, coord.y].source == ModuleSource.USER && matrix[coord.x, coord.y].value != ModuleValue.ERASED)
                                    pins[loc.blockIndex] += RsBitConstraintSolver.Bit(loc.localIndex, 7 - bit)
                            }
                        }
                        val stops = KnownBitQrSearch.run(de, version,
                            minOf(run.knownBitErrorLimit, maxKnownDataEccMismatches ?: run.knownBitErrorLimit),
                            pins, run.partialBitSearchLimit, run.availableWorkingBytes, run.knownBitErrorBudget, run.cancellation, payloadChecks) { combination ->
                            run.candidateCalculations++
                            parsedFound = run.recordEvaluation(evaluator.evaluate(combination)).parsed || parsedFound
                        }
                        recordStops(stops)
                        continue
                    }

                    if (run.listDecodingPhase) {
                        val original = QrBlockInterleaver.deinterleave(evidenceExtraction, version, format.ecLevel)
                        val nonEnumerable = de.blocks.indices.map { blockIndex ->
                            priorityRawIndices.mapNotNullTo(hashSetOf()) { raw ->
                                de.rawLocations.getOrNull(raw)?.takeIf { it.blockIndex == blockIndex }?.localIndex
                            }
                        }
                        val trialCounts = IntArray(de.blocks.size)
                        val interpolationCounts = IntArray(de.blocks.size)
                        val reusedCounts = IntArray(de.blocks.size)
                        val methodCounts = Array(de.blocks.size) { IntArray(ListDecoderMethod.entries.size) }
                        val radiusCounts = Array(de.blocks.size) { emptyMap<Int, Int>() }
                        val completedRadiusCounts = Array(de.blocks.size) { emptyMap<Int, Int>() }
                        val foundListDecoded = ListDecodingQrSearch(rs).run(de, original, matrix, extraction, priorityAssignments.keys, version, requireNotNull(listDecodingLimit),
                            trialBitEnumeration, nonEnumerable, run.partialBitSearchLimit, run.listSearchWorkingBytes,
                            run.cancellation, baseOnly = run.phase == RecoveryPhase.EARLY_LIST || basicOnly,
                            payloadChecks = payloadChecks,
                            cache = run.listDecodingCache, additionalErrors = run.listDecodingAdditionalErrors,
                            onRejection = { run.candidateRejections += it },
                            onProgress = { index, search ->
                                val previous = requireNotNull(run.listDecodingSummary)
                                fun addRadii(total: Map<Int, Int>, current: Map<Int, Int>, before: Map<Int, Int>) =
                                    (total.keys + current.keys).associateWith { radius ->
                                        (total[radius] ?: 0) + (current[radius] ?: 0) - (before[radius] ?: 0)
                                    }
                                run.listDecodingSummary = previous.copy(
                                    trials = previous.trials + search.trials - trialCounts[index],
                                    interpolations = previous.interpolations + search.interpolations - interpolationCounts[index],
                                    reusedTrials = previous.reusedTrials + search.reusedTrials - reusedCounts[index],
                                    skipReasons = previous.skipReasons + search.skipReasons,
                                    hardRadiusTrials = addRadii(previous.hardRadiusTrials, search.hardRadiusTrials, radiusCounts[index]),
                                    completedHardRadiusTrials = addRadii(previous.completedHardRadiusTrials,
                                        search.completedHardRadiusTrials, completedRadiusCounts[index]),
                                    methodTrials = ListDecoderMethod.entries.associateWith { method ->
                                        (previous.methodTrials[method] ?: 0) + (search.methodTrials[method] ?: 0) - methodCounts[index][method.ordinal]
                                    }.filterValues { it > 0 },
                                )
                                trialCounts[index] = search.trials
                                interpolationCounts[index] = search.interpolations
                                reusedCounts[index] = search.reusedTrials
                                radiusCounts[index] = search.hardRadiusTrials
                                completedRadiusCounts[index] = search.completedHardRadiusTrials
                                ListDecoderMethod.entries.forEach { method -> methodCounts[index][method.ordinal] = search.methodTrials[method] ?: 0 }
                            }, onStops = {
                                run.listDecodingStops += it
                                recordStops(it)
                            },
                        ) { combination ->
                            // Rediscovering an existing exact candidate must not end additional
                            // bit trials or priority assignments before another payload is tested.
                            run.recordEvaluation(evaluator.evaluate(combination)) == RecordedRecoveryCandidate.NEWLY_PARSED
                        }
                        parsedFound = foundListDecoded || parsedFound
                        continue
                    }

                    val trialSpaces by lazy { if (constraints.filledBits == 0) originalSpaces else
                        de.blocks.map { run.bitSolver.analyze(it, de.ecSymbolsPerBlock, run.cancellation) } }
                    if (maxKnownDataEccMismatches == 0 && constraints.filledBits > 0 &&
                        excludeExactConflict(de, trialSpaces, constraints.filledBits)) continue
                    val exactOnly = maxKnownDataEccMismatches == 0 || run.phase == RecoveryPhase.BIT_CONSTRAINTS
                    if (!basicOnly && run.phase != RecoveryPhase.ORIGINAL_RS && run.phase != RecoveryPhase.IMAGE_ERASURES && trialSpaces.any { (it?.dimension ?: 0) > 0 }) {
                        val nonEnumerable = de.blocks.indices.map { index ->
                            priorityRawIndices.mapNotNullTo(hashSetOf()) { raw ->
                                de.rawLocations.getOrNull(raw)?.takeIf { it.blockIndex == index }?.localIndex
                            }
                        }
                        val streamed = StreamingQrSearch(rs).run(de, trialSpaces, version, exactOnly,
                            trialBitEnumeration, nonEnumerable, run.partialBitSearchLimit, run.availableWorkingBytes,
                            run.cancellation, payloadChecks = payloadChecks, onStops = { recordStops(it) },
                            onSearch = { recordCompleteness(it) },
                            exactSpaceBitLimit = run.exactSpaceBitLimit,
                            maximumNodes = if (run.boundedExactSpaceSearch) run.exactSpaceNodesRemaining else 65_536,
                            stopAfterParsed = if (run.boundedExactSpaceSearch) 2 else Int.MAX_VALUE,
                            onNodes = { if (run.boundedExactSpaceSearch)
                                run.exactSpaceNodesRemaining = (run.exactSpaceNodesRemaining - it).coerceAtLeast(0) },
                        ) { combination ->
                            // New automatic enumeration only fills unknown observations. Inferred
                            // suffix/value constraints must not turn it into a known-bit repair route.
                            if (run.boundedExactSpaceSearch && combination.withIndex().any { (index, candidate) ->
                                    val observed = observedBlocks[index]
                                    candidate.corrected.indices.any { word ->
                                        ((candidate.corrected[word] xor observed.codewords[word]) and
                                            observed.unknownMasks[word].inv() and 255) != 0
                                    }
                                }) return@run false
                            run.candidateCalculations++
                            val recorded = run.recordEvaluation(evaluator.evaluate(combination))
                            recorded.parsed
                        }
                        parsedFound = streamed.parsed || parsedFound
                        if (streamed.failure != null) run.markUnresolved(streamed.failure.name)
                        if (streamed.candidates == 0) {
                            if (streamed.failure == null && !inputLimited)
                                formatTrial.exclusion = "COMPLETED_PAYLOAD_REJECTION"
                            else run.markUnresolved(streamed.failure?.name ?: "DECODER_NO_RESULT")
                            considerFailure(run, format, if (streamed.failure == null) RecoveryFailureStage.PAYLOAD_VALIDATION
                                else RecoveryFailureStage.REED_SOLOMON, originalErasedCodewords = originalErasures,
                                erasedCodewords = constrainedErasures, rsShortfallBits = rsShortfallBits,
                                constraintFilledBits = constraints.filledBits,
                                reason = streamed.failure?.let { classifyRsFailure(it, rsShortfallBits) },
                                failedBlockIndex = streamed.failedBlock, rsBlockCount = de.blocks.size,
                                failedBlockErasures = streamed.failedBlock?.let { de.blocks[it].unknownMasks.count { mask -> mask != 0 } },
                                ecSymbolsPerBlock = de.ecSymbolsPerBlock, rsBitDiagnostic = bitDiagnostic)
                        }
                        continue
                    }

                    val blockOutcome = blockSearch.run(
                        input = BlockQrSearch.Input(de, version, matrix, extraction, conventionalDiagnostic,
                            priorityRawIndices, phase = run.phase, basicOnly = basicOnly,
                            allowBitEnumeration = trialBitEnumeration, exactOnly = exactOnly,
                            partialBitSearchLimit = run.partialBitSearchLimit,
                            useConventionalMargins = matrix === run.diagnosticInput && constraints.filledBits == 0),
                        trialSpaces = { trialSpaces },
                        originalBlock = { block -> run.originalBlocks[Triple(format.ecLevel, format.dataMask, block)] },
                        availableWorkingBytes = { run.availableWorkingBytes },
                        cancellation = run.cancellation,
                        payloadChecks = payloadChecks,
                        onBlockAttempt = { run.candidateCalculations++ },
                        onSearch = { recordCompleteness(it) },
                        onStops = { recordStops(it) },
                    ) { combination ->
                        val recorded = run.recordEvaluation(evaluator.evaluate(combination))
                        parsedFound = recorded.parsed || parsedFound
                        recorded.parsed
                    }
                    when (val failure = blockOutcome.failure) {
                        is BlockQrSearch.Failure.Block -> {
                            // An ordinary no-result outcome terminates this block's specified policy.
                            run.markUnresolved(failure.reason?.name ?: "DECODER_NO_RESULT")
                            considerFailure(run, format, RecoveryFailureStage.REED_SOLOMON,
                                originalErasedCodewords = originalErasures, erasedCodewords = constrainedErasures,
                                rsShortfallBits = rsShortfallBits, constraintFilledBits = constraints.filledBits,
                                partialGuessedBits = failure.partialGuessedBits,
                                reason = classifyRsFailure(failure.reason, rsShortfallBits),
                                failedBlockIndex = failure.index, rsBlockCount = de.blocks.size,
                                failedBlockErasures = failure.erasures, ecSymbolsPerBlock = de.ecSymbolsPerBlock,
                                rsBitDiagnostic = bitDiagnostic)
                        }
                        BlockQrSearch.Failure.CombinationMemory -> considerFailure(run, format, RecoveryFailureStage.REED_SOLOMON,
                            reason = RecoveryFailureReason.QR_COMBINATION_SEARCH_LIMIT,
                            rsBlockCount = de.blocks.size, ecSymbolsPerBlock = de.ecSymbolsPerBlock,
                            rsBitDiagnostic = bitDiagnostic)
                        is BlockQrSearch.Failure.Payload -> {
                            if (!inputLimited) formatTrial.exclusion = "COMPLETED_PAYLOAD_REJECTION"
                            considerFailure(run, format, RecoveryFailureStage.PAYLOAD_VALIDATION,
                                originalErasedCodewords = originalErasures, erasedCodewords = constrainedErasures,
                                rsShortfallBits = rsShortfallBits, constraintFilledBits = constraints.filledBits,
                                reason = if (failure.stops.isNotEmpty()) RecoveryFailureReason.QR_COMBINATION_SEARCH_LIMIT else null,
                                rsBlockCount = de.blocks.size, ecSymbolsPerBlock = de.ecSymbolsPerBlock,
                                rsBitDiagnostic = bitDiagnostic)
                        }
                        null -> Unit
                    }
                }
                formatTrial.completed = true
            } finally {
                run.formatProgress.finish(formatTrial)
                run.activeFormatTrial = null
            }
        }
        return parsedFound
    }

    private fun considerFailure(
        run: RecoveryRunState,
        format: FormatCandidate,
        stage: RecoveryFailureStage,
        originalErasedCodewords: Int = 0,
        erasedCodewords: Int = 0,
        rsShortfallBits: Int? = null,
        constraintFilledBits: Int = 0,
        partialGuessedBits: Int = 0,
        reason: RecoveryFailureReason? = null,
        failedBlockIndex: Int? = null,
        rsBlockCount: Int? = null,
        failedBlockErasures: Int? = null,
        ecSymbolsPerBlock: Int? = null,
        knownBitMismatches: Int? = null,
        knownBitsCompared: Int? = null,
        knownBitMismatchLimit: Int? = null,
        formatMismatchLimit: Int? = null,
        rsBitDiagnostic: RsBitDiagnostic? = null,
        manualConflicts: List<ManualCellConflict> = emptyList(),
    ) {
        val candidate = RecoveryFailure(
            ecLevel = format.ecLevel,
            dataMask = format.dataMask,
            formatMatches = format.matches,
            formatMismatches = format.mismatches,
            formatKnownBits = format.knownBits,
            stage = stage,
            reason = reason,
            failedBlockIndex = failedBlockIndex,
            rsBlockCount = rsBlockCount,
            failedBlockErasures = failedBlockErasures,
            ecSymbolsPerBlock = ecSymbolsPerBlock,
            originalErasedCodewords = originalErasedCodewords,
            erasedCodewords = erasedCodewords,
            rsShortfallBits = rsShortfallBits,
            constraintFilledBits = constraintFilledBits,
            partialGuessedBits = partialGuessedBits,
            knownBitMismatches = knownBitMismatches,
            knownBitsCompared = knownBitsCompared,
            knownBitMismatchLimit = knownBitMismatchLimit,
            formatMismatchLimit = formatMismatchLimit,
            rsBitDiagnostic = rsBitDiagnostic,
            manualConflicts = manualConflicts,
            conventionalRsDiagnostic = run.conventionalDiagnostics[format.ecLevel to format.dataMask],
        )
        run.considerFailure(candidate)
    }

    fun applyCorrection(matrix: QrMatrix, candidate: RecoveryCandidate, overwriteKnownErrors: Boolean = false) {
        val codewordCoordinates = HashSet<Coord>()
        for (cwIndex in candidate.correctedInterleaved.indices) {
            val corrected = candidate.correctedInterleaved[cwIndex]
            val coords = candidate.extraction.codewords[cwIndex].coordinates
            for (bitIndex in 0 until 8) {
                val c = coords[bitIndex]
                codewordCoordinates += c
                val unmasked = (corrected shr (7 - bitIndex)) and 1
                val masked = unmasked xor if (CodewordExtractor.maskApplies(candidate.dataMask, c.x, c.y)) 1 else 0
                val target = if (masked == 1) ModuleValue.ONE else ModuleValue.ZERO
                val cell = matrix[c.x, c.y]
                // A manual 0/1 is a hard user decision. A manual '?' is an erasure request and
                // must be resolved in the candidate/After matrix once RS determines the bit.
                if (cell.source == ModuleSource.USER && cell.value != ModuleValue.ERASED) continue
                if (cell.value == ModuleValue.ERASED || overwriteKnownErrors) {
                    if (cell.value != target || cell.value == ModuleValue.ERASED) matrix.set(c.x, c.y, target, 1f, ModuleSource.RECOVERED)
                }
            }
        }
        // Modules left after the final ECC codeword are QR remainder bits. They are not protected
        // by RS, but their unmasked value is defined as zero, so the displayed masked value is
        // still uniquely determined by the selected mask (V2 has seven such modules).
        for (y in 0 until matrix.dimension) for (x in 0 until matrix.dimension) {
            val coord = Coord(x, y)
            if (QrFunctionMask.isFunction(candidate.version, x, y) || coord in codewordCoordinates) continue
            val cell = matrix[x, y]
            if (cell.source == ModuleSource.USER && cell.value != ModuleValue.ERASED) continue
            val target = if (CodewordExtractor.maskApplies(candidate.dataMask, x, y)) ModuleValue.ONE else ModuleValue.ZERO
            if (cell.value == ModuleValue.ERASED || overwriteKnownErrors) {
                if (cell.value != target || cell.value == ModuleValue.ERASED) matrix.set(x, y, target, 1f, ModuleSource.STRUCTURAL)
            }
        }
    }
}

/** Suffix forcing supports only a leading Numeric, Alphanumeric, Byte or Kanji header. */
internal fun trustablePayloadHeaderAvailable(data: IntArray, unknown: IntArray, version: Int): Boolean {
    require(data.size == unknown.size)
    if (data.isEmpty() || (unknown[0] and 0xF0) != 0) return false
    if (((data[0] ushr 4) and 15) !in setOf(1, 2, 4, 8)) return false
    return completePayloadHeaderAvailable(data, unknown, version)
}

/** Reads known control prefixes until the first character-count-bearing data segment. */
internal fun completePayloadHeaderAvailable(dataBytes: IntArray, unknownMasks: IntArray, version: Int): Boolean {
    require(dataBytes.size == unknownMasks.size)
    var position = 0
    val totalBits = dataBytes.size * 8
    fun read(width: Int): Int? {
        if (width < 0 || position + width > totalBits) return null
        var value = 0
        repeat(width) {
            val bit = 7 - position % 8
            if ((unknownMasks[position / 8] and (1 shl bit)) != 0) return null
            value = (value shl 1) or ((dataBytes[position / 8] shr bit) and 1)
            position++
        }
        return value
    }
    fun skipKnown(width: Int): Boolean = read(width) != null
    fun countWidth(mode: Int): Int = QrPayloadLayout.characterCountBits(mode, version) ?: 0

    while (position + 4 <= totalBits) {
        when (val mode = read(4) ?: return false) {
            0 -> return false
            1, 2, 4, 8 -> return read(countWidth(mode)) != null
            13 -> {
                if (read(4) != 1) return false // Hanzi GB2312 subset indicator.
                return read(countWidth(mode)) != null
            }
            3 -> if (!skipKnown(16)) return false // Structured Append
            5 -> Unit // FNC1 first position
            7 -> { // ECI
                val first = read(8) ?: return false
                val continuation = when {
                    (first and 0x80) == 0 -> 0
                    (first and 0xC0) == 0x80 -> 8
                    (first and 0xE0) == 0xC0 -> 16
                    else -> return false
                }
                if (!skipKnown(continuation)) return false
            }
            9 -> if (!skipKnown(8)) return false // FNC1 second position
            else -> return false
        }
    }
    return false
}


/** Enumerates the complete Cartesian product without materializing it in memory. */
internal fun <T> cartesianProductSequence(
    groups: List<List<T>>,
    canExtend: (List<T>) -> Boolean = { true },
): Sequence<List<T>> = sequence {
    if (groups.any { it.isEmpty() }) return@sequence
    val current = ArrayList<T>(groups.size)
    suspend fun SequenceScope<List<T>>.visit(groupIndex: Int) {
        if (groupIndex == groups.size) {
            yield(current.toList())
            return
        }
        for (value in groups[groupIndex]) {
            current += value
            if (canExtend(current)) visit(groupIndex + 1)
            current.removeAt(current.lastIndex)
        }
    }
    visit(0)
}

/** Preserves lazy traversal while reporting that a hard limit left validated values unvisited. */
internal fun <T> Sequence<T>.takeReportingTruncation(
    limit: Int,
    onTruncated: () -> Unit,
): Sequence<T> = sequence {
    require(limit >= 0)
    val source = this@takeReportingTruncation.iterator()
    var emitted = 0
    while (emitted < limit && source.hasNext()) {
        yield(source.next())
        emitted++
    }
    if (source.hasNext()) onTruncated()
}

/** Doubles a lazy search window only while the caller still has no satisfactory result. */
internal fun <T> Sequence<T>.takeInExpandingWindows(
    initialLimit: Int,
    maxLimit: Int,
    shouldExpand: () -> Boolean,
    onTruncated: () -> Unit,
): Sequence<T> = sequence {
    require(initialLimit > 0)
    require(maxLimit >= initialLimit)
    val source = this@takeInExpandingWindows.iterator()
    var emitted = 0
    var boundary = initialLimit
    while (source.hasNext()) {
        if (emitted == boundary) {
            if (!shouldExpand()) {
                onTruncated()
                return@sequence
            }
            if (boundary == maxLimit) {
                onTruncated()
                return@sequence
            }
            boundary = minOf(maxLimit, boundary * 2)
        }
        yield(source.next())
        emitted++
    }
}

/** Enumerates Cartesian products by the lowest possible total rank of each prefix. */
internal fun <T> bestFirstCartesianProductSequence(
    groups: List<List<T>>,
    rank: (T) -> Int,
    maxExpandedNodes: Int = Int.MAX_VALUE,
    onLimitReached: () -> Unit = {},
    isRelevantPrefix: (List<T>) -> Boolean = { true },
    canExtend: (List<T>) -> Boolean = { true },
): Sequence<List<T>> = sequence {
    require(maxExpandedNodes > 0)
    if (groups.any { it.isEmpty() }) return@sequence
    if (groups.isEmpty()) { yield(emptyList()); return@sequence }
    val ordered = groups.map { group -> group.withIndex().sortedWith(compareBy<IndexedValue<T>> { rank(it.value) }.thenBy { it.index }).map { it.value } }
    data class Node(val indices: IntArray, val totalRank: Long, val serial: Long)
    // A prefix tree with lazy siblings needs neither the full Cartesian frontier nor a visited
    // set. Prefer deeper prefixes at equal lower bounds so ties don't expand an entire level.
    val queue = PriorityQueue<Node>(compareBy<Node> { it.totalRank }.thenByDescending { it.indices.size }.thenBy { it.serial })
    var serial = 0L
    val initial = intArrayOf(0)
    queue += Node(initial, ordered.indices.sumOf { rank(ordered[it][0]).toLong() }, serial++)
    var expanded = 0
    while (queue.isNotEmpty()) {
        val node = queue.remove()
        val depth = node.indices.lastIndex
        val oldIndex = node.indices[depth]
        // Siblings can change a rejected prefix, so enqueue the next sibling before validation.
        if (oldIndex + 1 < ordered[depth].size) {
            val sibling = node.indices.copyOf()
            sibling[depth]++
            queue += Node(sibling, node.totalRank - rank(ordered[depth][oldIndex]) + rank(ordered[depth][oldIndex + 1]), serial++)
        }
        val values = node.indices.indices.map { ordered[it][node.indices[it]] }
        if (!isRelevantPrefix(values)) continue
        if (expanded++ == maxExpandedNodes) { onLimitReached(); return@sequence }
        if (!canExtend(values)) continue
        if (values.size == ordered.size) yield(values)
        else queue += Node(node.indices.copyOf(node.indices.size + 1), node.totalRank, serial++)
    }
}
