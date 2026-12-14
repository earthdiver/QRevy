package io.github.earthdiver.qrrepair.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/** Similarity grids from observed Finders; missing Finder roles are never assigned. */
internal object TwoFinderGridEstimator {
    /**
     * [detected] reuses an earlier [FinderDetector] pass over the same [image]. [diagnose] receives one
     * summary of skipped hypotheses and the deciding check; it never changes the estimate.
     */
    fun estimate(image: LumaImage, cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        detected: List<FinderCandidate>? = null, diagnose: ((String) -> Unit)? = null,
        unverified: UnverifiedGrids? = null): InitialGridEstimate? {
        // A Finder seen only around its core (for example with part of its ring torn away) can be the
        // second of a pair; scan direction alone can move a damaged Finder between the two evidence kinds.
        val candidates = detected ?: FinderDetector(image, cancellation = cancellation).detect(6)
        val finders = candidates.filter {
            it.moduleSize >= 2.0 && (complete(it) ||
                it.evidence == FinderEvidence.PARTIAL_CORE && it.score >= PARTIAL_FINDER_MIN_SCORE)
        }
        val skipped = diagnose?.let { GridRejectionTally() }
        var hypotheses = 0
        fun report(result: String) = diagnose?.invoke("detected=${candidates.size} usable=${finders.size} " +
            "hypotheses=$hypotheses skipped=${requireNotNull(skipped).summary()} $result")
        if (finders.size < 2) {
            report("rejected reason=FINDER usableFinders=${finders.size} required=2")
            return null
        }
        data class Choice(val fit: FittedGeometry, val error: Double, val alignmentValid: Boolean,
            val timing: TimingEvidence, val separatorsValid: Boolean, val findersIntact: Boolean)
        val choices = mutableListOf<Choice>()
        for (fit in GeometryFitter.twoFinderHypotheses(finders)) {
            cancellation.check()
            hypotheses++
            val g = fit.geometry
            // V1 has only five timing cells per axis and no alignment: insufficient independent evidence.
            if (g.version < 2) {
                skipped?.count("VERSION_1")
                continue
            }
            val observed = fit.finderIndices.map { finders[it] }
            fun axisError(angle: Double): Double {
                val d = angle - g.angleRad
                return abs(d - round(d / (PI / 2)) * (PI / 2))
            }
            if (observed.any { abs(it.moduleSize / g.modulePitch - 1.0) > .08 || axisError(it.angleRad) > .10 }) {
                skipped?.count("FINDER_SIZE_OR_AXIS")
                continue
            }
            if (g.moduleCenterQuad().asList().any { !image.inBounds(it.x, it.y) }) {
                skipped?.count("OUTSIDE_IMAGE")
                continue
            }
            fun mismatch(x: Double, y: Double, black: Boolean): Int {
                val p = g.moduleToImage(x, y)
                val value = image.sampleMean(p.x, p.y, 0.0) ?: return 1
                return if ((value <= image.threshold) == black) 0 else 1
            }
            if (fit.finderIndices.none { complete(finders[it]) }) {
                skipped?.count("NO_COMPLETE_FINDER")
                continue
            }
            var finderErrors = 0
            // A partly observed Finder never confirms roles or supports the alignment-only proposal.
            var intact = fit.finderIndices.all { complete(finders[it]) }
            var findersUsable = true
            for ((role, index) in fit.roleToFinderIndex) {
                val center = g.finderModulePoint(role)
                var worst = 0
                var centered = 0
                for ((dx, dy) in offsets) {
                    var errors = 0
                    for (y in -3..3) for (x in -3..3) errors += mismatch(center.x + x + dx, center.y + y + dy, finderBlack(x, y))
                    if (dx == 0.0 && dy == 0.0) centered = errors
                    worst = max(worst, errors)
                    finderErrors += errors
                }
                if (worst > INTACT_FINDER_ERRORS) intact = false
                // Displaced templates test an intact Finder's position. A torn ring already misses
                // several cells, so only the centered template decides whether it is still usable.
                if (centered > DAMAGED_FINDER_ERRORS &&
                    localFinderErrors(image, g, role, finders[index]) > DAMAGED_FINDER_ERRORS) findersUsable = false
            }
            if (!findersUsable) {
                skipped?.count("FINDER_TEMPLATE")
                continue
            }
            // The lower-right alignment pattern is present in Model 2 versions 2..40.
            // It provides independent image evidence for the inferred extent and logical orientation.
            val center = (g.dimension - 7).toDouble()
            var alignmentErrors = 0
            for (y in -2..2) for (x in -2..2) {
                alignmentErrors += mismatch(center + x, center + y,
                    abs(x) == 2 || abs(y) == 2 || (x == 0 && y == 0))
            }
            choices += Choice(fit, alignmentErrors / 25.0 + finderErrors / 490.0,
                intact && alignmentErrors <= 1, timingEvidence(image, fit), separatorsAgree(image, fit), intact)
        }
        // A damaged pair can seed repair without confirming the missing corner or polarity.
        // Keep all credible competitors so the outer search can reject ambiguous roles and versions.
        if (unverified != null) for (choice in choices) {
            val timing = choice.timing.error
            if (timing > InitialGridEstimator.UNVERIFIED_TIMING_LIMIT || choice.error > .55 ||
                (!choice.separatorsValid && choice.error > .25)) continue
            val geometry = choice.fit.geometry
            val quad = geometry.moduleCenterQuad()
            if (quad.asList().any { !image.inBounds(it.x, it.y) }) continue
            val score = timing + .4 * choice.error + if (choice.separatorsValid) 0.0 else .1
            unverified.offer(InitialGridEstimate(geometry.version, quad, InitialGridSource.TWO_FINDER,
                unverifiedTimingMismatch = timing), score)
        }
        // Compare all Finder-verified hypotheses, including ones failing the timing/coverage gate.
        // Otherwise rejecting the runner-up could make an ambiguous role appear certain.
        val timingOrder = choices.sortedBy { it.timing.error }
        val timed = timingOrder.firstOrNull()
        val timingGap = timed?.let { t -> timingOrder.getOrNull(1)?.let { it.timing.error - t.timing.error } }
        if (timed != null && timed.timing.sufficient && timed.separatorsValid &&
            timingOrder.drop(1).all { it.timing.error - timed.timing.error >= .12 }) {
            val g = timed.fit.geometry
            val observedRoles = timed.fit.roleToFinderIndex.keys
            if (observedRoles == setOf(FinderRole.TOP_RIGHT, FinderRole.BOTTOM_LEFT) && timed.findersIntact) {
                val roles = timed.fit.roleToFinderIndex.mapValues { (_, index) ->
                    val f = finders[index]
                    PointD(f.centerX, f.centerY)
                }
                report("verified=${choices.size} accepted=TIMING version=${g.version}")
                return InitialGridEstimate(g.version, g.moduleCenterQuad(), InitialGridSource.TWO_FINDER, roles)
            }
            // An adjacent pair includes the corner Finder from which both timing lines start. The
            // line toward the missing Finder also rejects the mirrored side, so timing can replace a
            // damaged alignment pattern and tolerate a partly damaged Finder ring. Roles stay
            // unconfirmed: this provisional grid does not establish the logical orientation.
            if (FinderRole.TOP_LEFT in observedRoles) {
                report("verified=${choices.size} accepted=TIMING version=${g.version}")
                return InitialGridEstimate(g.version, g.moduleCenterQuad(), InitialGridSource.TWO_FINDER)
            }
        }
        // Diagnostics only: the check that stopped the timing route for the best timing hypothesis.
        val timingRoute = if (diagnose == null) "" else when {
            timed == null -> "none"
            !timed.timing.sufficient -> "TIMING error=${diagnosticNumber(timed.timing.error)} version=${timed.fit.geometry.version}"
            !timed.separatorsValid -> "SEPARATOR version=${timed.fit.geometry.version}"
            timingGap != null && timingGap < .12 -> "AMBIGUOUS gap=${diagnosticNumber(timingGap)} limit=0.12"
            else -> "ROLES observed=${timed.fit.roleToFinderIndex.keys.sorted()}"
        }
        // Retain the alignment-supported provisional grid when timing cannot settle the roles.
        val ordered = choices.filter { it.alignmentValid }.sortedBy { it.error }
        val best = ordered.firstOrNull() ?: run {
            report("verified=${choices.size} rejected timingRoute=$timingRoute alignmentRoute=" +
                if (choices.isEmpty()) "none" else "ALIGNMENT_OR_INTACT_FINDERS")
            return null
        }
        // Do not choose arbitrarily between symbols, versions or logical orientations.
        ordered.drop(1).firstOrNull { it.error - best.error < .05 }?.let { runnerUp ->
            report("verified=${choices.size} rejected timingRoute=$timingRoute alignmentRoute=AMBIGUOUS " +
                "versions=${best.fit.geometry.version}/${runnerUp.fit.geometry.version} " +
                "gap=${diagnosticNumber(runnerUp.error - best.error)} limit=0.05")
            return null
        }
        report("verified=${choices.size} accepted=ALIGNMENT version=${best.fit.geometry.version}")
        return InitialGridEstimate(best.fit.geometry.version, best.fit.geometry.moduleCenterQuad(), InitialGridSource.TWO_FINDER)
    }

