package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Valid symbols on folded, blurred and partly covered paper must be decoded to their text, not only be followed closely. */
class FoldedSymbolRecoveryTest {
    private class Case(val version: Int, val level: ErrorCorrectionLevel, val slope: Double, val blur: Double, val direction: Double)
    private fun text(version: Int) = "FOLDED $version " + "A".repeat(version)

    private fun image(case: Case, inverted: Boolean, pitch: Double): Pair<LumaImage, GridGeometry> {
        val code = Encoder.encode(text(case.version), case.level, mapOf(EncodeHintType.QR_VERSION to case.version)).matrix
        val n = code.width; val margin = 6; val side = ((n + 2 * margin) * pitch).roundToInt()
        // Flat with all Finders up to a diagonal fold, tilted behind it.
        fun shift(x: Double, y: Double): PointD {
            val size = case.slope * n * max(0.0, (max(0.0, x + .5) + max(0.0, y + .5)) / (2 * n) - .6)
            return PointD(size * cos(case.direction), size * sin(case.direction))
        }
        fun tone(px: Double, py: Double): Double {
            val tx = (px + .5) / pitch - margin - .5; val ty = (py + .5) / pitch - margin - .5
            if (tx > n * .35 && tx < n * .47 && ty > n * .45 && ty < n * .57) return 128.0 // A gray sticker.
            var x = tx; var y = ty; repeat(15) { val s = shift(x, y); x = tx - s.x; y = ty - s.y }
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return if (mx in 0 until n && my in 0 until n && code[mx, my].toInt() == 1) 55.0 else 205.0
        }
        var tones = FloatArray(side * side) { i -> (listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).sumOf { dx -> tone(i % side + dx, i / side + dy) } } / 4).toFloat() }
        val sigma = case.blur * pitch; val r = ceil(sigma * 3).toInt(); val kernel = DoubleArray(2 * r + 1) { exp(-(it - r.toDouble()) * (it - r) / (2 * sigma * sigma)) }; val sum = kernel.sum()
        // Each pass blurs the rows and turns the image, so two passes restore the orientation.
        repeat(2) { val from = tones; tones = FloatArray(side * side) { i -> ((-r..r).sumOf { d -> kernel[d + r] * from[i % side * side + (i / side + d).coerceIn(0, side - 1)] } / sum).toFloat() } }
        val noise = Random(5)
        val image = LumaImage(side, side, IntArray(side * side) { val value = (tones[it].roundToInt() + noise.nextInt(-8, 9)).coerceIn(0, 255); if (inverted) 255 - value else value })
        // The starting grid knows the flat part only.
        val first = (margin + .5) * pitch - .5; val end = first + (n - 1) * pitch
        val quad = ImageQuad(PointD(first, first), PointD(end, first), PointD(end, end), PointD(first, end))
        return image to GridGeometry(case.version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
    }

    private fun decoded(image: LumaImage, base: GridGeometry, inverted: Boolean, track: Boolean): List<String?> {
        val profile = SamplingProfile(PreprocessSettings(version = base.version, manualQuad = base.imageQuad, distortionCorrection = true, automaticThresholds = true,
            blackMax = 100, whiteMin = 160), inverted)
        val best = CurvedGridDetector(image, profile, trackDeformation = track, maxContourWorkingBytes = CurvedFinderContours.DEFAULT_WORKING_BYTES).candidates(base)
            .minByOrNull { geometryRankingUnknownCount(image, it, profile) { false } } ?: return emptyList()
        return RecoveryEngine().recover(MatrixSampler(image, profile).sample(best).first, listDecodingBudget = ListDecodingBudget(0)).filter { it.payloadParsed }.map { it.text }.distinct()
    }

    @Test fun foldedSymbolsAreDecoded() {
        val cases = listOf(Case(3, ErrorCorrectionLevel.L, .34, .3, 4.71), Case(5, ErrorCorrectionLevel.L, .34, .3, 5.5), Case(7, ErrorCorrectionLevel.L, .34, .3, 2.36),
            Case(15, ErrorCorrectionLevel.Q, .22, .3, 2.36))
        for (case in cases) for (inverted in listOf(false, true)) {
            val label = "version=${case.version} inverted=$inverted"
            val (image, base) = image(case, inverted, if (case.version > 10) 5.0 else 7.0)
            assertEquals(label, listOf(text(case.version)), decoded(image, base, inverted, track = true))
            // Landmarks alone do not follow these folds.
            assertNotEquals("$label without tracking", listOf(text(case.version)), decoded(image, base, inverted, track = false))
        }
    }
}
