package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test

class QuickAutoRecoveryTest {
    @Test fun correctedSamplingKeepsTheOriginalImageAndRequiresUnusedTimeAndNoCandidates() {
        val payload = "LOCAL CONTRAST 42"
        val code = Encoder.encode(payload, ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
        val pitch = 8
        val size = (code.width + 8) * pitch
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / pitch - 4
            val y = i / size / pitch - 4
            val dark = x in 0 until code.width && y in 0 until code.width && code[x, y].toInt() == 1
            (if (dark) 15 else 115) + 130 * (i % size) / size
        })
        val pixels = image.pixels.copyOf()
        val settings = PreprocessSettings(photographicSource = true, automaticThresholds = true).withInitialGrid(null)
        val engine = QuickAutoRecovery()
        var now = 0L
        val budget = AutomaticScanBudget(clockMillis = { now })
        val missing = engine.run(image, settings, budget)
        assertNull(missing.selected)
        val scans = mutableListOf<LumaImage>()
        val recovered = engine.retryLocalContrast(missing, image, settings, budget) { scan, _ ->
            scans += scan
            GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA)
        }
        // The symbols of the image itself count, too: the corrected copy may lose one of them.
        assertEquals(listOf(true, false), scans.map { it.pixels.contentEquals(pixels) })
        val elsewhere = ImageQuad(PointD(1.0, 1.0), PointD(9.0, 1.0), PointD(9.0, 9.0), PointD(1.0, 9.0))
        val ambiguous = engine.retryLocalContrast(missing, image, settings, budget) { scan, _ ->
            GridBoundaries(if (scan === image) listOf(elsewhere) else emptyList(), GridDetectionBackend.ZXING_JAVA)
        }
        assertNull(ambiguous.selected); assertNull(ambiguous.contrastGrid)
        assertEquals(missing.failureReason, ambiguous.failureReason)
        assertEquals(payload, recovered.selected?.text)
        assertEquals(GridPreprocessing.LOCAL_CONTRAST, recovered.contrastGrid?.preprocessing)
        // The selected reading records the corrected pixels so detailed repair can analyze the same copy.
        val reading = recovered.recovery.entries.single { it.candidate.identity() == recovered.selected?.identity() }.profile!!.settings
        assertTrue(reading.localContrastSampling)
        assertTrue(reading.decideShiftSensitiveCells)
        assertFalse(settings.localContrastSampling)
        assertArrayEquals(pixels, image.pixels)
        assertNull(settings.manualQuad)
        fun untouched(result: QuickAutoRecoveryResult) = assertSame(result,
            engine.retryLocalContrast(result, image, settings, budget) { _, _ -> error("Unexpected second scan") })
        untouched(recovered)
        // Retained but unselected candidates do not prevent a corrected trial; only a corrected selection replaces them.
        var scanned = false
        val unresolved = recovered.copy(selected = null)
        val replaced = engine.retryLocalContrast(unresolved, image, settings, budget) { _, _ ->
            scanned = true
            GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA)
        }
        assertTrue(scanned)
        assertEquals(payload, replaced.selected?.text)
        val interrupted = engine.retryLocalContrast(missing, image, settings, budget) { _, _ ->
            now = AutomaticScanBudget.REPAIR_MILLIS
            GridBoundaries(emptyList(), GridDetectionBackend.UNKNOWN)
        }
        // A retry that runs out of time keeps the original reason and only marks that more time may help.
        assertNotEquals(QuickAutoFailureReason.TIME_LIMIT, missing.failureReason)
        assertEquals(missing.failureReason, interrupted.failureReason)
        assertTrue(interrupted.correctedRetryTimedOut)
        assertFalse(missing.correctedRetryTimedOut)
        assertSame(missing.recovery, interrupted.recovery)
        untouched(missing)
    }

    @Test fun aCorrectedReadingOfTheSameGridPrecedesTheCostlierCorrections() {
        val payload = "CONTRAST FIRST"
        val code = Encoder.encode(payload, ErrorCorrectionLevel.M, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
        val n = code.width; val pitch = 8; val size = (n + 8) * pitch
        fun image(slope: Int) = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / pitch - 4; val y = i / size / pitch - 4
            val dark = x in 0 until n && y in 0 until n && code[x, y].toInt() == 1
            (if (dark) 15 else 90) + slope * (i % size) / size
        })
        val first = 4 * pitch + (pitch - 1) / 2.0; val last = first + (n - 1) * pitch
        val grid = InitialGridEstimate(3, ImageQuad(PointD(first, first), PointD(last, first), PointD(last, last), PointD(first, last)),
            InitialGridSource.THREE_FINDER)
        val settings = PreprocessSettings(photographicSource = true, automaticThresholds = true).withInitialGrid(grid)
        fun run(image: LumaImage, settings: PreprocessSettings): Pair<QuickAutoRecoveryResult, String> {
            val trace = AutomaticScanTrace()
            return QuickAutoRecovery().run(image, settings, AutomaticScanBudget(clockMillis = { 0L }, trace = trace)) to trace.report()
        }
        val uneven = image(165); val pixels = uneven.pixels.copyOf()
        val (result, report) = run(uneven, settings)
        assertEquals(payload, result.selected?.text)
        assertTrue(report, "CONTRAST_FIRST: END selected=true" in report)
        assertFalse("No costlier correction may run before it", "CURVE_GENERATION" in report)
        // Detailed repair must be able to reproduce the reading, on the same grid.
        assertEquals(grid.moduleCenterQuad, result.contrastGrid?.moduleCenterQuad)
        assertEquals(GridPreprocessing.LOCAL_CONTRAST, result.contrastGrid?.preprocessing)
        val reading = result.recovery.entries.single { it.candidate.identity() == result.selected?.identity() }.profile!!.settings
        assertTrue(reading.localContrastSampling && reading.decideShiftSensitiveCells)
        assertArrayEquals(pixels, uneven.pixels)
        // An even image is read directly, and an already corrected one is not corrected twice.
        assertFalse("CONTRAST_FIRST" in run(image(0), settings).second)
        assertFalse("CONTRAST_FIRST" in run(uneven, settings.copy(localContrastSampling = true)).second)
    }

    @Test fun aRetryReusesTheEstimatesOnCopiesOfTheImage() {
        // Nothing to find: every pass estimates a grid on its corrected copy.
        val image = LumaImage(480, 480, IntArray(480 * 480) { if ((it % 480 / 7 + it / 480 / 11) % 3 == 0) 60 else 200 })
        val settings = PreprocessSettings(photographicSource = true, automaticThresholds = true).withInitialGrid(null)
        val engine = QuickAutoRecovery()
        val missing = engine.run(image, settings, AutomaticScanBudget(clockMillis = { 0L }))
        assertNull(missing.selected)
        fun attempt(steps: GridEstimationSteps): Triple<Int, QuickAutoRecoveryResult, String> {
            var detections = 0
            val detect = { _: LumaImage, _: RecoveryCancellation -> detections++; GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA) }
            val trace = AutomaticScanTrace()
            val budget = AutomaticScanBudget(clockMillis = { 0L }, trace = trace)
            val contrast = engine.retryLocalContrast(missing, image, settings, budget, steps, detect = detect)
            val reduced = engine.retryReducedCopy(contrast, image, settings, budget, { _, _ -> settings }, detect, steps)
            return Triple(detections, reduced, trace.report())
        }
        val steps = GridEstimationSteps()
        val first = attempt(steps)
        val again = attempt(steps)
        // Both the copy of the image and the copy of its half-size copy were estimated, each once.
        assertTrue(first.first >= 2)
        assertTrue("PERIODICITY: START" in first.third)
        assertEquals(0, again.first)
        assertFalse("PERIODICITY: START" in again.third)
        assertEquals(first.second.failureReason, again.second.failureReason)
        assertEquals(first.second.selected, again.second.selected)
        // Copies never answer for each other or for the image itself.
        val owners = listOf(steps, steps.ofCopy(GridImageCopy.LOCAL_CONTRAST), steps.ofCopy(GridImageCopy.HALF_SIZE),
            steps.ofCopy(GridImageCopy.HALF_SIZE).ofCopy(GridImageCopy.LOCAL_CONTRAST))
        assertEquals(owners.size, owners.map { System.identityHashCode(it) }.toSet().size)
    }

    @Test fun aHalfSizeCopyIsTriedOnlyWithoutASelectionAndReturnsOriginalCoordinates() {
        val payload = "HALF SIZE COPY"
        val code = Encoder.encode(payload, ErrorCorrectionLevel.M).matrix
        val n = code.width; val pitch = 10; val size = (n + 8) * pitch
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / pitch - 4; val y = i / size / pitch - 4
            if (x in 0 until n && y in 0 until n && code[x, y].toInt() == 1) 20 else 235
        })
        val first = 4 * pitch + (pitch - 1) / 2.0; val last = first + (n - 1) * pitch
        val quad = ImageQuad(PointD(first, first), PointD(last, first), PointD(last, last), PointD(first, last))
        val settings = PreprocessSettings(photographicSource = true, automaticThresholds = true).withInitialGrid(null)
        val engine = QuickAutoRecovery()
        val missing = engine.run(image, settings, AutomaticScanBudget(clockMillis = { 0L }))
        assertNull(missing.selected)
        val none = { _: LumaImage, _: RecoveryCancellation -> GridBoundaries(emptyList(), GridDetectionBackend.ZXING_JAVA) }
        val recovered = engine.retryReducedCopy(missing, image, settings, AutomaticScanBudget(clockMillis = { 0L }), { copy, stop ->
            assertEquals(size / 2 to size / 2, copy.width to copy.height)
            InitialGridEstimator.estimate(copy, emptyList(), stop)?.let(settings::withInitialGrid)
        }, none)
        assertEquals(payload, recovered.selected?.text)
        val entry = recovered.selectedEntry!!
        for ((expected, actual) in quad.asList().zip(entry.attempt.hypothesis.geometry.moduleCenterQuad().asList()))
            assertTrue("$expected $actual", expected.distanceTo(actual) < 2.0)
        assertTrue(quad.topLeft.distanceTo(recovered.reducedGrid!!.moduleCenterQuad.topLeft) < 3.0)
        // Another symbol that only the image shows leaves the choice open, also for the copy's contrast correction.
        val elsewhere = ImageQuad(PointD(1.0, 1.0), PointD(9.0, 1.0), PointD(9.0, 9.0), PointD(1.0, 9.0))
        for (found in listOf(true, false)) {
            val ambiguous = engine.retryReducedCopy(missing, image, settings, AutomaticScanBudget(clockMillis = { 0L }), { copy, stop ->
                if (found) InitialGridEstimator.estimate(copy, emptyList(), stop)?.let(settings::withInitialGrid) else settings
            }, { scan, _ -> GridBoundaries(if (scan === image) listOf(elsewhere) else emptyList(), GridDetectionBackend.ZXING_JAVA) })
            assertNull(ambiguous.selected); assertNull(ambiguous.reducedGrid)
        }
        // The copy never replaces a selection, and a copy without a grid keeps the original result.
        assertSame(recovered, engine.retryReducedCopy(recovered, image, settings, AutomaticScanBudget(clockMillis = { 0L }),
            { _, _ -> error("Unexpected copy") }, none))
        val kept = engine.retryReducedCopy(missing, image, settings, AutomaticScanBudget(clockMillis = { 0L }), { _, _ -> null }, none)
        assertNull(kept.selected); assertNull(kept.reducedGrid)
        assertEquals(missing.failureReason, kept.failureReason); assertSame(missing.recovery, kept.recovery)
        assertFalse(kept.correctedRetryTimedOut); assertFalse(kept.reducedCopyUnfinished)
        // A failure of the extra attempt never discards the original result.
        for (error in listOf(IllegalStateException("Synthetic"), OutOfMemoryError("Synthetic"))) {
            val failed = engine.retryReducedCopy(missing, image, settings, AutomaticScanBudget(clockMillis = { 0L }), { _, _ -> throw error }, none)
            assertSame(missing.recovery, failed.recovery); assertEquals(missing.failureReason, failed.failureReason)
            assertFalse(failed.reducedCopyUnfinished)
        }
        // Without time limits, a copy that settles the result ends the retry before the original image is repeated.
        assertSame(recovered, engine.runCopyFirst({ recovered }, { error("Unexpected original pass") }) { error("Unexpected correction") })
        // Otherwise the original image and then its corrected pixels are tried.
        assertSame(recovered, engine.runCopyFirst({ it.also { before -> assertNull(before.selected) } }, { missing }) {
            assertSame(missing, it); recovered })
        // Running out of time marks only that a longer retry may help.
        var now = 0L
        val late = engine.retryReducedCopy(missing, image, settings, AutomaticScanBudget(clockMillis = { now }), { _, stop ->
            now = AutomaticScanBudget.REPAIR_MILLIS; stop.check(); null }, none)
        assertEquals(missing.failureReason, late.failureReason); assertTrue(late.correctedRetryTimedOut)
        assertTrue(late.reducedCopyUnfinished)
        // The earlier passes can leave no time for the copy; a stop or an unsupported image is not unfinished work.
        val unexpected = { _: LumaImage, _: RecoveryCancellation -> error("Unexpected copy") }
        fun spent(stop: Boolean) = AutomaticScanBudget(limitMillis = 0, stopRequested = { stop }, clockMillis = { 0L })
        assertTrue(engine.retryReducedCopy(missing, image, settings, spent(false), unexpected, none).reducedCopyUnfinished)
        assertSame(missing, engine.retryReducedCopy(missing, image, settings, spent(true), unexpected, none))
        val tiny = LumaImage(40, 40, IntArray(1600) { 255 })
        assertSame(missing, engine.retryReducedCopy(missing, tiny, settings, spent(false), unexpected, none))
    }

    @Test fun reducedCopyPositionsMapCurvedGridsToTheOriginalImage() {
        val image = LumaImage(201, 300, IntArray(201 * 300)); val copy = LumaImage(101, 150, IntArray(101 * 150))
        val map = ReducedCopyMap(image, copy)
        val quad = ImageQuad(PointD(10.0, 12.0), PointD(80.0, 14.0), PointD(84.0, 90.0), PointD(8.0, 86.0))
        val warp = ThinPlateWarp(listOf(WarpLandmark(PointD(.1, .1), PointD(2.0, -1.0)), WarpLandmark(PointD(.9, .2), PointD(-1.5, .5)),
            WarpLandmark(PointD(.5, .9), PointD(.25, 1.25))))
        val curved = GridGeometry(2, FinderRole.TOP_LEFT, 18.0, 20.0, 3.0, 0.0, quad, GeometryModel.THIN_PLATE_SPLINE, warp)
        val mapped = map.geometry(curved)
        for ((x, y) in listOf(0.0 to 0.0, 24.0 to 0.0, 12.0 to 12.0, 24.0 to 24.0, 3.0 to 21.0)) {
            val expected = map.point(curved.moduleToImage(x, y)); val actual = mapped.moduleToImage(x, y)
            assertTrue("($x,$y) $expected $actual", expected.distanceTo(actual) < 1e-6)
        }
    }

    @Test fun detailedRepairStartsFromTheConditionsGridAndReadingOfTheSelectedTrial() {
        val code = Encoder.encode("ADOPTED GRID", ErrorCorrectionLevel.M).matrix
        val n = code.width; val pitch = 8; val size = (n + 8) * pitch
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / pitch - 4; val y = i / size / pitch - 4
            if (x in 0 until n && y in 0 until n && code[x, y].toInt() == 1) 235 else 20
        })
        val first = 4 * pitch + 3.5; val last = first + (n - 1) * pitch
        val quad = ImageQuad(PointD(first, first), PointD(last, first), PointD(last, last), PointD(first, last))
        val initial = PreprocessSettings(photographicSource = true, automaticThresholds = true, version = (n - 17) / 4,
            manualQuad = quad, provisionalBlackMax = 64, provisionalWhiteMin = 192).withInitialErrorLimits()
        val result = QuickAutoRecovery().run(image, initial, AutomaticScanBudget(clockMillis = { 0L }))
        val entry = result.selectedEntry!!
        val adopted = initial.withSelectedReading(result)
        assertEquals(entry.attempt.hypothesis.geometry.moduleCenterQuad(), adopted.manualQuad)
        assertEquals(entry.attempt.hypothesis.geometry.version, adopted.version)
        assertTrue(adopted.logicalGridAssigned)
        assertEquals(FinderPolarity.INVERTED, adopted.confirmedFinderPolarity)
        assertFalse(adopted.mirroredInput)
        // A mirrored photograph keeps its handedness for later corner edits and perspective correction.
        val mirrored = LumaImage(size, size, IntArray(size * size) { image.pixels[it / size * size + size - 1 - it % size] })
        val mirroredResult = QuickAutoRecovery().run(mirrored, initial, AutomaticScanBudget(clockMillis = { 0L }))
        assertNotNull(mirroredResult.selected)
        assertTrue(initial.withSelectedReading(mirroredResult).mirroredInput)
        assertTrue(adopted.useUniformRegionUnknowns)
        assertTrue(adopted.automaticThresholds)
        assertEquals(entry.attempt.samplingStats.thresholds, ThresholdPair(adopted.blackMax, adopted.whiteMin))
        // The wider error limit of automatic repair may be what found the candidate.
        assertTrue(adopted.effectiveDataEccMismatchLimit!! > initial.effectiveDataEccMismatchLimit!!)
        fun with(assumption: AutomaticScanAssumption, listExtension: Int) = result.copy(recovery = result.recovery.copy(
            entries = result.recovery.entries.map { if (it != entry) it else it.copy(profile = it.profile!!.copy(
                settings = QuickAutoRecovery.executionSettings(it.profile.settings, assumption, listExtension))) }))
        val text = initial.copy(photographicSource = false)
        for (start in listOf(initial, text)) {
            for ((assumption, extension) in listOf(AutomaticScanAssumption.NONE to 1, AutomaticScanAssumption.UTF8 to 1,
                AutomaticScanAssumption.UTF8_SINGLE_SEGMENT to 2, AutomaticScanAssumption.EXACT_KNOWN_BITS to 1)) {
                val trial = QuickAutoRecovery.executionSettings(initial, assumption, extension)
                val next = start.withSelectedReading(with(assumption, extension))
                assertEquals("$assumption", trial.assumeUtf8ByteSegments, next.assumeUtf8ByteSegments)
                assertEquals("$assumption", trial.trustKnownPayloadCount, next.trustKnownPayloadCount)
                assertEquals("$assumption", trial.listDecodingAdditionalErrors, next.listDecodingAdditionalErrors)
                assertEquals("$assumption", trial.effectiveDataEccMismatchLimit, next.effectiveDataEccMismatchLimit)
                assertEquals("$assumption", ErrorLimitPolicy.format(trial.formatMismatchLimitMode, trial.formatMismatchLimit),
                    ErrorLimitPolicy.format(next.formatMismatchLimitMode, next.formatMismatchLimit))
                assertEquals("$assumption", assumption == AutomaticScanAssumption.EXACT_KNOWN_BITS,
                    next.dataEccMismatchLimitMode == ErrorLimitMode.EXACT)
            }
        }
        assertEquals(initial.copy(decideShiftSensitiveCells = true, localContrastSampling = true).withSelectedReading(result).localContrastSampling, true)
        // Without a selection nothing is handed over; a text matrix has no grid or reading to adopt.
        for (start in listOf(initial, text)) assertSame(start, start.withSelectedReading(result.copy(selected = null)))
        val adoptedText = text.withSelectedReading(result)
        assertEquals(text.manualQuad, adoptedText.manualQuad)
        assertEquals(text.logicalGridAssigned, adoptedText.logicalGridAssigned)
        assertFalse(adoptedText.useUniformRegionUnknowns)
    }

    @Test fun automaticImageRepairErasesUniformDamageAndRetainsTheChoiceInItsResult() {
        val payload = "AUTOMATIC OCCLUSION"
        val code = Encoder.encode(payload, ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
        val n = code.width; val pitch = 8; val margin = 32; val size = (n + 8) * pitch
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / pitch - 4; val y = i / size / pitch - 4
            if (x !in 0 until n || y !in 0 until n || (x in 10..14 && y in 10..14)) 255
            else if (code[x, y].toInt() == 1) 0 else 255
        })
        val first = margin + 3.5; val last = first + (n - 1) * pitch
        val settings = PreprocessSettings(version = 3, automaticThresholds = false, blackMax = 64, whiteMin = 192,
            manualQuad = ImageQuad(PointD(first, first), PointD(last, first), PointD(last, last), PointD(first, last)),
            logicalGridAssigned = true, confirmedFinderPolarity = FinderPolarity.NORMAL, lmCorrectionEnabled = false)
        val result = QuickAutoRecovery().run(image, settings, AutomaticScanBudget(clockMillis = { 0L }))
        assertEquals(payload, result.selected?.text)
        val selected = result.recovery.entries.first { it.candidate.identity() == result.selected!!.identity() }
        assertTrue(selected.profile!!.settings.useUniformRegionUnknowns)
        for (y in 10..14) for (x in 10..14) assertEquals("$x,$y", ModuleValue.ERASED, selected.attempt.matrix[x, y].value)
        assertFalse(settings.useUniformRegionUnknowns)
    }

    @Test fun erasedOuterColumnsRecoverFromAnAutomaticallyAnchoredGrid() {
        val payload = "GRID ANCHOR 42"
        val qr = Encoder.encode(payload, ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 3))
        val n = qr.matrix.width
        val pitch = 8; val margin = 12; val size = n * pitch + margin * 2
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val px = i % size - margin; val py = i / size - margin
            val x = px / pitch; val y = py / pitch
            when {
                px < 0 || py < 0 || x >= n || y >= n -> 245
                x < 2 || (x < 8 && (y < 8 || y >= n - 8)) -> 120
                qr.matrix.get(x, y).toInt() == 1 -> 12
                else -> 245
            }
        })
        val initial = requireNotNull(InitialGridEstimator.estimate(image, emptyList()))
        assertEquals(3, initial.version)
        assertEquals(InitialGridSource.PERIODICITY, initial.source)
        val settings = PreprocessSettings(automaticThresholds = true, photographicSource = true)
            .withInitialGrid(initial).withInitialErrorLimits()
        val result = QuickAutoRecovery().run(image, settings, AutomaticScanBudget(clockMillis = { 0 }))
        assertEquals(payload, result.selected?.text)
        assertEquals(RecoveryDiscoveryCount.Exact(1), result.recovery.discoveredCandidates)
        assertFalse(result.recovery.searchDiagnostic!!.unresolvedCalculations)
    }

    @Test fun repairReportsHowItsInitialGridWasFound() {
        val payload = "UNVERIFIED GRID"
        val code = Encoder.encode(payload, ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
        val n = code.width; val pitch = 8; val size = (n + 8) * pitch
        // Every third timing module is inverted and the middle is bent by 0.7 modules: Finders still
        // agree, but neither the timing check nor periodicity finds the grid.
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val u = (i % size + .5) / pitch - 4; val v = (i / size + .5) / pitch - 4
            val bend = kotlin.math.sin(kotlin.math.PI * u / n) * kotlin.math.sin(kotlin.math.PI * v / n) * .7
            val x = kotlin.math.floor(u + bend).toInt(); val y = kotlin.math.floor(v + bend).toInt()
            val timing = (x == 6 && y in 8..n - 9 && y % 3 == 0) || (y == 6 && x in 8..n - 9 && x % 3 == 0)
            if (x !in 0 until n || y !in 0 until n) 245 else if ((code[x, y].toInt() == 1) != timing) 12 else 245
        })
        assertNull(InitialGridEstimator.estimate(image, emptyList()))
        fun settings(estimate: InitialGridEstimate) = PreprocessSettings(automaticThresholds = true, photographicSource = true)
            .withInitialGrid(estimate).withInitialErrorLimits()
        // Without a detected boundary, Finder outlines give the grid. With one, the timing search does.
        val outlines = requireNotNull(InitialGridEstimator.estimate(image, emptyList(), order = GridSearchOrder.OUTLINES_LAST))
        assertNull(outlines.timingMismatch)
        val estimate = requireNotNull(InitialGridEstimator.estimate(image, listOf(outlines.moduleCenterQuad), order = GridSearchOrder.OUTLINES_LAST))
        assertNotNull(estimate.timingMismatch)
        for (grid in listOf(outlines, estimate)) {
            val trace = AutomaticScanTrace()
            val result = QuickAutoRecovery().run(image, settings(grid), AutomaticScanBudget(clockMillis = { 0L }, trace = trace))
            assertEquals(payload, result.selected?.text)
            assertTrue(result.diagnosticReport!!, result.diagnosticReport!!.contains("INITIAL_GRID: method=${grid.method} "))
        }
    }

    private fun matrix(): QrMatrix {
        val qr = Encoder.encode("AUTO 42", ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 1))
        return QrMatrix(qr.matrix.width).apply {
            for (y in 0 until dimension) for (x in 0 until dimension)
                set(x, y, if (qr.matrix.get(x, y).toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO, 1f, ModuleSource.IMAGE)
        }
    }

    @Test fun automaticAllowanceIsSevenPercentWhileDetailedDefaultsStayAtFivePercent() {
        assertEquals(listOf(15, 25, 40, 56), (1..4).map(ErrorLimitPolicy::automaticScanData))
        assertEquals(listOf(11, 18, 28, 40), (1..4).map { PreprocessSettings(version = it).withInitialErrorLimits().effectiveDataEccMismatchLimit })
        for (version in 1..40) assertEquals(ErrorLimitPolicy.defaultData(version), ErrorLimitPolicy.listDecodingData(version))
    }

    @Test fun eightOrientationsRecoverObservedErrorsAboveTheOldDefaultAndPreserveSavedLm() {
        val observed = matrix()
        val original = RecoveryEngine().recover(observed).first { it.text == "AUTO 42" }
        original.extraction.codewords.first().coordinates.forEach { c ->
            observed.set(c.x, c.y, if (observed[c.x, c.y].value == ModuleValue.ONE) ModuleValue.ZERO else ModuleValue.ONE,
                1f, ModuleSource.IMAGE)
        }
        val size = (observed.dimension + 8) * 4
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / 4 - 4; val y = i / size / 4 - 4
            if (x in 0 until observed.dimension && y in 0 until observed.dimension && observed[x, y].value == ModuleValue.ONE) 0 else 255
        })
        val quad = ImageQuad(PointD(17.5, 17.5), PointD(97.5, 17.5), PointD(97.5, 97.5), PointD(17.5, 97.5))
        val savedLm = GridGeometry(1, FinderRole.TOP_LEFT, 30.0, 30.0, 4.0, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE)
        val orientations = QuickAutoRecovery.orientations(quad)
        assertEquals(8, orientations.toSet().size)
        for (inputQuad in orientations) {
            val saved = PreprocessSettings(manualQuad = inputQuad, logicalGridAssigned = false,
                automaticThresholds = true, photographicSource = true, lmCorrectionEnabled = false,
                lmGeometry = savedLm, knownBitErrorLimit = 2).withInitialErrorLimits()
            val result = QuickAutoRecovery().run(image, saved, AutomaticScanBudget(clockMillis = { 0 }))
            assertEquals("AUTO 42", result.selected?.text)
            assertEquals(AutomaticScanAssumption.NONE, result.assumption)
            assertEquals(RecoveryDiscoveryCount.Exact(1), result.recovery.discoveredCandidates)
            assertEquals(15, result.selected?.displayConditions?.dataEccLimit)
            assertEquals(0, result.selected?.displayConditions?.partialBitSearchLimit)
            assertFalse(result.recovery.searchDiagnostic!!.knownBitSearchAttempted)
            assertEquals(0L, result.recovery.searchDiagnostic.knownBitTrials)
            assertEquals(2, saved.knownBitErrorLimit)
            assertFalse(saved.lmCorrectionEnabled)
            assertSame(savedLm, saved.lmGeometry)
            assertFalse(saved.distortionCorrection)
            assertFalse(saved.useUniformRegionUnknowns)
            assertTrue(result.recovery.entries.isNotEmpty())
            assertTrue(result.recovery.entries.all { it.profile?.settings?.useUniformRegionUnknowns == true })
            assertEquals(11, saved.effectiveDataEccMismatchLimit)
        }
    }

    @Test fun correctionsStartWithAnAssignedOrientationEvenWhenAnotherFitsBetter() {
        // Only the fixed patterns are intact, so no orientation can be decoded and the corrections run.
        val observed = matrix()
        val data = QrCellRegions((observed.dimension - 17) / 4).codewordCoordinates.toSet()
        val size = (observed.dimension + 8) * 4
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = i % size / 4 - 4; val y = i / size / 4 - 4
            when {
                x !in 0 until observed.dimension || y !in 0 until observed.dimension -> 255
                Coord(x, y) in data -> if ((x * 7 + y * 13 + x * y) % 5 < 2) 0 else 255
                observed[x, y].value == ModuleValue.ONE -> 0
                else -> 255
            }
        })
        val upright = ImageQuad(PointD(17.5, 17.5), PointD(97.5, 17.5), PointD(97.5, 97.5), PointD(17.5, 97.5))
        val turned = QuickAutoRecovery.orientations(upright)[4]
        for (assigned in listOf(true, false)) {
            val trace = AutomaticScanTrace { 0L }
            val budget = AutomaticScanBudget(clockMillis = { 0L }, trace = trace,
                stopRequested = { trace.report().contains("ORIENTATION_CORRECTION: START") })
            QuickAutoRecovery().run(image, PreprocessSettings(manualQuad = turned, logicalGridAssigned = assigned,
                confirmedFinderPolarity = FinderPolarity.NORMAL, automaticThresholds = true, photographicSource = true)
                .withInitialErrorLimits(), budget)
            val report = trace.report()
            val scores = Regex("ranked=\\[(.*?)]").find(report)!!.groupValues[1].split(", ").associate {
                val (index, _, score) = it.split("/"); index.toInt() to score.toDouble() }
            assertTrue(scores.getValue(4) < scores.getValue(0))
            assertEquals(if (assigned) "0" else "4", Regex("ORIENTATION_CORRECTION: START orientation=(\\d)").find(report)?.groupValues?.get(1))
        }
    }

    @Test fun uniqueMeansOneValidatedQrInACompletedTrialNotOneRetainedItem() {
        val outcome = RecoveryEngine().recoverWithDiagnostics(matrix(), executionPolicy = RecoveryExecutionPolicy.AUTOMATIC_BASIC)
        assertTrue(QuickAutoRecovery.canReport(outcome))
        assertFalse(QuickAutoRecovery.canReport(outcome.copy(discoveredCandidates = RecoveryDiscoveryCount.Exact(2))))
        assertFalse(QuickAutoRecovery.canReport(outcome.copy(discoveredCandidates = RecoveryDiscoveryCount.AtLeast(1))))
        for (diagnostic in listOf(outcome.searchDiagnostic.copy(coverageComplete = false),
            outcome.searchDiagnostic.copy(candidatesOmitted = true),
            outcome.searchDiagnostic.copy(unsearched = true),
            outcome.searchDiagnostic.copy(incompleteReasons = setOf(SearchIncompleteReason.INTERNAL_ERROR)))) {
            assertFalse(QuickAutoRecovery.canReport(outcome.copy(searchDiagnostic = diagnostic)))
        }
        for (stop in CombinationSearchStop.entries) {
            assertFalse(QuickAutoRecovery.canReport(outcome.copy(candidates = outcome.candidates.map {
                it.copy(combinationSearch = CombinationSearchSummary(1, setOf(stop)))
            })))
        }
    }

    @Test fun counterKeepsEarlierCandidatesAcrossGeometryAndDecoderTrials() {
        val counter = RecoveryDiscoveryCounter()
        val engine = RecoveryEngine()
        val first = engine.recoverWithDiagnostics(matrix(), discoveryCounter = counter,
            executionPolicy = RecoveryExecutionPolicy.AUTOMATIC_BASIC)
        val candidate = first.candidates.single { it.isSelectableRecovery }
        counter.record(candidate.copy(dataMask = (candidate.dataMask + 1) % 8))
        val next = engine.recoverWithDiagnostics(matrix(), discoveryCounter = counter,
            executionPolicy = RecoveryExecutionPolicy.AUTOMATIC_EXTENDED)
        assertEquals(RecoveryDiscoveryCount.Exact(2), next.discoveredCandidates)
        assertFalse(QuickAutoRecovery.canReport(next))
    }

    @Test fun allStagesShareOneDeadlineAndStopRequest() {
        var now = 100L
        var stop = false
        val budget = AutomaticScanBudget(stopRequested = { stop }, clockMillis = { now })
        now += AutomaticScanBudget.REPAIR_MILLIS - 1 // Earlier repair trials consumed this part of the allowance.
        assertFalse(budget.stopped())
        now += 1
        assertTrue(budget.stopped())
        assertTrue(budget.stopIsTimeLimit())
        now = 100
        stop = true
        assertTrue(budget.stopped())
        assertFalse(budget.stopIsTimeLimit())
    }

    @Test fun missingAlignmentGeneratesCurvesBeforeLm() {
        val image = LumaImage(29, 29, IntArray(29 * 29) { 128 })
        val settings = PreprocessSettings(manualQuad = ImageQuad(PointD(4.0, 4.0), PointD(24.0, 4.0),
            PointD(24.0, 24.0), PointD(4.0, 24.0)), blackMax = 80, whiteMin = 175,
            automaticThresholds = false, lmCorrectionEnabled = false)
        val trace = AutomaticScanTrace()
        // End at the deferred LM stage; the test does not depend on machine speed.
        val result = QuickAutoRecovery().run(image, settings, AutomaticScanBudget(clockMillis = { 0L },
            trace = trace, stopRequested = { trace.report().contains("LM: START") }))
        val report = result.diagnosticReport!!
        assertTrue(report, report.contains("DECODE: DEFER reason=IMAGE_CORRECTION_FIRST"))
        assertTrue(report, report.indexOf("CURVE_GENERATION: START") >= 0)
        assertTrue(report, report.indexOf("CURVE_GENERATION: START") < report.indexOf("LM: START"))
        assertTrue(report, report.contains("LM: DEFER reason=CURVED_CORRECTION_FIRST"))
        assertNull(result.selected)
        assertFalse(settings.lmCorrectionEnabled)
    }

    @Test fun automaticAssumptionsDisableKnownBitSearchWithoutChangingDetailedSettings() {
        for (savedLimit in 0..2) for (assumption in AutomaticScanAssumption.entries) {
            val saved = PreprocessSettings(knownBitErrorLimit = savedLimit)
            assertEquals(0, QuickAutoRecovery.executionSettings(saved, assumption).knownBitErrorLimit)
            assertEquals(savedLimit, saved.knownBitErrorLimit)
        }
    }

    @Test fun automaticPhasesNeverRunTentativeRsAssignedListsOrKnownBitSearch() {
        for (policy in RecoveryExecutionPolicy.entries.filter { it != RecoveryExecutionPolicy.DETAILED }) {
            for (knownBitLimit in 0..2) {
                val run = RecoveryRunState(QrMatrix(21), RecoveryRetentionBudget(), RecoveryCancellation.NONE, 0,
                    ListDecodingBudget(clockMillis = { 0 }), knownBitErrorLimit = knownBitLimit)
                val phases = mutableListOf<RecoveryPhase>()
                RecoveryPhaseRunner(run, 11, RecoveryCancellation.NONE, { false },
                    searchPhase = { phases += run.phase }, finish = { it }, executionPolicy = policy).execute()
                assertFalse(RecoveryPhase.PARTIAL_RS in phases)
                assertFalse(RecoveryPhase.ADDITIONAL_LIST in phases)
                assertEquals(if (policy == RecoveryExecutionPolicy.AUTOMATIC_EXACT) ListDecodingStatus.ZERO_ERROR_LIMIT
                    else ListDecodingStatus.DISABLED, run.listDecodingStatuses[ListDecodingStage.ADDITIONAL])
                assertFalse(RecoveryPhase.KNOWN_BIT_ERRORS in phases)
                assertFalse(run.searchDiagnostic().knownBitSearchAttempted)
                assertEquals(0L, run.searchDiagnostic().knownBitTrials)
            }
        }
    }

    @Test fun detailedPhasesStillHonorKnownBitSearchSetting() {
        for (knownBitLimit in 0..2) {
            val run = RecoveryRunState(QrMatrix(21), RecoveryRetentionBudget(), RecoveryCancellation.NONE, 0,
                ListDecodingBudget(clockMillis = { 0 }), knownBitErrorLimit = knownBitLimit)
            val phases = mutableListOf<RecoveryPhase>()
            RecoveryPhaseRunner(run, 11, RecoveryCancellation.NONE, { false },
                searchPhase = { phases += run.phase }, finish = { it }).execute()
            assertEquals(knownBitLimit > 0, RecoveryPhase.KNOWN_BIT_ERRORS in phases)
            assertEquals(knownBitLimit > 0, run.searchDiagnostic().knownBitSearchAttempted)
        }
    }
}
