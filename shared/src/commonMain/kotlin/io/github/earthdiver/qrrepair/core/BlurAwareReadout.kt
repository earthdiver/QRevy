package io.github.earthdiver.qrrepair.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Uniform blur shape, with sizes in modules. A motion blur also has a small Gaussian component. */
data class BlurShape(val kind: Kind, val size: Double, val angleDegrees: Double = 0.0) {
    enum class Kind { GAUSSIAN, MOTION }

    init {
        require(size.isFinite() && size > 0.0)
        require(angleDegrees.isFinite())
    }

    override fun toString(): String = if (kind == Kind.GAUSSIAN) "gaussian(sigma=${fmt(size)})"
        else "motion(length=${fmt(size)},angle=${fmt(angleDegrees)})"

    private fun fmt(v: Double) = ((v * 100).roundToInt() / 100.0).toString()
}

/** Modules read at one unknown band around the midpoint of calibrated darkness. */
class BlurAwareReading(val band: Double, val matrix: QrMatrix)

class BlurAwareReadoutResult(
    /** Grid after refinement against the re-blurred estimate. Its quad is projective. */
    val geometry: GridGeometry,
    val blur: BlurShape,
    /** Calibrated darkness per module, row-major: 0 is the light level of fixed cells and 1 the dark level. */
    val darkness: DoubleArray,
    /** Mean squared error of calibrated darkness on fixed function-pattern cells. */
    val knownCellError: Double,
    /** Pixels per module after downsampling. */
    val workingPitch: Double,
    val readings: List<BlurAwareReading>,
) {
    /** The same reading for the transposed grid: module (x, y) becomes (y, x). */
    fun transposed(): BlurAwareReadoutResult {
        val d = geometry.dimension
        val quad = geometry.moduleCenterQuad().transposed()
        val flipped = GridGeometry(geometry.version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
            geometry.modulePitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        return BlurAwareReadoutResult(flipped, blur, DoubleArray(d * d) { darkness[(it % d) * d + it / d] },
            knownCellError, workingPitch, readings.map { reading ->
                BlurAwareReading(reading.band, QrMatrix(d).also { m ->
                    for (y in 0 until d) for (x in 0 until d) {
                        val cell = reading.matrix[y, x]
                        m.set(x, y, cell.value, cell.confidence, cell.source)
                    }
                })
            })
    }
}

/**
 * Model-based module reading for uniformly blurred photographs.
 *
 * Near the symbol, the image is modeled as an illumination plane plus a blurred map of module
 * darkness sampled through the grid, with a light margin around the symbol. A uniform Gaussian or
 * motion blur is selected by how well it reproduces the fixed finder, separator, timing and
 * alignment footprints (the dark module is excluded to keep them symmetric under transposition). Module darkness is then solved by damped least squares. The grid corners
 * and the blur are refined against the re-blurred binary estimate, and the darkness is solved again.
 * Spatially varying blur (rotation or approach during exposure), defocus disks, curved surfaces and
 * occlusions are outside this model.
 *
 * The model-based inversion and the alternating refinement are independently implemented after
 * Zeng et al., "Decoding Motion-Blurred QR Codes: Motion-Parameter Error Tolerance and Model-Based
 * Recovery", arXiv:2610.34788. Readings are image estimates, not confirmed observations.
 */
object BlurAwareReadout {
    /** Unknown bands around darkness 0.5. Automatic use requires agreement between bands. */
    val DEFAULT_BANDS = listOf(0.15, 0.25, 0.35)

    private const val TARGET_PITCH = 6.0
    private const val SELECTION_PITCH = 3.0
    private const val MIN_PITCH = 2.5
    private const val MAX_WORKING_PIXELS = 160_000
    private const val MARGIN = 2
    private const val SUPERSAMPLING = 3
    private const val DAMPING = 0.03
    private const val SOLVE_ITERATIONS = 40
    private const val WARM_SOLVE_ITERATIONS = 40
    private const val REFINEMENT_ROUNDS = 2
    private const val PREVIEW_ITERATIONS = 20

    fun read(
        image: LumaImage,
        geometry: GridGeometry,
        alignmentCenters: IntArray,
        inverted: Boolean,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
        bands: List<Double> = DEFAULT_BANDS,
        /** Receives the elapsed time of each stage, for diagnostics. */
        onStage: ((stage: String, elapsedMillis: Long) -> Unit)? = null,
        clockMillis: () -> Long = { 0L },
    ): BlurAwareReadoutResult? {
        require(bands.all { it in 0.0..0.49 })
        cancellation.check()
        var mark = clockMillis()
        fun stage(name: String) { val now = clockMillis(); onStage?.invoke(name, now - mark); mark = now }
        val quad = projectiveQuad(geometry)
        val coarse = Problem.create(image, quad, geometry.version, alignmentCenters, inverted, SELECTION_PITCH, cancellation)
            ?: return null
        val coarseBlur = coarse.selectBlur(coarse.localCorners(quad), coarse.candidates(), cancellation) ?: return null
        stage("SELECT_BLUR")
        val problem = Problem.create(image, quad, geometry.version, alignmentCenters, inverted, TARGET_PITCH, cancellation)
            ?: return null
        var corners = problem.localCorners(quad)
        var blur = problem.selectBlur(corners, listOf(coarseBlur) + problem.neighbors(coarseBlur), cancellation) ?: return null
        stage("REFINE_SELECTION")
        var solution = problem.solve(corners, blur, null, SOLVE_ITERATIONS, cancellation) ?: return null
        stage("SOLVE")
        repeat(REFINEMENT_ROUNDS) {
            val binary = problem.binaryEstimate(solution.darkness)
            corners = problem.refineCorners(corners, blur, binary, cancellation)
            stage("REFINE_CORNERS")
            blur = problem.refineBlur(corners, blur, binary, cancellation)
            stage("REFINE_BLUR")
            solution = problem.solve(corners, blur, solution.raw, WARM_SOLVE_ITERATIONS, cancellation) ?: return null
            stage("SOLVE")
        }
        val refined = problem.sourceQuad(corners)
        val refinedGeometry = try {
            GridGeometry(geometry.version, FinderRole.TOP_LEFT, refined.topLeft.x, refined.topLeft.y,
                geometry.modulePitch, 0.0, refined, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        } catch (_: IllegalArgumentException) {
            return null
        }
        val readings = bands.map { band -> BlurAwareReading(band, problem.matrix(solution.darkness, band)) }
        return BlurAwareReadoutResult(refinedGeometry, blur, solution.darkness, solution.knownCellError,
            problem.pitch, readings)
    }

    /**
     * Cheap blur evidence on fixed footprints at a coarse scale: the selected shape and the ratio of
     * its residual to that of a sharp image. A small ratio means that blur explains the image.
     */
    fun blurEvidence(
        image: LumaImage,
        geometry: GridGeometry,
        alignmentCenters: IntArray,
        inverted: Boolean,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
    ): BlurEvidence? {
        val quad = projectiveQuad(geometry)
        val problem = Problem.create(image, quad, geometry.version, alignmentCenters, inverted, SELECTION_PITCH, cancellation)
            ?: return null
        val corners = problem.localCorners(quad)
        val projection = problem.Projection(corners, cancellation)
        if (!projection.valid) return null
        val rendered = problem.renderKnown(projection)
        val mask = problem.comparisonMask(projection, rendered, problem.candidates())
        val sharp = problem.knownResidual(projection, rendered, null, mask)
        val blur = problem.selectBlur(corners, problem.candidates(), cancellation) ?: return null
        val selected = problem.knownResidual(projection, rendered, problem.kernel(blur), mask)
        if (!sharp.isFinite() || !selected.isFinite() || sharp <= 0.0) return null
        return BlurEvidence(blur, selected / sharp, selected, problem.pitch / problem.scale)
    }

    /**
     * RMS residual on fixed footprints for a given [blur] at the coarse scale, comparable with
     * [BlurEvidence.residual]. One convolution, for comparing orientations or grids cheaply.
     */
    fun knownResidual(
        image: LumaImage,
        geometry: GridGeometry,
        alignmentCenters: IntArray,
        inverted: Boolean,
        blur: BlurShape,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
    ): Double? {
        val quad = projectiveQuad(geometry)
        val problem = Problem.create(image, quad, geometry.version, alignmentCenters, inverted, SELECTION_PITCH, cancellation)
            ?: return null
        val projection = problem.Projection(problem.localCorners(quad), cancellation)
        if (!projection.valid) return null
        cancellation.check()
        val rendered = problem.renderKnown(projection)
        val mask = problem.comparisonMask(projection, rendered, problem.candidates())
        return problem.knownResidual(projection, rendered, problem.kernel(blur), mask).takeIf { it.isFinite() }
    }

    /**
     * Short preview of a full reading at the coarse selection scale: module darkness is solved with
     * [blur] and fewer iterations, optionally after one corner refinement. Returns the known-cell
     * error (as [BlurAwareReadoutResult.knownCellError]); a wrong orientation, grid or blur model
     * leaves it clearly higher than a reading that can succeed.
     */
    fun previewKnownError(
        image: LumaImage,
        geometry: GridGeometry,
        alignmentCenters: IntArray,
        inverted: Boolean,
        blur: BlurShape,
        refineCorners: Boolean,
        cancellation: RecoveryCancellation = RecoveryCancellation.NONE,
    ): Double? {
        val quad = projectiveQuad(geometry)
        val problem = Problem.create(image, quad, geometry.version, alignmentCenters, inverted, SELECTION_PITCH, cancellation)
            ?: return null
        var corners = problem.localCorners(quad)
        var solution = problem.solve(corners, blur, null, PREVIEW_ITERATIONS, cancellation) ?: return null
        if (refineCorners) {
            corners = problem.refineCorners(corners, blur, problem.binaryEstimate(solution.darkness), cancellation)
            solution = problem.solve(corners, blur, solution.raw, PREVIEW_ITERATIONS, cancellation) ?: return null
        }
        return solution.knownCellError
    }

    /**
     * [residual] is the RMS residual of the selected blur on fixed footprints (0..1 brightness); a
     * wrong orientation or grid fits them clearly worse. [sourcePitch] is the module pitch in source pixels.
     */
    class BlurEvidence(val blur: BlurShape, val residualRatio: Double, val residual: Double, val sourcePitch: Double) {
        /** Visible blur that explains the fixed patterns better than a sharp image. A false positive costs only time. */
        val indicatesBlur: Boolean get() = residualRatio < .95 && when (blur.kind) {
            BlurShape.Kind.GAUSSIAN -> blur.size >= .25
            BlurShape.Kind.MOTION -> blur.size >= .7
        }

        /**
         * Blur strong enough to excuse a failing timing pattern during grid estimation. Sharp renderings
         * already show about 0.26 modules of Gaussian blur with a residual ratio near 0.83, so this
         * check is stricter than [indicatesBlur]; even strong blur remains provisional geometry.
         */
        val indicatesStrongBlur: Boolean get() = residualRatio < .75 && when (blur.kind) {
            BlurShape.Kind.GAUSSIAN -> blur.size >= .4
            BlurShape.Kind.MOTION -> blur.size >= 1.0
        }
    }

    private fun projectiveQuad(geometry: GridGeometry): ImageQuad =
        (if (geometry.warp == null) geometry.imageQuad else null) ?: geometry.moduleCenterQuad()

    internal class Solution(val raw: DoubleArray, val darkness: DoubleArray, val knownCellError: Double)

    /** Downsampled region around the symbol, with fixed function-pattern knowledge. */
    internal class Problem private constructor(
        val dimension: Int,
        /** Source-to-working scale. */
        val scale: Double,
        val originX: Int,
        val originY: Int,
        val width: Int,
        val height: Int,
        /** Working luminance in 0..1 with dark low (polarity normalized). */
        val pixels: DoubleArray,
        val pitch: Double,
        alignmentCenters: IntArray,
    ) {
        val gridSize = dimension + 2 * MARGIN
        /**
         * Fixed function-pattern darkness per module (1 dark, 0 light, -1 unknown). The set is
         * symmetric under transposition, so a transposed grid gives exactly the transposed reading;
         * the asymmetric dark module is left out for that reason.
         */
        val known = IntArray(dimension * dimension) { -1 }
        private val basisX = DoubleArray(width * height) { (it % width - width / 2.0) / width }
        private val basisY = DoubleArray(width * height) { (it / width - height / 2.0) / height }

        init {
            fun patch(cx: Int, cy: Int, radius: Int, dark: (Int) -> Boolean) {
                for (y in max(0, cy - radius)..min(dimension - 1, cy + radius))
                    for (x in max(0, cx - radius)..min(dimension - 1, cx + radius))
                        known[y * dimension + x] = if (dark(max(abs(x - cx), abs(y - cy)))) 1 else 0
            }
            for ((x, y) in listOf(3 to 3, dimension - 4 to 3, 3 to dimension - 4))
                patch(x, y, 4) { it <= 1 || it == 3 }
            for (i in 8 until dimension - 8) {
                known[6 * dimension + i] = if (i % 2 == 0) 1 else 0
                known[i * dimension + 6] = if (i % 2 == 0) 1 else 0
            }
            for (x in alignmentCenters) for (y in alignmentCenters) {
                if ((x == 6 && (y == 6 || y == dimension - 7)) || (x == dimension - 7 && y == 6)) continue
                patch(x, y, 2) { it != 1 }
            }
        }

        /** Corners of the module-center quad in working coordinates. */
        fun localCorners(quad: ImageQuad): DoubleArray = DoubleArray(8).also { out ->
            quad.asList().forEachIndexed { i, p ->
                out[2 * i] = p.x * scale - originX
                out[2 * i + 1] = p.y * scale - originY
            }
        }

        fun sourceQuad(corners: DoubleArray): ImageQuad {
            fun p(i: Int) = PointD((corners[2 * i] + originX) / scale, (corners[2 * i + 1] + originY) / scale)
            return ImageQuad(p(0), p(1), p(2), p(3))
        }

        /** Area coverage of grid cells per pixel (sparse), including the light margin. */
        inner class Projection(corners: DoubleArray, private val cancellation: RecoveryCancellation = RecoveryCancellation.NONE) {
            private val rowStart = IntArray(width * height + 1)
            private var cells = IntArray(0)
            private var weights = DoubleArray(0)
            /** Pixels used in fits: within about one module of the symbol and away from the working border. */
            val fitMask = BooleanArray(width * height)
            /** Module coordinates of each pixel center, for corner derivatives. */
            val moduleX = DoubleArray(width * height)
            val moduleY = DoubleArray(width * height)
            val valid: Boolean

            init {
                val d = (dimension - 1).toDouble()
                val inverse = try {
                    Homography.fromCorrespondences(
                        listOf(PointD(corners[0], corners[1]), PointD(corners[2], corners[3]),
                            PointD(corners[4], corners[5]), PointD(corners[6], corners[7])),
                        listOf(PointD(0.0, 0.0), PointD(d, 0.0), PointD(d, d), PointD(0.0, d)))
                } catch (_: IllegalArgumentException) { null }
                valid = inverse != null
                if (inverse != null) build(inverse)
            }

            private fun build(inverse: Homography) {
                val border = ceil(2.5 * pitch).toInt()
                val sub = SUPERSAMPLING * SUPERSAMPLING
                val tmpCells = IntArray(sub)
                var outCells = IntArray(width * height * 2)
                var outWeights = DoubleArray(width * height * 2)
                var count = 0
                for (y in 0 until height) for (x in 0 until width) {
                    if (x == 0 && y % 16 == 0) cancellation.check()
                    var distinct = 0
                    val counts = IntArray(sub)
                    for (sy in 0 until SUPERSAMPLING) for (sx in 0 until SUPERSAMPLING) {
                        val p = mapOrNull(inverse, x + (sx + .5) / SUPERSAMPLING - .5, y + (sy + .5) / SUPERSAMPLING - .5)
                        val cell = if (p == null) -1 else {
                            val u = floor(p.x + .5).toInt() + MARGIN
                            val v = floor(p.y + .5).toInt() + MARGIN
                            if (u in 0 until gridSize && v in 0 until gridSize) v * gridSize + u else -1
                        }
                        if (cell < 0) continue
                        var j = 0
                        while (j < distinct && tmpCells[j] != cell) j++
                        if (j == distinct) { tmpCells[distinct] = cell; distinct++ }
                        counts[j]++
                    }
                    val i = y * width + x
                    if (count + distinct > outCells.size) {
                        outCells = outCells.copyOf(outCells.size * 2); outWeights = outWeights.copyOf(outWeights.size * 2)
                    }
                    for (j in 0 until distinct) {
                        outCells[count] = tmpCells[j]; outWeights[count] = counts[j].toDouble() / sub; count++
                    }
                    rowStart[i + 1] = count
                    val c = mapOrNull(inverse, x.toDouble(), y.toDouble())
                    moduleX[i] = c?.x ?: Double.NaN
                    moduleY[i] = c?.y ?: Double.NaN
                    fitMask[i] = c != null && c.x > -1.5 && c.x < dimension + .5 && c.y > -1.5 && c.y < dimension + .5 &&
                        x >= border && y >= border && x < width - border && y < height - border
                }
                cells = outCells.copyOf(count); weights = outWeights.copyOf(count)
            }

            fun forward(grid: DoubleArray, out: DoubleArray) {
                for (i in 0 until width * height) {
                    var s = 0.0
                    for (k in rowStart[i] until rowStart[i + 1]) s += weights[k] * grid[cells[k]]
                    out[i] = s
                }
            }

            fun adjoint(image: DoubleArray, out: DoubleArray) {
                out.fill(0.0)
                for (i in 0 until width * height) {
                    val v = image[i]
                    if (v == 0.0) continue
                    for (k in rowStart[i] until rowStart[i + 1]) out[cells[k]] += weights[k] * v
                }
            }
        }

        private fun mapOrNull(h: Homography, x: Double, y: Double): PointD? = try {
            h.map(x, y).takeIf { it.x.isFinite() && it.y.isFinite() }
        } catch (_: IllegalArgumentException) { null }

        fun kernel(shape: BlurShape) = BlurKernel(shape, pitch)

        // ---- blur selection on fixed footprints -------------------------------------------

        fun candidates(): List<BlurShape> = buildList {
            for (s in listOf(.15, .3, .45, .6, .8, 1.0)) add(BlurShape(BlurShape.Kind.GAUSSIAN, s))
            for (l in listOf(.75, 1.25, 1.75, 2.5, 3.25)) for (a in 0 until 180 step 15)
                add(BlurShape(BlurShape.Kind.MOTION, l, a.toDouble()))
        }

        fun neighbors(shape: BlurShape): List<BlurShape> = if (shape.kind == BlurShape.Kind.GAUSSIAN)
            listOf(.85, .93, 1.07, 1.15).map { BlurShape(shape.kind, shape.size * it) }
        else buildList {
            for (l in listOf(.85, 1.0, 1.15)) for (d in listOf(-7.5, 0.0, 7.5))
                if (l != 1.0 || d != 0.0) add(BlurShape(shape.kind, shape.size * l, shape.angleDegrees + d))
        }

        /** Rendered fixed cells with a light margin; NaN wherever an unknown cell contributes. */
        fun renderKnown(projection: Projection): DoubleArray {
            val grid = DoubleArray(gridSize * gridSize)
            for (y in 0 until dimension) for (x in 0 until dimension) {
                val v = known[y * dimension + x]
                grid[(y + MARGIN) * gridSize + x + MARGIN] = if (v < 0) Double.NaN else v.toDouble()
            }
            return DoubleArray(width * height).also { projection.forward(grid, it) }
        }

        /** Residual RMS on pixels whose blurred value depends only on fixed cells. */
        fun knownResidual(projection: Projection, rendered: DoubleArray, kernel: BlurKernel?,
                          mask: BooleanArray = projection.fitMask): Double {
            val blurred = if (kernel == null) rendered else DoubleArray(rendered.size).also {
                // NaN spreads over the kernel support, which excludes pixels that depend on unknown cells.
                kernel.apply(rendered, it, width, height, adjoint = false)
            }
            return linearFitResidual(blurred, mask)?.second ?: Double.NaN
        }

        /**
         * Every candidate, its local refinements and the sharp baseline use the same pixels.
         * A summed-area table excludes unknown cells under the union's bounding footprint without
         * retaining a rendered image for every candidate. Insufficient common evidence rejects the fit.
         */
        fun comparisonMask(projection: Projection, rendered: DoubleArray, candidates: List<BlurShape>): BooleanArray {
            val shapes = if (candidates.size <= 9) candidates else candidates + candidates.flatMap(::neighbors)
            val kernels = shapes.map(::kernel)
            val rx = kernels.maxOfOrNull { it.radiusX } ?: 0
            val ry = kernels.maxOfOrNull { it.radiusY } ?: 0
            val stride = width + 1
            val unknown = IntArray(stride * (height + 1))
            for (y in 0 until height) {
                var row = 0
                for (x in 0 until width) {
                    if (!rendered[y * width + x].isFinite()) row++
                    unknown[(y + 1) * stride + x + 1] = unknown[y * stride + x + 1] + row
                }
            }
            return BooleanArray(rendered.size) { i ->
                val x = i % width; val y = i / width
                val x0 = max(0, x - rx); val x1 = min(width, x + rx + 1)
                val y0 = max(0, y - ry); val y1 = min(height, y + ry + 1)
                projection.fitMask[i] && unknown[y1 * stride + x1] - unknown[y0 * stride + x1] -
                    unknown[y1 * stride + x0] + unknown[y0 * stride + x0] == 0
            }
        }

        fun selectBlur(corners: DoubleArray, candidates: List<BlurShape>, cancellation: RecoveryCancellation): BlurShape? {
            val projection = Projection(corners, cancellation)
            if (!projection.valid) return null
            val rendered = renderKnown(projection)
            val mask = comparisonMask(projection, rendered, candidates)
            var best: Pair<BlurShape, Double>? = null
            for (c in candidates) {
                cancellation.check()
                val r = knownResidual(projection, rendered, kernel(c), mask)
                if (r.isFinite() && (best == null || r < best.second)) best = c to r
            }
            val first = best ?: return null
            if (candidates.size <= 9) return first.first
            var current = first
            for (c in neighbors(first.first)) {
                cancellation.check()
                val r = knownResidual(projection, rendered, kernel(c), mask)
                if (r.isFinite() && r < current.second) current = c to r
            }
            return current.first
        }

        /**
         * Fits luminance = a + b*x + c*y + e*value on finite masked values. Returns the model for every
         * pixel (NaN where [value] is not finite) and the residual RMS.
         */
        private fun linearFitResidual(value: DoubleArray, mask: BooleanArray): Pair<DoubleArray, Double>? {
            val ata = DoubleArray(16); val atb = DoubleArray(4); var count = 0
            for (i in value.indices) {
                if (!mask[i] || !value[i].isFinite()) continue
                val r0 = 1.0; val r1 = basisX[i]; val r2 = basisY[i]; val r3 = value[i]
                val p = pixels[i]
                atb[0] += r0 * p; atb[1] += r1 * p; atb[2] += r2 * p; atb[3] += r3 * p
                ata[0] += 1.0; ata[1] += r1; ata[2] += r2; ata[3] += r3
                ata[5] += r1 * r1; ata[6] += r1 * r2; ata[7] += r1 * r3
                ata[10] += r2 * r2; ata[11] += r2 * r3; ata[15] += r3 * r3
                count++
            }
            if (count < 64) return null
            ata[4] = ata[1]; ata[8] = ata[2]; ata[12] = ata[3]; ata[9] = ata[6]; ata[13] = ata[7]; ata[14] = ata[11]
            val c = solveSymmetric(ata, atb, 4) ?: return null
            val model = DoubleArray(value.size)
            var sum = 0.0
            for (i in value.indices) {
                val v = value[i]
                model[i] = c[0] + c[1] * basisX[i] + c[2] * basisY[i] + c[3] * v
                if (mask[i] && v.isFinite()) { val e = model[i] - pixels[i]; sum += e * e }
            }
            return model to sqrt(sum / count)
        }

        // ---- damped least squares for module darkness -------------------------------------

        fun solve(corners: DoubleArray, shape: BlurShape, start: DoubleArray?, iterations: Int,
                  cancellation: RecoveryCancellation): Solution? {
            val projection = Projection(corners, cancellation)
            if (!projection.valid) return null
            val kernel = kernel(shape)
            val n = width * height
            val cellCount = gridSize * gridSize
            val mask = projection.fitMask
            val rendered = DoubleArray(n); val blurred = DoubleArray(n); val back = DoubleArray(n)
            val grid = DoubleArray(cellCount)
            fun apply(x: DoubleArray, out: DoubleArray) {
                x.copyInto(grid, 0, 0, cellCount)
                projection.forward(grid, rendered)
                kernel.apply(rendered, blurred, width, height, adjoint = false)
                val a = x[cellCount]; val b = x[cellCount + 1]; val c = x[cellCount + 2]
                for (i in 0 until n) out[i] = if (mask[i]) blurred[i] + a + b * basisX[i] + c * basisY[i] else 0.0
            }
            fun applyAdjoint(y: DoubleArray, out: DoubleArray) {
                var a = 0.0; var b = 0.0; var c = 0.0
                for (i in 0 until n) {
                    val v = if (mask[i]) y[i] else 0.0
                    back[i] = v; a += v; b += v * basisX[i]; c += v * basisY[i]
                }
                kernel.apply(back, blurred, width, height, adjoint = true)
                projection.adjoint(blurred, grid)
                grid.copyInto(out, 0, 0, cellCount)
                out[cellCount] = a; out[cellCount + 1] = b; out[cellCount + 2] = c
            }
            val target = DoubleArray(n) { if (mask[it]) pixels[it] else 0.0 }
            val x = cgls(cellCount + 3, n, ::apply, ::applyAdjoint, target, start, DAMPING, iterations, cancellation)
            // Darker cells lower the image; calibrate on fixed cells so that light is 0 and dark is 1.
            val raw = DoubleArray(dimension * dimension) { x[(it / dimension + MARGIN) * gridSize + it % dimension + MARGIN] }
            val darkKnown = raw.filterIndexed { i, _ -> known[i] == 1 }
            val lightKnown = raw.filterIndexed { i, _ -> known[i] == 0 }
            if (darkKnown.isEmpty() || lightKnown.isEmpty()) return null
            val ub = median(darkKnown); val uw = median(lightKnown)
            if (abs(ub - uw) < 1e-9) return null
            val darkness = DoubleArray(raw.size) { (raw[it] - uw) / (ub - uw) }
            var err = 0.0; var count = 0
            for (i in darkness.indices) if (known[i] >= 0) {
                val e = darkness[i].coerceIn(-.5, 1.5) - known[i]; err += e * e; count++
            }
            return Solution(x, darkness, err / count)
        }

        // ---- alternating refinement against the re-blurred binary estimate ----------------

        fun binaryEstimate(darkness: DoubleArray): DoubleArray = DoubleArray(gridSize * gridSize).also { g ->
            for (y in 0 until dimension) for (x in 0 until dimension) {
                val i = y * dimension + x
                g[(y + MARGIN) * gridSize + x + MARGIN] =
                    if (known[i] >= 0) known[i].toDouble() else if (darkness[i] > .5) 1.0 else 0.0
            }
        }

        private fun binaryModel(projection: Projection, kernel: BlurKernel, binary: DoubleArray): Pair<DoubleArray, Double>? {
            if (!projection.valid) return null
            val rendered = DoubleArray(width * height); projection.forward(binary, rendered)
            val blurred = DoubleArray(width * height); kernel.apply(rendered, blurred, width, height, adjoint = false)
            return linearFitResidual(blurred, projection.fitMask)
        }

        fun binaryResidual(corners: DoubleArray, kernel: BlurKernel, binary: DoubleArray,
                           cancellation: RecoveryCancellation = RecoveryCancellation.NONE): Double {
            cancellation.check()
            return binaryModel(Projection(corners, cancellation), kernel, binary)?.second ?: Double.NaN
        }

        /**
         * Gauss-Newton on the eight corner coordinates. A small corner move shifts the rendered pattern;
         * its effect on a pixel is minus the model gradient dotted with the induced displacement.
         */
        fun refineCorners(start: DoubleArray, shape: BlurShape, binary: DoubleArray, cancellation: RecoveryCancellation): DoubleArray {
            val kernel = kernel(shape)
            var corners = start.copyOf()
            var current = binaryResidual(corners, kernel, binary, cancellation)
            if (!current.isFinite()) return start
            val maxStep = .75 * pitch
            val g = DoubleArray(8)
            repeat(4) {
                cancellation.check()
                val projection = Projection(corners, cancellation)
                val (model, _) = binaryModel(projection, kernel, binary) ?: return corners
                val jtj = DoubleArray(64); val jtr = DoubleArray(8)
                for (y in 1 until height - 1) for (x in 1 until width - 1) {
                    val i = y * width + x
                    if (!projection.fitMask[i]) continue
                    val u = projection.moduleX[i]; val v = projection.moduleY[i]
                    if (!u.isFinite() || !v.isFinite()) continue
                    val gx = (model[i + 1] - model[i - 1]) / 2; val gy = (model[i + width] - model[i - width]) / 2
                    // Bilinear corner weights approximate the projective displacement of a corner move.
                    val s = (u / (dimension - 1)).coerceIn(-.1, 1.1); val t = (v / (dimension - 1)).coerceIn(-.1, 1.1)
                    val w0 = (1 - s) * (1 - t); val w1 = s * (1 - t); val w2 = s * t; val w3 = (1 - s) * t
                    g[0] = -gx * w0; g[1] = -gy * w0; g[2] = -gx * w1; g[3] = -gy * w1
                    g[4] = -gx * w2; g[5] = -gy * w2; g[6] = -gx * w3; g[7] = -gy * w3
                    val r = pixels[i] - model[i]
                    for (a in 0 until 8) { jtr[a] += g[a] * r; for (b in a until 8) jtj[a * 8 + b] += g[a] * g[b] }
                }
                for (a in 0 until 8) for (b in 0 until a) jtj[a * 8 + b] = jtj[b * 8 + a]
                var trace = 0.0; for (a in 0 until 8) trace += jtj[a * 9]
                if (trace <= 0) return corners
                for (a in 0 until 8) jtj[a * 9] += 1e-3 * trace / 8
                val step = solveSymmetric(jtj, jtr, 8) ?: return corners
                val norm = sqrt(step.sumOf { it * it })
                var factor = if (norm > maxStep) maxStep / norm else 1.0
                var accepted = false
                for (attempt in 0 until 3) {
                    val trial = DoubleArray(8) { corners[it] + step[it] * factor }
                    val r = binaryResidual(trial, kernel, binary, cancellation)
                    if (r.isFinite() && r < current - 1e-7) { corners = trial; current = r; accepted = true; break }
                    factor *= .5
                }
                if (!accepted) return corners
            }
            // Stay near the starting grid; larger moves belong to the geometry search.
            val drift = (0 until 4).maxOf { i ->
                val dx = corners[2 * i] - start[2 * i]; val dy = corners[2 * i + 1] - start[2 * i + 1]; sqrt(dx * dx + dy * dy)
            }
            return if (drift <= 1.5 * pitch) corners else start
        }

        fun refineBlur(corners: DoubleArray, shape: BlurShape, binary: DoubleArray, cancellation: RecoveryCancellation): BlurShape {
            val projection = Projection(corners, cancellation)
            var best = shape
            var current = binaryModel(projection, kernel(shape), binary)?.second ?: return shape
            for (c in neighbors(shape)) {
                cancellation.check()
                val r = binaryModel(projection, kernel(c), binary)?.second ?: continue
                if (r < current - 1e-7) { best = c; current = r }
            }
            return best
        }

        fun matrix(darkness: DoubleArray, band: Double): QrMatrix {
            val m = QrMatrix(dimension)
            for (y in 0 until dimension) for (x in 0 until dimension) {
                val d = darkness[y * dimension + x]
                val value = when {
                    d >= .5 + band -> ModuleValue.ONE
                    d <= .5 - band -> ModuleValue.ZERO
                    else -> ModuleValue.ERASED
                }
                val confidence = if (value == ModuleValue.ERASED) 0f else (abs(d - .5) * 2).coerceIn(0.0, 1.0).toFloat()
                m.set(x, y, value, confidence, ModuleSource.IMAGE)
            }
            return m
        }

        companion object {
            fun create(image: LumaImage, quad: ImageQuad, version: Int, alignmentCenters: IntArray, inverted: Boolean,
                       targetPitch: Double, cancellation: RecoveryCancellation): Problem? {
                val dimension = 17 + 4 * version
                val pts = quad.asList()
                if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) return null
                val sourcePitch = (0 until 4).sumOf { pts[it].distanceTo(pts[(it + 1) % 4]) } / (4.0 * (dimension - 1))
                if (!(sourcePitch > 0.0)) return null
                // Module centers span dimension-1 pitches; add the outer half modules, the margin and padding.
                val extentModules = dimension + 2.0 * MARGIN + 6.0
                val pitch = minOf(targetPitch, sourcePitch, sqrt(MAX_WORKING_PIXELS.toDouble()) / extentModules)
                if (pitch < min(MIN_PITCH, sourcePitch)) return null
                val scale = pitch / sourcePitch
                val pad = ceil((MARGIN + 3.0) * pitch).toInt()
                val workWidth = ceil(image.width * scale).toInt(); val workHeight = ceil(image.height * scale).toInt()
                val x0 = max(0, floor(pts.minOf { it.x } * scale).toInt() - pad)
                val y0 = max(0, floor(pts.minOf { it.y } * scale).toInt() - pad)
                val x1 = min(workWidth, ceil(pts.maxOf { it.x } * scale).toInt() + pad)
                val y1 = min(workHeight, ceil(pts.maxOf { it.y } * scale).toInt() + pad)
                val w = x1 - x0; val h = y1 - y0
                if (w < 16 || h < 16 || w.toLong() * h > 2L * MAX_WORKING_PIXELS) return null
                val pixels = areaResample(image, scale, x0, y0, w, h, inverted, cancellation)
                return Problem(dimension, scale, x0, y0, w, h, pixels, pitch, alignmentCenters)
            }

            /** Box-filtered resampling of the source to the working scale, luminance in 0..1. */
            private fun areaResample(image: LumaImage, scale: Double, x0: Int, y0: Int, w: Int, h: Int,
                                     inverted: Boolean, cancellation: RecoveryCancellation): DoubleArray {
                val out = DoubleArray(w * h)
                val inv = 1.0 / scale
                for (y in 0 until h) {
                    if (y % 16 == 0) cancellation.check()
                    val sy0 = (y0 + y) * inv; val sy1 = sy0 + inv
                    for (x in 0 until w) {
                        val sx0 = (x0 + x) * inv; val sx1 = sx0 + inv
                        var sum = 0.0; var area = 0.0
                        var iy = floor(sy0).toInt()
                        while (iy < sy1 && iy < image.height) {
                            val wy = min(sy1, iy + 1.0) - max(sy0, iy.toDouble())
                            if (iy >= 0 && wy > 0) {
                                var ix = floor(sx0).toInt()
                                while (ix < sx1 && ix < image.width) {
                                    val wx = min(sx1, ix + 1.0) - max(sx0, ix.toDouble())
                                    if (ix >= 0 && wx > 0) { sum += image.pixels[iy * image.width + ix] * wx * wy; area += wx * wy }
                                    ix++
                                }
                            }
                            iy++
                        }
                        // Outside the image there is no evidence; the light value keeps the margin model simple.
                        val v = if (area > 0) sum / area / 255.0 else 1.0
                        out[y * w + x] = if (inverted) 1.0 - v else v
                    }
                }
                return out
            }
        }
    }

    // ---- numerical helpers --------------------------------------------------------------

    /**
     * CGLS for min |A x - b|^2 + damping^2 |x|^2, optionally from [start]. In exact arithmetic it
     * produces the same iterates as damped LSQR.
     */
    internal fun cgls(
        unknowns: Int, rows: Int,
        apply: (DoubleArray, DoubleArray) -> Unit,
        applyAdjoint: (DoubleArray, DoubleArray) -> Unit,
        b: DoubleArray, start: DoubleArray?, damping: Double, iterations: Int, cancellation: RecoveryCancellation,
    ): DoubleArray {
        val x = start?.copyOf() ?: DoubleArray(unknowns)
        val r = b.copyOf()
        val q = DoubleArray(rows)
        if (start != null) { apply(x, q); for (i in 0 until rows) r[i] -= q[i] }
        val d2 = damping * damping
        val s = DoubleArray(unknowns); applyAdjoint(r, s)
        for (i in 0 until unknowns) s[i] -= d2 * x[i]
        val p = s.copyOf()
        var gamma = dot(s, s)
        repeat(iterations) {
            cancellation.check()
            if (gamma <= 1e-30) return x
            apply(p, q)
            val delta = dot(q, q) + d2 * dot(p, p)
            if (delta <= 0) return x
            val alpha = gamma / delta
            for (i in 0 until unknowns) x[i] += alpha * p[i]
            for (i in 0 until rows) r[i] -= alpha * q[i]
            applyAdjoint(r, s)
            for (i in 0 until unknowns) s[i] -= d2 * x[i]
            val next = dot(s, s)
            val beta = next / gamma
            gamma = next
            for (i in 0 until unknowns) p[i] = s[i] + beta * p[i]
        }
        return x
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }

    internal fun solveSymmetric(a: DoubleArray, b: DoubleArray, n: Int): DoubleArray? {
        val m = a.copyOf(); val v = b.copyOf()
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r * n + col]) > abs(m[pivot * n + col])) pivot = r
            if (abs(m[pivot * n + col]) < 1e-12) return null
            if (pivot != col) {
                for (c in 0 until n) { val t = m[col * n + c]; m[col * n + c] = m[pivot * n + c]; m[pivot * n + c] = t }
                val t = v[col]; v[col] = v[pivot]; v[pivot] = t
            }
            for (r in col + 1 until n) {
                val f = m[r * n + col] / m[col * n + col]
                if (f == 0.0) continue
                for (c in col until n) m[r * n + c] -= f * m[col * n + c]
                v[r] -= f * v[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = v[r]
            for (c in r + 1 until n) s -= m[r * n + c] * x[c]
            x[r] = s / m[r * n + r]
        }
        return x.takeIf { r -> r.all { it.isFinite() } }
    }

    private fun median(values: List<Double>): Double = values.sorted().let { s ->
        if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}

