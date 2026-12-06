package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

class GridThresholdEstimatorTest {
    private val code = Encoder.encode("Global thresholds", ErrorCorrectionLevel.M,
        mapOf(EncodeHintType.QR_VERSION to 2)).matrix!!
    private val n = code.width
    private val geometry = GridGeometry(2, FinderRole.TOP_LEFT, 32.0, 32.0, 8.0, 0.0)
    private val automatic = SamplingProfile(PreprocessSettings(version = 2, automaticThresholds = true), false)

    private fun image(tone: (x: Int, y: Int, black: Boolean) -> Int): LumaImage {
        val size = (n + 1) * 8
        return LumaImage(size, size, IntArray(size * size) { i ->
            val x = ((i % size - 4) / 8).coerceIn(0, n - 1)
            val y = ((i / size - 4) / 8).coerceIn(0, n - 1)
            tone(x, y, code[x, y].toInt() == 1)
        })
    }

    private fun assertTruth(matrix: QrMatrix) {
        for (y in 0 until n) for (x in 0 until n) assertEquals("$x,$y", code[x, y].toInt(), matrix[x, y].value.bitOrNull())
    }

    private fun edgeGeometry(x: Double, y: Double) =
        GridGeometry(1, FinderRole.TOP_LEFT, x + 12.0, y + 12.0, 4.0, 0.0)

    @Test fun photographicMarginsMeasureTheLeastStableWindowAndSkipUnknownCells() {
        val source = image { _, _, black -> if (black) 0 else 255 }
        val settings = PreprocessSettings(version = 2, photographicSource = true, blackMax = 96, whiteMin = 160)
        val profile = SamplingProfile(settings, false)
        val observations = GridThresholdEstimator.observe(source, geometry, false)
        observations[0] = ModuleObservation(90.0, 84.0, 94.0)
        observations[1] = ModuleObservation(167.0, 161.0, 173.0)
        observations[2] = ModuleObservation(127.0, 115.0, 140.0)
        val sampler = MatrixSampler(source, profile)
        val matrix = sampler.sampleObserved(geometry, profile, observations).first
        assertEquals(2, matrix.imageMargin(0, 0))
        assertEquals(1, matrix.imageMargin(1, 0))
        assertEquals(-1, matrix.imageMargin(2, 0))
        assertFalse(sampler.sampleObserved(geometry, profile.copy(settings = settings.copy(photographicSource = false)),
            observations).first.hasImageMargins)
    }

    @Test fun partialEdgeWindowsAverageOnlyValidSamplesInBothPolarities() {
        for (tone in listOf(0, 100, 255)) for (inverted in listOf(false, true)) {
            val image = LumaImage(100, 100, IntArray(10000) { tone })
            for ((x, y) in listOf(.5 to 10.0, 98.5 to 10.0, 10.0 to .5, 10.0 to 98.5)) {
                val observation = GridThresholdEstimator.observe(image, edgeGeometry(x, y), inverted)[0]
                assertNotNull("$x,$y", observation)
                val expected = if (inverted) 255.0 - tone else tone.toDouble()
                assertEquals(expected, observation!!.mean, 1e-9)
                assertEquals(expected, observation.low, 1e-9)
                assertEquals(expected, observation.high, 1e-9)
            }
        }
    }

    @Test fun partialWindowMeanDoesNotReplicateEdgePixels() {
        val image = LumaImage(100, 100, IntArray(10000) { it % 100 })
        val left = GridThresholdEstimator.observe(image, edgeGeometry(.5, 10.0), false)[0]!!
        // The central x positions are -.14, .5, 1.14; only the latter two have image evidence.
        assertEquals(.82, left.mean, 1e-9)
        val right = GridThresholdEstimator.observe(image, edgeGeometry(98.5, 10.0), false)[0]!!
        assertEquals(99 - .82, right.mean, 1e-9)
    }

    @Test fun outsideCentersAndInsufficientShiftedCoverageRemainUnknown() {
        val image = LumaImage(100, 100, IntArray(10000) { 0 })
        for ((x, y) in listOf(-.1 to 10.0, 100.0 to 10.0, 10.0 to -.1, 10.0 to 100.0,
            .2 to 10.0, 98.8 to 10.0, .5 to .5, 98.5 to 98.5, 99.9 to 10.0)) {
            assertNull("$x,$y", GridThresholdEstimator.observe(image, edgeGeometry(x, y), false)[0])
        }
    }

