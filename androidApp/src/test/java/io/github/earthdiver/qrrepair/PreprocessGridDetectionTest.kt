package io.github.earthdiver.qrrepair

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.earthdiver.qrrepair.core.*
import io.github.earthdiver.qrrepair.ui.BitmapUtils
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreprocessGridDetectionTest {
    @Test fun syntheticSymbolReestimatesVersionOrientationAndLmFromCurrentImage() {
        val bits = QRCodeWriter().encode("grid re-estimation", BarcodeFormat.QR_CODE, 290, 290,
            mapOf(com.google.zxing.EncodeHintType.QR_VERSION to 2))
        for (inverted in listOf(false, true)) {
        val bitmap = Bitmap.createBitmap(bits.width, bits.height, Bitmap.Config.ARGB_8888)
        for (y in 0 until bits.height) for (x in 0 until bits.width)
            bitmap.setPixel(x, y, if (bits[x, y] != inverted) android.graphics.Color.rgb(20, 20, 20) else android.graphics.Color.rgb(180, 180, 180))
        try {
            val image = BitmapUtils.prepare(bitmap)
            val result = PreprocessGridDetection.detect(image.luma, bitmap, PreprocessSettings(version = 1), RecoveryCancellation.NONE)
            assertTrue(result.found)
            assertEquals(2, result.settings.version)
            assertTrue(result.settings.logicalGridAssigned)
            assertEquals(3, result.settings.manualFinders.size)
            assertEquals(if (inverted) FinderPolarity.INVERTED else FinderPolarity.NORMAL, result.settings.confirmedFinderPolarity)
            assertNotNull(result.lm)
            val sampled = MatrixSampler(image.luma, SamplingProfile(result.settings, inverted)).sample(result.geometry).first
            assertEquals(25, sampled.dimension)
        } finally { bitmap.recycle() }
        }
    }
}
