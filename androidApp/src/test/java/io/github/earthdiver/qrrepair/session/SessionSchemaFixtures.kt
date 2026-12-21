package io.github.earthdiver.qrrepair.session

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

/** Builds older-schema fixtures from current payloads for compatibility tests. */
internal object SessionSchemaFixtures {
    /** First schema that stores the uniform-region choice after the LM correction choice. */
    const val UNIFORM_REGION_SCHEMA = 43
    /** First schema that stores the shift-sensitive cell and local-contrast sampling choices after the uniform-region choice. */
    const val SHIFT_SENSITIVE_CELL_SCHEMA = 44
    /** First schema that stores manually placed corners after the local-contrast choice. */
    const val MANUAL_CORNER_SCHEMA = 45
    /** First schema that stores the blur-correction choice after the manual corners. */
    const val BLUR_CORRECTION_SCHEMA = 46

    fun raw(encoded: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(encoded, 48, encoded.size - 48)).use { it.readBytes() }

    /**
     * Removes the uniform-region, shift-sensitive cell and local-contrast sampling choices and manual corners from every settings record of a
     * current raw payload, giving the schema-42 field layout. Positions are found by encoding [payload] with each choice off and on.
     */
    fun withoutUniformRegionChoice(raw: ByteArray, payload: RecoverySessionCodec.Payload): ByteArray {
        val positions = choicePositions(payload) { copy(useUniformRegionUnknowns = it) } +
            schema44ChoicePositions(payload) + manualCornerPositions(payload) + blurCorrectionPositions(payload)
        require(raw.size == raw(RecoverySessionCodec.encode(payload)).size)
        return raw.filterIndexed { index, _ -> index !in positions }.toByteArray()
    }

    /** Removes the schema-44 choices, manual corners and blur correction, giving the schema-43 field layout. */
    fun withoutShiftSensitiveCellChoice(raw: ByteArray, payload: RecoverySessionCodec.Payload): ByteArray {
        val positions = schema44ChoicePositions(payload) + manualCornerPositions(payload) + blurCorrectionPositions(payload)
        require(raw.size == raw(RecoverySessionCodec.encode(payload)).size)
        return raw.filterIndexed { index, _ -> index !in positions }.toByteArray()
    }

    /** Current raw payload of [payload] in the schema-42 field layout. */
    fun schema42Raw(payload: RecoverySessionCodec.Payload): ByteArray =
        withoutUniformRegionChoice(raw(RecoverySessionCodec.encode(payload)), payload)

    /** Relabels a current session as [version] using the field layout of that older schema. */
    fun downgrade(encoded: ByteArray, version: Int): ByteArray {
        require(version < BLUR_CORRECTION_SCHEMA)
        val payload = RecoverySessionCodec.decode(encoded)
        val legacy = if (version >= MANUAL_CORNER_SCHEMA) blurCorrectionPositions(payload).let { positions ->
                raw(encoded).filterIndexed { index, _ -> index !in positions }.toByteArray()
            } else if (version >= SHIFT_SENSITIVE_CELL_SCHEMA) (manualCornerPositions(payload) + blurCorrectionPositions(payload)).let { positions ->
                raw(encoded).filterIndexed { index, _ -> index !in positions }.toByteArray()
            } else if (version >= UNIFORM_REGION_SCHEMA) withoutShiftSensitiveCellChoice(raw(encoded), payload)
            else withoutUniformRegionChoice(raw(encoded), payload)
        return QrrContainerCodec.encode { it.write(legacy) }.also { ByteBuffer.wrap(it).putInt(4, version) }
    }

    /** The corner mask and its positions directly follow each local-contrast choice. */
    private fun manualCornerPositions(payload: RecoverySessionCodec.Payload): Set<Int> =
        choicePositions(payload) { copy(localContrastSampling = it) }.sorted()
            .zip(payload.historyEntries.mapNotNull { it.snapshot.preprocessSettings })
            .flatMapTo(hashSetOf()) { (choice, settings) -> choice + 1..choice + 1 + 16 * settings.manualCorners.size }

    private fun blurCorrectionPositions(payload: RecoverySessionCodec.Payload): Set<Int> =
        choicePositions(payload) { copy(blurCorrection = it) }

    private fun schema44ChoicePositions(payload: RecoverySessionCodec.Payload): Set<Int> =
        choicePositions(payload) { copy(decideShiftSensitiveCells = it) } + choicePositions(payload) { copy(localContrastSampling = it) }

    private fun choicePositions(payload: RecoverySessionCodec.Payload,
        choose: io.github.earthdiver.qrrepair.core.PreprocessSettings.(Boolean) -> io.github.earthdiver.qrrepair.core.PreprocessSettings): Set<Int> {
        fun encoded(choice: Boolean) = raw(RecoverySessionCodec.encode(payload.copy(historyEntries = payload.historyEntries.map { entry ->
            entry.copy(snapshot = entry.snapshot.copy(preprocessSettings =
                entry.snapshot.preprocessSettings?.choose(choice)))
        })))
        val off = encoded(false)
        val on = encoded(true)
        require(off.size == on.size)
        return off.indices.filterTo(hashSetOf()) { off[it] != on[it] }
            .also { positions -> require(positions.size == payload.historyEntries.count { it.snapshot.preprocessSettings != null }) }
    }
}