    @Test fun partialCoverageSamplingPreservesUnknownBandAndMissingEvidence() {
        for (automaticThresholds in listOf(false, true)) for (tone in listOf(0, 128, 255)) {
            val image = LumaImage(100, 100, IntArray(10000) { tone })
            val profile = SamplingProfile(PreprocessSettings(version = 1, blackMax = 96, whiteMin = 160,
                automaticThresholds = automaticThresholds), false)
            val sampler = MatrixSampler(image, profile)
            val expected = when (tone) { 0 -> ModuleValue.ONE; 255 -> ModuleValue.ZERO; else -> ModuleValue.ERASED }
            assertEquals(expected, sampler.sample(edgeGeometry(.5, 10.0)).first[0, 0].value)
            assertEquals(ModuleValue.ERASED, sampler.sample(edgeGeometry(.2, 10.0)).first[0, 0].value)
        }
    }

    @Test fun finderRefinementUsesGridThresholdsWhenTheImageWidePairDoesNotSeparateTheFinder() {
        val source = image { _, _, black -> if (black) 111 else 123 }
        val inverse = LumaImage(source.width, source.height, source.pixels.map { 255 - it }.toIntArray())
        val settings = automatic.settings.copy(manualQuad = geometry.moduleCenterQuad(),
            provisionalBlackMax = 40, provisionalWhiteMin = 80, quietZoneCorrection = false)
        val hint = geometry.moduleToImage(3.0, 3.0)
        val normal = requireNotNull(refineFinder(source, settings, hint))
        val inverted = requireNotNull(refineFinder(inverse,
            settings.copy(provisionalBlackMax = 175, provisionalWhiteMin = 215), hint))
        assertEquals(FinderPolarity.NORMAL, normal.polarity)
        assertEquals(FinderPolarity.INVERTED, inverted.polarity)
        assertEquals(normal.centerX, inverted.centerX, .001)
        assertEquals(normal.centerY, inverted.centerY, .001)
    }

    @Test fun invertedGridHistogramPreservesGrayErasuresAndDataBits() {
        val source = image { x, y, black ->
            if (QrFunctionMask.isFunction(2, x, y)) 60 else if (black) 20 else 100
        }
        val inverse = LumaImage(source.width, source.height, source.pixels.map { 255 - it }.toIntArray())
        val normal = automatic.copy(settings = automatic.settings.copy(provisionalBlackMax = 40, provisionalWhiteMin = 80))
        val inverted = SamplingProfile(normal.settings.copy(provisionalBlackMax = 175, provisionalWhiteMin = 215), true)
        val a = MatrixSampler(source, normal).sample(geometry)
        val b = MatrixSampler(inverse, inverted).sample(geometry)
        assertTrue(a.second.thresholds!!.blackMax in 20 until 60)
        assertTrue(a.second.thresholds!!.whiteMin in 61..100)
        assertEquals(a.second, b.second)
        for (y in 0 until n) for (x in 0 until n) {
            assertEquals(a.first[x, y], b.first[x, y])
            if (QrFunctionMask.isFunction(2, x, y)) assertEquals(ModuleValue.ERASED, b.first[x, y].value)
            else assertEquals(code[x, y].toInt(), b.first[x, y].value.bitOrNull())
        }
    }

    @Test fun narrowButStableBlackWhiteSeparationRemainsReadable() {
        val source = image { _, _, black -> if (black) 111 else 123 }
        val (matrix, stats) = MatrixSampler(source, automatic).sample(geometry)
        assertTruth(matrix)
        assertEquals(stats.thresholds!!.blackMax + 1, stats.thresholds.whiteMin)
        assertTrue(stats.thresholds.blackMax in 112..121)
    }

    @Test fun smoothSeparatedIlluminationGradientUsesOneSharedBoundary() {
        val source = image { x, _, black -> (if (black) 18 else 139) + x * 4 }
        assertTruth(MatrixSampler(source, automatic).sample(geometry).first)
    }

    @Test fun overlappingIlluminationRangesAbstainInsteadOfForcingKnownBits() {
        val source = image { x, _, black -> (if (black) 20 else 100) + x * 5 }
        val (matrix, stats) = MatrixSampler(source, automatic).sample(geometry)
        assertTrue(stats.thresholds!!.whiteMin - stats.thresholds.blackMax > 20)
        var unknown = 0
        for (y in 0 until n) for (x in 0 until n) {
            val bit = matrix[x, y].value.bitOrNull()
            if (bit == null) unknown++ else assertEquals(code[x, y].toInt(), bit)
        }
        assertTrue(unknown > 0 && unknown < n * n)
    }

