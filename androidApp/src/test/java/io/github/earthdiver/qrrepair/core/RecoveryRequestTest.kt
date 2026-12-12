package io.github.earthdiver.qrrepair.core

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test

class RecoveryRequestTest {
    @Test fun settingsResolveTheActualGeometryLimitAndSnapshotOnlyFixedEvidence() {
        val fixed = Coord(10, 10)
        val soft = Coord(11, 10)
        val erased = Coord(12, 10)
        val edits = mutableMapOf(fixed to ModuleValue.ONE, soft to ModuleValue.ZERO, erased to ModuleValue.ERASED)
        val settings = PreprocessSettings(version = 1, dataEccMismatchLimitMode = ErrorLimitMode.AUTOMATIC,
            formatMismatchLimitMode = ErrorLimitMode.STRICT, preRecoveryEdits = edits,
            preRecoverySoftEdits = setOf(soft), lockManualBits = false,
            formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.Q, 3))
        val request = RecoveryRequest.fromSettings(settings, version = 7)
        assertEquals(ErrorLimitPolicy.defaultData(7), request.maxKnownDataEccMismatches)
        assertNotEquals(settings.effectiveDataEccMismatchLimit, request.maxKnownDataEccMismatches)
        assertEquals(6, request.maxFormatMismatches)
        assertEquals(settings.formatConstraint, request.formatConstraint)
        assertEquals(false, request.displayLockManualBits)
        edits.clear()
        assertEquals(mapOf(fixed to ModuleValue.ONE), request.manualEdits)
    }

    @Test fun bothEntryPointsPreserveCandidateEvidenceAndReportedConditions() {
        val fixture = Fixture()
        val settings = PreprocessSettings(version = 2, formatConstraint = fixture.format,
            trustKnownPayloadCount = true, assumeUtf8ByteSegments = true, lockManualBits = false,
            formatMismatchLimit = 0, dataEccMismatchLimit = 0, partialBitSearchLimit = 13,
            listDecodingAdditionalErrors = 2, knownBitErrorLimit = 2)
        val engine = RecoveryEngine()
        val typed = engine.recoverWithDiagnostics(fixture.matrix, RecoveryRequest.fromSettings(settings))
        val legacy = engine.recoverWithDiagnostics(fixture.matrix, formatConstraint = fixture.format,
            trustKnownPayloadCount = true, assumeUtf8ByteSegments = true, displayLockManualBits = false,
            maxFormatMismatches = 0, maxKnownDataEccMismatches = 0, partialBitSearchLimit = 13,
            listDecodingAdditionalErrors = 2, knownBitErrorLimit = 2)
        val candidate = typed.candidates.single()
        assertEquals(fixture.text, candidate.text)
        assertArrayEquals(legacy.candidates.single().correctedInterleaved, candidate.correctedInterleaved)
        assertEquals(legacy.candidates.single().repairInfo, candidate.repairInfo)
        assertEquals(legacy.searchDiagnostic, typed.searchDiagnostic)
        assertEquals(legacy.discoveredCandidates, typed.discoveredCandidates)
        assertEquals(RecoveryDisplayConditions(true, false, fixture.format, 0, 0, 13, 2, 2, true),
            candidate.displayConditions)
    }

    @Test fun aReusableRequestDoesNotCarryAnEarlierStopOrDiscoveryStateIntoTheNextRun() {
        val fixture = Fixture()
        val request = RecoveryRequest(formatConstraint = fixture.format, maxKnownDataEccMismatches = 0)
        val engine = RecoveryEngine()
        val stopped = engine.recoverWithDiagnostics(fixture.matrix, request,
            RecoveryExecutionControls(stopRequested = { true }, stopIsTimeLimit = { true }))
        assertTrue(stopped.candidates.isEmpty())
        assertTrue(SearchIncompleteReason.TIME_LIMIT in stopped.searchDiagnostic.incompleteReasons)
        val complete = engine.recoverWithDiagnostics(fixture.matrix, request)
        assertEquals(fixture.text, complete.candidates.single().text)
        assertFalse(SearchIncompleteReason.TIME_LIMIT in complete.searchDiagnostic.incompleteReasons)
        assertEquals(RecoveryDiscoveryCount.Exact(1), complete.discoveredCandidates)
    }

    @Test fun interruptionSnapshotsRetainValidatedCandidatesWithoutChangingCompletion() {
        val fixture = Fixture()
        val request = RecoveryRequest(formatConstraint = fixture.format, maxKnownDataEccMismatches = 0)
        val engine = RecoveryEngine()
        val snapshots = mutableListOf<RecoveryOutcome>()
        val complete = engine.recoverWithDiagnostics(fixture.matrix, request,
            RecoveryExecutionControls(onPartialResult = snapshots::add))
        val partial = snapshots.last()
        assertEquals(fixture.text, partial.candidates.single().text)
        assertTrue(partial.candidates.all { it.isSelectableRecovery })
        assertTrue(SearchIncompleteReason.USER_INTERRUPTED in partial.searchDiagnostic.incompleteReasons)
        assertFalse(SearchIncompleteReason.USER_INTERRUPTED in complete.searchDiagnostic.incompleteReasons)
        assertArrayEquals(complete.candidates.single().correctedInterleaved, partial.candidates.single().correctedInterleaved)
        assertEquals(engine.recoverWithDiagnostics(fixture.matrix, request).searchDiagnostic, complete.searchDiagnostic)
        var stop = false
        fixture.matrix.setImageMargin(10, 10, 20)
        val stopped = engine.recoverWithDiagnostics(fixture.matrix, request.copy(maxKnownDataEccMismatches = null),
            RecoveryExecutionControls(stopRequested = { stop }, onPartialResult = { stop = true }))
        assertEquals(fixture.text, stopped.candidates.single().text)
        assertTrue(SearchIncompleteReason.USER_INTERRUPTED in stopped.searchDiagnostic.incompleteReasons)
    }

    @Test fun snapshotsWaitForFourTimesThePreviousDeliveryDuration() {
        var now = 0L
        val spacing = PartialResultSpacing { now }
        val delivered = mutableListOf<Long>()
        fun offer() = spacing.deliver { delivered += now; now += 10 }
        assertTrue(offer())
        now = 49
        assertFalse(offer())
        now = 50
        assertTrue(offer())
        now = 99
        assertFalse(offer())
        now = 100
        assertTrue(offer())
        assertEquals(listOf(0L, 50L, 100L), delivered)
    }

    @Test fun aWithheldSnapshotIsDeliveredAtTheFirstSafePointAfterItsSpacing() {
        var now = 0L
        val spacing = PartialResultSpacing { now }
        val delivered = mutableListOf<String>()
        assertTrue(spacing.deliver { delivered += "first"; now += 10 })
        now = 20
        assertFalse(spacing.deliver { delivered += "second" })
        assertFalse(spacing.deliverWithheld())
        now = 50
        assertTrue(spacing.deliverWithheld())
        // Nothing is withheld after a delivery, so later safe points do not repeat it.
        now = 1_000
        assertFalse(spacing.deliverWithheld())
        assertEquals(listOf("first", "second"), delivered)
    }

    @Test fun aWithheldChangeOutlivesItsTrialThroughTheSourceThatAbsorbedIt() {
        var now = 0L
        val spacing = PartialResultSpacing { now }
        val delivered = mutableListOf<String>()
        spacing.deliver { delivered += "trial"; now += 10 }
        val ended: () -> Unit = { delivered += "ended trial" }
        now = 20
        assertFalse(spacing.deliver(ended))
        spacing.release(ended)
        now = 100
        assertFalse("An ended trial must not present its stale state", spacing.deliverWithheld())
        spacing.continueWith { delivered += "accumulated" }
        assertTrue(spacing.deliverWithheld())
        // Handing over a source does not itself record a change.
        spacing.continueWith { delivered += "unchanged" }
        now = 1_000
        assertFalse(spacing.deliverWithheld())
        // Releasing a source that is no longer current keeps the current one.
        spacing.release(ended)
        assertTrue(spacing.deliver { delivered += "next" })
        assertEquals(listOf("trial", "accumulated", "next"), delivered)
    }

    @Test fun candidateFloodsDeliverSpacedSnapshotsWithoutChangingCompletion() {
        val matrix = floodMatrix()
        val (unspaced, every) = recoverFlood(matrix, PartialResultSpacing { 0L })
        assertTrue("The fixture must find many candidates", unspaced.candidates.size > 10)
        assertTrue(every.size >= unspaced.candidates.size)
        assertTrue(unspaced.candidates.any { it.text == "FLOOD" })
        // Time passes only while a snapshot is delivered, so its spacing never elapses during the search.
        var now = 0L
        val (spaced, delivered) = recoverFlood(matrix, PartialResultSpacing { now }.also { spacing ->
            spacing.deliver { now += 1_000 }
        })
        assertTrue(delivered.isEmpty())
        assertEquals(unspaced.candidates.map { it.correctedInterleaved.toList() },
            spaced.candidates.map { it.correctedInterleaved.toList() })
        assertEquals(unspaced.searchDiagnostic, spaced.searchDiagnostic)
    }

    @Test fun candidatesWithheldBySpacingReachALaterSnapshotWithoutFurtherDiscoveries() {
        // Every clock reading advances time, so a withheld change falls due after some safe points.
        // A slow presentation makes the spacing withhold changes found shortly after a delivery.
        var now = 0L
        val (outcome, snapshots) = recoverFlood(floodMatrix(), PartialResultSpacing { now++ }) { now += 60 }
        fun selectable(outcome: RecoveryOutcome) =
            outcome.candidates.filter { it.isSelectableRecovery }.map { it.correctedInterleaved.toList() }.toSet()
        val completed = selectable(outcome)
        assertTrue("The fixture must find many candidates", completed.size > 10)
        assertTrue("Spacing must still withhold some snapshots", snapshots.size < completed.size)
        assertTrue("The last snapshot must hold every completed candidate",
            selectable(snapshots.last()).containsAll(completed))
    }

    /** Most cells are unknown, so many valid payloads satisfy the remaining evidence. */
    private fun floodMatrix(): QrMatrix {
        val qr = Encoder.encode("FLOOD", ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 1))
        return QrMatrix(qr.matrix.width).apply {
            for (y in 0 until dimension) for (x in 0 until dimension) {
                if ((x * 5 + y * 3) % 5 == 0) set(x, y, if (qr.matrix.get(x, y).toInt() == 1) ModuleValue.ONE
                    else ModuleValue.ZERO, 1f, ModuleSource.IMAGE)
                else set(x, y, ModuleValue.ERASED, 0f, ModuleSource.IMAGE)
            }
        }
    }

    private fun recoverFlood(matrix: QrMatrix, spacing: PartialResultSpacing,
        present: () -> Unit = {}): Pair<RecoveryOutcome, List<RecoveryOutcome>> {
        val snapshots = mutableListOf<RecoveryOutcome>()
        val outcome = RecoveryEngine().recoverWithDiagnostics(matrix.copy(), RecoveryRequest(listDecodingAdditionalErrors = 0),
            RecoveryExecutionControls(listDecodingBudget = ListDecodingBudget(0),
                onPartialResult = { snapshots += it; present() }, partialResultSpacing = spacing))
        return outcome to snapshots
    }

    private class Fixture {
        val text = "REQUEST CONTRACT"
        private val qr = Encoder.encode(text, ErrorCorrectionLevel.H, mapOf(EncodeHintType.QR_VERSION to 2))
        val format = QrFormatConstraint(qr.ecLevel, qr.maskPattern)
        val matrix = QrMatrix(qr.matrix.width).apply {
            for (y in 0 until dimension) for (x in 0 until dimension) set(x, y,
                if (qr.matrix.get(x, y).toInt() == 1) ModuleValue.ONE else ModuleValue.ZERO, 1f, ModuleSource.IMAGE)
        }
    }
}
