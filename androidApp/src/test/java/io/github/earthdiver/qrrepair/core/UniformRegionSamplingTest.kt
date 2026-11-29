package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.decoder.Version
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uniform occlusions become unknown only when enabled, without changing thresholds or other readings. */
class UniformRegionSamplingTest {
    private val code = Encoder.encode("Uniform occlusions are sampled as unknown modules.", ErrorCorrectionLevel.L,
        mapOf(EncodeHintType.QR_VERSION to 3)).matrix!!
    private val n = code.width
    private val geometry = GridGeometry(3, FinderRole.TOP_LEFT, 32.0, 32.0, 8.0, 0.0)
    private val template = UniformRegionDetector.fixedPatternTemplate(n, Version.getVersionForNumber(3).alignmentPatternCenters)
    private val occluded = (10..18).flatMap { x -> (9..17).map { y -> x to y } }.toSet()
    private val strip = (19..23).flatMap { x -> (12..13).map { y -> x to y } }.toSet()

    private fun dataLike(x: Int, y: Int) = template[y * n + x] == UniformRegionDetector.DATA_LIKE

    private fun image(tone: (x: Int, y: Int, black: Boolean) -> Int): LumaImage {
        val size = (n + 1) * 8
        return LumaImage(size, size, IntArray(size * size) { i ->
            val x = ((i % size - 4) / 8).coerceIn(0, n - 1)
            val y = ((i / size - 4) / 8).coerceIn(0, n - 1)
            tone(x, y, code[x, y].toInt() == 1)
        })
    }

    private fun sample(source: LumaImage, settings: PreprocessSettings, inverted: Boolean = false) =
        MatrixSampler(source, SamplingProfile(settings, inverted)).sample(geometry)

    private fun settings(enabled: Boolean, whiteMin: Int = 192) = PreprocessSettings(version = 3, automaticThresholds = false,
        blackMax = 64, whiteMin = whiteMin, useUniformRegionUnknowns = enabled)

    @Test fun coveredFinderIsUnknownBeforeStructuralRepairAndFixedEditsStayProtected() {
        for (inverted in listOf(false, true)) {
            val source = image { x, y, black ->
                val level = if (x in 0..6 && y in 0..6) 150 else if (black) 0 else 255
                if (inverted) 255 - level else level
            }
            val matrix = sample(source, settings(true, whiteMin = 100), inverted).first
            for (y in 0..6) for (x in 0..6) {
                assertEquals("$x,$y", ModuleValue.ERASED, matrix[x, y].value)
                assertEquals(ModuleSource.IMAGE, matrix[x, y].source)
                assertEquals(-1, matrix.imageMargin(x, y))
            }
            matrix.set(0, 0, ModuleValue.ZERO, 1f, ModuleSource.USER)
            StructuralRepair.apply(matrix, ErrorCorrectionLevel.L, 0)
            assertEquals(ModuleValue.ZERO, matrix[0, 0].value)
            assertEquals(ModuleSource.USER, matrix[0, 0].source)
            assertEquals(ModuleValue.ONE, matrix[3, 3].value)
            assertEquals(ModuleSource.STRUCTURAL, matrix[3, 3].source)
        }
    }

    @Test fun whiteOcclusionBecomesUnknownOnlyWhenEnabled() {
        val source = image { x, y, black -> if ((x to y) in occluded) 255 else if (black) 0 else 255 }
        val disabled = sample(source, settings(false)).first
        for ((x, y) in occluded) assertEquals(ModuleValue.ZERO, disabled[x, y].value)
        val (enabled, stats) = sample(source, settings(true))
        assertEquals(sample(source, settings(false)).second, stats)
        for ((x, y) in occluded) if (dataLike(x, y)) assertEquals("$x,$y", ModuleValue.ERASED, enabled[x, y].value)
        for (y in 0 until n) for (x in 0 until n) {
            val cell = enabled[x, y]
            assertEquals(ModuleSource.IMAGE, cell.source)
            if (cell.value == ModuleValue.ERASED) {
                assertTrue("$x,$y", dataLike(x, y))
                assertEquals(-1, enabled.imageMargin(x, y))
            } else {
                assertEquals("$x,$y", disabled[x, y].value, cell.value)
            }
        }
    }

    @Test fun distinctGrayOcclusionIsBoundedByItsLuminance() {
        val gray = occluded + strip
        val source = image { x, y, black -> if ((x to y) in gray) 150 else if (black) 0 else 255 }
        // A lowered white threshold reads the gray occlusion as light modules.
        val matrix = sample(source, settings(true, whiteMin = 100)).first
        for (y in 0 until n) for (x in 0 until n) {
            val expected = when {
                (x to y) in gray && dataLike(x, y) -> ModuleValue.ERASED
                (x to y) in gray -> ModuleValue.ZERO
                else -> if (code[x, y].toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO
            }
            assertEquals("$x,$y", expected, matrix[x, y].value)
        }
    }

    @Test fun invertedSamplingUsesLogicalModuleValues() {
        val normal = image { x, y, black -> if ((x to y) in occluded) 255 else if (black) 0 else 255 }
        val inverse = LumaImage(normal.width, normal.height, normal.pixels.map { 255 - it }.toIntArray())
        val expected = sample(normal, settings(true)).first
        val actual = sample(inverse, settings(true), inverted = true).first
        for (y in 0 until n) for (x in 0 until n) assertEquals("$x,$y", expected[x, y].value, actual[x, y].value)
    }
}