    @Test fun grayCoverIsUnknownWithoutUsingPayloadCellsAsTrainingLabels() {
        val source = image { x, y, black -> if (x in 9..15 && y in 9..15) 128 else if (black) 20 else 230 }
        val matrix = MatrixSampler(source, automatic).sample(geometry).first
        for (y in 0 until n) for (x in 0 until n) {
            if (x in 9..15 && y in 9..15) assertEquals("$x,$y", ModuleValue.ERASED, matrix[x, y].value)
            else assertEquals("$x,$y", code[x, y].toInt(), matrix[x, y].value.bitOrNull())
        }
    }

    @Test fun shadowedWhiteWithSupportInSeparateRegionsStaysWhite() {
        val source = image { x, _, black -> if (black) 20 else if (x < n / 2) 112 else 230 }
        assertTruth(MatrixSampler(source, automatic).sample(geometry).first)
    }

    @Test fun unsupportedGridUsesOriginalProvisionalPairRegardlessOfPreviousEffectivePair() {
        val source = LumaImage(220, 220, IntArray(220 * 220) { 176 })
        val settings = automatic.settings.copy(blackMax = 30, whiteMin = 90, provisionalBlackMax = 80, provisionalWhiteMin = 220)
        val first = MatrixSampler(source, SamplingProfile(settings, false)).sample(geometry)
        val second = MatrixSampler(source, SamplingProfile(settings.copy(blackMax = 190, whiteMin = 240), false)).sample(geometry)
        assertEquals(ThresholdPair(80, 220), first.second.thresholds)
        assertEquals(first.second, second.second)
        for (y in 0 until n) for (x in 0 until n) assertEquals(ModuleValue.ERASED, first.first[x, y].value)
    }

    @Test fun sparseVisibleFunctionCellsUseTheGridThreeToneHistogram() {
        fun covered(x: Int, y: Int) = QrFunctionMask.isFunction(2, x, y) && Coord(x, y) !in setOf(Coord(0, 0), Coord(1, 1))
        val source = image { x, y, black -> if (covered(x, y)) 176 else if (black) 0 else 255 }
        val profile = automatic.copy(settings = automatic.settings.copy(provisionalBlackMax = 80, provisionalWhiteMin = 220))
        val (matrix, stats) = MatrixSampler(source, profile).sample(geometry)
        assertTrue(stats.thresholds!!.blackMax in 0 until 176)
        assertTrue(stats.thresholds.whiteMin in 177..255)
        for (y in 0 until n) for (x in 0 until n) {
            if (covered(x, y)) assertEquals(ModuleValue.ERASED, matrix[x, y].value)
            else assertEquals(code[x, y].toInt(), matrix[x, y].value.bitOrNull())
        }
    }

    @Test fun isolatedFunctionDamageDoesNotSetTheThresholdForIntactCells() {
        for (damaged in listOf(Coord(0, 0), Coord(1, 1), Coord(10, 6), Coord(6, 10),
            Coord(18, 18), Coord(17, 18))) {
            val source = image { x, y, black ->
                if (Coord(x, y) == damaged) { if (black) 245 else 10 } else if (black) 20 else 230
            }
            val (matrix, stats) = MatrixSampler(source, automatic).sample(geometry)
            assertTrue("$damaged: ${stats.thresholds}", stats.thresholds!!.blackMax in 21..228)
            for (y in 0 until n) for (x in 0 until n) if (Coord(x, y) != damaged)
                assertEquals("damage=$damaged cell=$x,$y", code[x, y].toInt(), matrix[x, y].value.bitOrNull())
            // Excluding a calibrator neither erases it nor substitutes its template bit.
            assertEquals(1 - code[damaged.x, damaged.y].toInt(), matrix[damaged.x, damaged.y].value.bitOrNull())
        }
    }

    @Test fun blurOfIsolatedPatternCellsStillContributesToTheSharedBoundary() {
        val source = image { x, y, black ->
            when {
                (x == 6 && y in 8..16) || (y == 6 && x in 8..16) -> if (black) 150 else 200
                x == 18 && y == 18 -> 150
                else -> if (black) 20 else 230
            }
        }
        // Timing cells and the alignment center differ from connected black cells even without damage.
        assertTruth(MatrixSampler(source, automatic).sample(geometry).first)
    }

