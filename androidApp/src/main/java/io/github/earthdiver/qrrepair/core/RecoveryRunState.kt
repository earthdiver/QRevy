package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Novelty is measured against the retained set before admission, regardless of retention limits. */
internal enum class RecordedRecoveryCandidate(val parsed: Boolean) {
    NO_PAYLOAD(false),
    PREVIOUSLY_PARSED(true),
    NEWLY_PARSED(true),
}

internal enum class RecoveryPhase {
    ORIGINAL_RS, IMAGE_ERASURES, EARLY_LIST, BIT_CONSTRAINTS, PARTIAL_RS, ADDITIONAL_LIST, KNOWN_BIT_ERRORS;

    val isListDecoding: Boolean get() = this == EARLY_LIST || this == ADDITIONAL_LIST
    val usesAssignments: Boolean get() = this == BIT_CONSTRAINTS || this == PARTIAL_RS || this == ADDITIONAL_LIST
}

/** Mutable search evidence belongs to exactly one invocation, including its fallback trials. */
internal class RecoveryRunState(
    val diagnosticInput: QrMatrix,
    val retentionBudget: RecoveryRetentionBudget,
    baseCancellation: RecoveryCancellation,
    val partialBitSearchLimit: Int,
    val listDecodingBudget: ListDecodingBudget,
    val listDecodingAdditionalErrors: Int = ListDecodingLimit.DEFAULT,
    private val discoveryCounter: RecoveryDiscoveryCounter = RecoveryDiscoveryCounter(),
    val knownBitErrorLimit: Int = 0,
    val knownBitErrorBudget: KnownBitErrorBudget = KnownBitErrorBudget(),
    val exactFormatProof: Boolean = false,
    val exactSpaceBitLimit: Int = partialBitSearchLimit,
) {
    /** Shared across formats/input variants in this invocation, in addition to the caller's deadline. */
    var exactSpaceNodesRemaining = 16_384
    val boundedExactSpaceSearch: Boolean get() = partialBitSearchLimit == 0 && exactSpaceBitLimit > 0
    val knownBitTrialsAtStart = knownBitErrorBudget.trials
    var knownBitSearchAttempted = false
    var phase = RecoveryPhase.ORIGINAL_RS
    val listDecodingPhase: Boolean get() = phase.isListDecoding
    var listDecodingSummary: ListDecodingSummary? = null
    val listDecodingCache = ListDecodingTrialCache(minOf(256L * 1024, retentionBudget.workingLimitBytes / 16))
    val bitSolver = RsBitConstraintSolver(maximumCacheBytes = minOf(128L * 1024, retentionBudget.workingLimitBytes / 32))
    val originalBlocks = mutableMapOf<Triple<ErrorCorrectionLevel, Int, Int>, ReedSolomonErasures.Result>()
    var originalBlockBytes = 0L
    val listSearchWorkingBytes: Long get() = retentionBudget.workingLimitBytes - originalBlockBytes - bitSolver.cacheWorkingBytes
    val availableWorkingBytes: Long get() = listSearchWorkingBytes - listDecodingCache.workingBytes
    val listDecodingStatuses = ListDecodingStage.entries.associateWith { ListDecodingStatus.NOT_REACHED }.toMutableMap()
    val listDecodingNewTrials = mutableMapOf<ListDecodingStage, Int>()
    val listDecodingStops = linkedSetOf<CombinationSearchStop>()
    val cancellation = RecoveryCancellation {
        baseCancellation.check()
        if (listDecodingPhase) listDecodingBudget.check()
        false
    }
    var ignoredFormatCoords: Set<Coord> = emptySet()
    val bitDiagnostics = mutableMapOf<Pair<ErrorCorrectionLevel, Int>, RsBitDiagnostic>()
    val conventionalDiagnostics = mutableMapOf<Pair<ErrorCorrectionLevel, Int>, ConventionalRsDiagnostic>()
    var failure: RecoveryFailure? = null
        private set
    var formatAttempts: Int = 0
    var combinationSearch = CombinationSearchSummary()
    var expectedFormats: Set<Pair<ErrorCorrectionLevel, Int>> = emptySet()
    val inputBlockers = mutableMapOf<Pair<ErrorCorrectionLevel, Int>, RecoveryInputBlocker?>()
    var earlyBlocker: RecoveryInputBlocker? = null
    val candidateRejections = linkedSetOf<RecoveryCandidateRejection>()
    val singleSegmentStatuses = linkedSetOf<SingleSegmentStatus>()
    val priorityHeaderHypotheses = linkedSetOf<String>()
    var singleSegmentRetryAvailable = false
    var decodedCandidate = false
        private set
    var acceptedCandidate = false
        private set
    val formatProgress = RecoveryFormatProgress()
    var activeFormatTrial: RecoveryFormatTrial? = null
    private var unresolvedOutsideFormat = false
    var solverCompleteness = SearchCompleteness.COMPLETE
    var finished = false
    var completedSteps = 0
    val incompleteReasons = linkedSetOf<SearchIncompleteReason>()
    var candidateCalculations = 0
    val candidates = BoundedRecoveryCandidates(retentionBudget)
    var onCandidatesChanged: (() -> Unit)? = null

    /** Record validation before bounded retention; search routes decide when a parsed result ends a pass. */
    fun recordEvaluation(evaluation: RecoveryCandidateEvaluation): RecordedRecoveryCandidate = when (evaluation) {
        is RecoveryCandidateEvaluation.Accepted -> {
            if (evaluation.candidate.isSelectableRecovery) activeFormatTrial?.candidate = true
            if (evaluation.decoderFailed) incompleteReasons += SearchIncompleteReason.INTERNAL_ERROR
            acceptedCandidate = true
            decodedCandidate = decodedCandidate || evaluation.candidate.payloadParsed
            discoveryCounter.record(evaluation.candidate)
            val alreadyParsed = candidates.containsParsed(evaluation.candidate)
            candidates.add(evaluation.candidate)
            if (!alreadyParsed && evaluation.candidate.isSelectableRecovery) onCandidatesChanged?.invoke()
            when {
                !evaluation.candidate.payloadParsed -> RecordedRecoveryCandidate.NO_PAYLOAD
                alreadyParsed -> RecordedRecoveryCandidate.PREVIOUSLY_PARSED
                else -> RecordedRecoveryCandidate.NEWLY_PARSED
            }
        }
        is RecoveryCandidateEvaluation.Rejected -> {
            candidateRejections += evaluation.reason
            evaluation.failure?.let(::considerFailure)
            RecordedRecoveryCandidate.NO_PAYLOAD
        }
        RecoveryCandidateEvaluation.UnresolvedPriorityAssignment -> {
            markUnresolved("PRIORITY_ASSIGNMENT_UNRESOLVED")
            RecordedRecoveryCandidate.NO_PAYLOAD
        }
    }

    fun markUnresolved(reason: String) {
        val trial = activeFormatTrial
        if (trial == null) unresolvedOutsideFormat = true else trial.unresolved = reason
    }

    fun considerFailure(candidate: RecoveryFailure) {
        val current = failure
        if (current == null || failureComparator.compare(candidate, current) <= 0) failure = candidate
    }

    private companion object {
        private val failureComparator = compareBy<RecoveryFailure> { it.formatMismatches }
            .thenByDescending { it.formatMatches }
            .thenBy { it.rsShortfallBits ?: Int.MAX_VALUE }
            .thenByDescending { it.stage.ordinal }
            // Do not replace an actionable rejection with the generic end-of-format diagnostic.
            .thenBy { if (it.reason == null) 1 else 0 }
            .thenBy { it.knownBitMismatches ?: Int.MAX_VALUE }
            .thenBy { it.erasedCodewords }
            .thenBy { it.partialGuessedBits }
    }

    fun searchDiagnostic(): RecoverySearchDiagnostic {
        val formats = formatProgress.snapshot(expectedFormats)
        val allInputsChecked = expectedFormats.isNotEmpty() && expectedFormats.all(inputBlockers::containsKey)
        val blockers = expectedFormats.map { inputBlockers[it] }.toSet()
        return RecoverySearchDiagnostic(
            inputBlocker = earlyBlocker ?: blockers.singleOrNull()?.takeIf { allInputsChecked },
            candidateRejections = candidateRejections.toSet(),
            listDecoding = listDecodingSummary,
            knownBitSearchAttempted = knownBitSearchAttempted,
            knownBitTrials = knownBitErrorBudget.trials - knownBitTrialsAtStart,
            listDecodingExecution = ListDecodingExecution(listDecodingStatuses.mapValues { setOf(it.value) },
                newTrials = listDecodingNewTrials.toMap()),
            singleSegmentStatuses = singleSegmentStatuses.toSet(),
            priorityHeaderHypotheses = priorityHeaderHypotheses.toSet(),
            acceptedCandidate = acceptedCandidate,
            decodedCandidate = decodedCandidate,
            singleSegmentRetryAvailable = singleSegmentRetryAvailable,
            unresolvedCalculations = unresolvedOutsideFormat || formats.any { it.state == RecoveryFormatState.UNRESOLVED },
            formatOutcomes = formats,
            combinationStops = combinationSearch.stops,
            unsearched = incompleteReasons.isNotEmpty() || combinationSearch.unsearched,
            incompleteReasons = incompleteReasons + combinationSearch.incompleteReasons,
            completedSteps = completedSteps,
            candidateCalculations = candidateCalculations,
            coverageComplete = finished || incompleteReasons.isNotEmpty() || combinationSearch.unsearched,
            solverCompleteness = solverCompleteness,
            candidatesOmitted = candidates.candidatesOmitted,
            derivationsOmitted = candidates.derivationsOmitted,
        )
    }
}
