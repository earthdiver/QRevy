package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds occluded areas that were sampled as one uniform module value, so their modules can be
 * treated as unknown instead of as observed bits.
 *
 * Masked QR data rarely forms large uniform blocks, but the data mask and low-entropy payloads can still
 * produce uniform 3x3 windows, 2-module stripes and occasional 4x4 blocks. A region therefore needs a
 * uniform 5x5 seed, and it grows only through uniform 3x3 windows. Because the region is a union of 3x3
 * windows, protrusions and necks narrower than three modules are never included.
 *
 * Fixed function-pattern modules are compared with their expected value. A module that matches the
 * expected value of the region color is allowed inside a window but is not evidence, so intact Finder
 * centers, separators and alignment rings cannot create a region. A module that contradicts its
 * expected value with the region color counts as strong evidence. Covered function modules are marked too.
 * A complete uniform 5x5 square is a seed even inside function patterns.
 * Components separated only by one or two intact fixed modules, such as a timing pattern, are joined.
 *
 * When module luminance is supplied, each region is examined separately. If a region is clearly darker
 * or lighter than the other modules of the same color, that luminance is used only within this
 * detection: modules that look like the ordinary color are excluded, adjacent modules with the region
 * luminance are included regardless of width, and separate clusters of at least [MIN_LUMINANCE_CLUSTER]
 * modules with that luminance are included. Each module is also compared with the ordinary
 * modules within [LOCAL_RADIUS], excluding members of its own connected group of region-like modules
 * whose luminance is close to the region: when enough of
 * them share its luminance, as in a shadow, it is treated as ordinary, and a module outside the binary
 * region is added only when enough references show that its luminance is not ordinary. A shadow with the
 * same luminance as the occlusion cannot be distinguished. Thresholds and color clusters are not changed.
 */
object UniformRegionDetector {
    const val LIGHT = 0
    const val DARK = 1
    const val UNKNOWN = 2
    /** Template value for data, ECC, remainder, format and version modules. */
    const val DATA_LIKE = -1

    const val SEED_SIZE = 5
    const val WINDOW_SIZE = 3
    const val MIN_WINDOW_EVIDENCE = 6
    const val MAX_BRIDGE_MODULES = 2
    const val MIN_LUMINANCE_SEPARATION = 25.0
    /** Minimum number of modules in a separate cluster added by luminance. */
    const val MIN_LUMINANCE_CLUSTER = 3
    /** The region must also be separated from the ordinary color by this many median absolute deviations. */
    const val DEVIATION_FACTOR = 3.0
    /** Chebyshev radius of the neighborhood whose ordinary modules are compared with a module. */
    const val LOCAL_RADIUS = 6
    /**
     * Ordinary modules required in a neighborhood before it is trusted, and nearby ordinary modules closer
     * to a module's luminance than the region level that make the module ordinary.
     */
    const val MIN_LOCAL_REFERENCES = 6