    @Test fun moderateShadowsRetainTheirWhiteToneAsCalibrationEvidence() {
        for (side in listOf(1, 3, 8)) for (white in listOf(65, 105)) {
            val source = image { x, y, black ->
                val tone = if (black) 20 else 230
                if (x in 7 until 7 + side && y in 7 until 7 + side) (tone * white / 230.0).roundToInt() else tone
            }
            val matrix = MatrixSampler(source, automatic).sample(geometry).first
            for (y in 0 until n) for (x in 0 until n) {
                val bit = matrix[x, y].value.bitOrNull()
                assertTrue("side=$side white=$white cell=$x,$y", bit == null || bit == code[x, y].toInt())
                if (x !in 7 until 7 + side || y !in 7 until 7 + side)
                    assertEquals(code[x, y].toInt(), bit)
            }
        }
    }

    @Test fun blurredMisalignedCellsAreNotForcedToTheOppositeBit() {
        val qr = Encoder.encode("QR-0", ErrorCorrectionLevel.M,
            mapOf(EncodeHintType.QR_VERSION to 1)).matrix!!
        for (pitch in listOf(3, 6)) for (lowContrast in listOf(false, true)) {
            val dimension = qr.width
            val size = (dimension + 8) * pitch
            val margin = 4 * pitch
            val raw = DoubleArray(size * size) { i ->
                val x = Math.floorDiv(i % size - margin, pitch)
                val y = Math.floorDiv(i / size - margin, pitch)
                val black = x in 0 until dimension && y in 0 until dimension && qr[x, y].toInt() == 1
                if (lowContrast) { if (black) 111.0 else 123.0 } else if (black) 20.0 else 230.0
            }
            val sigma = .4 * pitch
            val radius = ceil(3 * sigma).toInt()
            val kernel = DoubleArray(2 * radius + 1) { val x = (it - radius).toDouble(); exp(-x * x / (2 * sigma * sigma)) }
            val weight = kernel.sum()
            val horizontal = DoubleArray(raw.size) { i ->
                (-radius..radius).sumOf { k -> raw[(i / size) * size + (i % size + k).coerceIn(0, size - 1)] * kernel[k + radius] } / weight
            }
            val pixels = IntArray(raw.size) { i ->
                ((-radius..radius).sumOf { k -> horizontal[(i / size + k).coerceIn(0, size - 1) * size + i % size] * kernel[k + radius] } / weight).roundToInt()
            }
            val source = LumaImage(size, size, pixels)
            val grid = GridGeometry(1, FinderRole.TOP_LEFT, margin + 3.8 * pitch - .5,
                margin + 3.2 * pitch - .5, pitch.toDouble(), 0.0)
            val profile = automatic.copy(settings = automatic.settings.copy(version = 1))
            val matrix = MatrixSampler(source, profile).sample(grid).first
            var readable = 0
            for (y in 0 until dimension) for (x in 0 until dimension) {
                val bit = matrix[x, y].value.bitOrNull() ?: continue
                readable++
                assertEquals("pitch=$pitch lowContrast=$lowContrast cell=$x,$y", qr[x, y].toInt(), bit)
            }
            assertTrue(readable > 0)
        }
    }

    @Test fun missingFinderAndTornTimingDoNotPullIntactWhiteIntoTheUnknownBand() {
        val version = 3
        val qr = Encoder.encode("Synthetic diagonal occlusion", ErrorCorrectionLevel.M,
            mapOf(EncodeHintType.QR_VERSION to version)).matrix!!
        val dimension = qr.width
        val pitch = 8
        val size = (dimension + 1) * pitch
        val source = LumaImage(size, size, IntArray(size * size) { i ->
            val mx = (i % size - 4.0) / pitch
            val my = (i / size - 4.0) / pitch
            val x = kotlin.math.floor(mx).toInt().coerceIn(0, dimension - 1)
            val y = kotlin.math.floor(my).toInt().coerceIn(0, dimension - 1)
            when {
                mx + my < 17.0 -> 0
                mx + my < 19.1 -> 245
                qr[x, y].toInt() == 1 -> 20
                else -> 230
            }
        })
        val profile = automatic.copy(settings = automatic.settings.copy(version = version))
        val grid = GridGeometry(version, FinderRole.TOP_LEFT, 32.0, 32.0, pitch.toDouble(), 0.0)
        val matrix = MatrixSampler(source, profile).sample(grid).first
        for (y in 0 until dimension) for (x in 0 until dimension) if (x + y >= 21)
            assertEquals("$x,$y", qr[x, y].toInt(), matrix[x, y].value.bitOrNull())
    }

