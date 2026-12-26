package io.github.earthdiver.qrrepair.core

/**
 * Combines externally detected boundaries with the finder-independent periodicity fallback and,
 * when neither applies, three- and two-Finder fallbacks. Every route serves both quick automatic
 * repair and the detailed editor's automatic corners.
 */
object InitialGridEstimator {
    /** Reserve the rest of the five-second preparation allowance for other routes. */
    fun importTripletDeadline(): () -> Boolean {
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        return { start.elapsedNow().inWholeMilliseconds >= 120 }
    }

    /**
     * [detectNormalized] retries the platform detector on locally adjusted luminance when no raw
     * boundaries exist. [unverifiedFallback] permits editable, unassigned geometry as a fallback.
     * [tripletExpired] limits only a quick import's advance check of the original Finders.
     * The full search remains available when the fast routes fail.
     * [outlinesFirst] prefers the unverified grid from Finder outlines to every other route that finds one.
     */
    fun estimate(image: LumaImage, detectedBoundaries: List<ImageQuad>,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        trace: GridEstimationTrace? = null, unverifiedFallback: Boolean = false,
        tripletExpired: (() -> Boolean)? = null, outlinesFirst: Boolean = false,
        detectNormalized: ((LumaImage, RecoveryCancellation) -> GridBoundaries)? = null): InitialGridEstimate? {
        cancellation.check()
        var partial: InitialGridEstimate? = null
        var localUnverified: InitialGridEstimate? = null
        val adjustedBoundaries = ArrayList<List<ImageQuad>>()
        val contour by lazy {
            if (!unverifiedFallback) null
            else trace.measure("CONTOUR") { ContourGridSearch.find(image, detectedBoundaries, cancellation, trace) }
        }
        // Boundaries on the adjusted luminance can show another symbol that the original detection missed.
        fun contourGrid(): InitialGridEstimate? = contour?.takeIf { grid ->
            ContourGridSearch.encloses(grid.moduleCenterQuad, adjustedBoundaries.flatten()).also {
                if (!it) trace?.record("CONTOUR_GRID", "rejected=ADJUSTED_BOUNDARY_ELSEWHERE") }
        }
        if (outlinesFirst && contour != null) {
            if (detectNormalized != null && detectedBoundaries.isEmpty() && LocalGridSearch.supports(image))
                for (binary in listOf(false, true)) {
                    adjustedBoundaries += detectNormalized(LocalGridSearch.normalize(image, binary, cancellation), cancellation).boundaries
                    cancellation.check()
                }
            contourGrid()?.let { return it }
        }
        fun additionalGrid(): InitialGridEstimate? {
            if (detectedBoundaries.isNotEmpty() || !LocalGridSearch.supports(image)) return null
            cancellation.check()
            if (detectNormalized != null) {
                LocalGridSearch.estimate(image, cancellation, trace,
                    unverified = if (unverifiedFallback) ({ localUnverified = it }) else null,
                    onBoundaries = { adjustedBoundaries += it }, detect = detectNormalized)?.let { return it }
            }
            contourGrid()?.let { return it }
            if (unverifiedFallback && adjustedBoundaries.none { it.size > 1 }) {
                cancellation.check()
                partial = trace.measure("PARTIAL_FINDERS") { PartialFinderSearch(image, cancellation).estimate(trace) }
            }
            return null
        }
        // A slow original triplet must not starve the fast routes. Its slice can expire
        // independently of user cancellation or the overall preparation deadline.
        var probing = tripletExpired != null && detectedBoundaries.isEmpty()
        val finderStop = if (!probing) cancellation else RecoveryCancellation {
            cancellation.isCancelled() || (probing && tripletExpired?.invoke() == true)
        }
        val finders = FinderSearch(image, finderStop, trace)
        if (probing) {
            try {
                finders.verifiedTriplet()?.let { return it }
            } catch (e: RecoveryCancelledException) {
                cancellation.check()
                if (tripletExpired?.invoke() != true) throw e
                trace?.record("THREE_FINDERS", "deferred reason=SLICE_LIMIT")
            } finally {
                probing = false
            }
            additionalGrid()?.let { return it }
            probingFallback(localUnverified, partial)?.let { return it }
        }
        val unverified = if (unverifiedFallback) UnverifiedGrids() else null
        var blurred: InitialGridEstimate? = null
        val native = nativeEstimate(image, detectedBoundaries, finders, cancellation, trace, unverified,
            blurred = if (unverifiedFallback && detectedBoundaries.size == 1) ({ blurred = it }) else null)
        native.estimate?.let { return it }
        // Outlines take a fraction of the symbol-window search, which a bounded import may not finish.
        if (tripletExpired != null) contourGrid()?.let { return it }
        // Raw detections count symbols only after image evidence establishes their identity.
        val boundaries = if (native.symbols.isNotEmpty() || native.duplicates) detectedBoundaries.take(1) else detectedBoundaries
        val accepts: (InitialGridEstimate) -> Boolean = { estimate ->
            val supported = native.symbols.isEmpty() || native.symbols.any { it.supports(estimate) }
            if (!supported) trace?.record("NATIVE_GROUPING", "fallbackRejected source=${estimate.source} version=${estimate.version} corners=${estimate.moduleCenterQuad.asList()}")
            supported
        }
        val originalEstimate by lazy { estimateInImage(image, boundaries, cancellation, trace, finders, unverified)?.takeIf(accepts) }
        val windowed = if (boundaries.size <= 1) trace.measure("SYMBOL_WINDOW") {
            estimateInSymbolWindow(image, cancellation, trace, accepts, unverified) { originalEstimate }
        } else null
        val verified = windowed ?: originalEstimate ?: if (native.symbols.isNotEmpty())
            estimateFromFinders(image, finders, cancellation, trace, accepts, unverified) else null
        if (verified != null) return verified
        if (tripletExpired == null) additionalGrid()?.let { return it }
        if (unverified == null) return null
        // Blur can explain damaged timing, but must not suppress verified routes or settle a
        // conflict between their proposals. Use it only when no ordinary proposal is available.
        return unverified.select(boundaries.size, accepts, localUnverified ?: partial ?: contourGrid() ?: blurred, trace)
    }

    /**
     * A partial-ring proposal ends the quick import's early routes before the costly symbol-window search.
     * A locally contrast-adjusted proposal from the same routes ranks above it, as in the final selection.
     */
    internal fun probingFallback(localUnverified: InitialGridEstimate?, partial: InitialGridEstimate?): InitialGridEstimate? =
        partial?.let { localUnverified ?: it }