    /**
     * Expected values of fixed function patterns: Finder patterns, separators, timing patterns, alignment
     * patterns and the dark module. Every other module is [DATA_LIKE].
     */
    fun fixedPatternTemplate(dimension: Int, alignmentCenters: IntArray): IntArray {
        require(dimension in 21..177 && (dimension - 17) % 4 == 0)
        val template = IntArray(dimension * dimension) { DATA_LIKE }
        fun set(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until dimension && y in 0 until dimension) template[y * dimension + x] = if (dark) DARK else LIGHT
        }
        for ((startX, startY) in listOf(0 to 0, dimension - 7 to 0, 0 to dimension - 7)) {
            for (y in -1..7) for (x in -1..7) {
                val inside = x in 0..6 && y in 0..6
                val dark = inside && (x == 0 || x == 6 || y == 0 || y == 6 || (x in 2..4 && y in 2..4))
                set(startX + x, startY + y, dark)
            }
        }
        for (i in 8..dimension - 9) {
            set(i, 6, i % 2 == 0)
            set(6, i, i % 2 == 0)
        }
        val last = alignmentCenters.lastIndex
        for (ix in alignmentCenters.indices) for (iy in alignmentCenters.indices) {
            if ((ix == 0 && (iy == 0 || iy == last)) || (ix == last && iy == 0)) continue
            val cx = alignmentCenters[iy]
            val cy = alignmentCenters[ix]
            for (dy in -2..2) for (dx in -2..2) {
                val ring = max(abs(dx), abs(dy))
                set(cx + dx, cy + dy, ring != 1)
            }
        }
        set(8, dimension - 8, true)
        return template
    }

    /**
     * Returns the image modules to treat as unknown.
     *
     * @param values sampled [LIGHT], [DARK] or [UNKNOWN] values in row-major order.
     * @param template expected fixed values from [fixedPatternTemplate].
     * @param luminance optional polarity-normalized module luminance (dark is low); non-finite values are ignored.
     */
    fun detect(dimension: Int, values: IntArray, template: IntArray, luminance: DoubleArray? = null): BooleanArray {
        val count = dimension * dimension
        require(values.size == count && template.size == count && (luminance == null || luminance.size == count))
        val marked = BooleanArray(count)
        for (color in intArrayOf(LIGHT, DARK)) {
            val regions = detectColor(dimension, values, template, color).map { component ->
                component.filter { values[it] == color }.toIntArray()
            }
            if (regions.isEmpty()) continue
            val binary = BooleanArray(count)
            for (region in regions) for (i in region) binary[i] = true
            if (luminance == null) {
                for (i in 0 until count) if (binary[i]) marked[i] = true
                continue
            }
            val ordinary = BooleanArray(count) { !binary[it] && values[it] == color && luminance[it].isFinite() }
            val levels = (0 until count).filter { ordinary[it] }.map { luminance[it] }.sorted()
            for (region in regions) {
                if (levels.isEmpty()) {
                    for (i in region) marked[i] = true
                } else {
                    // Each region has its own luminance, so one region never trims or grows another.
                    refineByLuminance(dimension, values, luminance, color, region, ordinary,
                        quantile(levels, ordinaryQuantile(color)), marked)
                }
            }
        }
        return marked
    }

    /** Returns the seeded components, each including the windows and fixed modules joined to it. */
    private fun detectColor(dimension: Int, values: IntArray, template: IntArray, color: Int): List<IntArray> {
        val count = dimension * dimension
        fun evidence(i: Int): Int = when {
            values[i] != color -> 0
            template[i] == DATA_LIKE -> 1
            template[i] != color -> 2
            else -> 0
        }
        val blocking = prefix(dimension) { values[it] != color && values[it] != UNKNOWN }
        val nonColor = prefix(dimension) { values[it] != color }
        val evidence = prefixSum(dimension, ::evidence)
        val dataLike = prefix(dimension) { template[it] == DATA_LIKE }
        val inRegion = BooleanArray(count)
        val seeded = BooleanArray(count)
        for (y in 0..dimension - WINDOW_SIZE) for (x in 0..dimension - WINDOW_SIZE) {
            if (window(blocking, dimension, x, y, WINDOW_SIZE) == 0 &&
                window(evidence, dimension, x, y, WINDOW_SIZE) >= MIN_WINDOW_EVIDENCE) {
                fill(inRegion, dimension, x, y, WINDOW_SIZE)
            }
        }
        for (y in 0..dimension - SEED_SIZE) for (x in 0..dimension - SEED_SIZE) {
            // A fully covered alignment pattern has only eight contradicted light modules when
            // sampled dark. It is still a complete 5x5 occlusion, unlike intact separators adjoining data.
            if (window(nonColor, dimension, x, y, SEED_SIZE) == 0 &&
                (window(evidence, dimension, x, y, SEED_SIZE) >= SEED_SIZE * SEED_SIZE ||
                    (window(dataLike, dimension, x, y, SEED_SIZE) == 0 &&
                        window(evidence, dimension, x, y, SEED_SIZE) > 0))) {
                fill(seeded, dimension, x, y, SEED_SIZE)
                fill(inRegion, dimension, x, y, SEED_SIZE)
            }
        }
        val components = ArrayList<IntArray>()
        val visited = BooleanArray(count)
        val queue = IntArray(count)
        for (start in 0 until count) {
            if (!inRegion[start] || visited[start]) continue
            var head = 0; var tail = 0
            queue[tail++] = start; visited[start] = true
            var hasSeed = false
            while (head < tail) {
                val i = queue[head++]
                if (seeded[i]) hasSeed = true
                val x = i % dimension; val y = i / dimension
                for ((dx, dy) in DIRECTIONS) {
                    for (gap in 0..MAX_BRIDGE_MODULES) {
                        val nx = x + dx * (gap + 1); val ny = y + dy * (gap + 1)
                        if (nx !in 0 until dimension || ny !in 0 until dimension) break
                        val n = ny * dimension + nx
                        if (inRegion[n]) {
                            if (!visited[n]) { visited[n] = true; queue[tail++] = n }
                            break
                        }
                        // Bridges cross only intact or unmarked fixed modules, never data.
                        if (template[n] == DATA_LIKE) break
                    }
                }
            }
            if (hasSeed) components += queue.copyOf(tail)
        }
        return components
    }

    /** Marks [region] in [marked], refined by luminance when the region is clearly distinct. */
    private fun refineByLuminance(
        dimension: Int, values: IntArray, luminance: DoubleArray, color: Int,
        region: IntArray, ordinary: BooleanArray, ordinaryLevel: Double, marked: BooleanArray,
    ) {
        val count = dimension * dimension
        val inside = region.filter { luminance[it].isFinite() }.map { luminance[it] }.sorted()
        if (inside.isEmpty()) { for (i in region) marked[i] = true; return }
        val regionLevel = quantile(inside, .5)
        // The median absolute deviation measures texture without being inflated by a minority of
        // ordinary modules that joined the binary region at its boundary.
        val deviation = quantile(inside.map { abs(it - regionLevel) }.sorted(), .5)
        if (abs(regionLevel - ordinaryLevel) < max(MIN_LUMINANCE_SEPARATION, DEVIATION_FACTOR * deviation)) {
            for (i in region) marked[i] = true
            return
        }
        fun globallyRegionLike(i: Int) = values[i] == color && luminance[i].isFinite() &&
            abs(luminance[i] - regionLevel) < abs(luminance[i] - ordinaryLevel)
        // Include binary-region modules when grouping modules with region-like luminance. Otherwise
        // a narrow extension outside the binary region can be mistaken for ordinary references and
        // punch holes in the same occlusion. Distinct shadow luminance still supplies local evidence.
        val group = IntArray(count) { -1 }
        val queue = IntArray(count)
        var groups = 0
        for (start in 0 until count) {
            if (group[start] >= 0 || !globallyRegionLike(start)) continue
            var head = 0; var tail = 0
            queue[tail++] = start; group[start] = groups
            while (head < tail) {
                val i = queue[head++]
                val x = i % dimension; val y = i / dimension
                for ((dx, dy) in DIRECTIONS) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until dimension || ny !in 0 until dimension) continue
                    val n = ny * dimension + nx
                    if (group[n] < 0 && globallyRegionLike(n)) { group[n] = groups; queue[tail++] = n }
                }
            }
            groups++
        }
        val band = max(MIN_LUMINANCE_SEPARATION / 2, DEVIATION_FACTOR * deviation)
        // 0 = not evaluated, 1 = too few references, 2 = explained as ordinary, 3 = distinct from ordinary.
        val neighborhood = ByteArray(count)
        fun neighborhoodState(i: Int): Int {
            if (neighborhood[i].toInt() == 0) {
                val x = i % dimension; val y = i / dimension
                val own = group[i]
                var references = 0; var closer = 0
                for (ny in max(0, y - LOCAL_RADIUS)..min(dimension - 1, y + LOCAL_RADIUS)) {
                    for (nx in max(0, x - LOCAL_RADIUS)..min(dimension - 1, x + LOCAL_RADIUS)) {
                        val n = ny * dimension + nx
                        // A group never supports itself with the region luminance, but its clearly
                        // different members still count, as the modules of a large shadow do.
                        if (!ordinary[n] || (own >= 0 && group[n] == own && abs(luminance[n] - regionLevel) < band)) continue
                        references++
                        if (abs(luminance[i] - luminance[n]) < abs(luminance[i] - regionLevel)) closer++
                    }
                }
                neighborhood[i] = when {
                    references < MIN_LOCAL_REFERENCES -> 1
                    closer >= MIN_LOCAL_REFERENCES -> 2
                    else -> 3
                }.toByte()
            }
            return neighborhood[i].toInt()
        }
        // Binary region modules stay unless nearby ordinary modules share their luminance; added modules
        // also need enough nearby references to show that their luminance is not ordinary.
        fun keeps(i: Int) = globallyRegionLike(i) && neighborhoodState(i) != 2
        fun regionLike(i: Int) = globallyRegionLike(i) && neighborhoodState(i) == 3
        val reached = BooleanArray(count)
        var tail = 0
        for (i in region) if (keeps(i)) { reached[i] = true; queue[tail++] = i }
        fun extend(initialTail: Int, start: Int): Int {
            var head = start; var end = initialTail
            while (head < end) {
                val i = queue[head++]
                val x = i % dimension; val y = i / dimension
                for ((dx, dy) in DIRECTIONS) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until dimension || ny !in 0 until dimension) continue
                    val n = ny * dimension + nx
                    if (!reached[n] && regionLike(n)) { reached[n] = true; queue[end++] = n }
                }
            }
            return end
        }
        tail = extend(tail, 0)
        for (k in 0 until tail) marked[queue[k]] = true
        for (start in 0 until count) {
            if (reached[start] || !regionLike(start)) continue
            reached[start] = true
            val first = tail
            queue[tail++] = start
            tail = extend(tail, first)
            if (tail - first >= MIN_LUMINANCE_CLUSTER) {
                for (k in first until tail) marked[queue[k]] = true
            }
        }
    }

    /** The ordinary color is the extreme end of the same-color modules outside the regions. */
    private fun ordinaryQuantile(color: Int) = if (color == LIGHT) .9 else .1

    private val DIRECTIONS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    private fun quantile(sorted: List<Double>, q: Double): Double =
        sorted[(sorted.size * q).toInt().coerceIn(0, sorted.lastIndex)]

    private inline fun prefix(dimension: Int, predicate: (Int) -> Boolean): IntArray =
        prefixSum(dimension) { if (predicate(it)) 1 else 0 }

    private inline fun prefixSum(dimension: Int, value: (Int) -> Int): IntArray {
        val stride = dimension + 1
        val sums = IntArray(stride * stride)
        for (y in 0 until dimension) {
            var row = 0
            for (x in 0 until dimension) {
                row += value(y * dimension + x)
                sums[(y + 1) * stride + x + 1] = sums[y * stride + x + 1] + row
            }
        }
        return sums
    }

    private fun window(sums: IntArray, dimension: Int, x: Int, y: Int, size: Int): Int {
        val stride = dimension + 1
        return sums[(y + size) * stride + x + size] - sums[y * stride + x + size] -
            sums[(y + size) * stride + x] + sums[y * stride + x]
    }

    private fun fill(target: BooleanArray, dimension: Int, x: Int, y: Int, size: Int) {
        for (dy in 0 until size) for (dx in 0 until size) target[(y + dy) * dimension + x + dx] = true
    }
}
