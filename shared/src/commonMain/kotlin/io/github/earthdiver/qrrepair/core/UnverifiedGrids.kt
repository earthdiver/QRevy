package io.github.earthdiver.qrrepair.core

/**
 * Collects unverified grids offered by every route. The best-scoring offer is usable only when no
 * different grid scores within the same ambiguity margin as verified boundaries; scores are heuristics.
 */
internal class UnverifiedGrids {
    class Offer(val estimate: InitialGridEstimate, val score: Double)
    val offers = mutableListOf<Offer>()

    fun offer(estimate: InitialGridEstimate, score: Double) { offers += Offer(estimate, score) }

    /** The best offer, or null with the competing offer when another grid is within the margin. */
    fun resolve(): Pair<Offer?, Offer?> {
        // Two-Finder scores include alignment error and are not comparable with boundary scores.
        // They may rescue an empty search, never settle a conflict between stronger candidates.
        val strong = offers.filterNot { it.estimate.source == InitialGridSource.TWO_FINDER }
        val pool = strong.ifEmpty { offers }
        val margin = if (strong.isEmpty()) .05 else AMBIGUITY_MARGIN
        val best = pool.minByOrNull { it.score } ?: return null to null
        val rival = pool.firstOrNull { it !== best && it.score - best.score < margin &&
            !sameGrid(it.estimate, best.estimate) }
        return (if (rival == null) best else null) to rival
    }

    /** Reject ambiguous symbols before considering the last-resort locally measured grid. */
    fun select(boundaryCount: Int, accepts: (InitialGridEstimate) -> Boolean,
        lastResort: InitialGridEstimate?, trace: GridEstimationTrace?): InitialGridEstimate? {
        // Lowest priority: Finders agreed but timing failed. Repair must still verify the result.
        offers.removeAll { it.estimate.source == InitialGridSource.TWO_FINDER && !accepts(it.estimate) }
        val offerCount = offers.size
        trace?.let { t -> offers.forEach { o -> t.record("UNVERIFIED_GRID", "offer source=${o.estimate.source} " +
            "version=${o.estimate.version} score=${diagnosticNumber(o.score)} corners=${o.estimate.moduleCenterQuad.asList()}") } }
        // Separate detections that could not be grouped may be different symbols, as in the verified routes.
        if (boundaryCount > 1) {
            trace?.record("UNVERIFIED_GRID", "none reason=MULTIPLE_UNGROUPED_BOUNDARIES count=${boundaryCount} offers=$offerCount")
            return null
        }
        val (best, rival) = resolve()
        if (rival != null) {
            trace?.record("UNVERIFIED_GRID", "none reason=AMBIGUOUS offers=$offerCount " +
                "versions=${listOfNotNull(offers.minByOrNull { it.score }, rival).map { it.estimate.version }}")
            return null
        }
        // Existing comparable evidence takes precedence; a partial ring may rescue an empty pool,
        // but must never resolve an ambiguity between existing candidates.
        val fallback = best?.estimate?.takeIf(accepts) ?: lastResort.takeIf { offers.isEmpty() }
        trace?.record("UNVERIFIED_GRID", if (fallback == null) "none offers=$offerCount" else
            "accepted source=${fallback.source} version=${fallback.version} " +
                "timing=${fallback.unverifiedTimingMismatch?.let(::diagnosticNumber) ?: "unknown"} offers=$offerCount " +
                "validation=${fallback.validation} backend=${fallback.backend} preprocessing=${fallback.preprocessing}")
        return fallback
    }

    companion object {
        const val AMBIGUITY_MARGIN = .03

        /** Same version and every corner, in the same logical order, within half a module. */
        fun sameGrid(a: InitialGridEstimate, b: InitialGridEstimate): Boolean {
            if (a.version != b.version) return false
            val pa = a.moduleCenterQuad.asList(); val pb = b.moduleCenterQuad.asList()
            val intervals = (16 + 4 * a.version).toDouble()
            return (0..3).all { k ->
                val pitch = minOf(pa[k].distanceTo(pa[(k + 1) % 4]), pa[k].distanceTo(pa[(k + 3) % 4])) / intervals
                pitch.isFinite() && pitch > 0 && pa[k].distanceTo(pb[k]) <= .5 * pitch
            }
        }
    }
}