    private val offsets = listOf(0.0 to 0.0, -.2 to 0.0, .2 to 0.0, 0.0 to -.2, 0.0 to .2)

    /** Worst displaced-template mismatches (of 49 cells) for an intact Finder. */
    private const val INTACT_FINDER_ERRORS = 2

    /** Centered-template mismatches (of 49 cells) tolerated for a partly damaged Finder ring. */
    private const val DAMAGED_FINDER_ERRORS = 7

    /** Detector score required for a Finder observed only around its core. */
    private const val PARTIAL_FINDER_MIN_SCORE = .9

    private fun complete(finder: FinderCandidate) = finder.evidence == FinderEvidence.COMPLETE_CROSS && finder.score >= 1.0

    private fun finderBlack(x: Int, y: Int) = abs(x) == 3 || abs(y) == 3 || (abs(x) <= 1 && abs(y) <= 1)

    /**
     * Centered-template mismatches of one observed Finder in its own frame. A similarity anchored at
     * the other Finder cannot represent perspective, so the module size and axis are searched near
     * the shared grid while the observed center stays fixed.
     */
    private fun localFinderErrors(image: LumaImage, grid: GridGeometry, role: FinderRole, finder: FinderCandidate): Int {
        val center = grid.finderModulePoint(role)
        var best = Int.MAX_VALUE
        for (scale in localScales) for (turn in localTurns) {
            val local = GridGeometry(grid.version, role, finder.centerX, finder.centerY, grid.modulePitch * scale,
                grid.angleRad + turn, null, GeometryModel.TWO_FINDER)
            var errors = 0
            for (y in -3..3) for (x in -3..3) {
                val p = local.moduleToImage(center.x + x, center.y + y)
                val value = image.sampleMean(p.x, p.y, 0.0)
                if (value == null || (value <= image.threshold) != finderBlack(x, y)) errors++
            }
            best = minOf(best, errors)
        }
        return best
    }

