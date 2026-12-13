package io.github.earthdiver.qrrepair.core

import kotlin.time.TimeSource

/** Optional stage diagnostics; implementations must not retain source-image data. */
fun interface GridEstimationTrace {
    fun record(stage: String, detail: String)
}

/**
 * Why one proposed grid did not pass its checks. Only computed values are reported; nothing here
 * feeds back into estimation. [closeness] orders rejections for display: lower was nearer to passing.
 */
internal data class GridRejection(val reason: String, val detail: String = "",
    val closeness: Double = Double.MAX_VALUE) {
    fun describe(): String = if (detail.isEmpty()) reason else "$reason $detail"
}

/** Counts rejection reasons over many hypotheses and keeps the one closest to passing. */
internal class GridRejectionTally {
    private val counts = linkedMapOf<String, Int>()
    var closest: GridRejection? = null
        private set
    val total: Int get() = counts.values.sum()

    fun add(rejection: GridRejection) {
        counts[rejection.reason] = (counts[rejection.reason] ?: 0) + 1
        if (closest.let { it == null || rejection.closeness < it.closeness }) closest = rejection
    }

    fun count(reason: String) {
        counts[reason] = (counts[reason] ?: 0) + 1
    }

    fun summary(): String = counts.entries.joinToString(",", "{", "}") { "${it.key}=${it.value}" }
}

/** Fixed three-decimal text without platform formatting APIs. */
internal fun diagnosticNumber(value: Double): String =
    if (!value.isFinite()) value.toString() else (kotlin.math.round(value * 1000) / 1000).toString()

internal inline fun <T> GridEstimationTrace?.measure(stage: String, action: () -> T): T {
    if (this == null) return action()
    val start = TimeSource.Monotonic.markNow()
    record(stage, "START")
    return try {
        action().also { record(stage, "END durationMs=${start.elapsedNow().inWholeMilliseconds}") }
    } catch (e: RecoveryCancelledException) {
        record(stage, "CANCELLED durationMs=${start.elapsedNow().inWholeMilliseconds}")
        throw e
    }
}
