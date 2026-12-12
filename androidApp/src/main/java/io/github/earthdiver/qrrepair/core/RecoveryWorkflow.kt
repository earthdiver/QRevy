package io.github.earthdiver.qrrepair.core

data class RecoveryProgress(
    val profile: SamplingProfile,
    val variantIndex: Int,
    val variantCount: Int,
    val done: Int,
    /** Negative until lazy geometry generation finishes. */
    val total: Int,
    val message: String,
)

/** Runs the requested sampling profiles with one retention budget and one result accumulator. */
internal class RecoveryWorkflow(private val engine: RecoveryEngine,
    private val sampler: (LumaImage, () -> Unit) -> (GridGeometry, SamplingProfile) -> Pair<QrMatrix, MatrixSampler.SamplingStats>) {
    constructor(engine: RecoveryEngine, observationCache: RecoveryObservationCache = RecoveryObservationCache()) :
        this(engine, observationCache::sampler)

    fun run(
        image: LumaImage,
        settings: PreprocessSettings,
        retentionBudget: RecoveryRetentionBudget,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        stopRequested: () -> Boolean = { false },
        onPriorityProgress: (Int, Int) -> Unit = { _, _ -> },
        listDecodingBudget: ListDecodingBudget = ListDecodingBudget(),
        knownBitErrorBudget: KnownBitErrorBudget = KnownBitErrorBudget(),
        discoveryCounter: RecoveryDiscoveryCounter = RecoveryDiscoveryCounter(),
        onProgress: (RecoveryProgress) -> Unit = {},
        onPartialResult: ((AutoRecoveryResult) -> Unit)? = null,
        partialResultSpacing: PartialResultSpacing = PartialResultSpacing(),
    ): AutoRecoveryResult {
        require(settings.preRecoveryPrioritySearch.size <= settings.prioritySearchLimit) { "Priority marks exceed the configured limit" }
        val sampleGrid = sampler(image) { cancellation.check() }
        val variants = settings.variants()
        val accumulator = RecoveryResultAccumulator(retentionBudget)
        var finders = emptyList<FinderCandidate>()
        for ((index, profile) in variants.withIndex()) {
            cancellation.check()
            if (stopRequested()) {
                accumulator.markIncomplete(SearchIncompleteReason.USER_INTERRUPTED)
                break
            }
            try {
                finders = AutoRecoveryEngine(engine).run(
                    image, profile = profile, retentionBudget = retentionBudget, resultAccumulator = accumulator,
                    cancellation = cancellation, sampleGrid = sampleGrid,
                    onPartialResult = onPartialResult,
                    partialResultSpacing = partialResultSpacing,
                    stopRequested = stopRequested,
                    onPriorityProgress = onPriorityProgress,
                    listDecodingBudget = listDecodingBudget, knownBitErrorBudget = knownBitErrorBudget,
                    discoveryCounter = discoveryCounter,
                    onProgress = { done, total, message ->
                        onProgress(RecoveryProgress(profile, index, variants.size, done, total, message))
                    },
                ).finders
            } catch (error: RecoveryCancelledException) {
                throw error
            } catch (_: Exception) {
                accumulator.markIncomplete(SearchIncompleteReason.INTERNAL_ERROR)
            }
        }
        val result = accumulator.result(finders)
        return result.copy(discoveredCandidates = discoveryCounter.snapshot, interrupted = SearchIncompleteReason.USER_INTERRUPTED in
            result.searchDiagnostic?.incompleteReasons.orEmpty())
    }
}
