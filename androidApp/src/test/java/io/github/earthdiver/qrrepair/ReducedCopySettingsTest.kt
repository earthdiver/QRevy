package io.github.earthdiver.qrrepair

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import io.github.earthdiver.qrrepair.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReducedCopySettingsTest {
    /** Tone adjustments change the luminance only; the source colors must not decide where the grid is. */
    @Test fun gridOfAReducedCopyFollowsTheAdjustedLuminance() {
        val code = Encoder.encode("ADJUSTED TONES", ErrorCorrectionLevel.M).matrix
        val n = code.width; val pitch = 6; val size = (n + 8) * pitch
        val luminance = IntArray(size * size) { i ->
            val x = i % size / pitch - 4; val y = i / size / pitch - 4
            if (x in 0 until n && y in 0 until n && code[x, y].toInt() == 1) 20 else 235
        }
        val copy = LumaImage(size, size, luminance, IntArray(size * size) { 0x808080 })
        val settings = PreprocessSettings(photographicSource = true, automaticThresholds = true).withInitialGrid(null)
        val prepared = assertNotNullValue(InitialGridDetection.reducedCopySettings(copy, settings, RecoveryCancellation.NONE, null))
        assertEquals((n - 17) / 4, prepared.version)
        assertNotNull(prepared.manualQuad)
    }

    private fun <T : Any> assertNotNullValue(value: T?): T { assertNotNull(value); return value!! }
}