    private class FinderSearch(private val image: LumaImage, private val cancellation: RecoveryCancellation,
        private val trace: GridEstimationTrace?) {
        val inverse by lazy { LumaImage(image.width, image.height, IntArray(image.pixels.size) { 255 - image.pixels[it] }) }
        val normal by lazy { trace.measure("NORMAL_FINDERS") {
            FinderDetector(image, cancellation = cancellation).detect(FINDER_CANDIDATES)
        } }
        val inverted by lazy { trace.measure("INVERTED_FINDERS") {
            FinderDetector(inverse, cancellation = cancellation).detect(FINDER_CANDIDATES)
        } }

        // Defer sharing timing failures until this route is eligible in the full search.
        private val triplet by lazy {
            // A cancelled lazy calculation is retried. Publish offers only when it completes.
            val provisional = UnverifiedGrids()
            val candidates = listOf(normal, inverted)
            trace.measure("THREE_FINDERS") {
                threeFinderEstimate(image, inverse, candidates, cancellation, trace, provisional)
            } to provisional
        }

        fun verifiedTriplet(unverified: UnverifiedGrids? = null): InitialGridEstimate? {
            val (verified, provisional) = triplet
            unverified?.offers?.addAll(provisional.offers)
            return verified
        }

        fun around(estimate: InitialGridEstimate, polarity: FinderPolarity): List<FinderCandidate> =
            trace.measure("NATIVE_LOCAL_FINDERS") {
                cancellation.check()
                val last = (16 + 4 * estimate.version).toDouble()
                val h = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(last, 0.0),
                    PointD(last, last), PointD(0.0, last)), estimate.moduleCenterQuad.asList())
                val detector = FinderDetector(if (polarity == FinderPolarity.NORMAL) image else inverse,
                    cancellation = cancellation)
                // A verified grid supplies bounded search windows, never observed Finder positions.
                // Scan each physical pattern once for the whole group, not once per boundary.
                listOf(PointD(3.0, 3.0), PointD(last - 3, 3.0), PointD(3.0, last - 3)).mapNotNull { module ->
                    val hint = h.map(module.x, module.y)
                    val pitch = (hint.distanceTo(h.map(module.x + 1, module.y)) +
                        hint.distanceTo(h.map(module.x, module.y + 1))) / 2
                    detector.detectNear(hint, maxOf(3.0, 1.5 * pitch))
                }.distinctBy { it.centerX to it.centerY }
            }
    }

    private data class BoundaryFit(val quad: ImageQuad, val pitch: Double, val finders: Map<FinderRole, Int>)
    private data class SymbolEvidence(val version: Int, val polarity: FinderPolarity, val fits: List<BoundaryFit>) {
        fun supports(estimate: InitialGridEstimate): Boolean = estimate.version == version &&
            (estimate.confirmedPolarity == FinderPolarity.UNKNOWN || estimate.confirmedPolarity == polarity) &&
            fits.all { nearby(it, BoundaryFit(estimate.moduleCenterQuad, it.pitch, emptyMap())) }
    }
    private data class NativeAssessment(val estimate: InitialGridEstimate? = null,
        val symbols: List<SymbolEvidence> = emptyList(),
        /** The boundaries overlap almost completely: repeated detections of one symbol. */
        val duplicates: Boolean = false)

    /** Finite corners in a convex, consistently ordered quadrilateral; self-intersecting quads fail. */
    private fun wellFormedBoundary(q: ImageQuad): Boolean {
        val p = q.asList()
        return p.all { it.x.isFinite() && it.y.isFinite() } && p.indices.all { i ->
            val a = p[(i + 1) % 4] - p[i]; val b = p[(i + 2) % 4] - p[(i + 1) % 4]
            a.x * b.y - a.y * b.x > 0
        }
    }

    /**
     * Repeated detections of one symbol overlap almost completely, while separate symbols cannot
     * overlap. Every boundary must be well formed, as for Finder grouping, and every pair must have
     * similar sizes and centroids within a quarter side, so a chain of small shifts cannot join
     * distant detections. Finder and timing checks still decide which boundary, if any, supplies a grid.
     */
    internal fun overlappingDuplicates(boundaries: List<ImageQuad>): Boolean {
        if (boundaries.size < 2 || !boundaries.all(::wellFormedBoundary)) return false
        fun side(q: ImageQuad) = q.asList().let { p -> (0..3).sumOf { p[it].distanceTo(p[(it + 1) % 4]) } / 4 }
        fun center(q: ImageQuad) = q.asList().let { p -> PointD(p.sumOf { it.x } / 4, p.sumOf { it.y } / 4) }
        return boundaries.all { a -> boundaries.all { b ->
            val sa = side(a); val sb = side(b)
            sa.isFinite() && sb.isFinite() && sa > 0 && sb > 0 && maxOf(sa, sb) / minOf(sa, sb) <= 1.25 &&
                center(a).distanceTo(center(b)) <= .25 * minOf(sa, sb)
        } }
    }

    /**
     * Verified grids from repeated detections must describe the same symbol in the same orientation:
     * one version and polarity, and each Finder corner (top-left, top-right, bottom-left) within one
     * module of the same logical corner of every other grid. The bottom-right corner has no Finder and
     * may differ, for example on curved or blurred prints; the selected grid is one of the verified ones.
     */
    internal fun consistentDuplicateGrids(estimates: List<InitialGridEstimate>): Boolean {
        if (estimates.map { it.version }.distinct().size > 1) return false
        if (estimates.map { it.confirmedPolarity }.filter { it != FinderPolarity.UNKNOWN }.distinct().size > 1) return false
        fun pitch(e: InitialGridEstimate) = e.moduleCenterQuad.asList().let { p ->
            (0..3).sumOf { p[it].distanceTo(p[(it + 1) % 4]) } / 4 / (16 + 4 * e.version) }
        return estimates.all { a -> estimates.all { b ->
            val pa = a.moduleCenterQuad.asList(); val pb = b.moduleCenterQuad.asList()
            val tolerance = minOf(pitch(a), pitch(b))
            tolerance.isFinite() && tolerance > 0 && listOf(0, 1, 3).all { pa[it].distanceTo(pb[it]) <= tolerance }
        } }
    }

    private fun nativeEstimate(image: LumaImage, boundaries: List<ImageQuad>, finders: FinderSearch,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?, unverified: UnverifiedGrids? = null,
        blurred: ((InitialGridEstimate) -> Unit)? = null): NativeAssessment {
        if (boundaries.isEmpty()) return NativeAssessment()
        val rejections = arrayOfNulls<GridRejection>(boundaries.size)
        val estimates = trace.measure("NATIVE_BOUNDARIES") {
            boundaries.mapIndexed { index, quad ->
                fromBoundary(image, finders.inverse, quad, cancellation,
                    reject = trace?.let { { r: GridRejection -> rejections[index] = r } },
                    unverified = unverified?.let { p -> { e: InitialGridEstimate, score: Double -> p.offer(e, score) } },
                    blurred = blurred?.let { b -> { e: InitialGridEstimate ->
                        trace?.record("BLURRED_BOUNDARY", "index=$index version=${e.version} timing=${e.unverifiedTimingMismatch} corners=${e.moduleCenterQuad.asList()}")
                        b(e)
                    } })
            }
        }
        val verified = estimates.filterNotNull()
        trace?.record("NATIVE_CANDIDATES", "count=${boundaries.size} verified=${verified.size}")
        if (trace != null) boundaries.forEachIndexed { index, quad ->
            trace.record("NATIVE_CANDIDATE", "index=$index verified=${estimates[index] != null} corners=${quad.asList()}" +
                (rejections[index]?.let { " rejected=${it.describe()}" } ?: ""))
        }
        if (verified.size == estimates.size) {
            mergeNativeEstimates(verified)?.let { return NativeAssessment(it) }
            trace?.record("NATIVE_MERGE", "rejected reason=DISAGREEMENT versions=${verified.map { it.version }}")
        }
        if (boundaries.size < 2) return NativeAssessment()
        var groupingRejection: String? = null
        val symbols = trace.measure("NATIVE_GROUPING") {
            sameSymbolEvidence(boundaries, estimates, finders, cancellation,
                trace?.let { { reason: String -> groupingRejection = reason } })
        }
        trace?.record("NATIVE_GROUPING", "singleSymbol=${symbols.isNotEmpty()} verified=${verified.size} versions=${symbols.map { it.version }.distinct()}" +
            (groupingRejection?.takeIf { symbols.isEmpty() }?.let { " rejected=$it" } ?: ""))
        // Last resort when Finder evidence cannot group them: boundaries that overlap almost completely
        // are repeated detections of one symbol. Verified grids must agree as consistentDuplicateGrids
        // requires; with none, the search continues as for a single boundary.
        if (symbols.isEmpty() && overlappingDuplicates(boundaries)) {
            val consistent = consistentDuplicateGrids(verified)
            trace?.record("NATIVE_DUPLICATES", "count=${boundaries.size} verified=${verified.size} versions=${verified.map { it.version }.distinct()}" +
                if (consistent) "" else " rejected=CONFLICT")
            if (consistent) return NativeAssessment(selectNativeEstimate(verified.distinct()), duplicates = true)
        }
        // An unverified boundary is retained unless independent Finder evidence accounts for it.
        // Candidate multiplicity never adds confidence; select an individually verified grid.
        return NativeAssessment(if (symbols.isNotEmpty()) selectNativeEstimate(verified.distinct()) else null, symbols)
    }

    /** All-pairs proximity prevents a chain of overlapping detections from hiding another symbol. */
    private fun nearby(a: BoundaryFit, b: BoundaryFit): Boolean {
        val pa = a.quad.asList(); val pb = b.quad.asList()
        val tolerance = minOf(a.pitch, b.pitch)
        return tolerance.isFinite() && tolerance > 0 && pa.indices.all { k ->
            val next = (k + 1) % 4
            val ea = pa[next] - pa[k]; val eb = pb[next] - pb[k]
            pa[k].distanceTo(pb[k]) <= tolerance &&
                (ea.x * eb.x + ea.y * eb.y) > .98 * pa[k].distanceTo(pa[next]) * pb[k].distanceTo(pb[next])
        }
    }

    /** Proximity proposes a group; at least two independently observed Finders establish its identity. */
    private fun sameSymbolEvidence(boundaries: List<ImageQuad>, estimates: List<InitialGridEstimate?>,
        search: FinderSearch, cancellation: RecoveryCancellation,
        reject: ((String) -> Unit)? = null): List<SymbolEvidence> {
        if (!boundaries.all(::wellFormedBoundary)) {
            reject?.invoke("GEOMETRY")
            return emptyList()
        }
        val versions = estimates.filterNotNull().map { it.version }.distinct()
        val polarities = estimates.filterNotNull().map { it.confirmedPolarity }.filter { it != FinderPolarity.UNKNOWN }.distinct()
        if (versions.size > 1 || polarities.size > 1) {
            reject?.invoke(if (versions.size > 1) "VERSION_CONFLICT versions=$versions" else "POLARITY_CONFLICT")
            return emptyList()
        }
        // Reject clearly separate detections before running any additional image analysis.
        val reference = boundaries.first().asList()
        val coarsePitch = reference.indices.minOf { reference[it].distanceTo(reference[(it + 1) % 4]) } / 21.0
        if (boundaries.drop(1).any { q -> (0..3).none { r ->
            reference.indices.all { k -> reference[k].distanceTo(q.asList()[(k + r) % 4]) <= coarsePitch }
        } }) {
            reject?.invoke("SEPARATE_DETECTIONS")
            return emptyList()
        }
        val results = mutableListOf<SymbolEvidence>()
        // Diagnostics only: the most observed complete Finders in any polarity.
        var mostFinders = 0
        val anchor = selectNativeEstimate(estimates.filterNotNull().distinct())
        for (polarity in polarities.ifEmpty { listOf(FinderPolarity.NORMAL, FinderPolarity.INVERTED) }) {
            val observed = (if (anchor != null) search.around(anchor, polarity)
                else if (polarity == FinderPolarity.NORMAL) search.normal else search.inverted).filter {
                it.evidence == FinderEvidence.COMPLETE_CROSS && it.score >= THREE_FINDER_MIN_SCORE && it.moduleSize >= 2.0
            }
            mostFinders = maxOf(mostFinders, observed.size)
            if (observed.size < 2) continue
            for (version in versions.ifEmpty { (1..40).toList() }) {
                cancellation.check()
                val n = (17 + 4 * version).toDouble()
                val options = boundaries.mapIndexed { index, boundary -> (0..3).mapNotNull { rotation ->
                    val p = boundary.asList()
                    val h = try { Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(n, 0.0),
                        PointD(n, n), PointD(0.0, n)), List(4) { p[(it + rotation) % 4] }) }
                    catch (_: IllegalArgumentException) { return@mapNotNull null }
                    val q = ImageQuad(h.map(.5, .5), h.map(n - .5, .5), h.map(n - .5, n - .5), h.map(.5, n - .5))
                    // A verified orientation cannot be rotated to manufacture agreement.
                    if (estimates[index]?.moduleCenterQuad?.asList()?.zip(q.asList())?.any { (a, b) -> a.distanceTo(b) > .001 } == true)
                        return@mapNotNull null
                    val centers = listOf(FinderRole.TOP_LEFT to PointD(3.5, 3.5),
                        FinderRole.TOP_RIGHT to PointD(n - 3.5, 3.5), FinderRole.BOTTOM_LEFT to PointD(3.5, n - 3.5))
                    val matched = mutableMapOf<FinderRole, Int>()
                    for ((role, module) in centers) {
                        val center = h.map(module.x, module.y)
                        val pitch = (center.distanceTo(h.map(module.x + 1, module.y)) + center.distanceTo(h.map(module.x, module.y + 1))) / 2
                        val matches = observed.indices.filter { i ->
                            val f = observed[i]
                            f.moduleSize in .75 * pitch..1.33 * pitch && center.distanceTo(PointD(f.centerX, f.centerY)) <= .75 * pitch
                        }
                        if (matches.size == 1) matched[role] = matches.single()
                    }
                    if (matched.size < 2 || matched.values.distinct().size != matched.size) return@mapNotNull null
                    val pitch = q.asList().indices.minOf { k -> q.asList()[k].distanceTo(q.asList()[(k + 1) % 4]) } / (n - 1)
                    BoundaryFit(q, pitch, matched)
                } }
                for (first in options.first()) {
                    val fits = mutableListOf(first)
                    for (choices in options.drop(1)) {
                        val next = choices.firstOrNull { candidate -> nearby(first, candidate) &&
                            first.finders.count { (role, id) -> candidate.finders[role] == id } >= 2 } ?: break
                        fits += next
                    }
                    if (fits.size != boundaries.size) continue
                    if (fits.indices.any { i -> (i + 1 until fits.size).any { j -> !nearby(fits[i], fits[j]) } }) continue
                    if (first.finders.count { (role, id) -> fits.all { it.finders[role] == id } } < 2) continue
                    if (FinderRole.entries.any { role -> fits.mapNotNull { it.finders[role] }.distinct().size > 1 }) continue
                    results += SymbolEvidence(version, polarity, fits)
                }
            }
        }
        if (results.isEmpty()) reject?.invoke(if (mostFinders < 2) "FINDER observedCompleteFinders=$mostFinders required=2"
            else "NO_CONSISTENT_FIT observedCompleteFinders=$mostFinders")
        return results
    }

    /**
     * Estimates in a window derived from the symbol content ([SymbolExtent]) rather than from the crop.
     * The window adds a fixed proportional margin, filled with the surround tone where the crop is
     * tighter, so a tight crop and a crop with a wide clean margin present the same pixels to the
     * estimator. When that finds nothing, the content bounds alone are tried: a symbol whose outer
     * modules are unknown has no edge of its own, and only the content extent can delimit it.
     * Pixels inside the image are copied unchanged; the result is mapped back to source coordinates.
     */
    private fun estimateInSymbolWindow(image: LumaImage,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        accepts: (InitialGridEstimate) -> Boolean, unverified: UnverifiedGrids? = null,
        originalEstimate: () -> InitialGridEstimate?): InitialGridEstimate? {
        cancellation.check()
        val bounds = SymbolExtent.bounds(image) ?: run {
            trace?.record("WINDOW_CHECK", "rejected reason=NO_CONTENT")
            return null
        }
        // A light surround is the usual quiet zone; a dark one may belong to a light-on-dark symbol, and
        // content reaching the image edge leaves either possible.
        val surround = SymbolExtent.surroundTone(image)
        val fills = when {
            surround == null -> listOf(255, 0)
            surround >= SymbolExtent.LIGHT_BORDER -> listOf(255)
            else -> listOf(0, 255)
        }
        val side = maxOf(bounds[2] - bounds[0] + 1, bounds[3] - bounds[1] + 1)
        for (margin in listOf(maxOf(8, (side * SYMBOL_WINDOW_MARGIN).toInt()), 0)) {
            cancellation.check()
            if (margin == 0 && bounds.contentEquals(intArrayOf(0, 0, image.width - 1, image.height - 1))) {
                originalEstimate()?.let { return it }
                continue
            }
            val inside = bounds[0] >= margin && bounds[1] >= margin &&
                bounds[2] + margin < image.width && bounds[3] + margin < image.height
            for (fill in if (inside) fills.take(1) else fills) {
                estimateInWindow(image, bounds, margin, fill, cancellation, trace, unverified)?.let { estimate ->
                    if (accepts(estimate)) {
                        trace?.record("WINDOW_CHECK", "margin=$margin fill=$fill accepted source=${estimate.source} version=${estimate.version}")
                        return estimate
                    }
                    trace?.record("WINDOW_CHECK", "margin=$margin fill=$fill rejected reason=NATIVE_EVIDENCE_MISMATCH version=${estimate.version}")
                }
            }
        }
        return null
    }

    private fun estimateInWindow(image: LumaImage, bounds: IntArray, margin: Int, fill: Int,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?, unverified: UnverifiedGrids? = null): InitialGridEstimate? {
        cancellation.check()
        val left = bounds[0] - margin; val top = bounds[1] - margin
        val width = bounds[2] - bounds[0] + 1 + 2 * margin; val height = bounds[3] - bounds[1] + 1 + 2 * margin
        val pixels = IntArray(width * height) { fill }
        val x0 = maxOf(0, left); val x1 = minOf(image.width, left + width)
        for (y in maxOf(0, top) until minOf(image.height, top + height))
            image.pixels.copyInto(pixels, (y - top) * width + (x0 - left), y * image.width + x0, y * image.width + x1)
        trace?.record("WINDOW_CHECK", "margin=$margin fill=$fill window=${width}x$height START")
        val local = unverified?.let { UnverifiedGrids() }
        val windowed = estimateInImage(LumaImage(width, height, pixels), emptyList(), cancellation, trace,
            unverified = local).also { _ ->
            // Map a window's unverified grid back; the same outside-image rule applies below.
            local?.offers?.forEach { o ->
                val e = o.estimate
                val q = e.moduleCenterQuad.asList().map { PointD(it.x + left, it.y + top) }
                val d = 17 + 4 * e.version
                val pitch = (q[0].distanceTo(q[1]) + q[0].distanceTo(q[3])) / (2.0 * (d - 1))
                if (e.source == InitialGridSource.TWO_FINDER && q.any { !image.inBounds(it.x, it.y) }) return@forEach
                if (q.none { it.x < -1.5 * pitch || it.y < -1.5 * pitch ||
                        it.x > image.width - 1 + 1.5 * pitch || it.y > image.height - 1 + 1.5 * pitch })
                    unverified.offer(e.copy(moduleCenterQuad = ImageQuad(q[0], q[1], q[2], q[3])), o.score)
            }
        } ?: run {
            trace?.record("WINDOW_CHECK", "margin=$margin fill=$fill rejected reason=NO_GRID")
            return null
        }
        fun back(p: PointD) = PointD(p.x + left, p.y + top)
        val quad = windowed.moduleCenterQuad.asList().map(::back)
        val dimension = 17 + 4 * windowed.version
        val pitch = (quad[0].distanceTo(quad[1]) + quad[0].distanceTo(quad[3])) / (2.0 * (dimension - 1))
        // The symbol must come from the original pixels, not from the added uniform border.
        if (quad.any { it.x < -1.5 * pitch || it.y < -1.5 * pitch ||
                it.x > image.width - 1 + 1.5 * pitch || it.y > image.height - 1 + 1.5 * pitch }) {
            trace?.record("WINDOW_CHECK", "margin=$margin fill=$fill rejected reason=OUTSIDE_IMAGE version=${windowed.version}")
            return null
        }
        return windowed.copy(moduleCenterQuad = ImageQuad(quad[0], quad[1], quad[2], quad[3]),
            autoAssignedFinders = windowed.autoAssignedFinders.mapValues { back(it.value) })
    }

    private const val SYMBOL_WINDOW_MARGIN = 0.15

    /** Periodicity and Finder-based fallbacks after external boundaries, if any, did not validate. */
    private fun estimateInImage(image: LumaImage, detectedBoundaries: List<ImageQuad>,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        finders: FinderSearch = FinderSearch(image, cancellation, trace),
        unverified: UnverifiedGrids? = null): InitialGridEstimate? {
        cancellation.check()
        val inverse by lazy { finders.inverse }
        fun periodicity(input: LumaImage, estimate: GridPeriodicityEstimate?) = estimate?.let {
            InitialGridEstimate(it.version, it.moduleCenterQuad, InitialGridSource.PERIODICITY)
        }?.takeUnless { hasUniformPerimeter(input, it) && !PeriodicityStructure.hasTimingSupport(input, it) }
        val normal = trace.measure("NORMAL_PERIODICITY") { GridPeriodicityEstimator.estimate(image, cancellation, trace) }
        val inverted = trace.measure("INVERTED_PERIODICITY") { GridPeriodicityEstimator.estimate(inverse, cancellation, trace) }
        val normalPeriodicity = periodicity(image, normal)
        val invertedPeriodicity = periodicity(inverse, inverted)
        if (trace != null) {
            fun describe(estimate: GridPeriodicityEstimate?, accepted: InitialGridEstimate?) = when {
                estimate == null -> "none"
                accepted == null -> "v${estimate.version}:rejected=UNIFORM_PERIMETER_WITHOUT_TIMING"
                else -> "v${estimate.version}"
            }
            trace.record("PERIODICITY_CHECK", "normal=${describe(normal, normalPeriodicity)} " +
                "inverted=${describe(inverted, invertedPeriodicity)}")
        }
        if (normalPeriodicity != null || invertedPeriodicity != null) {
            val merged = mergePolarityEstimates(normalPeriodicity, invertedPeriodicity)
            if (merged != null || normalPeriodicity == null || invertedPeriodicity == null || detectedBoundaries.size > 1) {
                if (merged == null) trace?.record("PERIODICITY_CHECK", "rejected reason=" +
                    if (normalPeriodicity != null && invertedPeriodicity != null) "POLARITY_DISAGREEMENT" else "MERGE")
                return merged
            }
            // An inverted quiet zone can look like a larger periodic grid. Resolve only with
            // independently verified QR structure; unresolved conflicts still stop the fallback.
            return trace.measure("POLARITY_CHECK") {
                resolvePeriodicityConflict(image, inverse, normalPeriodicity, invertedPeriodicity, cancellation)
                    ?: PeriodicityStructure.resolveQuietZoneAlias(image, inverse,
                        requireNotNull(normal), requireNotNull(inverted), cancellation)
            }.also { if (it == null) trace?.record("PERIODICITY_CHECK", "rejected reason=POLARITY_CONFLICT_UNRESOLVED") }
        }
        if (detectedBoundaries.size > 1) {
            trace?.record("FINDER_FALLBACKS", "skipped reason=MULTIPLE_UNGROUPED_BOUNDARIES count=${detectedBoundaries.size}")
            return null
        }
        return estimateFromFinders(image, finders, cancellation, trace, unverified = unverified)
            ?: if (normal != null && inverted != null) trace.measure("QUIET_ZONE_ALIAS") {
                PeriodicityStructure.resolveQuietZoneAlias(image, inverse, normal, inverted, cancellation)
            } else null
    }

    private fun estimateFromFinders(image: LumaImage, finders: FinderSearch,
        cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        accepts: (InitialGridEstimate) -> Boolean = { true },
        unverified: UnverifiedGrids? = null): InitialGridEstimate? {
        // Detection is shared by grouping and every fallback, including an unsupported periodic grid.
        val normal = finders.normal
        val inverted = finders.inverted
        finders.verifiedTriplet(unverified)?.takeIf(accepts)?.let { return it }
        fun twoFinderTrace(polarity: String) = trace?.let { t -> { detail: String ->
            t.record("TWO_FINDER_CHECK", "polarity=$polarity $detail") } }
        val normalTwo = trace.measure("NORMAL_TWO_FINDERS") {
            TwoFinderGridEstimator.estimate(image, cancellation, normal, twoFinderTrace("NORMAL"), unverified)
        }
        val invertedTwo = trace.measure("INVERTED_TWO_FINDERS") {
            TwoFinderGridEstimator.estimate(finders.inverse, cancellation, inverted, twoFinderTrace("INVERTED"), unverified)
        }
        val merged = mergePolarityEstimates(normalTwo, invertedTwo)
        if (merged == null && normalTwo != null && invertedTwo != null)
            trace?.record("TWO_FINDER_CHECK", "rejected reason=POLARITY_DISAGREEMENT normal=v${normalTwo.version} inverted=v${invertedTwo.version}")
        return merged?.takeIf(accepts)
    }

    private const val FINDER_CANDIDATES = 6
    /**
     * Timing mismatch still offered as an unverified grid. Unrelated grids average 0.5; with the
     * 34 timing modules of version 4 that is a standard deviation near 0.086, so this limit keeps
     * about two deviations from chance. It cannot separate right from wrong grids on its own:
     * selection after repair remains the only proof of a result.
     */
    internal const val UNVERIFIED_TIMING_LIMIT = 0.35
    /**
     * Timing mismatch tolerated for a boundary whose Finders and separators pass when blur explains
     * its fixed patterns. Unrelated grids average 0.5; the blur evidence, not this limit, carries the
     * decision.
     */
    internal const val BLURRED_TIMING_LIMIT = 0.45

    internal class BlurChoice(val version: Int, val quad: ImageQuad, val mismatch: Double, val timingMismatch: Double)

    /**
     * The best Finder-consistent choice of a boundary, if it is unambiguous and blur explains its
     * fixed patterns (Finder, separator and timing; alignment positions are not needed here).
     */
    internal fun blurredBoundaryGrid(image: LumaImage, choices: List<BlurChoice>,
        cancellation: RecoveryCancellation): InitialGridEstimate? {
        val ordered = choices.sortedBy { it.mismatch }
        val first = ordered.firstOrNull() ?: return null
        // The same ambiguity rule as verified and unverified grids.
        if (ordered.getOrNull(1).let { it != null && it.mismatch - first.mismatch < .03 }) return null
        val geometry = try {
            GridGeometry(first.version, FinderRole.TOP_LEFT, first.quad.topLeft.x, first.quad.topLeft.y, 1.0, 0.0,
                first.quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        } catch (_: IllegalArgumentException) { return null }
        val evidence = BlurAwareReadout.blurEvidence(image, geometry, IntArray(0), inverted = false, cancellation) ?: return null
        if (!evidence.indicatesStrongBlur) return null
        return InitialGridEstimate(first.version, first.quad, InitialGridSource.ZXING_CPP,
            unverifiedTimingMismatch = first.timingMismatch)
    }
    /**
     * Mean Finder mismatch and timing mismatch accepted for a verified boundary grid. Unrelated
     * grids average 0.5; repair must still verify the result.
     */
    internal const val STRUCTURE_MISMATCH_LIMIT = 0.25
    /**
     * The same limit for grids proposed by Finder triplets. They test many version and rotation
     * hypotheses, so a looser limit would let a wrong version pass and hide the correct unverified grid.
     */
    internal const val FINDER_TRIPLET_MISMATCH_LIMIT = 0.20
    /**
     * Separator mismatch of the worst Finder accepted for a verified or unverified grid. A wrong
     * version can match the Finders and a short timing pattern by chance on average while its module
     * centers fall on the Finder rings; the white separators then read dark.
     */
    internal const val SEPARATOR_MISMATCH_LIMIT = 0.5

    /**
     * Proposes outer boundaries from three detected Finders, one of which may be only partially
     * observed, for example when a label covers part of its ring. Each proposal must pass the same
     * Finder, separator, timing and ambiguity checks as an external detector boundary; only its own
     * version is tested, and accepted proposals with different versions or corners remain ambiguous.
     */
    private fun threeFinderEstimate(image: LumaImage, inverse: LumaImage,
        detectedByPolarity: List<List<FinderCandidate>>, cancellation: RecoveryCancellation,
        trace: GridEstimationTrace? = null, unverified: UnverifiedGrids? = null): InitialGridEstimate? {
        val estimates = mutableListOf<InitialGridEstimate>()
        for ((polarityIndex, detected) in detectedByPolarity.withIndex()) {
            val finders = detected.filter {
                it.score >= THREE_FINDER_MIN_SCORE && it.moduleSize >= 2.0 &&
                    (it.evidence == FinderEvidence.COMPLETE_CROSS || it.evidence == FinderEvidence.PARTIAL_CORE)
            }
            val tally = trace?.let { GridRejectionTally() }
            var hypotheses = 0
            var accepted = 0
            var cornerFitAccepted = 0
            for (fit in GeometryFitter.threeFinderHypotheses(finders)) {
                cancellation.check()
                hypotheses++
                if (fit.finderIndices.count { finders[it].evidence == FinderEvidence.COMPLETE_CROSS } < 2) {
                    tally?.count("FEWER_THAN_TWO_COMPLETE_FINDERS")
                    continue
                }
                val g = fit.geometry
                val last = g.dimension - .5
                val boundary = try {
                    ImageQuad(g.moduleToImage(-.5, -.5), g.moduleToImage(last, -.5),
                        g.moduleToImage(last, last), g.moduleToImage(-.5, last))
                } catch (_: IllegalArgumentException) {
                    tally?.count("GEOMETRY")
                    continue
                }
                // The affine and corner-fitted boundaries of one hypothesis describe the same grid. Offer only
                // the better of their unverified grids, so that they never compete as an ambiguity.
                var hypothesisOffer: Pair<InitialGridEstimate, Double>? = null
                fun check(candidate: ImageQuad, record: Boolean) = fromBoundary(image, inverse, candidate, cancellation,
                    g.version..g.version, FINDER_TRIPLET_MISMATCH_LIMIT,
                    tally?.takeIf { record }?.let { t -> { r: GridRejection -> t.add(if ("version=" in r.detail) r
                        else r.copy(detail = "version=${g.version} ${r.detail}".trimEnd())) } },
                    unverified?.let { { e: InitialGridEstimate, score: Double ->
                        if (hypothesisOffer.let { it == null || score < it.second }) hypothesisOffer = e to score } })
                // Strong perspective defeats the affine boundary; retry with a boundary fitted to the measured
                // Finder corners. It must pass the same checks, and its rejections are not tallied twice.
                val found = check(boundary, true) ?: FinderCornerFit.boundary(if (polarityIndex == 0) image else inverse, g)
                    ?.let { fitted -> check(fitted, false)?.also { cornerFitAccepted++ } }
                hypothesisOffer?.let { (e, score) -> unverified?.offer(e.copy(source = InitialGridSource.THREE_FINDER,
                    backend = GridDetectionBackend.INTERNAL), score) }
                found?.let { estimates += it.copy(source = InitialGridSource.THREE_FINDER, backend = GridDetectionBackend.INTERNAL); accepted++ }
            }
            if (trace != null) trace.record("THREE_FINDER_CHECK",
                "polarity=${if (polarityIndex == 0) "NORMAL" else "INVERTED"} detected=${detected.size} usable=${finders.size} " +
                    "complete=${finders.count { it.evidence == FinderEvidence.COMPLETE_CROSS }} hypotheses=$hypotheses " +
                    "accepted=$accepted cornerFit=$cornerFitAccepted rejected=${requireNotNull(tally).summary()}" +
                    (tally.closest?.let { " closest=${it.describe()}" } ?: ""))
        }
        return mergeNativeEstimates(estimates).also {
            if (it == null && estimates.isNotEmpty()) trace?.record("THREE_FINDER_CHECK",
                "rejected reason=DISAGREEMENT accepted=${estimates.size} versions=${estimates.map { e -> e.version }.distinct()}")
        }
    }

    /** Detector score below which a Finder-like pattern cannot anchor a three-Finder proposal. */
    private const val THREE_FINDER_MIN_SCORE = .8

    /**
     * Flags a potentially uniform surround or insufficient perimeter evidence. Damaged symbols can
     * also meet this condition, so independent timing support is checked before rejecting a grid.
     */
    internal fun hasUniformPerimeter(image: LumaImage, estimate: InitialGridEstimate): Boolean {
        val n = 17 + 4 * estimate.version
        val last = (n - 1).toDouble()
        val map = runCatching {
            Homography.fromCorrespondences(
                listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)),
                estimate.moduleCenterQuad.asList())
        }.getOrNull() ?: return true
        var dark = 0
        var light = 0
        var total = 0
        for (i in 0 until n - 1) for ((x, y) in listOf(i to 0, n - 1 to i, n - 1 - i to n - 1, 0 to n - 1 - i)) {
            total++
            val p = map.map(x.toDouble(), y.toDouble())
            val xi = kotlin.math.floor(p.x).toInt(); val yi = kotlin.math.floor(p.y).toInt()
            if (xi !in 0 until image.width || yi !in 0 until image.height) continue
            if (image.luma(xi, yi) <= image.threshold) dark++ else light++
        }
        val known = dark + light
        return known * 2 < total || minOf(dark, light) < maxOf(3.0, known * UNIFORM_PERIMETER_FRACTION)
    }

    /** Minimum minority-color fraction before independent structural support is required. */
    private const val UNIFORM_PERIMETER_FRACTION = 0.02

    /** Preserve periodicity geometry and role assignment; this only adjudicates conflicting grids. */
    internal fun resolvePeriodicityConflict(image: LumaImage, inverse: LumaImage,
        normal: InitialGridEstimate, inverted: InitialGridEstimate,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE): InitialGridEstimate? {
        fun supported(input: LumaImage, estimate: InitialGridEstimate): Boolean {
            cancellation.check()
            val last = (16 + 4 * estimate.version).toDouble()
            return try {
                val h = Homography.fromCorrespondences(
                    listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)),
                    estimate.moduleCenterQuad.asList())
                val boundary = ImageQuad(h.map(-.5, -.5), h.map(last + .5, -.5),
                    h.map(last + .5, last + .5), h.map(-.5, last + .5))
                // Reuse the boundary verifier's strict three-Finder, separator, timing and
                // centering checks. Test only the proposed version, not a new version search.
                fromNormalizedBoundary(input, boundary, cancellation, estimate.version..estimate.version)
                    ?.autoAssignedFinders?.size == 3
            } catch (_: IllegalArgumentException) {
                false
            }
        }
        val normalSupported = supported(image, normal)
        val invertedSupported = supported(inverse, inverted)
        return when {
            normalSupported == invertedSupported -> null
            normalSupported -> normal
            else -> inverted
        }
    }

    /** Both inputs use source-image coordinates; only image-verified roles establish polarity. */
    internal fun mergePolarityEstimates(normal: InitialGridEstimate?, inverted: InitialGridEstimate?): InitialGridEstimate? {
        fun confirmed(estimate: InitialGridEstimate?, polarity: FinderPolarity) = estimate?.copy(
            confirmedPolarity = if (estimate.autoAssignedFinders.isEmpty()) FinderPolarity.UNKNOWN else polarity,
        )
        // Reuse the native gate: same version/orientation, corners within 0.25 module,
        // no conflicting confirmed polarities, and no averaging of verified candidates.
        return mergeNativeEstimates(listOfNotNull(confirmed(normal, FinderPolarity.NORMAL),
            confirmed(inverted, FinderPolarity.INVERTED)))
    }

    /** One group only; distinct or unverified symbols retain the existing manual fallback. */
    internal fun mergeNativeEstimates(estimates: List<InitialGridEstimate>): InitialGridEstimate? {
        if (estimates.isEmpty()) return null
        // Complete-link agreement prevents a chain of small shifts from merging distant grids.
        for (i in estimates.indices) for (j in i + 1 until estimates.size) {
            val a = estimates[i]; val b = estimates[j]
            if (a.version != b.version) return null
            if (a.confirmedPolarity != FinderPolarity.UNKNOWN && b.confirmedPolarity != FinderPolarity.UNKNOWN &&
                a.confirmedPolarity != b.confirmedPolarity) return null
            val pa = a.moduleCenterQuad.asList(); val pb = b.moduleCenterQuad.asList()
            val intervals = (16 + 4 * a.version).toDouble()
            for (k in 0..3) {
                // Already in logical order: never rotate corners just to make them match.
                val pitch = minOf(pa[k].distanceTo(pa[(k + 1) % 4]), pa[k].distanceTo(pa[(k + 3) % 4]),
                    pb[k].distanceTo(pb[(k + 1) % 4]), pb[k].distanceTo(pb[(k + 3) % 4])) / intervals
                if (!pitch.isFinite() || pitch <= 0 || pa[k].distanceTo(pb[k]) > .25 * pitch) return null
            }
        }
        return selectNativeEstimate(estimates)
    }

    private fun selectNativeEstimate(estimates: List<InitialGridEstimate>): InitialGridEstimate? {
        // Keep an individually verified candidate, never an untested average. Prefer a
        // candidate that passed the stricter role gate, then the medoid with stable tie-breaking.
        fun distanceSum(e: InitialGridEstimate): Double = estimates.sumOf { other ->
            e.moduleCenterQuad.asList().zip(other.moduleCenterQuad.asList()).sumOf { (a, b) -> a.distanceTo(b) }
        }
        return estimates.minWithOrNull(compareBy<InitialGridEstimate> { it.autoAssignedFinders.isEmpty() }
            .thenBy { distanceSum(it) }
            .thenBy { it.moduleCenterQuad.topLeft.x }.thenBy { it.moduleCenterQuad.topLeft.y }
            .thenBy { it.moduleCenterQuad.topRight.x }.thenBy { it.moduleCenterQuad.topRight.y }
            .thenBy { it.moduleCenterQuad.bottomRight.x }.thenBy { it.moduleCenterQuad.bottomRight.y }
            .thenBy { it.moduleCenterQuad.bottomLeft.x }.thenBy { it.moduleCenterQuad.bottomLeft.y })
    }

    /** Validates a platform detector's outer boundary and returns the editor's outer module centers. */
    fun fromBoundary(image: LumaImage, boundary: ImageQuad,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        unverified: ((InitialGridEstimate, Double) -> Unit)? = null): InitialGridEstimate? {
        cancellation.check()
        val inverse = IntArray(image.pixels.size) {
            if (it % image.width == 0) cancellation.check()
            255 - image.pixels[it]
        }
        return fromBoundary(image, LumaImage(image.width, image.height, inverse), boundary, cancellation, unverified = unverified)
    }

    private fun fromBoundary(image: LumaImage, inverse: LumaImage, boundary: ImageQuad,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE, versions: IntRange = 1..40,
        structureLimit: Double = STRUCTURE_MISMATCH_LIMIT,
        reject: ((GridRejection) -> Unit)? = null,
        unverified: ((InitialGridEstimate, Double) -> Unit)? = null,
        blurred: ((InitialGridEstimate) -> Unit)? = null): InitialGridEstimate? {
        var normalBlurred: InitialGridEstimate? = null
        var invertedBlurred: InitialGridEstimate? = null
        var normalUnverified: Pair<InitialGridEstimate, Double>? = null
        var invertedUnverified: Pair<InitialGridEstimate, Double>? = null
        var normalRejection: GridRejection? = null
        var invertedRejection: GridRejection? = null
        // The inverted image is 255 - luma, so its histogram is this one reversed.
        val histogram by lazy { image.histogramInside(boundary) }
        val normal = fromNormalizedBoundary(image, boundary, cancellation, versions,
            reject?.let { { r: GridRejection -> normalRejection = r } },
            unverified?.let { { e: InitialGridEstimate, score: Double -> normalUnverified = e to score } }, structureLimit,
            threshold = { histogram?.let(image::thresholdOf) }, blurred = blurred?.let { { e: InitialGridEstimate -> normalBlurred = e } })
        val inverted = fromNormalizedBoundary(inverse, boundary, cancellation, versions,
            reject?.let { { r: GridRejection -> invertedRejection = r } },
            unverified?.let { { e: InitialGridEstimate, score: Double -> invertedUnverified = e to score } }, structureLimit,
            threshold = { histogram?.let(image::invertedThresholdOf) }, blurred = blurred?.let { { e: InitialGridEstimate -> invertedBlurred = e } })
        // A unverified grid needs one unambiguous polarity and no verified grid for this boundary.
        if (unverified != null && normal == null && inverted == null) {
            val n = normalUnverified; val i = invertedUnverified
            if ((n == null) != (i == null)) (n ?: i)?.let { (e, score) -> unverified(e, score) }
        }
        // A blurred grid, like an unverified one, needs one unambiguous polarity.
        if (blurred != null && normal == null && inverted == null && (normalBlurred == null) != (invertedBlurred == null))
            (normalBlurred ?: invertedBlurred)?.let(blurred)
        // Conflicting polarity evidence must not silently select an orientation.
        if (normal != null && inverted != null) {
            reject?.invoke(GridRejection("POLARITY_CONFLICT",
                "normal=v${normal.version} inverted=v${inverted.version}", 0.0))
            return null
        }
        if (normal == null && inverted == null && reject != null) {
            val n = requireNotNull(normalRejection); val i = requireNotNull(invertedRejection)
            val (closer, other, label) = if (i.closeness < n.closeness) Triple(i, n, "NORMAL") else Triple(n, i, "INVERTED")
            reject(closer.copy(detail = listOf(if (closer === i) "polarity=INVERTED" else "polarity=NORMAL",
                closer.detail, "other=$label:${other.reason}").filter { it.isNotEmpty() }.joinToString(" ")))
        }
        val result = normal ?: inverted ?: return null
        return result.copy(confirmedPolarity = if (result.autoAssignedFinders.isEmpty()) FinderPolarity.UNKNOWN
            else if (normal != null) FinderPolarity.NORMAL else FinderPolarity.INVERTED)
    }

    /**
     * [reject] receives the reason when no grid is returned: invalid geometry, no usable threshold,
     * modules too small, extreme module centers outside the image, the structural Finder/timing gate
     * (for the alternative nearest to passing), or an ambiguous version or orientation.
     */
    private fun fromNormalizedBoundary(image: LumaImage, boundary: ImageQuad,
        cancellation: RecoveryCancellation, versions: IntRange = 1..40,
        reject: ((GridRejection) -> Unit)? = null,
        unverified: ((InitialGridEstimate, Double) -> Unit)? = null,
        structureLimit: Double = STRUCTURE_MISMATCH_LIMIT,
        threshold: () -> Int? = { image.thresholdInside(boundary) },
        blurred: ((InitialGridEstimate) -> Unit)? = null): InitialGridEstimate? {
        cancellation.check()
        val points = boundary.asList()
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) {
            reject?.invoke(GridRejection("GEOMETRY", "nonFinite"))
            return null
        }
        for (i in 0..3) {
            val a = points[(i + 1) % 4] - points[i]
            val b = points[(i + 2) % 4] - points[(i + 1) % 4]
            val cross = a.x * b.y - a.y * b.x
            if (!cross.isFinite() || cross <= 0.0) {
                reject?.invoke(GridRejection("GEOMETRY", "notConvex"))
                return null
            }
        }
        // The threshold is needed only once a version and rotation keeps its extreme centers inside the image.
        var thresholdValue: Int? = null
        var thresholdReady = false
        data class Choice(val version: Int, val rotation: Int, val quad: ImageQuad, val mismatch: Double,
            val worstFinderMismatch: Double, val timingMismatch: Double, val separatorMismatch: Double)
        val allScores = mutableListOf<Double>()
        val choices = mutableListOf<Choice>()
        // Diagnostics only: why candidate versions/orientations did not reach the choice list.
        var smallVersions = 0
        var outsideCenters = 0
        var gated: Choice? = null
        val timingOnly = mutableListOf<Choice>()
        val blurTimingOnly = mutableListOf<Choice>()
        for (version in versions) {
            cancellation.check()
            val n = 17 + 4 * version
            if ((0..3).any { points[it].distanceTo(points[(it + 1) % 4]) / n < .75 }) {
                smallVersions++
                continue
            }
            for (rotation in 0..3) {
                try {
                    val h = Homography.fromCorrespondences(
                        listOf(PointD(0.0, 0.0), PointD(n.toDouble(), 0.0),
                            PointD(n.toDouble(), n.toDouble()), PointD(0.0, n.toDouble())),
                        List(4) { points[(it + rotation) % 4] },
                    )
                    // Outer edges may be cropped, but the convex grid's extreme centers must be visible.
                    val centers = listOf(h.map(.5, .5), h.map(n - .5, .5),
                        h.map(n - .5, n - .5), h.map(.5, n - .5))
                    if (centers.any { !it.x.isFinite() || !it.y.isFinite() || !image.inBounds(it.x, it.y) }) {
                        outsideCenters++
                        continue
                    }
                    if (!thresholdReady) { thresholdValue = threshold(); thresholdReady = true }
                    val threshold = thresholdValue ?: run {
                        reject?.invoke(GridRejection("THRESHOLD"))
                        return null
                    }
                    fun mismatch(x: Int, y: Int, black: Boolean): Double {
                        val p = h.map(x + .5, y + .5)
                        val value = image.sampleMean(p.x, p.y, 0.0) ?: return 1.0
                        return if ((value <= threshold) == black) 0.0 else 1.0
                    }
                    var finderMismatch = 0.0
                    var worstFinderMismatch = 0.0
                    var separatorMismatch = 0.0
                    for ((sx, sy) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                        var localMismatch = 0.0
                        for (y in 0..6) for (x in 0..6) {
                            localMismatch += mismatch(sx + x, sy + y,
                                x == 0 || y == 0 || x == 6 || y == 6 || (x in 2..4 && y in 2..4))
                        }
                        finderMismatch += localMismatch
                        worstFinderMismatch = maxOf(worstFinderMismatch, localMismatch / 49)
                        val separatorX = if (sx == 0) 7 else -1
                        val separatorY = if (sy == 0) 7 else -1
                        var whiteMismatch = 0.0
                        for (i in 0..6) {
                            whiteMismatch += mismatch(sx + separatorX, sy + i, false)
                            whiteMismatch += mismatch(sx + i, sy + separatorY, false)
                        }
                        whiteMismatch += mismatch(sx + separatorX, sy + separatorY, false)
                        separatorMismatch = maxOf(separatorMismatch, whiteMismatch / 15)
                    }
                    finderMismatch /= 147
                    var timingMismatch = 0.0
                    for (i in 8..n - 9) {
                        timingMismatch += mismatch(i, 6, i % 2 == 0) + mismatch(6, i, i % 2 == 0)
                    }
                    timingMismatch /= 2 * (n - 16)
                    val score = .55 * finderMismatch + .45 * timingMismatch
                    allScores += score // Include rejected alternatives when measuring the assignment margin.
                    // Conservative structural gate; agreement is a heuristic, not a probability.
                    if (finderMismatch > structureLimit || timingMismatch > structureLimit ||
                        separatorMismatch > SEPARATOR_MISMATCH_LIMIT) {
                        if (unverified != null && finderMismatch <= structureLimit && timingMismatch <= UNVERIFIED_TIMING_LIMIT &&
                            separatorMismatch <= SEPARATOR_MISMATCH_LIMIT)
                            timingOnly += Choice(version, rotation, ImageQuad(centers[0], centers[1], centers[2], centers[3]),
                                score, worstFinderMismatch, timingMismatch, separatorMismatch)
                        if (blurred != null && finderMismatch <= structureLimit && timingMismatch <= BLURRED_TIMING_LIMIT &&
                            separatorMismatch <= SEPARATOR_MISMATCH_LIMIT)
                            blurTimingOnly += Choice(version, rotation, ImageQuad(centers[0], centers[1], centers[2], centers[3]),
                                score, worstFinderMismatch, timingMismatch, separatorMismatch)
                        if (reject != null && gated.let { it == null || score < it.mismatch })
                            gated = Choice(version, rotation, ImageQuad(centers[0], centers[1], centers[2], centers[3]),
                                score, finderMismatch, timingMismatch, separatorMismatch)
                        continue
                    }
                    choices += Choice(version, rotation, ImageQuad(centers[0], centers[1], centers[2], centers[3]),
                        score, worstFinderMismatch, timingMismatch, separatorMismatch)
                } catch (_: IllegalArgumentException) {
                    // Degenerate/projectively invalid boundaries must not break image import.
                }
            }
        }
        val ordered = choices.sortedBy { it.mismatch }
        val best = ordered.firstOrNull() ?: run {
            if (blurred != null) blurredBoundaryGrid(image, blurTimingOnly.map { BlurChoice(it.version, it.quad, it.mismatch, it.timingMismatch) },
                cancellation)?.let(blurred)
            if (unverified != null) {
                val candidates = timingOnly.sortedBy { it.mismatch }
                val first = candidates.firstOrNull()
                // The same ambiguity rule as verified grids; no Finder roles are assigned.
                if (first != null && candidates.getOrNull(1).let { it == null || it.mismatch - first.mismatch >= .03 })
                    unverified(InitialGridEstimate(first.version, first.quad, InitialGridSource.ZXING_CPP,
                        unverifiedTimingMismatch = first.timingMismatch), first.mismatch)
            }
            if (reject != null) {
                val g = gated
                reject(when {
                    // Here worstFinderMismatch holds the mean Finder mismatch tested by the gate.
                    g != null -> GridRejection(when {
                        g.worstFinderMismatch > structureLimit && g.timingMismatch > structureLimit -> "FINDER_AND_TIMING"
                        g.worstFinderMismatch > structureLimit -> "FINDER"
                        g.timingMismatch > structureLimit -> "TIMING"
                        else -> "SEPARATOR"
                    }, "version=${g.version} rotation=${g.rotation} finder=${diagnosticNumber(g.worstFinderMismatch)} " +
                        "timing=${diagnosticNumber(g.timingMismatch)} separator=${diagnosticNumber(g.separatorMismatch)} " +
                        "limit=$structureLimit", g.mismatch)
                    outsideCenters > 0 -> GridRejection("OUTSIDE_IMAGE", "versionsTested=${versions.count() - smallVersions}")
                    smallVersions > 0 -> GridRejection("MODULE_TOO_SMALL", "versions=${versions.first}..${versions.last}")
                    else -> GridRejection("GEOMETRY", "projection")
                })
            }
            return null
        }
        // Ambiguous version or orientation remains a manual/periodicity task.
        ordered.drop(1).firstOrNull { it.mismatch - best.mismatch < .03 }?.let { runnerUp ->
            reject?.invoke(GridRejection(if (runnerUp.version != best.version) "AMBIGUOUS_VERSION" else "AMBIGUOUS_ORIENTATION",
                "best=v${best.version}/r${best.rotation} runnerUp=v${runnerUp.version}/r${runnerUp.rotation} " +
                    "gap=${diagnosticNumber(runnerUp.mismatch - best.mismatch)} limit=0.03", 0.0))
            return null
        }
        // Auto-assignment is stricter than merely proposing a grid. Every Finder and its
        // separator must agree independently, with enough resolution and a clear runner-up gap.
        val n = 17 + 4 * best.version
        val assignmentMargin = allScores.sorted().getOrNull(1)?.minus(best.mismatch) ?: 1.0
        val assign = best.worstFinderMismatch <= 2.0 / 49 && best.timingMismatch <= .05 &&
            best.separatorMismatch <= 1.0 / 15 && assignmentMargin >= .08 &&
            (0..3).all { points[it].distanceTo(points[(it + 1) % 4]) / n >= 2.0 }
        // A choice exists only after the threshold was computed.
        val threshold = requireNotNull(thresholdValue)
        var finders: Map<FinderRole, PointD> = emptyMap()
        if (assign) {
            val h = Homography.fromCorrespondences(
                listOf(PointD(.5, .5), PointD(n - .5, .5), PointD(n - .5, n - .5), PointD(.5, n - .5)),
                best.quad.asList(),
            )
            // Verify several points within each module, not just centers. A slightly displaced
            // quad can match centers yet place a Finder too far away for an automatic constraint.
            val wellCentered = listOf(0 to 0, n - 7 to 0, 0 to n - 7).all { (sx, sy) ->
                listOf(-.25 to 0.0, .25 to 0.0, 0.0 to -.25, 0.0 to .25).all { (dx, dy) ->
                    var errors = 0
                    for (y in 0..6) for (x in 0..6) {
                        val p = h.map(sx + x + .5 + dx, sy + y + .5 + dy)
                        val value = image.sampleMean(p.x, p.y, 0.0)
                        val black = x == 0 || y == 0 || x == 6 || y == 6 || (x in 2..4 && y in 2..4)
                        if (value == null || (value <= threshold) != black) errors++
                    }
                    errors <= 2
                }
            }
            if (wellCentered) finders = mapOf(FinderRole.TOP_LEFT to h.map(3.5, 3.5),
                FinderRole.TOP_RIGHT to h.map(n - 3.5, 3.5),
                FinderRole.BOTTOM_LEFT to h.map(3.5, n - 3.5))
        }
        return InitialGridEstimate(best.version, best.quad, InitialGridSource.ZXING_CPP, finders)
    }
}