    @Test fun labelAcrossOneFinderDoesNotWidenTheSharedUnknownBand() {
        // A label covers part of the lower-left Finder's top ring; its shadow grades the rest of
        // that Finder. The covered black cells are brighter than the paper elsewhere.
        val shadow = mapOf(18 to 150, 19 to 150, 20 to 120, 21 to 90, 22 to 60, 23 to 30)
        val source = image { x, y, black ->
            when {
                x in 0..4 && y == 18 -> 245
                x in 0..6 && y in 18..24 && black -> shadow[y] ?: 20
                black -> 20
                else -> 230
            }
        }
        val (matrix, stats) = MatrixSampler(source, automatic).sample(geometry)
        assertTrue("${stats.thresholds}", stats.thresholds!!.whiteMin <= 230)
        for (y in 0 until n) for (x in 0 until n) if (x !in 0..7 || y !in 17..24)
            assertEquals("$x,$y", code[x, y].toInt(), matrix[x, y].value.bitOrNull())
    }

    @Test fun displacedBinaryGridDoesNotInventGrayTonesForFallbackThresholds() {
        val source = image { _, _, black -> if (black) 0 else 255 }
        val shifts = listOf(-4.8 to 0.0, 4.8 to 0.0, 0.0 to -4.8, 0.0 to 4.8)
        for (inverted in listOf(false, true)) {
            val input = if (inverted) LumaImage(source.width, source.height,
                source.pixels.map { 255 - it }.toIntArray()) else source
            val profile = automatic.copy(inverted = inverted)
            for ((dx, dy) in shifts) {
                val displaced = geometry.copy(finderCenterX = geometry.finderCenterX + dx,
                    finderCenterY = geometry.finderCenterY + dy)
                val (matrix, stats) = MatrixSampler(input, profile).sample(displaced)
                assertEquals("shift=$dx,$dy inverted=$inverted", ThresholdPair(127, 128), stats.thresholds)
                val manual = profile.copy(settings = profile.settings.copy(automaticThresholds = false,
                    blackMax = 127, whiteMin = 128))
                val expected = MatrixSampler(input, manual).sample(displaced).first
                for (y in 0 until n) for (x in 0 until n)
                    assertEquals("$x,$y", expected[x, y].value, matrix[x, y].value)
            }
        }
    }

    @Test fun gridHistogramFollowsTheCurrentGeometryWithoutUsingTheBackgroundOrPreviousThresholds() {
        val left = image { x, y, black -> if (QrFunctionMask.isFunction(2, x, y)) 60 else if (black) 20 else 100 }
        val width = left.width * 2
        val source = LumaImage(width, left.height, IntArray(width * left.height) { i ->
            val x = i % width
            left.pixels[(i / width) * left.width + x % left.width] + if (x < left.width) 0 else 120
        })
        val shifted = GridGeometry(2, FinderRole.TOP_LEFT, 32.0 + left.width, 32.0, 8.0, 0.0)
        val profile = automatic.copy(settings = automatic.settings.copy(provisionalBlackMax = 1, provisionalWhiteMin = 254))
        val a = MatrixSampler(source, profile).sample(geometry)
        val b = MatrixSampler(source, profile).sample(shifted)
        assertTrue(a.second.thresholds!!.whiteMin < 120)
        assertTrue(b.second.thresholds!!.blackMax > 120)
        for (y in 0 until n) for (x in 0 until n) {
            assertEquals(a.first[x, y].value, b.first[x, y].value)
            if (QrFunctionMask.isFunction(2, x, y)) assertEquals(ModuleValue.ERASED, b.first[x, y].value)
            else assertEquals(code[x, y].toInt(), b.first[x, y].value.bitOrNull())
        }
    }

