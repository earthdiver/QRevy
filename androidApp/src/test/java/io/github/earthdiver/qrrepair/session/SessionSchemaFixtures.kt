package io.github.earthdiver.qrrepair.session

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

/** Builds older-schema fixtures from current payloads for compatibility tests. */
internal object SessionSchemaFixtures {
    /** First schema that stores the uniform-region choice after the LM correction choice. */
    const val UNIFORM_REGION_SCHEMA = 43

    fun raw(encoded: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(encoded, 48, encoded.size - 48)).use { it.readBytes() }

    /**
     * Removes the uniform-region choice from every settings record of a current raw payload, giving the
     * schema-42 field layout. Positions are found by encoding [payload] with the choice off and on.
     */
    fun withoutUniformRegionChoice(raw: ByteArray, payload: RecoverySessionCodec.Payload): ByteArray {
        val positions = uniformRegionChoicePositions(payload)
        require(raw.size == raw(RecoverySessionCodec.encode(payload)).size)
        return raw.filterIndexed { index, _ -> index !in positions }.toByteArray()
    }

    /** Current raw payload of [payload] in the schema-42 field layout. */
    fun schema42Raw(payload: RecoverySessionCodec.Payload): ByteArray =
        withoutUniformRegionChoice(raw(RecoverySessionCodec.encode(payload)), payload)

    /** Relabels a current session as [version] using the field layout shared by schemas before 43. */
    fun downgrade(encoded: ByteArray, version: Int): ByteArray {
        require(version < UNIFORM_REGION_SCHEMA)
        val payload = RecoverySessionCodec.decode(encoded)
        val legacy = withoutUniformRegionChoice(raw(encoded), payload)
        return QrrContainerCodec.encode { it.write(legacy) }.also { ByteBuffer.wrap(it).putInt(4, version) }
    }

    private fun uniformRegionChoicePositions(payload: RecoverySessionCodec.Payload): Set<Int> {
        fun encoded(choice: Boolean) = raw(RecoverySessionCodec.encode(payload.copy(historyEntries = payload.historyEntries.map { entry ->
            entry.copy(snapshot = entry.snapshot.copy(preprocessSettings =
                entry.snapshot.preprocessSettings?.copy(useUniformRegionUnknowns = choice)))
        })))
        val off = encoded(false)
        val on = encoded(true)
        require(off.size == on.size)
        return off.indices.filterTo(hashSetOf()) { off[it] != on[it] }
            .also { positions -> require(positions.size == payload.historyEntries.count { it.snapshot.preprocessSettings != null }) }
    }
}
