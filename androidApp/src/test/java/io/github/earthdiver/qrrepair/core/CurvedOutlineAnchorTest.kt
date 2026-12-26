package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/** Small bent symbols whose Finders neither pattern matching nor the outlines of the original pixels can measure. */
class CurvedOutlineAnchorTest {
    private val text = "QRevy"
    private val pitch = 1.6
    private class Scene(val image: LumaImage, val base: GridGeometry)

    private fun scene(version: Int, bend: Double, inverted: Boolean): Scene {
        val code = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.QR_VERSION to version)).matrix
        val n = code.width; val last = n - 1.0; val side = ((n + 10 + bend) * pitch).toInt()
        fun lift(x: Double) = bend * sin(PI * (x + .5) / n)
        fun position(x: Double, y: Double) = PointD((x + 5.5) * pitch - .5, (y + lift(x) + 5.5) * pitch - .5)
        fun black(px: Double, py: Double): Boolean {
            val x = (px + .5) / pitch - 5.5; val y = (py + .5) / pitch - 5.5 - lift(x)
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return mx in 0 until n && my in 0 until n && code[mx, my].toInt() == 1
        }
        val image = LumaImage(side, side, IntArray(side * side) { i ->
            val dark = listOf(-.33, 0.0, .33).sumOf { dy -> listOf(-.33, 0.0, .33).count { dx -> black(i % side + dx, i / side + dy) } }
            val value = 230 - 190 * dark / 9
            if (inverted) 255 - value else value
        })
        val quad = ImageQuad(position(0.0, 0.0), position(last, 0.0), position(last, last), position(0.0, last))
        return Scene(image, GridGeometry(version, FinderRole.TOP_LEFT, 0.0, 0.0, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored())
    }
    private fun profile(scene: Scene, inverted: Boolean) = SamplingProfile(PreprocessSettings(version = scene.base.version,
        manualQuad = scene.base.imageQuad, distortionCorrection = true, blackMax = 100, whiteMin = 155), inverted)

    @Test fun enlargedOutlinesMeasureFindersThatOtherRoutesMiss() {
        for (version in 2..4) for (inverted in listOf(false, true)) {
            val label = "version=$version inverted=$inverted"
            val scene = scene(version, 1.2, inverted); val profile = profile(scene, inverted)
            assertTrue(label, CurvedFinderContours(scene.image, inverted) { false }.seeds(scene.base).isEmpty())
            for (progressive in listOf(false, true)) {
                val detector = CurvedGridDetector(scene.image, profile)
                val grids = if (progressive) detector.progressiveCandidates(scene.base).toList() else detector.candidates(scene.base)
                assertTrue(label, grids.isNotEmpty())
                assertFalse(label, detector.contourMemoryLimited)
                val best = grids.minBy { geometryRankingUnknownCount(scene.image, it, profile) { false } }
                assertTrue(label, RecoveryEngine().recover(MatrixSampler(scene.image, profile).sample(best).first,
                    listDecodingBudget = ListDecodingBudget(0)).any { it.payloadParsed && it.text == text })
            }
        }
    }

    @Test fun outlinesRespectTheMemoryLimitAndCancellation() {
        val scene = scene(3, 1.2, false); val profile = profile(scene, false)
        val limited = CurvedGridDetector(scene.image, profile, maxContourWorkingBytes = 0)
        assertTrue(limited.candidates(scene.base).isEmpty())
        assertTrue(limited.contourMemoryLimited)
        assertTrue(CurvedGridDetector(scene.image, profile, stopRequested = { true }).candidates(scene.base).isEmpty())
    }
}
