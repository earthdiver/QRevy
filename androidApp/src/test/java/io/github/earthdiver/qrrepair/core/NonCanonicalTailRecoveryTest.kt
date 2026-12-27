package io.github.earthdiver.qrrepair.core

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.*
import org.junit.Test

class NonCanonicalTailRecoveryTest {
    private fun body(value: Int = 65) = PayloadBits().apply { put(4, 4); put(1, 8); put(value, 8) }.finish()
    private fun nonCanonical() = body().also { it[3] = 0x73; it[it.lastIndex] = 0x55 }
    private fun valid(data: ByteArray, prefix: Boolean = false, utf8: Boolean = false) =
        StrictQrPayloadValidator.checkRecoveryData(data, 1, prefix, utf8, allowNonCanonicalTail = true)
    private fun recover(data: ByteArray, force: Boolean = false, mismatches: Int = 0) = RecoveryEngine().recoverWithDiagnostics(
        payloadMatrix(data), formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0),
        maxKnownDataEccMismatches = mismatches, trustKnownPayloadCount = force,
        executionPolicy = RecoveryExecutionPolicy.DETAILED)

    @Test fun nonCanonicalTailSurvivesEveryPrefixAndOrdinaryRecoveryWithoutRewriting() {
        val data = nonCanonical()
        assertFalse(StrictQrPayloadValidator.isValid(data, 1))
        for (size in 0..data.size) assertTrue("prefix=$size", valid(data.copyOf(size), prefix = true))
        assertTrue(valid(data))
        val candidate = recover(data).candidates.single()
        assertEquals("A", candidate.text)
        assertTrue(candidate.hasNonCanonicalTail)
        assertArrayEquals(data, candidate.dataBytes)
        assertEquals(0, candidate.constraintFilledBits)
        assertEquals(0, candidate.knownBitMismatchesAfterCorrection)
        assertTrue(candidate.conventionalRsDiagnostic!!.matches(candidate.correctedInterleaved) == true)
        val preview = QrContentPreviewParser.parse(candidate)!!
        assertTrue(preview.qrStructureValid)
        assertTrue(preview.nonCanonicalTail)
        assertEquals(listOf(4), preview.encodingModes)
        assertArrayEquals(byteArrayOf(65), preview.byteSegments.single().second)
        assertTrue(preview.resultContentText(candidate.text).contains(nonCanonicalTailNotice()))
        assertTrue(candidate.resultExplanationText().contains(nonCanonicalTailNotice()))
    }

    @Test fun alignmentAfterAParsedTerminatorIsAlsoAdvisory() {
        val data = PayloadBits().apply { put(1, 4); put(1, 10); put(1, 4) }.finish()
        // The payload ends at bit 18, terminator at 22; bits 22..23 align to a byte.
        data[2] = (data[2].toInt() or 3).toByte()
        assertFalse(StrictQrPayloadValidator.isValid(data, 1))
        assertTrue(valid(data))
        assertEquals("1", recover(data).candidates.single().text)
    }

    @Test fun emptyControlOnlyAndZeroLengthPayloadsAreNotRecoveryCandidates() {
        val streams = listOf(PayloadBits().finish(),
            PayloadBits().apply { put(4, 4); put(0, 8) }.finish(),
            PayloadBits().apply { put(7, 4); put(26, 8) }.finish(),
            PayloadBits().apply { put(5, 4) }.finish())
        for (data in streams) {
            assertFalse(valid(data))
            assertTrue(recover(data).candidates.isEmpty())
        }
        assertTrue(valid(body(32)))
        assertTrue(valid(body(0)))
    }

    @Test fun bodyAndUtf8ChecksRemainMandatory() {
        assertFalse(valid(byteArrayOf(0x60, 0, 0)))
        assertFalse(valid(byteArrayOf(0x40, 0x50, 0))) // Count exceeds available bytes.
        assertFalse(valid(PayloadBits().apply { put(1, 4); put(1, 10); put(15, 4) }.finish()))
        assertTrue(valid(body(0xFF)))
        assertFalse(valid(body(0xFF), utf8 = true))
        val explicitUtf8 = PayloadBits().apply { put(7, 4); put(26, 8); put(4, 4); put(1, 8); put(0xFF, 8) }.finish()
        assertFalse(valid(explicitUtf8))
        // Embedded zero nibbles in a byte payload do not terminate it early.
        val embedded = PayloadBits().apply { put(4, 4); put(2, 8); put(0, 8); put(65, 8) }.finish()
        assertEquals("\u0000A", recover(embedded).candidates.single().text)
    }

    @Test fun shortenedAndAbsentTerminatorsRetainTheirValidation() {
        assertTrue(valid(byteArrayOf(0x10, 0x08, 0x60)))
        assertFalse(valid(byteArrayOf(0x10, 0x08, 0x61)))
        assertTrue(valid(byteArrayOf(0x10, 0x0C, 0x7B))) // Numeric 123 fills all 24 bits.
    }

    @Test fun explicitSingleSegmentForcingStillRequiresCanonicalSuffix() {
        assertTrue(recover(nonCanonical(), force = true).candidates.isEmpty())
        assertEquals("A", recover(body(), force = true).candidates.single().text)
        assertNotNull(RecoveryPayloadChecks().rejection(nonCanonical(), 1))
    }

    @Test fun forcedCanonicalEmptySegmentKeepsItsExistingPreview() {
        val data = PayloadBits().apply { put(4, 4); put(0, 8) }.finish()
        val candidate = recover(data, force = true).candidates.single()
        val preview = QrContentPreviewParser.parse(candidate)!!
        assertTrue(preview.qrStructureValid)
        assertFalse(preview.nonCanonicalTail)
        assertEquals(listOf(4), preview.encodingModes)
        assertEquals(0, preview.byteSegments.single().second.size)
    }

    @Test fun rankingAndRetentionPreferCanonicalPaddingButKeepTailIdentitiesDistinct() {
        val canonical = recover(body()).candidates.single()
        val relaxed = recover(nonCanonical()).candidates.single().copy(formatMatches = 30)
        assertTrue(recoveryCandidateComparator.compare(canonical, relaxed) < 0)
        val retained = BoundedRecoveryCandidates(RecoveryRetentionBudget(maxCandidates = 1))
        retained.add(relaxed); retained.add(canonical)
        assertEquals(canonical.identity(), retained.results().single().identity())
        assertTrue(retained.candidatesOmitted)
        val both = BoundedRecoveryCandidates(RecoveryRetentionBudget())
        both.add(canonical); both.add(relaxed)
        assertEquals(2, both.results().size)
    }

    @Test fun automaticPoliciesRejectNonCanonicalPaddingBeforeRetainingCandidates() {
        for (policy in RecoveryExecutionPolicy.entries.filter { it != RecoveryExecutionPolicy.DETAILED }) {
            for (data in listOf(nonCanonical(), body())) {
                val partialCandidates = mutableListOf<RecoveryCandidate>()
                val outcome = RecoveryEngine().recoverWithDiagnostics(payloadMatrix(data),
                    formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0),
                    maxKnownDataEccMismatches = if (policy == RecoveryExecutionPolicy.AUTOMATIC_EXACT) 0 else 8,
                    executionPolicy = policy, onPartialResult = { partialCandidates += it.candidates })
                if (data.contentEquals(body())) {
                    assertEquals("A", outcome.candidates.single().text)
                    assertTrue(QuickAutoRecovery.canReport(outcome))
                } else {
                    assertTrue("$policy retained a noncanonical candidate", outcome.candidates.isEmpty())
                    assertFalse(QuickAutoRecovery.canReport(outcome))
                }
                assertTrue(partialCandidates.none { it.hasNonCanonicalTail })
            }
        }
        val detailed = recover(nonCanonical(), mismatches = 8)
        assertEquals("A", detailed.candidates.single().text)
        assertTrue(detailed.candidates.single().hasNonCanonicalTail)
        assertFalse(QuickAutoRecovery.canReport(detailed))
    }

    private fun flip(matrix: QrMatrix, extraction: CodewordExtraction, raw: Int, bit: Int) {
        val coord = extraction.codewords[raw].coordinates[bit]
        matrix.set(coord.x, coord.y, if (matrix[coord.x, coord.y].value == ModuleValue.ONE) ModuleValue.ZERO
            else ModuleValue.ONE, 1f, ModuleSource.IMAGE)
    }

    @Test fun onlyAComfortableConventionalCorrectionEndsTheSearchWithoutCanonicalPadding() {
        for ((data, errors, stops) in listOf(Triple(nonCanonical(), 2, true), Triple(nonCanonical(), 3, false),
            Triple(body(), 3, true))) {
            val matrix = payloadMatrix(data)
            val extraction = CodewordExtractor.extract(matrix, 1, 0)
            for (raw in 20 until 20 + errors) flip(matrix, extraction, raw, 7)
            val outcome = RecoveryEngine().recoverWithDiagnostics(matrix,
                formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0), maxKnownDataEccMismatches = 8)
            val candidate = outcome.candidates.single { it.dataBytes.contentEquals(data) }
            assertEquals("A", candidate.text)
            assertEquals(7 - 2 * errors, candidate.conventionalRsDiagnostic!!.minMargin)
            assertEquals("errors=$errors", stops, outcome.searchDiagnostic.listDecodingExecution!!.stages.values.all {
                it == setOf(ListDecodingStatus.ORIGINAL_RS_SUCCEEDED) })
        }
    }

    @Test fun searchesBeyondTheOriginalConventionalResultRequireCanonicalPadding() {
        val matrix = payloadMatrix(body())
        val extraction = CodewordExtractor.extract(matrix, 1, 0)
        for (y in 0 until matrix.dimension) for (x in 0 until matrix.dimension) {
            matrix.set(x, y, matrix[x, y].value, 1f, ModuleSource.IMAGE)
            matrix.setImageMargin(x, y, 100)
        }
        // Four erasures and two errors exceed conventional RS by one codeword. Erasing any three weak
        // codewords exhausts its capacity, so every trial decodes and only the QR checks can reject it.
        for (raw in listOf(5, 10)) flip(matrix, extraction, raw, 7)
        for (raw in 5..12) extraction.codewords[raw].coordinates[0].let { matrix.setImageMargin(it.x, it.y, raw) }
        for (raw in 20..23) for (coord in extraction.codewords[raw].coordinates)
            matrix.set(coord.x, coord.y, ModuleValue.ERASED, 0f, ModuleSource.IMAGE)
        val outcome = RecoveryEngine().recoverWithDiagnostics(matrix,
            formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0))
        assertEquals("noncanonical candidates", 0, outcome.candidates.count { it.hasNonCanonicalTail })
        val candidate = outcome.candidates.single { it.dataBytes.contentEquals(body()) }
        assertFalse(candidate.conventionalRsDiagnostic!!.succeeded)
    }

    @Test fun fixedTailCellsAndMismatchLimitsStillApply() {
        val matrix = payloadMatrix(nonCanonical())
        val location = CodewordExtractor.extract(matrix, 1, 0).codewords[3].coordinates[0]
        val value = matrix[location.x, location.y].value
        matrix.set(location.x, location.y, if (value == ModuleValue.ONE) ModuleValue.ZERO else ModuleValue.ONE,
            1f, ModuleSource.USER)
        val engine = RecoveryEngine()
        assertTrue(engine.recover(matrix, formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0),
            maxKnownDataEccMismatches = 0).isEmpty())
        assertTrue(engine.recover(matrix, formatConstraint = QrFormatConstraint(ErrorCorrectionLevel.L, 0),
            maxKnownDataEccMismatches = 8).isEmpty())
    }
}