/**
 * Blur kernel on the working grid. A Gaussian is applied separably. A motion blur is integrated
 * along its line with bilinear taps one pixel apart and then smoothed by a separable Gaussian of a
 * quarter module. Values outside the working region count as zero, and [apply] with `adjoint`
 * applies the exact transpose. A NaN anywhere in the support yields NaN.
 */
internal class BlurKernel(val shape: BlurShape, pitch: Double) {
    private val gaussian: DoubleArray
    private val lineX: DoubleArray
    private val lineY: DoubleArray

    init {
        val sigma = if (shape.kind == BlurShape.Kind.GAUSSIAN) shape.size * pitch else .25 * pitch
        gaussian = gaussianTaps(sigma)
        if (shape.kind == BlurShape.Kind.MOTION) {
            val length = shape.size * pitch
            val count = max(2, ceil(length).toInt() + 1)
            val a = shape.angleDegrees * PI / 180
            lineX = DoubleArray(count) { (it.toDouble() / (count - 1) - .5) * length * cos(a) }
            lineY = DoubleArray(count) { (it.toDouble() / (count - 1) - .5) * length * sin(a) }
        } else {
            lineX = DoubleArray(0); lineY = DoubleArray(0)
        }
    }

    /** Conservative symmetric support, including the bilinear motion taps. */
    val radiusX: Int get() = gaussian.size / 2 + ceil(lineX.maxOfOrNull { abs(it) } ?: 0.0).toInt()
    val radiusY: Int get() = gaussian.size / 2 + ceil(lineY.maxOfOrNull { abs(it) } ?: 0.0).toInt()

