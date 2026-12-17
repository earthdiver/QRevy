package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test

class QuickAutoListRadiusTest {
    private class Fixture(errors: Int = 10) {
        val text = "RADIUS"
        val qr = Encoder.encode(text, ErrorCorrectionLevel.H,
            mapOf(EncodeHintType.QR_VERSION to 1, EncodeHintType.QR_MASK_PATTERN to 0)).matrix
        val matrix = QrMatrix(qr.width).apply {
            for (y in 0 until dimension) for (x in 0 until dimension)
                set(x, y, if (qr[x, y].toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO, 1f, ModuleSource.IMAGE)
        }
        init {
            // Ten one-bit parity errors exceed the +1 radius (nine symbols), but fit the
            // automatic eleven-bit mismatch allowance. Payload assumptions cannot repair parity.
            for (word in CodewordExtractor.extract(matrix, 1, 0).codewords.drop(9).take(errors)) {
                val p = word.coordinates.last()
                matrix.set(p.x, p.y, if (matrix[p.x, p.y].value == ModuleValue.ONE)
                    ModuleValue.ZERO else ModuleValue.ONE, 1f, ModuleSource.IMAGE)
            }
        }
        private val pitch = 5
        private val margin = 20
        private val size = matrix.dimension * pitch + margin * 2
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val x = (i % size - margin); val y = (i / size - margin)
            if (x < 0 || y < 0 || x / pitch >= matrix.dimension || y / pitch >= matrix.dimension) 255
            else if (matrix[x / pitch, y / pitch].value == ModuleValue.ONE) 0 else 255
        })
        val saved = PreprocessSettings(version = 1,
            manualQuad = ImageQuad(PointD(22.0, 22.0), PointD(122.0, 22.0),
                PointD(122.0, 122.0), PointD(22.0, 122.0)),
            formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.H, 0),
            automaticThresholds = false, blackMax = 40, whiteMin = 210,
            lmCorrectionEnabled = false, listDecodingAdditionalErrors = 3, knownBitErrorLimit = 2)
        fun run(): QuickAutoRecoveryResult = QuickAutoRecovery().run(image, saved,
            AutomaticScanBudget(trace = AutomaticScanTrace { 0L }, timeLimitsEnabled = false))
    }

    @Test fun automaticRepairKeepsTheOrdinaryListRadiusAndSavedSettings() {
        val f = Fixture()
        val result = f.run()
        val report = result.diagnosticReport!!
        assertNull(report, result.selected)
        assertTrue(report, report.contains("listExtension=1"))
        assertFalse(report, report.contains("listExtension=2"))
        assertEquals(3, f.saved.listDecodingAdditionalErrors)
        assertEquals(2, f.saved.knownBitErrorLimit)
        assertFalse(f.saved.lmCorrectionEnabled)
    }

    @Test fun ordinaryDamageIsRecoveredWithTheOrdinaryRadius() {
        val result = Fixture(errors = 0).run()
        assertEquals("RADIUS", result.selected?.text)
        assertFalse(result.diagnosticReport!!.contains("listExtension=2"))
    }
}