    @Test fun manualThresholdRoundTripReproducesAutomaticCellsConfidenceAndMargins() {
        val sources = listOf(
            image { x, y, black -> if (x == 0 && y == 0) 245 else if (black) 20 else 230 },
            image { x, y, black -> if (x < 8 && y < 8) 128 else if (black) 20 else 230 },
            image { x, y, black -> if (QrFunctionMask.isFunction(2, x, y)) 60 else if (black) 20 else 100 },
            image { x, _, black -> (if (black) 20 else 100) + 5 * x },
        )
        for (original in sources) for (inverted in listOf(false, true)) {
            val source = if (inverted) LumaImage(original.width, original.height,
                original.pixels.map { 255 - it }.toIntArray()) else original
            val profile = automatic.copy(settings = automatic.settings.copy(photographicSource = true), inverted = inverted)
            val sampler = MatrixSampler(source, profile)
            val (expected, stats) = sampler.sample(geometry)
            val pair = requireNotNull(stats.thresholds)
            val manual = profile.copy(settings = profile.settings.copy(automaticThresholds = false,
                blackMax = pair.blackMax, whiteMin = pair.whiteMin))
            // An intervening manual setting must not leave hidden state in classification.
            MatrixSampler(source, manual.copy(settings = manual.settings.copy(blackMax = 1, whiteMin = 254))).sample(geometry)
            val (actual, actualStats) = MatrixSampler(source, manual).sample(geometry)
            assertEquals(stats, actualStats)
            for (y in 0 until n) for (x in 0 until n) {
                assertEquals("$x,$y", expected[x, y], actual[x, y])
                assertEquals(expected.imageMargin(x, y), actual.imageMargin(x, y))
            }
        }
    }

    @Test fun manualPairIsKeptEvenWhenAutomaticEstimateWouldDiffer() {
        val source = image { _, _, black -> if (black) 111 else 123 }
        val manual = automatic.copy(settings = automatic.settings.copy(automaticThresholds = false, blackMax = 115, whiteMin = 119))
        assertTruth(MatrixSampler(source, manual).sample(geometry).first)
        assertEquals(ThresholdPair(115, 119), MatrixSampler(source, manual).sample(geometry).second.thresholds)
    }

    @Test fun subModuleBoundaryCrossingsAreUnknownEvenWithAdjacentManualThresholds() {
        val source = LumaImage(220, 220, IntArray(220 * 220) { if (it % 220 < 88) 0 else 255 })
        val manual = automatic.copy(settings = automatic.settings.copy(automaticThresholds = false, blackMax = 127, whiteMin = 128))
        val matrix = MatrixSampler(source, manual).sample(geometry).first
        assertEquals(ModuleValue.ONE, matrix[9, 10].value)
        assertEquals(ModuleValue.ERASED, matrix[10, 10].value)
        assertEquals(ModuleValue.ZERO, matrix[11, 10].value)
    }

    @Test fun invertedImageAndProfileProduceTheSameGridAndThresholds() {
        val source = image { x, _, black -> (if (black) 18 else 139) + x * 4 }
        val inverse = LumaImage(source.width, source.height, source.pixels.map { 255 - it }.toIntArray())
        val first = MatrixSampler(source, automatic).sample(geometry)
        val second = MatrixSampler(inverse, automatic.copy(inverted = true)).sample(geometry)
        assertEquals(first.second.thresholds, second.second.thresholds)
        assertTruth(second.first)
    }

    @Test fun manualAndAutomaticSamplingDoNotAddRecoveryAttemptsAndPreserveEdits() {
        val source = image { _, _, black -> if (black) 20 else 230 }
        val fixed = Coord(11, 11); val soft = Coord(12, 11)
        for (auto in listOf(false, true)) {
            val settings = automatic.settings.copy(automaticThresholds = auto, manualQuad = geometry.moduleCenterQuad(),
                polarity = PolarityMode.NORMAL, preRecoveryEdits = mapOf(fixed to ModuleValue.ONE, soft to ModuleValue.ZERO),
                preRecoverySoftEdits = setOf(soft))
            val profile = SamplingProfile(settings, false)
            val result = AutoRecoveryEngine().run(source, maxGeometryAttempts = 1, profile = profile)
            assertEquals(1, result.attempts.size)
            val attempt = result.attempts.single()
            assertEquals(ModuleValue.ONE, attempt.matrix[fixed.x, fixed.y].value)
            assertEquals(ModuleSource.USER, attempt.matrix[fixed.x, fixed.y].source)
            assertEquals(ModuleValue.ZERO, attempt.matrix[soft.x, soft.y].value)
            assertEquals(ModuleSource.USER_SOFT, attempt.matrix[soft.x, soft.y].source)
            val preview = MatrixSampler(source, profile).sample(attempt.hypothesis.geometry)
            assertEquals(preview.second, attempt.samplingStats)
            for (y in 0 until n) for (x in 0 until n) if (Coord(x, y) !in settings.preRecoveryEdits)
                assertEquals(preview.first[x, y].value, attempt.matrix[x, y].value)
        }
    }
}