    private val localScales = listOf(.88, .92, .96, 1.0, 1.04, 1.08, 1.12)
    private val localTurns = listOf(-.08, -.04, 0.0, .04, .08)
    private data class TimingEvidence(val error: Double, val sufficient: Boolean)

    private fun timingEvidence(image: LumaImage, fit: FittedGeometry): TimingEvidence {
        val g = fit.geometry
        fun sample(x: Double, y: Double): Double? {
            val p = g.moduleToImage(x, y)
            return image.sampleMean(p.x, p.y, 0.0)
        }
        // Calibrate an unknown band from the two verified Finders, not the global background.
        val black = mutableListOf<Double>()
        val white = mutableListOf<Double>()
        for (role in fit.roleToFinderIndex.keys) {
            val c = g.finderModulePoint(role)
            for (y in -3..3) for (x in -3..3) {
                val v = sample(c.x + x, c.y + y) ?: continue
                if (abs(x) == 3 || abs(y) == 3 || (abs(x) <= 1 && abs(y) <= 1)) black += v else white += v
            }
        }
        if (black.isEmpty() || white.isEmpty()) return TimingEvidence(1.0, false)
        val dark = black.sorted()[black.size / 2]
        val light = white.sorted()[white.size / 2]
        if (light - dark < 64) return TimingEvidence(1.0, false)
        val darkLimit = dark + (light - dark) * .3
        val lightLimit = dark + (light - dark) * .7
        val count = g.dimension - 16
        var worstError = 0.0
        var sufficient = true
        for ((dx, dy) in offsets) for (horizontal in listOf(true, false)) {
            var known = 0; var errors = 0; var blacks = 0; var whites = 0
            for (i in 8..g.dimension - 9) {
                val v = if (horizontal) sample(i + dx, 6.0 + dy) else sample(6.0 + dx, i + dy)
                val observed = when {
                    v == null -> null
                    v <= darkLimit -> true
                    v >= lightLimit -> false
                    else -> null
                } ?: continue
                known++
                if (observed) blacks++ else whites++
                if (observed != (i % 2 == 0)) errors++
            }
            // Unknown samples supply no positive evidence and still penalize the ranking.
            worstError = maxOf(worstError, (errors + .5 * (count - known)) / count)
            if (known < 8 || known < count * .6 || blacks < 3 || whites < 3 || errors > known * .05) sufficient = false
        }
        return TimingEvidence(worstError, sufficient)
    }

    private fun separatorsAgree(image: LumaImage, fit: FittedGeometry): Boolean {
        val g = fit.geometry
        for (role in fit.roleToFinderIndex.keys) {
            val c = g.finderModulePoint(role)
            val sx = if (role == FinderRole.TOP_RIGHT) -4 else 4
            val sy = if (role == FinderRole.BOTTOM_LEFT) -4 else 4
            for ((dx, dy) in offsets) {
                fun black(x: Double, y: Double): Int {
                    val p = g.moduleToImage(x + dx, y + dy)
                    val v = image.sampleMean(p.x, p.y, 0.0) ?: return 1
                    return if (v <= image.threshold) 1 else 0
                }
                var errors = black(c.x + sx, c.y + sy)
                for (i in -3..3) errors += black(c.x + sx, c.y + i) + black(c.x + i, c.y + sy)
                if (errors > 1) return false
            }
        }
        return true
    }

}
