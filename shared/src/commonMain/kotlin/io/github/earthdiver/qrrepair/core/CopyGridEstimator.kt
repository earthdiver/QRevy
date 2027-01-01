package io.github.earthdiver.qrrepair.core

/** Maps pixel centers of a reduced copy to the image it was averaged from. */
class ReducedCopyMap(image: LumaImage, copy: LumaImage) {
    private val sx = image.width.toDouble() / copy.width
    private val sy = image.height.toDouble() / copy.height
    fun point(p: PointD) = PointD((p.x + .5) * sx - .5, (p.y + .5) * sy - .5)
    fun quad(q: ImageQuad) = ImageQuad(point(q.topLeft), point(q.topRight), point(q.bottomRight), point(q.bottomLeft))
    /** The reverse of [quad]. */
    fun copyQuad(q: ImageQuad) = q.asList().map { PointD((it.x + .5) / sx - .5, (it.y + .5) / sy - .5) }.let { ImageQuad(it[0], it[1], it[2], it[3]) }
    fun grid(g: InitialGridEstimate) = g.copy(moduleCenterQuad = quad(g.moduleCenterQuad),
        autoAssignedFinders = g.autoAssignedFinders.mapValues { point(it.value) }, curvedGrid = g.curvedGrid?.let(::geometry))
    fun geometry(g: GridGeometry): GridGeometry {
        val center = point(PointD(g.finderCenterX, g.finderCenterY))
        return g.copy(finderCenterX = center.x, finderCenterY = center.y, modulePitch = g.modulePitch * (sx + sy) / 2,
            imageQuad = g.imageQuad?.let(::quad),
            warp = g.warp?.let { w -> ThinPlateWarp(w.landmarks.map { l ->
                l.copy(displacement = PointD(l.displacement.x * sx, l.displacement.y * sy)) }) })
    }
}

/**
 * Grids of the copies on which quick repair searches again. Detailed repair looks there itself, so that it
 * does not depend on quick repair. [detect] finds boundaries on a copy.
 *
 * A copy can lose a symbol that was detected on the image itself. Its grid counts only when it contains all
 * boundaries of the image; otherwise the choice between several symbols would depend on what the copy lost.
 */
object CopyGridEstimator {
    /**
     * The grid of [corrected], the locally contrast-corrected copy of the image that [steps] belongs to and on
     * which [boundaries] were detected.
     */
    fun contrast(corrected: LumaImage, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation, trace: GridEstimationTrace?, steps: GridEstimationSteps,
        detect: (LumaImage, RecoveryCancellation) -> GridBoundaries): InitialGridEstimate? {
        val own = steps.ofCopy(GridImageCopy.LOCAL_CONTRAST)
        // The estimate of the image itself may already have looked for boundaries on the same corrected pixels.
        val detected = steps.once(GridEstimationStep.ADJUSTED_BOUNDARIES, cancellation, false, trace) { detect(corrected, cancellation) }
        cancellation.check()
        // Multiple corrected detections require the shared single-symbol grouping gate.
        // Never accept a periodicity fallback over ungrouped corrected boundaries.
        val order = if (detected.boundaries.size <= 1) GridSearchOrder.OUTLINES_LAST else GridSearchOrder.CROP
        val grid = InitialGridEstimator.estimate(corrected, detected.boundaries, cancellation, trace, order, steps = own) ?: return null
        if (detected.boundaries.size > 1 && grid.source != InitialGridSource.ZXING_CPP) return null
        if (!containsAll(grid.moduleCenterQuad, boundaries, trace)) return null
        return grid.copy(preprocessing = GridPreprocessing.LOCAL_CONTRAST,
            backend = if (grid.source == InitialGridSource.ZXING_CPP) detected.backend else grid.backend)
    }

    /** Whether [grid], in coordinates of the image itself, leaves none of its [boundaries] to another symbol. */
    fun containsAll(grid: ImageQuad, boundaries: List<ImageQuad>, trace: GridEstimationTrace?): Boolean =
        ContourGridSearch.encloses(grid, boundaries).also { if (!it) trace?.record("COPY_GRID", "rejected=IMAGE_BOUNDARY_ELSEWHERE") }

    /**
     * The grid [found] on [image] with the detected [boundaries] or, when nothing or only a cell period was found there, one of the copies. A cell
     * period is not compared with the Finders, so any other method takes precedence over it.
     */
    fun estimate(found: InitialGridEstimate?, image: LumaImage, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        steps: GridEstimationSteps, detect: (LumaImage, RecoveryCancellation) -> GridBoundaries): InitialGridEstimate? {
        if (found != null && found.source != InitialGridSource.PERIODICITY) return found
        val periods = ArrayList<InitialGridEstimate>()
        for (grid in copies(image, boundaries, cancellation, trace, steps, detect)) {
            if (grid.source != InitialGridSource.PERIODICITY) return grid
            periods += grid
        }
        return found ?: periods.firstOrNull()
    }

    /** The grids of the contrast-corrected and then of the half-size copy, in coordinates of [image]. */
    private fun copies(image: LumaImage, boundaries: List<ImageQuad>, cancellation: RecoveryCancellation, trace: GridEstimationTrace?,
        steps: GridEstimationSteps, detect: (LumaImage, RecoveryCancellation) -> GridBoundaries): Sequence<InitialGridEstimate> = sequence {
        if (LocalGridSearch.supports(image)) {
            val grid = contrast(LocalGridSearch.normalize(image, false, cancellation), boundaries, cancellation, trace, steps, detect)
            trace?.record("CONTRAST_COPY", "source=${grid?.source} version=${grid?.version}")
            if (grid != null) yield(grid)
        }
        cancellation.check()
        if (!EnhancedReadingCopies.supportsHalfSize(image)) return@sequence
        val copy = EnhancedReadingCopies.halfSize(image, cancellation)
        val own = steps.ofCopy(GridImageCopy.HALF_SIZE)
        val detected = own.once(GridEstimationStep.BOUNDARIES, cancellation) { detect(copy, cancellation) }
        val grid = InitialGridEstimator.estimate(copy, detected.boundaries, cancellation, trace, GridSearchOrder.OUTLINES_FIRST,
            steps = own, detectNormalized = detect)
        trace?.record("HALF_SIZE_COPY", "source=${grid?.source} version=${grid?.version}")
        if (grid == null) return@sequence
        val mapped = ReducedCopyMap(image, copy).grid(if (grid.source == InitialGridSource.ZXING_CPP) grid.copy(backend = detected.backend) else grid)
        if (containsAll(mapped.moduleCenterQuad, boundaries, trace)) yield(mapped)
    }
}
