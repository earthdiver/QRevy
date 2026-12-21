package io.github.earthdiver.qrrepair.session

import io.github.earthdiver.qrrepair.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class ImageAdjustmentSessionCodecTest {
    @Test fun lmChoiceRoundTripsIndependentlyAndLegacySessionsKeepTheirChoice() {
        assertTrue(PreprocessSettings().lmCorrectionEnabled)
        for (enabled in listOf(false, true)) {
            val original = payload(PreprocessSettings(lmCorrectionEnabled = enabled))
            val bytes = RecoverySessionCodec.encode(original)
            assertEquals(original, RecoverySessionCodec.decode(bytes))
            val invalid = rewrite(bytes) { it[it.size - 4] = 2; it }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(invalid) }
            assertFalse(RecoverySessionCodec.decode(rewrite(bytes, 34) { it })
                .historyEntries.single().snapshot.preprocessSettings!!.lmCorrectionEnabled)
        }
        val lm = GridGeometry(1, FinderRole.TOP_LEFT, 34.0, 34.0, 6.0, 0.0).asProjective()
        val bytes = RecoverySessionCodec.encode(payload(PreprocessSettings(manualQuad = lm.imageQuad, lmGeometry = lm)))
        assertTrue(RecoverySessionCodec.decode(rewrite(bytes, 34) { it })
            .historyEntries.single().snapshot.preprocessSettings!!.lmCorrectionEnabled)
    }

    @Test fun utf8AssumptionRoundTripsAndOlderSessionsDefaultOff() {
        val enabled = payload(PreprocessSettings(assumeUtf8ByteSegments = true))
        val bytes = RecoverySessionCodec.encode(enabled)
        assertEquals(enabled, RecoverySessionCodec.decode(bytes))
        assertFalse(RecoverySessionCodec.decode(rewrite(bytes, 31) { it })
            .historyEntries.single().snapshot.preprocessSettings!!.assumeUtf8ByteSegments)
        val invalid = rewrite(bytes) { it[it.size - 6] = 2; it }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(invalid) }
    }

    @Test fun schema26DefaultsRuntimeForcingOff() {
        val original = payload(PreprocessSettings(lmCorrectionEnabled = false))
        val legacy = rewrite(RecoverySessionCodec.encode(original), version = 26) { it }
        assertEquals(original, RecoverySessionCodec.decode(legacy))
        assertFalse(RecoverySessionCodec.decode(legacy).historyEntries.single().snapshot.oneTimeSingleSegment)
    }

    @Test fun runtimeForcingBooleanMustBePresentAndCanonical() {
        val encoded = RecoverySessionCodec.encode(payload(PreprocessSettings()))
        for (invalid in listOf(2, 255)) {
            val altered = rewrite(encoded) { it[it.lastIndex] = invalid.toByte(); it }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(altered) }
        }
        val missing = rewrite(encoded) { it.copyOf(it.size - 1) }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(missing) }
    }

    @Test fun listDecodingExtensionDefaultsAndSelectionsRoundTripAcrossHistory() {
        assertEquals(1, PreprocessSettings().listDecodingAdditionalErrors)
        val original = payload(PreprocessSettings()).copy(historyEntries = (0..3).map { limit ->
            RecoveryHistoryEntry(kind = HistoryEventKind.SETTINGS, label = "List extension",
                snapshot = RecoverySnapshot(null, null, null, -1,
                    PreprocessSettings(listDecodingAdditionalErrors = limit)))
        }, historyCursor = 1)
        assertEquals(original, RecoverySessionCodec.decode(RecoverySessionCodec.encode(original)))
    }

    @Test fun schema25UsesOneExtraSymbolAndPreservesMirrorAndPartialBitLimit() {
        val original = payload(PreprocessSettings(lmCorrectionEnabled = false, mirroredInput = true, partialBitSearchLimit = 14))
        val legacy = rewrite(RecoverySessionCodec.encode(original), version = 25) { raw ->
            raw.copyOfRange(0, raw.size - 6) + raw.copyOfRange(raw.size - 2, raw.size)
        }
        assertEquals(original, RecoverySessionCodec.decode(legacy))
    }

    @Test fun invalidOrMissingListExtensionIsRejectedEvenWithValidChecksum() {
        val encoded = RecoverySessionCodec.encode(payload(PreprocessSettings()))
        for (limit in listOf(-1, 4, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { PreprocessSettings(listDecodingAdditionalErrors = limit) }
            val invalid = rewrite(encoded) { raw -> ByteBuffer.wrap(raw).putInt(raw.size - 16, limit); raw }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(invalid) }
        }
        val missing = rewrite(encoded) { raw -> raw.copyOfRange(0, raw.size - 16) + raw.copyOfRange(raw.size - 12, raw.size) }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(missing) }
    }

    @Test fun priorityLimitAndOverLimitMarksRoundTripWithoutDeletion() {
        val matrix = QrMatrix(21)
        val coords = CodewordExtractor.extract(matrix, 1, 0).codewords.take(14).map { it.coordinates.first() }.toSet()
        for (limit in listOf(4, 8, 12, 13, 14)) {
            val settings = PreprocessSettings(prioritySearchLimit = limit,
                preRecoveryEdits = coords.associateWith { ModuleValue.ERASED }, preRecoveryPrioritySearch = coords)
            assertEquals(settings, RecoverySessionCodec.decode(RecoverySessionCodec.encode(payload(settings)))
                .historyEntries.single().snapshot.preprocessSettings)
        }
    }

    @Test fun fourteenMatrixMarksRoundTrip() {
        val matrix = QrMatrix(21)
        CodewordExtractor.extract(matrix, 1, 0).codewords.take(14).forEach {
            val c = it.coordinates.first()
            matrix.set(c.x, c.y, ModuleValue.ERASED, 0f, ModuleSource.USER_SOFT)
            matrix.setPrioritySearch(c.x, c.y, true)
        }
        val original = payload(PreprocessSettings()).let { it.copy(historyEntries = listOf(
            it.historyEntries.single().copy(snapshot = RecoverySnapshot(null, matrix, matrix.copy(), -1, null)))) }
        val encoded = RecoverySessionCodec.encode(original)
        assertEquals(14, RecoverySessionCodec.decode(encoded).historyEntries.single().snapshot.workingMatrix!!.prioritySearchCoordinates().size)
    }

    @Test fun invalidPriorityLimitsAreRejected() {
        val encoded = RecoverySessionCodec.encode(payload(PreprocessSettings(prioritySearchLimit = 14)))
        for (limit in listOf(-1, 3, 15, Int.MAX_VALUE)) {
            val changed = rewrite(encoded) { raw -> ByteBuffer.wrap(raw).putInt(raw.size - 25, limit); raw }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(changed) }
        }
    }

    @Test fun partialBitLimitDefaultsAndAllSelectionsRoundTrip() {
        assertEquals(12, PreprocessSettings().partialBitSearchLimit)
        val original = payload(PreprocessSettings()).copy(historyEntries = (12..14).map { limit ->
            RecoveryHistoryEntry(kind = HistoryEventKind.SETTINGS, label = "Partial-bit limit",
                snapshot = RecoverySnapshot(null, null, null, -1,
                    PreprocessSettings(partialBitSearchLimit = limit)))
        }, historyCursor = 1)
        assertEquals(original, RecoverySessionCodec.decode(RecoverySessionCodec.encode(original)))
    }

    @Test fun invalidPartialBitLimitsAreRejectedEvenWithValidChecksum() {
        val encoded = RecoverySessionCodec.encode(payload(PreprocessSettings()))
        for (limit in listOf(-1, 0, 11, 15, 31, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { PreprocessSettings(partialBitSearchLimit = limit) }
            val changed = rewrite(encoded) { raw -> ByteBuffer.wrap(raw).putInt(raw.size - 21, limit); raw }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(changed) }
        }
    }

    @Test fun schema23DefaultsPartialBitLimitAndPreservesExistingSettings() {
        val original = payload(PreprocessSettings(lmCorrectionEnabled = false, prioritySearchLimit = 13,
            imageAdjustment = ImageAdjustment(25, -10, true), lockManualBits = true,
            preRecoveryEdits = mapOf(Coord(12, 12) to ModuleValue.ONE)))
        val current = RecoverySessionCodec.encode(original)
        // Schema 23 omits the partial-bit limit, mirror flag and list-decoding extension.
        val legacy = rewrite(current, version = 23) { raw ->
            raw.copyOfRange(0, raw.size - 11) + raw.copyOfRange(raw.size - 2, raw.size)
        }
        assertEquals(original, RecoverySessionCodec.decode(legacy))
        val malformedLegacy = rewrite(legacy, version = 23) { raw ->
            ByteBuffer.wrap(raw).putInt(raw.size - 6, 15); raw
        }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) {
            RecoverySessionCodec.decode(malformedLegacy)
        }
        val missingCurrentField = legacy.copyOf().also {
            ByteBuffer.wrap(it).putInt(4, RecoverySessionCodec.CURRENT_VERSION)
        }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) {
            RecoverySessionCodec.decode(missingCurrentField)
        }
    }

    @Test fun schema24DefaultsMirrorOffAndPreservesPartialBitLimit() {
        val original = payload(PreprocessSettings(lmCorrectionEnabled = false, partialBitSearchLimit = 14))
        val legacy = rewrite(RecoverySessionCodec.encode(original), version = 24) { raw ->
            raw.copyOfRange(0, raw.size - 7) + raw.copyOfRange(raw.size - 2, raw.size)
        }
        assertEquals(original, RecoverySessionCodec.decode(legacy))
    }

    @Test fun mirrorFlagRoundTripsWithLogicalGeometryAndFixedEdits() {
        val settings = PreprocessSettings(mirroredInput = true,
            manualQuad = ImageQuad(PointD(0.0, 0.0), PointD(0.0, 20.0), PointD(20.0, 20.0), PointD(20.0, 0.0)),
            manualFinders = mapOf(FinderRole.TOP_RIGHT to PointD(3.0, 17.0)),
            preRecoveryEdits = mapOf(Coord(9, 12) to ModuleValue.ONE), lockManualBits = true)
        val original = payload(settings)
        assertEquals(original, RecoverySessionCodec.decode(RecoverySessionCodec.encode(original)))
        val invalid = rewrite(RecoverySessionCodec.encode(original)) { it[it.size - 17] = 2; it }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(invalid) }
    }

    private fun payload(settings: PreprocessSettings) = RecoverySessionCodec.Payload("image-tones", 1L, UiMode.ANALYSIS,
        listOf(RecoveryHistoryEntry(kind = HistoryEventKind.SETTINGS, label = "Image adjustment",
            snapshot = RecoverySnapshot(null, null, null, -1, settings))), 0)

    @Test fun historyRoundTripPreservesTonesManualEditsAndIndependentDecoderPolarity() {
        val values = listOf(ImageAdjustment(), ImageAdjustment(25, -30, true), ImageAdjustment(-100, 100))
        val original = payload(PreprocessSettings()).copy(historyEntries = values.map { adjustment ->
            val settings = PreprocessSettings(imageAdjustment = adjustment, polarity = PolarityMode.NORMAL,
                preRecoveryEdits = mapOf(Coord(12, 12) to ModuleValue.ONE), lockManualBits = true)
            RecoveryHistoryEntry(kind = HistoryEventKind.SETTINGS, label = "Tones",
                snapshot = RecoverySnapshot(null, null, null, -1, settings))
        }, historyCursor = 1)
        val restored = RecoverySessionCodec.decode(RecoverySessionCodec.encode(original))
        assertEquals(original, restored)
        assertEquals(ModuleValue.ONE, restored.historyEntries[1].snapshot.preprocessSettings!!.fixedPreRecoveryEdits[Coord(12, 12)])
    }

    @Test fun checksummedInvalidTonesAndBooleanAreRejected() {
        val encoded = RecoverySessionCodec.encode(payload(PreprocessSettings()))
        for (offset in listOf(34, 30)) for (invalid in listOf(-101, 101, Int.MAX_VALUE)) {
            val changed = rewrite(encoded) { raw -> ByteBuffer.wrap(raw).putInt(raw.size - offset, invalid); raw }
            assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(changed) }
        }
        val invalidBoolean = rewrite(encoded) { it[it.size - 26] = 2; it }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(invalidBoolean) }
        val missing = rewrite(encoded) { it.copyOfRange(0, it.size - 34) + it.copyOfRange(it.size - 21, it.size) }
        assertThrows(RecoverySessionCodec.CorruptSessionException::class.java) { RecoverySessionCodec.decode(missing) }
    }

    private fun rewrite(encoded: ByteArray, version: Int = RecoverySessionCodec.CURRENT_VERSION, transform: (ByteArray) -> ByteArray): ByteArray {
        val sourceVersion = ByteBuffer.wrap(encoded).getInt(4)
        val stored = GZIPInputStream(ByteArrayInputStream(encoded, 48, encoded.size - 48)).use { it.readBytes() }
        // Offsets below use the schema-42 layout; the later reading choices are restored afterwards.
        val storedPayload = if (sourceVersion >= SessionSchemaFixtures.UNIFORM_REGION_SCHEMA) RecoverySessionCodec.decode(encoded) else null
        val current = storedPayload?.let { SessionSchemaFixtures.withoutUniformRegionChoice(stored, it) } ?: stored
        val storedSettings = storedPayload?.historyEntries?.single()?.snapshot?.preprocessSettings
        val uniformChoice: Byte = if (storedSettings?.useUniformRegionUnknowns == true) 1 else 0
        val shiftSensitiveChoice: Byte = if (storedSettings?.decideShiftSensitiveCells == true) 1 else 0
        val localContrastChoice: Byte = if (storedSettings?.localContrastSampling == true) 1 else 0
        // Mutations below address the existing settings fields in a single schema-35 entry.
        val decoded = if (sourceVersion >= 36) current.copyOf(current.size - 1) else current
        // One settings-bearing history entry: remove fields absent from the target schema.
        val withoutLmChoice = if (sourceVersion >= 35 && version < 35)
            decoded.copyOfRange(0, decoded.size - 4) + decoded.copyOfRange(decoded.size - 3, decoded.size) else decoded
        val withoutLm = if (sourceVersion >= 34 && version < 34)
            withoutLmChoice.copyOfRange(0, withoutLmChoice.size - 4) + withoutLmChoice.copyOfRange(withoutLmChoice.size - 3, withoutLmChoice.size) else withoutLmChoice
        val settings = if (sourceVersion >= 32 && version < 32)
            withoutLm.copyOfRange(0, withoutLm.size - 4) + withoutLm.copyOfRange(withoutLm.size - 3, withoutLm.size) else withoutLm
        val withoutPreview = if (sourceVersion >= 31 && version < 31)
            settings.copyOfRange(0, settings.size - 4) + settings.copyOfRange(settings.size - 3, settings.size) else settings
        val withoutDistortion = if (sourceVersion >= 30 && version < 30)
            withoutPreview.copyOfRange(0, withoutPreview.size - 4) + withoutPreview.copyOfRange(withoutPreview.size - 3, withoutPreview.size) else withoutPreview
        val withoutKnownBitLimit = if (sourceVersion >= 28 && version < 28)
            withoutDistortion.copyOfRange(0, withoutDistortion.size - 7) + withoutDistortion.copyOfRange(withoutDistortion.size - 3, withoutDistortion.size) else withoutDistortion
        val input = if (sourceVersion >= 27 && version < 27) withoutKnownBitLimit.copyOf(withoutKnownBitLimit.size - 1) else withoutKnownBitLimit
        val transformed = transform(input)
        require(storedSettings?.manualCorners.isNullOrEmpty())
        require(storedSettings?.blurCorrection != true)
        val choices = when {
            version >= SessionSchemaFixtures.BLUR_CORRECTION_SCHEMA ->
                byteArrayOf(uniformChoice, shiftSensitiveChoice, localContrastChoice, 0, 0)
            version >= SessionSchemaFixtures.MANUAL_CORNER_SCHEMA ->
                byteArrayOf(uniformChoice, shiftSensitiveChoice, localContrastChoice, 0)
            version >= SessionSchemaFixtures.SHIFT_SENSITIVE_CELL_SCHEMA -> byteArrayOf(uniformChoice, shiftSensitiveChoice, localContrastChoice)
            version >= SessionSchemaFixtures.UNIFORM_REGION_SCHEMA -> byteArrayOf(uniformChoice)
            else -> byteArrayOf()
        }
        val withChoice = transformed.copyOfRange(0, transformed.size - 3) + choices + transformed.copyOfRange(transformed.size - 3, transformed.size)
        val raw = if (version >= 36) withChoice + current.last() else withChoice
        val compressed = ByteArrayOutputStream().also { bytes -> GZIPOutputStream(bytes).use { it.write(raw) } }.toByteArray()
        return ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use {
            it.writeInt(0x5152523A); it.writeInt(version); it.writeInt(raw.size); it.writeInt(compressed.size)
            it.write(MessageDigest.getInstance("SHA-256").digest(raw)); it.write(compressed)
        } }.toByteArray()
    }
}
