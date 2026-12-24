package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

class BlurCorrectionRecoveryTest {
    private val payload = "BLUR CORRECTION TEST 2026"
    private val code = Encoder.encode(payload, ErrorCorrectionLevel.L, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
    private val n = code.width
    private val pitch = 9
    private val margin = 4 * pitch
    private val size = n * pitch + 2 * margin

    /**
     * Synthetic photograph: an optional straight shake of [motionModules] at [motionDegrees], Gaussian
     * blur of [sigmaModules], a light gradient and deterministic noise.
     */
    private fun photo(sigmaModules: Double, motionModules: Double = 0.0, motionDegrees: Double = 0.0): LumaImage {
        val sharp = DoubleArray(size * size) { i ->
            val x = (i % size - margin).floorDiv(pitch); val y = (i / size - margin).floorDiv(pitch)
            if (x in 0 until n && y in 0 until n && code[x, y].toInt() == 1) 1.0 else 0.0
        }
        val length = motionModules * pitch; val steps = (length * 4).toInt() + 1
        val dx = kotlin.math.cos(Math.toRadians(motionDegrees)); val dy = kotlin.math.sin(Math.toRadians(motionDegrees))
        val dark = if (length <= 0.0) sharp else DoubleArray(sharp.size) { i ->
            (0 until steps).sumOf { k ->
                val t = (k.toDouble() / (steps - 1) - .5) * length
                sharp[(i / size + t * dy).roundToInt().coerceIn(0, size - 1) * size + (i % size + t * dx).roundToInt().coerceIn(0, size - 1)]
            } / steps
        }
        val sigma = sigmaModules * pitch
        val r = ceil(3 * sigma).toInt()
        val taps = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }.let { t -> t.map { it / t.sum() } }
        val tmp = DoubleArray(dark.size); val blurred = DoubleArray(dark.size)
        for (y in 0 until size) for (x in 0 until size)
            tmp[y * size + x] = (-r..r).sumOf { k -> taps[k + r] * dark[y * size + (x + k).coerceIn(0, size - 1)] }
        for (y in 0 until size) for (x in 0 until size)
            blurred[y * size + x] = (-r..r).sumOf { k -> taps[k + r] * tmp[(y + k).coerceIn(0, size - 1) * size + x] }
        var state = 17L
        return LumaImage(size, size, IntArray(size * size) { i ->
            state = state * 6364136223846793005L + 1442695040888963407L
            val light = 215.0 - 30.0 * (i % size) / size
            (light - (light - 35.0) * blurred[i] + ((state ushr 33) % 7).toInt() - 3).roundToInt().coerceIn(0, 255)
        })
    }

    private val quad: ImageQuad get() {
        val first = margin + (pitch - 1) / 2.0; val last = first + (n - 1) * pitch
        return ImageQuad(PointD(first, first), PointD(last, first), PointD(last, last), PointD(first, last))
    }

    private fun settings() = PreprocessSettings(version = 3, photographicSource = true, automaticThresholds = true,
        manualQuad = quad, logicalGridAssigned = true, confirmedFinderPolarity = FinderPolarity.NORMAL, lmCorrectionEnabled = false)

    private fun detailed(image: LumaImage, settings: PreprocessSettings): List<String?> =
        AutoRecoveryEngine().run(image, profile = SamplingProfile(settings, false)).entries.map { it.candidate.text }

    @Test fun quickRepairOfABlurredPhotoIsReproducedByDetailedBlurCorrection() {
        val image = photo(.6)
        val ordinary = MatrixSampler(image, SamplingProfile(settings(), false)).sample(
            GridGeometry(3, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch.toDouble(), 0.0, quad,
                GeometryModel.MANUAL_PROJECTIVE).reanchored()).first
        val blurProfile = SamplingProfile(settings().copy(blurCorrection = true), false)
        val corrected = MatrixSampler(image, blurProfile).sample(
            GridGeometry(3, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch.toDouble(), 0.0, quad,
                GeometryModel.MANUAL_PROJECTIVE).reanchored()).first
        fun unknown(m: QrMatrix) = (0 until n).sumOf { y -> (0 until n).count { x -> m[x, y].value == ModuleValue.ERASED } }
        fun wrong(m: QrMatrix) = (0 until n).sumOf { y -> (0 until n).count { x ->
            val v = m[x, y].value; v != ModuleValue.ERASED && (v == ModuleValue.ONE) != (code[x, y].toInt() == 1) } }
        assertTrue("ordinary unknown=${unknown(ordinary)} corrected=${unknown(corrected)}", unknown(corrected) * 3 < unknown(ordinary))
        assertTrue("corrected wrong=${wrong(corrected)}", wrong(corrected) <= 2)

        val quick = QuickAutoRecovery().run(image, settings(), AutomaticScanBudget(clockMillis = { 0L }))
        assertEquals(payload, quick.selected?.text)
        val reading = quick.recovery.entries.single { it.candidate.identity() == quick.selected?.identity() }.profile!!.settings
        assertTrue(reading.blurCorrection)
        assertTrue(quick.diagnosticReport == null || quick.diagnosticReport!!.isNotEmpty())

        // Detailed repair with the adopted reading finds the same text.
        val adopted = settings().withBlurReading(reading)
        assertTrue(adopted.blurCorrection)
        assertTrue(payload in detailed(image, adopted))
        // Turning blur correction on in detailed repair, with automatic thresholds, reads the same symbol.
        assertTrue(payload in detailed(image, settings().copy(blurCorrection = true)))
    }

