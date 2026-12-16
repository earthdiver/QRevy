package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Modules whose reading changes under small sampling shifts stay unknown by default. When enabled, they are
 * classified from their center brightness as low-margin image readings; other readings and thresholds are unchanged.
 */
class ShiftSensitiveSamplingTest {
    private val code = Encoder.encode("Shift-sensitive modules use their center brightness.", ErrorCorrectionLevel.L,
        mapOf(EncodeHintType.QR_VERSION to 3)).matrix!!
    private val n = code.width
    private val geometry = GridGeometry(3, FinderRole.TOP_LEFT, 32.0, 32.0, 8.0, 0.0)

    /** Modules are drawn [shift] pixels right and down of the sampled grid, more than a third of a module. */
    private fun image(shift: Int = 3, inverted: Boolean = false): LumaImage {
        val size = (n + 1) * 8
        return LumaImage(size, size, IntArray(size * size) { i ->
            val x = ((i % size - 4 - shift).floorDiv(8)).coerceIn(0, n - 1)
            val y = ((i / size - 4 - shift).floorDiv(8)).coerceIn(0, n - 1)
            val level = if (code[x, y].toInt() == 1) 0 else 255
            if (inverted) 255 - level else level
        })
    }

    private fun settings(enabled: Boolean) = PreprocessSettings(version = 3, automaticThresholds = false,
        blackMax = 64, whiteMin = 192, photographicSource = true, decideShiftSensitiveCells = enabled)

    private fun sample(source: LumaImage, enabled: Boolean, inverted: Boolean = false) =
        MatrixSampler(source, SamplingProfile(settings(enabled), inverted)).sample(geometry)

    private fun expected(x: Int, y: Int) = if (code[x, y].toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO

    @Test fun shiftSensitiveModulesStayUnknownUnlessEnabled() {
        val source = image()
        val (disabled, disabledStats) = sample(source, enabled = false)
        val (enabled, enabledStats) = sample(source, enabled = true)
        assertEquals(disabledStats, enabledStats)
        var sensitive = 0
        var estimated = 0
        var correct = 0
        for (y in 0 until n) for (x in 0 until n) {
            assertEquals(ModuleSource.IMAGE, enabled[x, y].source)
            if (disabled[x, y].value == ModuleValue.ERASED) {
                sensitive++
                if (enabled[x, y].value == ModuleValue.ERASED) continue
                estimated++
                if (enabled[x, y].value == expected(x, y)) correct++
                // A center-brightness reading is not a confirmed observation and keeps no image margin.
                assertEquals("$x,$y", 0, enabled.imageMargin(x, y))
            } else {
                assertEquals("$x,$y", disabled[x, y].value, enabled[x, y].value)
                assertEquals("$x,$y", disabled.imageMargin(x, y), enabled.imageMargin(x, y))
            }
        }
        assertTrue("the shifted drawing must leave some modules shift-sensitive", sensitive > 20)
        assertTrue("most shift-sensitive modules are estimated", estimated * 2 > sensitive)
        assertTrue("center brightness estimates the drawn value", correct * 10 >= estimated * 9)
    }

    @Test fun alignedModulesAreUnaffected() {
        val source = image(shift = 0)
        val disabled = sample(source, enabled = false).first
        val enabled = sample(source, enabled = true).first
        for (y in 0 until n) for (x in 0 until n) {
            assertEquals("$x,$y", disabled[x, y].value, enabled[x, y].value)
            assertEquals("$x,$y", disabled.imageMargin(x, y), enabled.imageMargin(x, y))
        }
    }

    @Test fun invertedSamplingUsesLogicalModuleValues() {
        val expected = sample(image(), enabled = true).first
        val actual = sample(image(inverted = true), enabled = true, inverted = true).first
        for (y in 0 until n) for (x in 0 until n) assertEquals("$x,$y", expected[x, y].value, actual[x, y].value)
    }
}
