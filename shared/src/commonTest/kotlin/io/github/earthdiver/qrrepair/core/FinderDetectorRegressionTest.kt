package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FinderDetectorRegressionTest {
    @Test
    fun templateSampleMeansMatchIntegerSumsAtClippedAndRoundedEdges() {
        val image = LumaImage(19, 13, IntArray(19 * 13) { it * 73 % 256 })
        for (x in listOf(0.0, 4.49, 4.5, 18.9)) for (y in listOf(0.0, 7.5, 12.9)) {
            for (r in listOf(0.0, .49, .5, 1.5, 20.0)) {
                val values = image.pixels.filterIndexed { i, _ ->
                    abs(i % image.width - x.roundToInt()) <= r.roundToInt() &&
                        abs(i / image.width - y.roundToInt()) <= r.roundToInt()
                }
                val expected = if (values.isEmpty()) null else values.sumOf { it.toLong() }.toDouble() / values.size
                assertEquals(expected, image.sampleMean(x, y, r))
            }
        }
        assertEquals(null, image.sampleMean(-.1, 1.0, 2.0))
    }

    @Test
    fun nearestIntMatchesRoundToInt() {
        val values = listOf(0.0, -0.0, .49999999999999994, .5, -.5, -.50000000000000011, 1.5, 2.5, -1.5, -2.5,
            4503599.5, 1e9 + .5, -1e9 - .5, Int.MAX_VALUE.toDouble(), Int.MIN_VALUE.toDouble()) +
            List(2000) { (it - 1000) * .1237 } + List(2000) { (it - 1000) * .25 }
        for (value in values) assertEquals(value.roundToInt(), value.nearestInt(), "$value")
    }

    @Test
    fun givingUpOnATemplateEarlyKeepsTheBestFit() {
        val random = kotlin.random.Random(5)
        val noise = IntArray(120 * 120) { random.nextInt(256) }
        // From a clear Finder to one that is hardly visible, and next to its center.
        for (share in listOf(0.0, .3, .6, 1.0)) for (offset in listOf(0.0, 3.0, 11.0)) {
            val detector = FinderDetector(LumaImage(120, 120, IntArray(120 * 120) { i ->
                val x = i % 120 / 6 - 6; val y = i / 120 / 6 - 6
                val black = x in 0..6 && y in 0..6 && (x == 0 || x == 6 || y == 0 || y == 6 || (x in 2..4 && y in 2..4))
                if (noise[i] < share * 256) noise[(i * 7 + 3) % noise.size] else if (black) 10 else 240
            }))
            var best = 0.0
            for (degrees in 0 until 90 step 3) {
                var scale = 0.68
                while (scale <= 1.36 + 1e-9) {
                    best = maxOf(best, detector.templateFit(56.5 + offset, 56.5, 6.0 * scale, degrees * kotlin.math.PI / 180.0))
                    scale += 0.04
                }
            }
            assertEquals(best, detector.bestTemplateFitAt(56.5 + offset, 56.5, 6.0), "share=$share offset=$offset")
        }
    }

    @Test
    fun detectsFinderRotatedInCameraPlane() {
        val size = 180
        val center = 90.0
        val pitch = 10.0
        val angle = 27.0 * kotlin.math.PI / 180.0
        val c = cos(angle); val s = sin(angle)
        val pixels = IntArray(size * size) { index ->
            val x = index % size - center
            val y = index / size - center
            val mx = (c * x + s * y) / pitch + 3.5
            val my = (-s * x + c * y) / pitch + 3.5
            val ix = floor(mx).toInt(); val iy = floor(my).toInt()
            val black = ix in 0..6 && iy in 0..6 &&
                (ix == 0 || ix == 6 || iy == 0 || iy == 6 || (ix in 2..4 && iy in 2..4))
            if (black) 0 else 255
        }

        val finder = FinderDetector(LumaImage(size, size, pixels)).detect(4).firstOrNull()
        assertTrue(finder != null)
        assertTrue(PointD(finder!!.centerX, finder.centerY).distanceTo(PointD(center, center)) < pitch)
    }

    @Test
    fun nearbyCompleteCrossDoesNotPullFinderCenter() {
        assertTrue(shouldMergeFinderSeeds(100.0, 100.0, 10.0, 106.0, 103.0, 10.0))
        assertFalse(shouldMergeFinderSeeds(100.0, 100.0, 10.0, 112.0, 108.0, 10.0))
    }

    @Test
    fun binaryOtsuThresholdStillTreatsZeroAsBlack() {
        val image = pureFinderImage(scale = 10)
        assertEquals(0, image.threshold)
        assertTrue(image.isBlack(50, 50), "0-luma pixels must remain black when Otsu threshold is 0")
    }

    @Test
    fun finderRefinementPrefersRunPitchWhenTemplateScoresTie() {
        val image = pureFinderImage(scale = 10)
        val finder = FinderDetector(image).detect(maxCandidates = 2).firstOrNull()
        assertTrue(finder != null, "finder should be detected in a binary image")
        assertTrue(abs(finder!!.moduleSize - 10.0) < 0.75, "module pitch drifted to ${finder.moduleSize}")
        assertTrue(
            PointD(finder.centerX, finder.centerY).distanceTo(PointD(84.5, 84.5)) < .75,
            "complete finder center drifted to (${finder.centerX}, ${finder.centerY})",
        )
    }

    @Test
    fun completeFinderUsesPixelCentersForOddAndEvenModuleWidths() {
        for (pitch in listOf(2, 3, 4, 5, 8, 10)) {
            val source = pureFinderImage(scale = pitch)
            // Integer image coordinates denote pixel centers, including both ends of each run.
            val expected = 8.5 * pitch - .5
            for (local in listOf(false, true)) {
                val detector = FinderDetector(source)
                val finder = if (local) detector.detectNear(PointD(expected + pitch, expected - pitch),
                    searchRadius = 4.0 * pitch) else detector.detect(maxCandidates = 2).firstOrNull()
                assertTrue(finder != null, "pitch=$pitch local=$local: finder missing")
                assertEquals(expected, finder.centerX, 1e-9, "pitch=$pitch local=$local: horizontal center")
                assertEquals(expected, finder.centerY, 1e-9, "pitch=$pitch local=$local: vertical center")
                assertEquals(pitch.toDouble(), finder.moduleSize, 1e-9, "pitch=$pitch local=$local: module pitch")
            }
        }
    }

    @Test
    fun nearbyPartialCoreCannotDisplaceCompleteFinderCandidate() {
        val base = pureFinderImage(scale = 10)
        val pixels = base.pixels.copyOf()
        // Add a separate 1:3:1 cross less than 2.5 finder modules away. It is deliberately a
        // plausible weak seed but must not be averaged into the complete finder's raw center.
        fun set(x: Int, y: Int, value: Int) { if (x in 0 until base.width && y in 0 until base.height) pixels[y * base.width + x] = value }
        val weakCenter = PointD(108.0, 108.0)
        for (dy in -20..20) for (dx in -20..20) {
            val horizontal = dy in -4..4 && (dx in -19..-15 || dx in -14..14 || dx in 15..19)
            val vertical = dx in -4..4 && (dy in -19..-15 || dy in -14..14 || dy in 15..19)
            if (horizontal || vertical) {
                val black = (horizontal && dx in -14..14) || (vertical && dy in -14..14)
                set(weakCenter.x.toInt() + dx, weakCenter.y.toInt() + dy, if (black) 0 else 255)
            }
        }

        val finder = FinderDetector(LumaImage(base.width, base.height, pixels)).detect(maxCandidates = 4)
            .minByOrNull { PointD(it.centerX, it.centerY).distanceTo(PointD(84.5, 84.5)) }
        assertTrue(finder != null)
        assertTrue(PointD(finder!!.centerX, finder.centerY).distanceTo(PointD(84.5, 84.5)) < 1.0,
            "nearby core displaced the center to (${finder.centerX}, ${finder.centerY})")
    }

    @Test
    fun approximateTapIsRefinedToSubModuleFinderCenter() {
        val image = pureFinderImage(scale = 10)
        val expected = PointD(84.5, 84.5)
        val finder = FinderDetector(image).detectNear(PointD(108.0, 66.0), searchRadius = 45.0)

        assertTrue(finder != null, "finder should be recovered near a rough tap")
        assertTrue(PointD(finder!!.centerX, finder.centerY).distanceTo(expected) < 3.0,
            "rough tap was not refined: (${finder.centerX}, ${finder.centerY})")
        assertTrue(abs(finder.moduleSize - 10.0) < 0.75, "local pitch drifted to ${finder.moduleSize}")
    }

    @Test
    fun unknownGrayDoesNotMergeIntoBlackFinderRuns() {
        val image = pureFinderImage(scale = 10, background = 128)
        val finder = FinderDetector(image, blackThresholdOverride = 80, whiteThresholdOverride = 180)
            .detect(maxCandidates = 2).firstOrNull()

        assertTrue(finder != null, "a gray erasure surrounding a known finder must not be classified as black")
        assertTrue(PointD(finder!!.centerX, finder.centerY).distanceTo(PointD(84.5, 84.5)) < 3.0)
    }

    @Test
    fun finderWithMissingOuterRingIsStillDetectedFromCoreRatio() {
        val complete = pureFinderImage(scale = 10)
        val pixels = complete.pixels.copyOf()
        val size = complete.width
        val quiet = 5
        // Remove the complete outer black ring while preserving the 1:3:1 core.
        for (my in 0 until 7) for (mx in 0 until 7) {
            if (mx != 0 && mx != 6 && my != 0 && my != 6) continue
            val x0 = (mx + quiet) * 10
            val y0 = (my + quiet) * 10
            for (y in y0 until y0 + 10) for (x in x0 until x0 + 10) pixels[y * size + x] = 255
        }
        val finder = FinderDetector(LumaImage(size, size, pixels)).detect(maxCandidates = 2).firstOrNull()
        assertTrue(finder != null, "finder core should seed detection even when its outer ring is missing")
        assertTrue(PointD(finder!!.centerX, finder.centerY).distanceTo(PointD(84.5, 84.5)) < 3.0)
    }

    @Test
    fun resampledFinderEdgesStillFormACompleteCross() {
        // A non-integer pitch places module edges inside pixels, which then fall between the thresholds.
        val image = resampledFinderImage(ringLuma = 255)
        val finder = FinderDetector(image, blackThresholdOverride = 63, whiteThresholdOverride = 192)
            .detectNear(PointD(31.5, 31.5))
        assertTrue(finder != null, "a resampled finder must be detected")
        assertEquals(FinderEvidence.COMPLETE_CROSS, finder!!.evidence)
        assertTrue(PointD(finder.centerX, finder.centerY).distanceTo(PointD(31.8, 31.8)) < 1.0,
            "complete finder center drifted to (${finder.centerX}, ${finder.centerY})")
    }

    @Test
    fun unknownFinderRingIsNotTreatedAsAnEdge() {
        val image = resampledFinderImage(ringLuma = 128)
        val finder = FinderDetector(image, blackThresholdOverride = 63, whiteThresholdOverride = 192)
            .detectNear(PointD(31.5, 31.5))
        assertTrue(finder == null || finder.evidence != FinderEvidence.COMPLETE_CROSS,
            "an unknown white ring must not complete the 1:1:3:1:1 cross")
    }

    /** Area-samples a 7.95-pixel finder with a 4-pixel margin; [ringLuma] fills its white ring. */
    private fun resampledFinderImage(ringLuma: Int): LumaImage {
        val size = 72
        val pitch = 7.95
        val samples = 8
        val pixels = IntArray(size * size) { index ->
            var luma = 0.0
            for (sy in 0 until samples) for (sx in 0 until samples) {
                val mx = floor((index % size + (sx + .5) / samples - 4.0) / pitch).toInt()
                val my = floor((index / size + (sy + .5) / samples - 4.0) / pitch).toInt()
                luma += when {
                    mx !in 0..6 || my !in 0..6 -> 255.0
                    mx == 0 || mx == 6 || my == 0 || my == 6 || (mx in 2..4 && my in 2..4) -> 0.0
                    else -> ringLuma.toDouble()
                }
            }
            (luma / (samples * samples)).roundToInt()
        }
        return LumaImage(size, size, pixels)
    }

    private fun pureFinderImage(scale: Int, background: Int = 255): LumaImage {
        val quiet = 5
        val modules = 7 + quiet * 2
        val size = modules * scale
        val pixels = IntArray(size * size) { background }
        for (my in 0 until 7) for (mx in 0 until 7) {
            val black = mx == 0 || mx == 6 || my == 0 || my == 6 || (mx in 2..4 && my in 2..4)
            val x0 = (mx + quiet) * scale
            val y0 = (my + quiet) * scale
            for (y in y0 until y0 + scale) for (x in x0 until x0 + scale) {
                pixels[y * size + x] = if (black) 0 else 255
            }
        }
        return LumaImage(size, size, pixels)
    }
}
