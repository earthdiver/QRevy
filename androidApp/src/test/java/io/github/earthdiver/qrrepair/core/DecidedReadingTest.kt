package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/** Curved grids whose pale cells leave too many unknown cells are also read with every cell decided. */
class DecidedReadingTest {
    private val pitch = 8.0
    // Fills version 3-L, so that payload assumptions cannot replace the unknown cells.
    private val text = "Pale cells keep their side of the threshold on bent."
    private class Scene(val image: LumaImage, val settings: PreprocessSettings)

    /** A bent symbol in which about half of the data cells are pale: between the thresholds, but on their own side. */
    private fun scene(inverted: Boolean = false, wrong: Boolean = false, pale: Boolean = true): Scene {
        val code = Encoder.encode(text, ErrorCorrectionLevel.L, mapOf(EncodeHintType.QR_VERSION to 3)).matrix
        val n = code.width; val last = n - 1.0; val side = ((n + 12) * pitch).toInt()
        val data = QrCellRegions(3).codewordCoordinates
        if (wrong) for (c in data) if ((c.x * 5 + c.y * 3) % 7 < 3) code[c.x, c.y] = 1 - code[c.x, c.y]
        fun lift(x: Double, y: Double): Double {
            val u = ((x + .5) / n).coerceIn(0.0, 1.0); val v = ((y + .5) / n).coerceIn(0.0, 1.0)
            return .8 * sin(PI * u) * sin(PI * v)
        }
        fun position(x: Double, y: Double) = PointD((x + lift(x, y) + 6.5) * pitch - .5, (y - lift(x, y) + 6.5) * pitch - .5)
        fun tone(px: Double, py: Double): Int {
            val tx = (px + .5) / pitch - 6.5; val ty = (py + .5) / pitch - 6.5; var x = tx; var y = ty
            repeat(12) { val s = lift(x, y); x = tx - s; y = ty + s }
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            if (mx !in 0 until n || my !in 0 until n) return 220
            val dark = code[mx, my].toInt() == 1
            return if (pale && Coord(mx, my) in data && (mx * 7 + my * 11 + mx * my) % 5 < 3) (if (dark) 92 else 168)
                else if (dark) 40 else 220
        }
        val image = LumaImage(side, side, IntArray(side * side) { i ->
            val value = listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).sumOf { dx -> tone(i % side + dx, i / side + dy) } } / 4
            if (inverted) 255 - value else value
        })
        val quad = ImageQuad(position(0.0, 0.0), position(last, 0.0), position(last, last), position(0.0, last))
        return Scene(image, PreprocessSettings(photographicSource = true, automaticThresholds = true, version = 3, manualQuad = quad,
            logicalGridAssigned = true, confirmedFinderPolarity = if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL,
            provisionalBlackMax = 96, provisionalWhiteMin = 160).withInitialErrorLimits())
    }

    private fun run(scene: Scene, settings: PreprocessSettings = scene.settings): Pair<QuickAutoRecoveryResult, String> {
        val trace = AutomaticScanTrace()
        return QuickAutoRecovery().run(scene.image, settings, AutomaticScanBudget(clockMillis = { 0L }, trace = trace)) to trace.report()
    }

    @Test fun paleCellsOfACurvedGridAreDecidedAndDetailedRepairRepeatsTheReading() {
        for (inverted in listOf(false, true)) {
            val scene = scene(inverted)
            val (result, report) = run(scene)
            assertEquals("inverted=$inverted", text, result.selected?.text)
            assertTrue(report, Regex("DECIDED_READING: END .*selected=true").containsMatchIn(report))
            val entry = result.selectedEntry!!; val reading = entry.profile!!.settings
            assertNotNull(entry.attempt.hypothesis.geometry.warp)
            assertTrue(reading.decideShiftSensitiveCells && reading.localContrastSampling)
            assertFalse(reading.automaticThresholds)
            assertEquals(reading.blackMax + 1, reading.whiteMin)
            val adopted = scene.settings.withSelectedReading(result)
            assertTrue(adopted.decideShiftSensitiveCells && adopted.localContrastSampling)
            assertFalse(adopted.automaticThresholds)
            assertEquals(reading.blackMax to reading.whiteMin, adopted.blackMax to adopted.whiteMin)
            val again = MatrixSampler(adopted.analysisImage(scene.image), SamplingProfile(adopted, inverted)).sample(adopted.previewGeometry!!).first
            for (y in 0 until again.dimension) for (x in 0 until again.dimension)
                assertEquals("$x,$y", entry.attempt.matrix[x, y].value, again[x, y].value)
        }
    }

    @Test fun clearCellsAreReadWithoutDecidingAny() {
        val scene = scene(pale = false)
        val (result, report) = run(scene)
        assertEquals(text, result.selected?.text)
        assertFalse(report, "selected=true" in report.lines().filter { "DECIDED_READING" in it }.joinToString())
        val adopted = scene.settings.withSelectedReading(result)
        assertTrue(adopted.automaticThresholds)
        assertFalse(adopted.decideShiftSensitiveCells || adopted.localContrastSampling)
    }

    @Test fun anUnsuccessfulDecidedReadingLeavesNothingInTheResult() {
        val scene = scene(wrong = true)
        val (result, report) = run(scene)
        assertNull(result.selected)
        assertTrue(report, "DECIDED_READING: END" in report)
        fun decided(thresholds: ThresholdPair?) = thresholds != null && thresholds.whiteMin - thresholds.blackMax == 1
        assertTrue(result.recovery.attempts.isNotEmpty())
        assertTrue(result.recovery.attempts.none { decided(it.samplingStats.thresholds) })
        assertTrue(result.recovery.entries.none { decided(it.attempt.samplingStats.thresholds) })
        assertEquals(scene.settings, scene.settings.withSelectedReading(result))
    }
}
