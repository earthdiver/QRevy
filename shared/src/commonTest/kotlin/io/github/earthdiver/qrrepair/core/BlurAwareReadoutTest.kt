package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BlurAwareReadoutTest {
    /** Version 2-M, mask 3, payload "QREVY BLUR SYNTHETIC"; generated independently of any photograph. */
    private val symbol = listOf(
        "1111111011010001101111111", "1000001010111011001000001", "1011101001111111001011101",
        "1011101011101000101011101", "1011101000001100001011101", "1000001001100010001000001",
        "1111111010101010101111111", "0000000010101110000000000", "1011011101011110101001011",
        "1111100110100001101101100", "0100111111010011000011110", "1011110011111111001110010",
        "0011011001010000000101011", "0000010110110100000011000", "0100101110101010110111011",
        "1010000111001101111111100", "0001001110110001111111011", "0000000011001100100010100",
        "1111111010011000101011011", "1000001010001001100010011", "1011101000011100111110001",
        "1011101010101111101000001", "1011101011111101011101010", "1000001000100001001001101",
        "1111111011001011011001101",
    )
    private val dimension = symbol.size
    private val alignmentCenters = intArrayOf(6, 18)

    /** Module-center corners of the rendered symbol, with mild perspective. */
    private val trueQuad = ImageQuad(PointD(52.0, 47.0), PointD(240.0, 55.0), PointD(233.0, 238.0), PointD(46.0, 229.0))

    private fun render(sigmaPixels: Double, seed: Int = 7, motionPixels: Double = 0.0, motionDegrees: Double = 0.0): LumaImage {
        val width = 290; val height = 290; val ss = 4
        val d = (dimension - 1).toDouble()
        val toModule = Homography.fromCorrespondences(trueQuad.asList(),
            listOf(PointD(0.0, 0.0), PointD(d, 0.0), PointD(d, d), PointD(0.0, d)))
        val dark = DoubleArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0.0
            for (sy in 0 until ss) for (sx in 0 until ss) {
                val p = toModule.map(x + (sx + .5) / ss - .5, y + (sy + .5) / ss - .5)
                val mx = floor(p.x + .5).toInt(); val my = floor(p.y + .5).toInt()
                if (mx in 0 until dimension && my in 0 until dimension && symbol[my][mx] == '1') s += 1.0
            }
            dark[y * width + x] = s / (ss * ss)
        }
        val blurred = gaussian(motion(dark, width, height, motionPixels, motionDegrees), width, height, sigmaPixels)
        var state = seed.toLong()
        val pixels = IntArray(width * height) { i ->
            state = (state * 6364136223846793005L + 1442695040888963407L)
            val noise = ((state ushr 33) % 9).toInt() - 4
            // Light 205 falling to 185 across the image, dark 45.
            val light = 205.0 - 20.0 * (i % width) / width
            (light - (light - 45.0) * blurred[i] + noise).roundToInt().coerceIn(0, 255)
        }
        return LumaImage(width, height, pixels)
    }

    /** Average along a straight shake, sampled every quarter pixel with nearest-pixel lookups. */
    private fun motion(src: DoubleArray, width: Int, height: Int, length: Double, degrees: Double): DoubleArray {
        if (length <= 0.0) return src
        val steps = (length * 4).toInt() + 1
        val dx = kotlin.math.cos(degrees * kotlin.math.PI / 180); val dy = kotlin.math.sin(degrees * kotlin.math.PI / 180)
        return DoubleArray(src.size) { i ->
            val x = i % width; val y = i / width
            (0 until steps).sumOf { k ->
                val t = (k.toDouble() / (steps - 1) - .5) * length
                val sx = (x + t * dx).roundToInt().coerceIn(0, width - 1); val sy = (y + t * dy).roundToInt().coerceIn(0, height - 1)
                src[sy * width + sx]
            } / steps
        }
    }

    private fun gaussian(src: DoubleArray, width: Int, height: Int, sigma: Double): DoubleArray {
        if (sigma <= 0.0) return src.copyOf()
        val r = ceil(3 * sigma).toInt()
        val taps = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val sum = taps.sum(); for (i in taps.indices) taps[i] /= sum
        val tmp = DoubleArray(src.size); val out = DoubleArray(src.size)
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0.0
            for (k in -r..r) s += taps[k + r] * src[y * width + (x + k).coerceIn(0, width - 1)]
            tmp[y * width + x] = s
        }
        for (y in 0 until height) for (x in 0 until width) {
            var s = 0.0
            for (k in -r..r) s += taps[k + r] * tmp[(y + k).coerceIn(0, height - 1) * width + x]
            out[y * width + x] = s
        }
        return out
    }

    private fun geometry(quad: ImageQuad) = GridGeometry(2, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y,
        1.0, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()

    private fun shifted(quad: ImageQuad, dx: List<Double>, dy: List<Double>): ImageQuad {
        val p = quad.asList().mapIndexed { i, c -> PointD(c.x + dx[i], c.y + dy[i]) }
        return ImageQuad(p[0], p[1], p[2], p[3])
    }

    private fun errors(matrix: QrMatrix): Pair<Int, Int> {
        var wrong = 0; var unknown = 0
        for (y in 0 until dimension) for (x in 0 until dimension) {
            val v = matrix[x, y].value
            if (v == ModuleValue.ERASED) unknown++
            else if ((v == ModuleValue.ONE) != (symbol[y][x] == '1')) wrong++
        }
        return wrong to unknown
    }

    @Test
    fun blurredSymbolIsReadWhereCenterThresholdingLeavesManyCellsAmbiguous() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val image = render(.55 * pitch)
        // Center brightness alone: the midpoint threshold misreads or leaves isolated modules gray.
        val g = geometry(trueQuad)
        var ambiguous = 0
        for (y in 0 until dimension) for (x in 0 until dimension) {
            val p = g.moduleToImage(x.toDouble(), y.toDouble())
            val v = image.luma(p.x.roundToInt(), p.y.roundToInt())
            if (v in 95..155) ambiguous++
        }
        assertTrue(ambiguous > 60, "fixture should be strongly blurred, ambiguous=$ambiguous")

        val result = assertNotNull(BlurAwareReadout.read(image, g, alignmentCenters, inverted = false))
        assertEquals(BlurShape.Kind.GAUSSIAN, result.blur.kind)
        assertTrue(abs(result.blur.size - .55) < .12, "blur=${result.blur}")
        for (reading in result.readings) {
            val (wrong, unknown) = errors(reading.matrix)
            assertTrue(wrong <= 2, "band=${reading.band} wrong=$wrong")
            assertTrue(unknown <= 40, "band=${reading.band} unknown=$unknown")
        }
    }

    @Test
    fun cornerRefinementReducesAStartingGridError() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val image = render(.45 * pitch, seed = 11)
        val off = .35 * pitch
        val start = shifted(trueQuad, listOf(off, -off, off, 0.0), listOf(0.0, off, -off, off))
        val result = assertNotNull(BlurAwareReadout.read(image, geometry(start), alignmentCenters, inverted = false))
        fun maxError(q: ImageQuad) = q.asList().zip(trueQuad.asList()).maxOf { (a, b) -> a.distanceTo(b) }
        val refined = maxError(result.geometry.moduleCenterQuad())
        assertTrue(refined < maxError(start) * .6, "start=${maxError(start)} refined=$refined")
        val (wrong, _) = errors(result.readings[1].matrix)
        assertTrue(wrong <= 2, "wrong=$wrong")
    }

    @Test
    fun blurEvidenceSeparatesSharpAndBlurredImages() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val sharp = assertNotNull(BlurAwareReadout.blurEvidence(render(0.0), geometry(trueQuad), alignmentCenters, false))
        val blurred = assertNotNull(BlurAwareReadout.blurEvidence(render(.55 * pitch), geometry(trueQuad), alignmentCenters, false))
        assertTrue(blurred.residualRatio < sharp.residualRatio, "sharp=${sharp.residualRatio} blurred=${blurred.residualRatio}")
        assertTrue(blurred.residualRatio < .6, "blurred=${blurred.residualRatio} ${blurred.blur}")
        assertTrue(sharp.residualRatio > .8, "sharp=${sharp.residualRatio} ${sharp.blur}")
    }

    @Test
    fun pixelsOutsideTheCommonFootprintDoNotChangeBlurSelection() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val problem = assertNotNull(BlurAwareReadout.Problem.create(render(.2 * pitch), trueQuad,
            2, alignmentCenters, false, 3.0, RecoveryCancellation.NONE))
        val corners = problem.localCorners(trueQuad)
        val projection = problem.Projection(corners)
        val known = problem.renderKnown(projection)
        val shapes = listOf(BlurShape(BlurShape.Kind.GAUSSIAN, .2), BlurShape(BlurShape.Kind.GAUSSIAN, .8))
        val blurred = shapes.map { shape -> DoubleArray(known.size).also {
            BlurKernel(shape, problem.pitch).apply(known, it, problem.width, problem.height, false)
        } }
        val before = assertNotNull(problem.selectBlur(corners, shapes, RecoveryCancellation.NONE))
        assertEquals(shapes.first(), before)
        var changed = 0
        for (i in known.indices) if (projection.fitMask[i] && blurred[0][i].isFinite() && !blurred[1][i].isFinite()) {
            problem.pixels[i] = if (i % 2 == 0) 0.0 else 1.0
            changed++
        }
        assertTrue(changed > 64, "The fixture must exercise differently sized footprints")
        assertEquals(before, problem.selectBlur(corners, shapes, RecoveryCancellation.NONE),
            "A blur must not win merely by excluding the damaged pixels from its score")
    }

    @Test
    fun invertedPolarityIsReadAfterNormalization() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val normal = render(.4 * pitch, seed = 3)
        val inverted = LumaImage(normal.width, normal.height, IntArray(normal.pixels.size) { 255 - normal.pixels[it] })
        val result = assertNotNull(BlurAwareReadout.read(inverted, geometry(trueQuad), alignmentCenters, inverted = true))
        assertTrue(errors(result.readings[1].matrix).first <= 2)
    }

    @Test
    fun aTransposedGridReadsTheTransposedDarkness() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        // The symbol's format bits differ under transposition; the shake is oblique to both axes.
        for (image in listOf(render(.5 * pitch, seed = 5), render(.25 * pitch, seed = 9, motionPixels = 1.25 * pitch, motionDegrees = 33.0))) {
            val shifted = shifted(trueQuad, listOf(.2 * pitch, -.1 * pitch, 0.0, .15 * pitch), listOf(-.1 * pitch, .2 * pitch, .1 * pitch, 0.0))
            val direct = assertNotNull(BlurAwareReadout.read(image, geometry(shifted), alignmentCenters, false))
            val flipped = assertNotNull(BlurAwareReadout.read(image, geometry(shifted.transposed()), alignmentCenters, false))
            val reused = direct.transposed()
            assertEquals(flipped.blur, reused.blur)
            val cornerGap = reused.geometry.moduleCenterQuad().asList().zip(flipped.geometry.moduleCenterQuad().asList())
                .maxOf { (a, b) -> a.distanceTo(b) }
            // Only floating-point rounding differs: summation order and the pivoting order of the corner fit.
            assertTrue(cornerGap < 1e-3 * pitch, "corner gap $cornerGap")
            val worst = reused.darkness.indices.maxOf { abs(reused.darkness[it] - flipped.darkness[it]) }
            assertTrue(worst < 1e-3, "worst darkness difference $worst")
            assertTrue(abs(reused.knownCellError - flipped.knownCellError) < 1e-4)
            for (band in reused.readings.indices) for (y in 0 until dimension) for (x in 0 until dimension)
                assertEquals(flipped.readings[band].matrix[x, y].value, reused.readings[band].matrix[x, y].value)
            assertTrue(reused.transposed().darkness.contentEquals(direct.darkness))
        }
    }

    @Test
    fun aBlurredBoundaryWithFailingTimingIsOfferedAsAnUnverifiedGrid() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val choice = InitialGridEstimator.BlurChoice(2, trueQuad, .12, .4)
        val blurred = assertNotNull(InitialGridEstimator.blurredBoundaryGrid(render(.55 * pitch), listOf(choice), RecoveryCancellation.NONE))
        assertEquals(2, blurred.version)
        assertEquals(trueQuad, blurred.moduleCenterQuad)
        assertEquals(.4, blurred.unverifiedTimingMismatch)
        // A sharp image does not show blur, so its failing timing is not excused.
        assertEquals(null, InitialGridEstimator.blurredBoundaryGrid(render(0.0), listOf(choice), RecoveryCancellation.NONE))
        // Near ties between choices stay ambiguous, as for other boundary grids.
        assertEquals(null, InitialGridEstimator.blurredBoundaryGrid(render(.55 * pitch),
            listOf(choice, InitialGridEstimator.BlurChoice(3, trueQuad, .13, .4)), RecoveryCancellation.NONE))
    }

    @Test
    fun aBlurredBoundaryStillRunsTheRemainingGridSearch() {
        val pitch = trueQuad.topLeft.distanceTo(trueQuad.topRight) / (dimension - 1)
        val g = geometry(trueQuad)
        val edge = dimension - .5
        val boundary = ImageQuad(g.moduleToImage(-.5, -.5), g.moduleToImage(edge, -.5),
            g.moduleToImage(edge, edge), g.moduleToImage(-.5, edge))
        var offered = 0
        for (sigma in listOf(.45, .55, .65, .75)) {
            var blurred = false
            var continued = false
            try {
                InitialGridEstimator.estimate(render(sigma * pitch), listOf(boundary),
                    trace = GridEstimationTrace { stage, detail ->
                        if (stage == "BLURRED_BOUNDARY") blurred = true
                        if (stage == "SYMBOL_WINDOW" && detail == "START") {
                            continued = true
                            throw RecoveryCancelledException()
                        }
                    }, unverifiedFallback = true)
            } catch (_: RecoveryCancelledException) { }
            if (blurred) {
                offered++
                assertTrue(continued, "A blurred boundary must not bypass the remaining verified routes")
            }
        }
        assertTrue(offered > 0, "The synthetic fixture must offer at least one blurred boundary")
    }

    @Test
    fun kernelsApplyTheirExactAdjoint() {
        val width = 23; val height = 19
        var state = 5L
        fun next(): Double { state = state * 6364136223846793005L + 1442695040888963407L; return ((state ushr 11) % 1000) / 1000.0 - .5 }
        for (shape in listOf(BlurShape(BlurShape.Kind.GAUSSIAN, .6), BlurShape(BlurShape.Kind.MOTION, 1.7, 33.0),
            BlurShape(BlurShape.Kind.MOTION, 2.4, 150.0))) {
            val kernel = BlurKernel(shape, 4.0)
            val x = DoubleArray(width * height) { next() }; val y = DoubleArray(width * height) { next() }
            val kx = DoubleArray(x.size); val kty = DoubleArray(y.size)
            kernel.apply(x, kx, width, height, adjoint = false)
            kernel.apply(y, kty, width, height, adjoint = true)
            val left = kx.indices.sumOf { kx[it] * y[it] }; val right = x.indices.sumOf { x[it] * kty[it] }
            assertTrue(abs(left - right) < 1e-9 * (abs(left) + 1), "$shape: $left vs $right")
        }
    }

    @Test
    fun dampedLeastSquaresMatchesTheNormalEquations() {
        // 3 unknowns, 5 rows.
        val a = arrayOf(doubleArrayOf(1.0, 2.0, 0.0), doubleArrayOf(0.0, 1.0, 1.0), doubleArrayOf(2.0, 0.0, 1.0),
            doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(0.0, 3.0, -1.0))
        val b = doubleArrayOf(1.0, 2.0, 0.5, -1.0, 3.0)
        val damping = .1
        val x = BlurAwareReadout.cgls(3, 5,
            { v, out -> for (r in 0 until 5) out[r] = (0 until 3).sumOf { a[r][it] * v[it] } },
            { v, out -> for (c in 0 until 3) out[c] = (0 until 5).sumOf { a[it][c] * v[it] } },
            b, null, damping, 20, RecoveryCancellation.NONE)
        val ata = DoubleArray(9) { val r = it / 3; val c = it % 3; (0 until 5).sumOf { k -> a[k][r] * a[k][c] } + if (r == c) damping * damping else 0.0 }
        val atb = DoubleArray(3) { c -> (0 until 5).sumOf { a[it][c] * b[it] } }
        val expected = assertNotNull(BlurAwareReadout.solveSymmetric(ata, atb, 3))
        for (i in 0 until 3) assertTrue(abs(x[i] - expected[i]) < 1e-8, "x=${x.toList()} expected=${expected.toList()}")
    }

    @Test
    fun cancellationStopsTheReading() {
        val image = render(3.0)
        var calls = 0
        val result = runCatching {
            BlurAwareReadout.read(image, geometry(trueQuad), alignmentCenters, false, RecoveryCancellation { ++calls > 5 })
        }
        assertTrue(result.exceptionOrNull() is RecoveryCancelledException)
    }
}