    @Test fun sharpPhotosDoNotSpendTimeOnBlurCorrection() {
        val evidence = BlurAwareReadout.blurEvidence(photo(.05), GridGeometry(3, FinderRole.TOP_LEFT, quad.topLeft.x,
            quad.topLeft.y, pitch.toDouble(), 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored(),
            com.google.zxing.qrcode.decoder.Version.getVersionForNumber(3).alignmentPatternCenters, false)
        assertNotNull(evidence)
        assertFalse("${evidence!!.blur} ratio=${evidence.residualRatio}", QuickAutoRecovery.blurAwareReadingApplies(evidence))
    }

    @Test fun aRefinedGridDoesNotInheritAnEarlierFailedPreview() {
        val cache = BlurGridCache<Double?>()
        var computed = 0
        fun shifted(dx: Double) = ImageQuad(PointD(quad.topLeft.x + dx, quad.topLeft.y), quad.topRight, quad.bottomRight, quad.bottomLeft)
        assertNull(cache.getOrPut(quad, n, false) { computed++; null })
        assertNull(cache.getOrPut(quad, n, false) { error("Identical failed previews are reused") })
        // Even a small refinement may move a failing preview below the acceptance threshold.
        val refined = shifted(.01 * pitch)
        assertEquals(.09, cache.getOrPut(refined, n, false) { computed++; .09 }!!, 0.0)
        assertEquals(2, computed)
        assertEquals(.11, cache.getOrPut(quad, n, true) { .11 }!!, 0.0)
        assertFalse(cache.contains(shifted(.1 * pitch), n, true))
        assertThrows(RecoveryCancelledException::class.java) {
            cache.getOrPut(shifted(5.0 * pitch), n, false) { throw RecoveryCancelledException() }
        }
        assertFalse(cache.contains(shifted(5.0 * pitch), n, false))
        // Exact transposition is still reusable, and polarity stays part of the key.
        val flipped = quad.transposed()
        assertNull(cache.find(flipped, n, true))
        val hit = cache.find(flipped, n, true, transposed = true)
        assertNotNull(hit)
        assertTrue(hit!!.transposed)
        assertEquals(.11, hit.value!!, 0.0)
        assertFalse(cache.find(quad, n, true, transposed = true)!!.transposed)
    }

    @Test fun reusingATransposedReadingDecodesLikeReadingTheTransposedGrid() {
        val image = photo(.25, motionModules = 1.3, motionDegrees = 28.0)
        fun grid(q: ImageQuad) = GridGeometry(3, FinderRole.TOP_LEFT, q.topLeft.x, q.topLeft.y, pitch.toDouble(), 0.0, q,
            GeometryModel.MANUAL_PROJECTIVE).reanchored()
        val direct = BlurCorrectedSampling.read(image, grid(quad), false, { false })!!
        val fresh = BlurCorrectedSampling.read(image, grid(quad.transposed()), false, { false })!!
        val reused = direct.transposed()
        val profile = SamplingProfile(settings().copy(blurCorrection = true, automaticThresholds = false), false)
        for (band in BlurAwareReadout.DEFAULT_BANDS) {
            val pair = BlurCorrectedSampling.thresholds(band)
            val p = profile.copy(settings = profile.settings.copy(blackMax = pair.blackMax, whiteMin = pair.whiteMin))
            fun matrix(r: BlurAwareReadoutResult) =
                MatrixSampler(image, p).sampleObserved(r.geometry, p, BlurCorrectedSampling.observations(r.darkness)).first
            val a = matrix(fresh); val b = matrix(reused)
            for (y in 0 until n) for (x in 0 until n) assertEquals("band=$band ($x,$y)", a[x, y].value, b[x, y].value)
            fun texts(m: QrMatrix) = RecoveryEngine().recoverWithDiagnostics(m, maxFormatMismatches = 5,
                maxKnownDataEccMismatches = 20).candidates.map { it.text }
            assertEquals(texts(a), texts(b))
        }
    }

    /** Low contrast outside the Finders leaves more modules unknown in the wider bands. */
    private fun lowContrast(percent: Int): LumaImage = photo(.6).let { sharp -> LumaImage(size, size, IntArray(size * size) { i ->
        val x = (i % size - margin).floorDiv(pitch); val y = (i / size - margin).floorDiv(pitch)
        val finder = x < 9 && y < 9 || x >= n - 9 && y < 9 || x < 9 && y >= n - 9
        if (x in 0 until n && y in 0 until n && !finder) 125 + (sharp.pixels[i] - 125) * percent / 100 else sharp.pixels[i]
    }) }

    /** The first blur-corrected reading: unknown modules and the recorded stop of each band. */
    private fun bands(report: String): List<Pair<Int, String>> {
        val lines = report.substringAfter("BAND ").substringBefore("BLUR_READOUT: END").lines()
        fun values(event: String, key: String) = lines.filter { "DECODE: $event" in it }.map { Regex("$key=(\\w+)").find(it)!!.groupValues[1] }
        return values("START", "unknown").map { it.toInt() }.zip(values("END", "stop"))
    }

    @Test fun bandsAfterAReportableOneFinishDespiteTheWorkLimit() {
        val trace = AutomaticScanTrace { 0L }
        val result = QuickAutoRecovery().run(lowContrast(62), settings(),
            AutomaticScanBudget(clockMillis = { 0L }, trace = trace, decodeCheckLimit = { 0L }))
        val bands = bands(trace.report())
        assertEquals(BlurAwareReadout.DEFAULT_BANDS.size, bands.size)
        assertTrue("$bands", bands.any { it.first * 2 > n * n })
        assertTrue("$bands", bands.all { it.second == "NONE" })
        assertEquals(payload, result.selected?.text)
    }

    @Test fun aStopDuringTheLastBandPreventsASelectionFromEarlierBands() {
        val image = lowContrast(62)
        for (userStop in listOf(false, true)) {
            val trace = AutomaticScanTrace { 0L }
            // Both stops begin when the decoding of the last band starts.
            fun lastBandStarted() = "DECODE: START" in trace.report().substringAfter("BAND ${BlurAwareReadout.DEFAULT_BANDS.last()} ", "")
            val result = QuickAutoRecovery().run(image, settings(), AutomaticScanBudget(trace = trace,
                clockMillis = { if (!userStop && lastBandStarted()) AutomaticScanBudget.REPAIR_MILLIS else 0L },
                stopRequested = { userStop && lastBandStarted() }))
            val bands = bands(trace.report())
            assertEquals("$bands", listOf("NONE", "NONE", if (userStop) "STOP_REQUESTED" else "TOTAL_TIME_LIMIT"), bands.map { it.second })
            assertNull(result.selected)
            assertEquals(if (userStop) QuickAutoFailureReason.INTERRUPTED else QuickAutoFailureReason.TIME_LIMIT, result.failureReason)
            // Candidates of the finished bands stay available.
            assertTrue(result.recovery.entries.any { it.candidate.text == payload })
        }
    }

    @Test fun oneReportingBandSufficesUnlessBandsDisagree() {
        assertNull(QuickAutoRecovery.blurBandChoice(emptyList(), emptyList()))
        assertEquals(0, QuickAutoRecovery.blurBandChoice(listOf("A"), listOf(false)))
        // The automatic-threshold band is preferred so that detailed repair keeps automatic thresholds.
        assertEquals(1, QuickAutoRecovery.blurBandChoice(listOf("A", "A"), listOf(false, true)))
        assertEquals(0, QuickAutoRecovery.blurBandChoice(listOf("A", "A"), listOf(false, false)))
        // Different sole candidates in two bands are not a unique result.
        assertNull(QuickAutoRecovery.blurBandChoice(listOf("A", "B"), listOf(true, false)))
        // Neither is a sole candidate while another band is unfinished.
        assertNull(QuickAutoRecovery.blurBandChoice(listOf("A"), listOf(true), unfinishedBand = true))
    }

    @Test fun automaticBlurThresholdsAreTheMiddleUnknownBand() {
        assertEquals(ThresholdPair(64, 191), BlurCorrectedSampling.AUTOMATIC_THRESHOLDS)
        assertEquals(ThresholdPair(89, 166), BlurCorrectedSampling.thresholds(.15))
        val observations = BlurCorrectedSampling.observations(doubleArrayOf(-.2, 0.0, .5, 1.0, 1.3))
        assertEquals(listOf(255.0, 255.0, 127.5, 0.0, 0.0), observations.map { it!!.mean })
        // Manual thresholds are kept unless automatic blur thresholds reproduce them.
        val base = PreprocessSettings(automaticThresholds = true)
        assertTrue(base.withBlurReading(base.copy(blackMax = 64, whiteMin = 191)).automaticThresholds)
        val narrow = base.withBlurReading(base.copy(blackMax = 89, whiteMin = 166))
        assertFalse(narrow.automaticThresholds)
        assertEquals(89 to 166, narrow.blackMax to narrow.whiteMin)
    }
}
