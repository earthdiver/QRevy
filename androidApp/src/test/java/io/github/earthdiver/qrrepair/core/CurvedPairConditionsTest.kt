package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** Bent symbols with one covered Finder under conditions other than those of [CurvedPairSearchTest]. */
class CurvedPairConditionsTest {
    private val pitch = 6.0

    /** [vertical] bends the columns instead of the rows. A mirrored symbol has its rows and columns exchanged. */
    private inner class Symbol(val version: Int, val mirrored: Boolean = false, val vertical: Boolean = false, val amplitude: Double = 1.4,
        val holes: Int = 0, seed: Int = 1) {
        val text = "Bent symbol of version $version"
        private val code = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.QR_VERSION to version)).matrix
        val n = code.width; val last = n - 1.0
        private val span = last * pitch; private val size = (n * pitch * 1.25).toInt(); private val o = size * .1
        private val flat = Homography.fromCorrespondences(listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)),
            listOf(PointD(o, o), PointD(o + span, o + .03 * span), PointD(o + .96 * span, o + span), PointD(o - .02 * span, o + .97 * span)))
        private val inverse = flat.inverse()
        private val random = Random(seed)
        private val damage = List(holes) { random.nextInt(9, n - 9) to random.nextInt(9, n - 9) }
        private fun bend(t: Double) = amplitude * sin(2 * PI * t / last)
        fun truth(x: Double, y: Double) = if (vertical) flat.map(x + bend(y), y) else flat.map(x, y + bend(x))
        val corners get() = ImageQuad(truth(0.0, 0.0), truth(last, 0.0), truth(last, last), truth(0.0, last))

        /** [alignment] replaces black and white of the lower-right alignment pattern. */
        fun render(covered: FinderRole?, alignment: Pair<Int, Int>? = null) = LumaImage(size, size, IntArray(size * size) { index ->
            var sum = 0
            for (j in 0..1) for (i in 0..1) {
                val p = inverse.map(index % size + (i - .5) / 2, index / size + (j - .5) / 2)
                val u = floor(p.x - (if (vertical) bend(p.y) else 0.0) + .5).toInt()
                val v = floor(p.y - (if (vertical) 0.0 else bend(p.x)) + .5).toInt()
                val x = if (mirrored) v else u; val y = if (mirrored) u else v
                val finder = when { x !in 0 until n || y !in 0 until n -> null; x < 8 && y < 8 -> FinderRole.TOP_LEFT
                    x >= n - 8 && y < 8 -> FinderRole.TOP_RIGHT; x < 8 && y >= n - 8 -> FinderRole.BOTTOM_LEFT; else -> null }
                val black = x in 0 until n && y in 0 until n && code[x, y].toInt() == 1
                sum += when {
                    finder != null && finder == covered || damage.any { abs(it.first - x) <= 2 && abs(it.second - y) <= 2 } -> 128
                    alignment != null && x in n - 9..n - 5 && y in n - 9..n - 5 -> if (black) alignment.first else alignment.second
                    else -> if (black) 20 else 235
                }
            }
            sum / 4
        })
    }

    private fun estimate(image: LumaImage, trace: GridEstimationTrace? = null, cancellation: RecoveryCancellation = RecoveryCancellation.NONE) =
        InitialGridEstimator.estimate(image, emptyList(), cancellation, trace, GridSearchOrder.OUTLINES_FIRST)
    private fun quick(image: LumaImage, grid: InitialGridEstimate?): QuickAutoRecoveryResult = QuickAutoRecovery().run(image,
        PreprocessSettings(automaticThresholds = true).withInitialGrid(grid).copy(photographicSource = true).withInitialErrorLimits(),
        AutomaticScanBudget(clockMillis = { 0L }, trace = AutomaticScanTrace()))

    @Test fun largerAndVerticallyBentSymbolsAreRead() {
        for ((symbol, covered) in listOf(Symbol(10) to FinderRole.BOTTOM_LEFT, Symbol(10, vertical = true) to FinderRole.TOP_LEFT,
            Symbol(20, vertical = true) to FinderRole.TOP_RIGHT, Symbol(4, vertical = true) to FinderRole.TOP_LEFT)) {
            val name = "version=${symbol.version} vertical=${symbol.vertical} covered=$covered"
            val image = symbol.render(covered); val grid = requireNotNull(estimate(image)) { name }
            assertEquals(name, symbol.version, grid.version); assertNotNull(name, grid.curvedGrid)
            for ((a, b) in grid.moduleCenterQuad.asList().zip(symbol.corners.asList())) assertTrue("$name $a $b", a.distanceTo(b) < pitch)
            assertEquals(name, symbol.text, quick(image, grid).selected?.text)
        }
    }

    @Test fun quickRepairReadsTheFollowedGridOfAMirroredSymbol() {
        for (version in listOf(4, 7)) for (covered in FinderRole.entries) {
            val symbol = Symbol(version, mirrored = true); val image = symbol.render(covered); val name = "version=$version covered=$covered"
            val grid = requireNotNull(estimate(image)) { name }
            val result = quick(image, grid)
            assertEquals(name, symbol.text, result.selected?.text)
            assertFalse(name, "ORIENTATION_CORRECTION" in result.diagnosticReport!!)
            // The selected reading hands the mirrored corners on, with which detailed repair finds the same grid again.
            val settings = PreprocessSettings(photographicSource = true).withInitialGrid(grid).copy(photographicSource = true).withSelectedReading(result)
            assertTrue(name, settings.mirroredInput)
            assertEquals(name, result.selectedEntry!!.attempt.hypothesis.geometry, settings.previewGeometry)
            assertEquals(name, settings.previewGeometry!!.moduleCenterQuad(), settings.manualQuad)
        }
    }

    /** Detailed repair reaches the mirrored grid by its own setting, without quick repair. */
    @Test fun detailedRepairOffersTheFollowedGridOfAMirroredSymbol() {
        for (covered in FinderRole.entries) {
            val symbol = Symbol(4, mirrored = true); val image = symbol.render(covered); val name = "covered=$covered"
            val plain = PreprocessSettings(automaticThresholds = true).withInitialGrid(requireNotNull(estimate(image)) { name })
            val settings = plain.copy(mirroredInput = true, manualQuad = plain.manualQuad!!.transposed())
            val followed = requireNotNull(settings.followedGrid()) { name }
            assertEquals(name, plain.followedGrid(), followed.transposed())
            for (x in 0..32 step 8) for (y in 0..32 step 8) assertTrue(name, followed.moduleToImage(x.toDouble(), y.toDouble())
                .distanceTo(plain.followedGrid()!!.moduleToImage(y.toDouble(), x.toDouble())) < 1e-6)
            val quad = settings.manualQuad!!; val profile = SamplingProfile(settings, false)
            val base = GridGeometry(4, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
            assertTrue(name, followed in CurvedGridDetector(image, profile).candidates(base, followed = followed))
            fun texts(grid: GridGeometry) = RecoveryEngine().recoverWithDiagnostics(MatrixSampler(image, profile).sample(grid).first,
                RecoveryRequest.fromSettings(settings, 4)).candidates.map { it.text }
            assertTrue(name, symbol.text in texts(followed)); assertFalse(name, symbol.text in texts(plain.followedGrid()!!))
        }
    }

    /** A bent grid can lie on the alignment pattern and still be wrong elsewhere. */
    @Test fun theFlatGridIsRepairedWhenTheBentGridGivesNoResult() {
        val symbol = Symbol(4, amplitude = 0.0); val quad = symbol.corners
        val flat = GridGeometry(4, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        val kept = listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, .75 to .75, .88 to .75, .75 to .88, .88 to .88, .8125 to .8125)
        val wrong = flat.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp(
            kept.map { (x, y) -> WarpLandmark(PointD(x, y), PointD(0.0, 0.0)) } + WarpLandmark(PointD(.35, .45), PointD(13.0, 13.0))))
        for (tones in listOf(127 to 129, 100 to 150)) {
            val image = symbol.render(FinderRole.TOP_RIGHT, tones)
            val settings = PreprocessSettings(version = 4, manualQuad = quad, lmCorrectionEnabled = true, distortionCorrection = true,
                blackMax = 96, whiteMin = 160, previewGeometry = wrong).withInitialErrorLimits()
            val profile = SamplingProfile(settings, false)
            assertTrue("$tones", showsAlignmentPattern(image, profile, wrong))
            assertTrue("$tones", needsUncorrectedGridVerification(image, profile, flat))
            val result = AutoRecoveryEngine().run(image, profile = profile)
            assertEquals("$tones", listOf(wrong, flat), result.testedHypotheses.map { it.geometry })
            assertEquals("$tones", listOf(symbol.text), result.entries.map { it.candidate.text }.distinct())
        }
    }

    @Test fun aStopRequestEndsTheListOfFinderPairs() {
        val image = Symbol(10).render(FinderRole.BOTTOM_LEFT); val stages = mutableListOf<String>(); var stopped = false
        assertThrows(RecoveryCancelledException::class.java) {
            estimate(image, { stage, detail -> stages += stage; if (stage == "CURVED_PAIR" && detail.startsWith("START")) stopped = true }, { stopped })
        }
        assertTrue("CURVED_PAIR" in stages); assertFalse("PAIR_CANDIDATES" in stages)
    }

    /** Here only the trials with payload assumptions read the symbol, which no generated grid needs to repeat. */
    @Test fun laterTrialsOfQuickRepairUseTheFollowedGridAsWell() {
        val symbol = Symbol(4, holes = 10, seed = 16); val image = symbol.render(FinderRole.entries[1])
        val grid = requireNotNull(estimate(image)); val result = quick(image, grid)
        assertEquals(symbol.text, result.selected?.text)
        assertNotEquals(AutomaticScanAssumption.NONE, result.assumption)
        assertEquals(grid.curvedGrid!!.moduleCenterQuad(), result.selectedEntry!!.attempt.hypothesis.geometry.moduleCenterQuad())
        assertFalse("CURVE_TRACKING" in result.diagnosticReport!!)
    }
}