    fun apply(src: DoubleArray, out: DoubleArray, width: Int, height: Int, adjoint: Boolean) {
        val tmp = DoubleArray(src.size)
        if (lineX.isEmpty()) { separable(src, out, tmp, width, height); return }
        val mid = DoubleArray(src.size)
        if (adjoint) {
            separable(src, mid, tmp, width, height)
            line(mid, out, width, height, -1.0)
        } else {
            line(src, mid, width, height, 1.0)
            separable(mid, out, tmp, width, height)
        }
    }

    private fun line(src: DoubleArray, out: DoubleArray, width: Int, height: Int, sign: Double) {
        val wTap = 1.0 / lineX.size
        out.fill(0.0)
        for (k in lineX.indices) {
            // Each tap is a constant shift, so its bilinear weights are shared by every pixel.
            val dx = -sign * lineX[k]; val dy = -sign * lineY[k]
            val ox = floor(dx).toInt(); val oy = floor(dy).toInt()
            val fx = dx - ox; val fy = dy - oy
            val w00 = (1 - fx) * (1 - fy) * wTap; val w10 = fx * (1 - fy) * wTap
            val w01 = (1 - fx) * fy * wTap; val w11 = fx * fy * wTap
            for (y in 0 until height) {
                val y0 = y + oy; val y1 = y0 + 1
                val in0 = y0 in 0 until height; val in1 = y1 in 0 until height
                for (x in 0 until width) {
                    val x0 = x + ox; val x1 = x0 + 1
                    var s = 0.0
                    if (x0 in 0 until width) {
                        if (in0 && w00 != 0.0) s += w00 * src[y0 * width + x0]
                        if (in1 && w01 != 0.0) s += w01 * src[y1 * width + x0]
                    }
                    if (x1 in 0 until width) {
                        if (in0 && w10 != 0.0) s += w10 * src[y0 * width + x1]
                        if (in1 && w11 != 0.0) s += w11 * src[y1 * width + x1]
                    }
                    out[y * width + x] += s
                }
            }
        }
    }

    private fun separable(src: DoubleArray, out: DoubleArray, tmp: DoubleArray, width: Int, height: Int) {
        val r = gaussian.size / 2
        if (r == 0) { src.copyInto(out); return }
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var s = 0.0
                val lo = max(-r, -x); val hi = min(r, width - 1 - x)
                for (k in lo..hi) s += gaussian[k + r] * src[row + x + k]
                tmp[row + x] = s
            }
        }
        for (y in 0 until height) {
            val lo = max(-r, -y); val hi = min(r, height - 1 - y)
            for (x in 0 until width) {
                var s = 0.0
                for (k in lo..hi) s += gaussian[k + r] * tmp[(y + k) * width + x]
                out[y * width + x] = s
            }
        }
    }

    private fun gaussianTaps(sigma: Double): DoubleArray {
        if (sigma < .3) return doubleArrayOf(1.0)
        val r = ceil(3 * sigma).toInt()
        val t = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val sum = t.sum()
        for (i in t.indices) t[i] /= sum
        return t
    }
}
