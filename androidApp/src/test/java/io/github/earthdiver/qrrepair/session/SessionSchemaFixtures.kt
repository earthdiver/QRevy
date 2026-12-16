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

    fun raw(encoded: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(encoded, 48, encoded.size - 48)).use { it.readBytes() }

    /**
     * Removes the uniform-region, shift-sensitive cell and local-contrast sampling choices from every settings record of a
     * current raw payload, giving the schema-42 field layout. Positions are found by encoding [payload] with each choice off and on.
     */
    fun withoutUniformRegionChoice(raw: ByteArray, payload: RecoverySessionCodec.Payload): ByteArray {
        val positions = choicePositions(payload) { copy(useUniformRegionUnknowns = it) } + schema44ChoicePositions(payload)
        require(raw.size == raw(RecoverySessionCodec.encode(payload)).size)
        return raw.filterIndexed { index, _ -> index !in positions }.toByteArray()
    }

    /** Removes only the schema-44 choices, giving the schema-43 field layout. */
    fun withoutShiftSensitiveCellChoice(raw: ByteArray, payload: RecoverySessionCodec.Payload): ByteArray {
        val positions = schema44ChoicePositions(payload)
        require(raw.size == raw(RecoverySessionCodec.encode(payload)).size)
        return raw.filterIndexed { index, _ -> index !in positions }.toByteArray()
    }

    /** Current raw payload of [payload] in the schema-42 field layout. */
    fun schema42Raw(payload: RecoverySessionCodec.Payload): ByteArray =
        withoutUniformRegionChoice(raw(RecoverySessionCodec.encode(payload)), payload)

    /** Relabels a current session as [version] using the field layout of that older schema. */
    fun downgrade(encoded: ByteArray, version: Int): ByteArray {
        require(version < SHIFT_SENSITIVE_CELL_SCHEMA)
        val payload = RecoverySessionCodec.decode(encoded)
        val legacy = if (version >= UNIFORM_REGION_SCHEMA) withoutShiftSensitiveCellChoice(raw(encoded), payload)
            else withoutUniformRegionChoice(raw(encoded), payload)
        return QrrContainerCodec.encode { it.write(legacy) }.also { ByteBuffer.wrap(it).putInt(4, version) }
    }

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
