package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test

class QuickAutoSchedulingTest {
    private fun interruptedFirstTrial(totalTimeout: Boolean = false, userStop: Boolean = false): QuickAutoRecoveryResult {
        val qr = Encoder.encode("timed trial", ErrorCorrectionLevel.H,
            mapOf(EncodeHintType.QR_VERSION to 2, EncodeHintType.QR_MASK_PATTERN to 3)).matrix
        val matrix = QrMatrix(qr.width).apply {
            for (y in 0 until dimension) for (x in 0 until dimension)
                set(x, y, if (qr[x, y].toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO, 1f, ModuleSource.IMAGE)
        }
        val pitch = 5; val margin = 20; val n = matrix.dimension
        val size = n * pitch + margin * 2
        val image = LumaImage(size, size, IntArray(size * size) { i ->
            val px = i % size - margin; val py = i / size - margin
            val x = px / pitch; val y = py / pitch
            if (px < 0 || py < 0 || x >= n || y >= n) 255 else when (matrix[x, y].value) {
                ModuleValue.ZERO -> 255
                ModuleValue.ONE -> 0
                ModuleValue.ERASED -> 120
            }
        })
        val a = margin + (pitch - 1) / 2.0; val b = a + (n - 1) * pitch
        val settings = PreprocessSettings(version = 2,
            manualQuad = ImageQuad(PointD(a, a), PointD(b, a), PointD(b, b), PointD(a, b)),
            blackMax = 40, whiteMin = 210, automaticThresholds = false, photographicSource = true,
            lmCorrectionEnabled = false)
        var now = 0L
        var interrupted = false
        val trace = AutomaticScanTrace { now }
        fun decodingStarted() = trace.report().contains("DECODE: START policy=AUTOMATIC_BASIC assumption=NONE ")
        val budget = AutomaticScanBudget.forImport(false, trace = trace, clockMillis = {
            if (!interrupted && decodingStarted()) {
                interrupted = true
                now = if (totalTimeout) 20_000 else AutomaticScanBudget.PREPARATION_MILLIS - 1
            }
            now
        }, stopRequested = {
            (userStop && decodingStarted()) || trace.report().contains("LM: START") ||
                trace.report().contains("CURVE_GENERATION: START")
        })
        return QuickAutoRecovery().run(image, settings, budget)
    }

    @Test fun aSlowTrialContinuesWithinTheSharedAllowance() {
        val result = interruptedFirstTrial()
        assertEquals("timed trial", result.selected?.text)
        assertEquals(AutomaticScanAssumption.NONE, result.assumption)
        assertFalse(result.diagnosticReport!!.contains("LM: START"))
    }

    @Test fun totalDeadlineDoesNotStartAnotherAssumptionTrial() {
        val result = interruptedFirstTrial(totalTimeout = true)
        assertNull(result.selected)
        assertTrue(result.diagnosticReport!!.contains("reason=TOTAL_TIME_LIMIT"))
        assertFalse(result.diagnosticReport.contains("assumption=UTF8 "))
    }

    @Test fun userCancellationDoesNotStartAnotherAssumptionTrial() {
        val result = interruptedFirstTrial(userStop = true)
        assertNull(result.selected)
        assertTrue(result.diagnosticReport!!.contains("reason=STOP_REQUESTED"))
        assertFalse(result.diagnosticReport.contains("assumption=UTF8 "))
    }
}
