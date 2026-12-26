package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Nested dark/light/dark components measured at bounded image scales, without payload evidence. */
class CurvedFinderContours(
    private val image: LumaImage,
    private val inverted: Boolean,
    private val maxWorkingBytes: Long = DEFAULT_WORKING_BYTES,
    private val scaleLimits: List<Int> = listOf(384, 640, 960),
    private val fastConvolution: Boolean = false,
    /** Half width of a square averaging window as a divisor of the longer side; 0 selects the Gaussian window. */
    private val boxDivisor: Int = 0,
    private val minimumSquareness: Double = .90,
    /** Work on the same image that another search, also of the other polarity, can use again. */
    private val shared: Shared? = null,
    private val stopped: () -> Boolean,
) {
    data class Observation(val module: PointD, val image: PointD)
    data class Seed(val base: GridGeometry, val points: List<Observation>)
    private data class Component(val dark: Boolean, val parent: Int, val hull: List<PointD>,
        val area: Double, var nested: Boolean = false)
    var memoryLimited = false
        private set
    init { require(maxWorkingBytes >= 0) }
    private data class Scale(val image: LumaImage, val sx: Double, val sy: Double)
    /** Reduced copies of one image and their Gaussian binarizations for dark and for light symbols, by longer side. */
    class Shared {
        internal val copies = HashMap<Int, LumaImage>()
        internal val gaussian = HashMap<Int, List<BooleanArray>>()
        internal fun bytes(source: LumaImage) = copies.values.sumOf { if (it === source) 0L else 4L * it.pixels.size } +
            gaussian.values.sumOf { 2L * it[0].size }
        internal fun clear() { copies.clear(); gaussian.clear() }
    }
    companion object {
        const val DEFAULT_WORKING_BYTES = 32L * 1024 * 1024
        private const val QUAD_WORKING_BYTES = 1024L
        private const val UNVISITED = -1
        private const val EXCLUDED = -2
    }
    private val contours by lazy {
        var retainedBytes = 0L
        scaleLimits.map { minOf(it, max(image.width, image.height)) }.distinct().mapNotNull { limit ->
            if (stopped()) null else {
                val factor = minOf(1.0, limit.toDouble() / max(image.width, image.height))
                val w = max(1, (image.width * factor).roundToInt())
                val h = max(1, (image.height * factor).roundToInt())
                // Source pixels, blur, labels, queue, row extrema and temporary hull collections.
                val convolutionBytes = if (fastConvolution) w.toLong() * (41 * 4 + 8) else 0
                var workingBytes = retainedBytes + 8192L + w.toLong() * h * 21 + h * 1024L + convolutionBytes
                if (shared != null) {
                    // A second copy of the pixels and the binarization of the other polarity.
                    workingBytes += w.toLong() * h * 5
                    if (workingBytes + shared.bytes(image) > maxWorkingBytes) shared.clear()
                    workingBytes += shared.bytes(image)
                }
                if (workingBytes > maxWorkingBytes) {
                    memoryLimited = true
                    return@mapNotNull null
                }
                val scale = resize(limit) ?: return@mapNotNull null
                val found = nestedQuads(scale.image, limit, workingBytes)
                retainedBytes += found.size * QUAD_WORKING_BYTES
                found.map { q -> q.map { PointD((it.x + .5) * scale.sx - .5, (it.y + .5) * scale.sy - .5) } }
            }
        }
    }

    /** Outer Finder squares of every scale, without assumptions about their roles. */
    fun squares(): List<List<List<PointD>>> = contours

    /** Keep larger fallback images unallocated until a consumer requests another seed. */
    fun progressiveSeeds(base: GridGeometry): Sequence<Seed> = sequence {
        for (limit in listOf(640, 384, 960).map { minOf(it, max(image.width, image.height)) }.distinct()) {
            if (stopped()) return@sequence
            val stage = CurvedFinderContours(image, inverted, maxWorkingBytes,
                scaleLimits = listOf(limit), fastConvolution = true, stopped = stopped)
            val seeds = stage.seeds(base)
            memoryLimited = memoryLimited || stage.memoryLimited
            yieldAll(seeds)
        }
    }

    fun seeds(base: GridGeometry): List<Seed> {
        val n = base.dimension
        val last = (n - 1).toDouble()
        return contours.mapNotNull { quads ->
            if (stopped()) return@mapNotNull null
            val available = quads.toMutableList()
            val observations = mutableListOf<Observation>()
            for ((ox, oy) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                val target = PointD(ox + 3.0, oy + 3.0)
                val ordered = available.mapNotNull { q ->
                    val logical = q.map { base.imageToModule(it.x, it.y) }
                    if (logical.any { !it.x.isFinite() || !it.y.isFinite() }) return@mapNotNull null
                    val center = PointD(logical.map { it.x }.average(), logical.map { it.y }.average())
                    val distance = center.distanceTo(target)
                    val width = logical.indices.map { logical[it].distanceTo(logical[(it + 1) % 4]) }.average()
                    if (distance > n * .24 || width !in 3.5..11.0) null else Triple(q, logical, distance)
                }.sortedBy { it.third }
                val selected = ordered.firstOrNull() ?: return@mapNotNull null
                // Competing nested squares near the same role do not establish an assignment.
                if (ordered.getOrNull(1)?.third?.let { it - selected.third < .75 } == true) return@mapNotNull null
                available.remove(selected.first)
                val edges = listOf(PointD(ox - .5, oy - .5), PointD(ox + 6.5, oy - .5),
                    PointD(ox + 6.5, oy + 6.5), PointD(ox - .5, oy + 6.5))
                val permutations = (0..3).flatMap { start -> listOf(1, -1).map { direction ->
                    (0..3).map { (start + direction * it + 8) % 4 }
                } }
                val order = permutations.minBy { p -> p.indices.sumOf { i ->
                    val d = selected.second[p[i]].distanceTo(edges[i]); d * d
                } }
                val h = try { Homography.fromCorrespondences(edges, order.map { selected.first[it] }) }
                    catch (_: IllegalArgumentException) { return@mapNotNull null }
                // Inset half a module: stored landmarks use the existing module-center domain.
                for (p in listOf(PointD(ox.toDouble(), oy.toDouble()), PointD(ox + 6.0, oy.toDouble()),
                    PointD(ox + 6.0, oy + 6.0), PointD(ox.toDouble(), oy + 6.0))) {
                    observations += Observation(p, h.map(p))
                }
            }
            val h = fitProjective(observations, last) ?: return@mapNotNull null
            try {
                val corners = listOf(PointD(0.0, 0.0), PointD(last, 0.0), PointD(last, last), PointD(0.0, last)).map(h::map)
                val fitted = base.copy(imageQuad = ImageQuad(corners[0], corners[1], corners[2], corners[3])).reanchored()
                Seed(fitted, observations)
            } catch (_: IllegalArgumentException) { null }
        }
    }

    /** The image at the longer side [limit] with dark symbols, or null when stopped. */
    private fun resize(limit: Int): Scale? {
        val normal = shared?.copies?.get(limit) ?: reduced(limit)?.also { shared?.copies?.put(limit, it) } ?: return null
        val sx = image.width.toDouble() / normal.width; val sy = image.height.toDouble() / normal.height
        return Scale(if (inverted) LumaImage(normal.width, normal.height, IntArray(normal.pixels.size) { 255 - normal.pixels[it] }) else normal, sx, sy)
    }

    private fun reduced(limit: Int): LumaImage? {
        val factor = minOf(1.0, limit.toDouble() / max(image.width, image.height))
        if (factor == 1.0) return image
        val w = max(1, (image.width * factor).roundToInt()); val h = max(1, (image.height * factor).roundToInt())
        val sx = image.width.toDouble() / w; val sy = image.height.toDouble() / h
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            if (stopped()) return null
            for (x in 0 until w) {
                val x0 = x * sx; val x1 = (x + 1) * sx; val y0 = y * sy; val y1 = (y + 1) * sy
                var sum = 0.0
                for (iy in floor(y0).toInt() until ceil(y1).toInt().coerceAtMost(image.height)) {
                    val wy = minOf(y1, iy + 1.0) - maxOf(y0, iy.toDouble())
                    for (ix in floor(x0).toInt() until ceil(x1).toInt().coerceAtMost(image.width)) {
                        val weight = wy * (minOf(x1, ix + 1.0) - maxOf(x0, ix.toDouble()))
                        sum += image.luma(ix, iy) * weight
                    }
                }
                pixels[y * w + x] = (sum / (sx * sy)).roundToInt().coerceIn(0, 255)
            }
        }
        return LumaImage(w, h, pixels)
    }

    private fun boxDark(input: LumaImage): BooleanArray? {
        val w = input.width; val h = input.height; val r = max(5, max(w, h) / boxDivisor)
        val sums = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            if (stopped()) return null
            var row = 0
            for (x in 0 until w) { row += input.pixels[y * w + x]; sums[(y + 1) * (w + 1) + x + 1] = sums[y * (w + 1) + x + 1] + row }
        }
        return BooleanArray(w * h) { i ->
            val x = i % w; val y = i / w
            val x0 = max(0, x - r); val x1 = minOf(w, x + r + 1); val y0 = max(0, y - r); val y1 = minOf(h, y + r + 1)
            val sum = sums[y1 * (w + 1) + x1] - sums[y0 * (w + 1) + x1] - sums[y1 * (w + 1) + x0] + sums[y0 * (w + 1) + x0]
            input.pixels[i] <= sum.toDouble() / ((x1 - x0) * (y1 - y0)) - 4
        }
    }

    /** Both polarities follow from one blur of the image with dark symbols. */
    private fun sharedGaussian(limit: Int, shared: Shared): BooleanArray? {
        val both = shared.gaussian[limit] ?: run {
            val normal = shared.copies.getValue(limit); val w = normal.width; val h = normal.height; val source = normal.pixels
            val weights = gaussianWeights()
            // Whole rows are added per weight, in the same order as pixel by pixel.
            val across = DoubleArray(w * h)
            for (y in 0 until h) {
                if (stopped()) return null
                val row = y * w
                for (k in -20..20) {
                    val weight = weights[k + 20]
                    for (x in 0 until minOf(w, max(0, -k))) across[row + x] += source[row] * weight
                    for (x in max(0, -k) until minOf(w, w - k)) across[row + x] += source[row + x + k] * weight
                    for (x in max(0, minOf(w, w - k)) until w) across[row + x] += source[row + w - 1] * weight
                }
            }
            val dark = BooleanArray(w * h); val light = BooleanArray(w * h); val means = DoubleArray(w)
            for (y in 0 until h) {
                if (stopped()) return null
                means.fill(0.0)
                for (k in -20..20) {
                    val row = (y + k).coerceIn(0, h - 1) * w; val weight = weights[k + 20]
                    for (x in 0 until w) means[x] += across[row + x] * weight
                }
                for (x in 0 until w) {
                    val value = source[y * w + x]
                    // Five levels apart after the mean was rounded.
                    dark[y * w + x] = means[x] >= value + 4.5; light[y * w + x] = 255 - means[x] >= 255 - value + 4.5
                }
            }
            listOf(dark, light).also { shared.gaussian[limit] = it }
        }
        return both[if (inverted) 1 else 0]
    }

    private fun gaussianWeights(): DoubleArray {
        val weights = DoubleArray(41) { exp(-((it - 20.0) * (it - 20.0)) / (2 * 6.5 * 6.5)) }
        val total = weights.sum(); weights.indices.forEach { weights[it] /= total }
        return weights
    }

    private fun gaussianDark(input: LumaImage): BooleanArray? {
        val w = input.width; val h = input.height
        // Separable Gaussian, matching the experiment's 41-pixel adaptive window.
        val weights = gaussianWeights()
        val horizontal = DoubleArray(w * h)
        // Preserve the exact summation order. Only address calculation and repeated array
        // writes are removed; the detailed path remains available as the reference.
        val columns = if (fastConvolution) IntArray(w * 41) { i -> (i / 41 + i % 41 - 20).coerceIn(0, w - 1) } else null
        for (y in 0 until h) {
            if (stopped()) return null
            val row = y * w
            for (x in 0 until w) {
                if (columns == null) {
                    for (k in -20..20) horizontal[row + x] += input.luma((x + k).coerceIn(0, w - 1), y) * weights[k + 20]
                } else {
                    var sum = 0.0
                    val column = x * 41
                    for (k in 0..40) sum += input.pixels[row + columns[column + k]] * weights[k]
                    horizontal[row + x] = sum
                }
            }
        }
        val dark = BooleanArray(w * h)
        val means = if (fastConvolution) DoubleArray(w) else null
        for (y in 0 until h) {
            if (stopped()) return null
            if (means != null) {
                means.fill(0.0)
                // Traverse contiguous rows while preserving each pixel's accumulation order.
                for (k in -20..20) {
                    val row = (y + k).coerceIn(0, h - 1) * w
                    val weight = weights[k + 20]
                    for (x in 0 until w) means[x] += horizontal[row + x] * weight
                }
            }
            for (x in 0 until w) {
                var mean = means?.get(x) ?: 0.0
                if (means == null) for (k in -20..20) mean += horizontal[(y + k).coerceIn(0, h - 1) * w + x] * weights[k + 20]
                dark[y * w + x] = input.luma(x, y) <= mean.roundToInt() - 5
            }
        }
        return dark
    }

    private fun nestedQuads(input: LumaImage, limit: Int, initialWorkingBytes: Long): List<List<PointD>> {
        val w = input.width; val h = input.height
        val dark = (if (boxDivisor > 0) boxDark(input) else if (shared != null) sharedGaussian(limit, shared) else gaussianDark(input))
            ?: return emptyList()
        if (dark.none { it }) return emptyList()
        val labels = IntArray(w * h) { UNVISITED }
        val queue = IntArray(w * h)
        val left = IntArray(h) { w }
        val right = IntArray(h) { -1 }
        val components = mutableListOf<Component>()
        var workingBytes = initialWorkingBytes
        for (start in labels.indices) {
            if (labels[start] != UNVISITED) continue
            if (stopped()) return emptyList()
            val color = dark[start]; val label = components.size
            val parent = if (start >= w) labels[start - w] else EXCLUDED
            var head = 0; var tail = 1; queue[0] = start; labels[start] = label
            var border = false
            while (head < tail) {
                if (head % 4096 == 0 && stopped()) return emptyList()
                val i = queue[head++]; val x = i % w; val y = i / w
                if (x == 0 || x == w - 1 || y == 0 || y == h - 1) border = true
                for (j in 0..3) {
                    val nx = x + if (j == 0) -1 else if (j == 1) 1 else 0
                    val ny = y + if (j == 2) -1 else if (j == 3) 1 else 0
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val ni = ny * w + nx
                    if (dark[ni] == color && labels[ni] == UNVISITED) {
                        labels[ni] = label
                        queue[tail++] = ni
                    }
                }
            }
            if (tail < 9 || border) {
                // Children keep this excluded parent, rather than attaching to its ancestor.
                for (i in 0 until tail) labels[queue[i]] = EXCLUDED
                continue
            }
            val outline = componentHull(queue, tail, w, left, right)
            // Includes retained geometry and the later candidate sorting/mapping collections.
            workingBytes += QUAD_WORKING_BYTES + outline.size * 48L
            if (workingBytes > maxWorkingBytes) {
                memoryLimited = true
                // An unvisited competing finder must not turn an ambiguous scale into a match.
                return emptyList()
            }
            val component = Component(color, parent, outline, area(outline))
            components += component
            // Ancestors are already complete in raster order. Only parent indices are needed.
            val white = components.getOrNull(parent)
            val outer = white?.let { components.getOrNull(it.parent) }
            if (color && white?.dark == false && outer?.dark == true &&
                white.area / outer.area in .15..0.85 && component.area / outer.area in .03..0.5) {
                outer.nested = true
            }
        }
        return components.mapNotNull { component ->
            if (stopped()) return emptyList()
            if (!component.dark || !component.nested || component.hull.size < 4 || component.area < 40)
                return@mapNotNull null
            val q = component.hull.toMutableList()
            while (q.size > 4) {
                val remove = q.indices.minBy { k -> abs(cross(q[(k + q.size - 1) % q.size], q[k], q[(k + 1) % q.size])) }
                q.removeAt(remove)
            }
            if (area(q) / component.area < minimumSquareness) null else q
        }
    }

    /** Row endpoints have exactly the same convex hull as all component boundary pixels. */
    private fun componentHull(queue: IntArray, count: Int, width: Int, left: IntArray, right: IntArray): List<PointD> {
        var firstRow = left.size
        var lastRow = -1
        for (i in 0 until count) {
            val x = queue[i] % width; val y = queue[i] / width
            left[y] = minOf(left[y], x); right[y] = maxOf(right[y], x)
            firstRow = minOf(firstRow, y); lastRow = maxOf(lastRow, y)
        }
        val endpoints = ArrayList<PointD>(2 * (lastRow - firstRow + 1))
        for (y in firstRow..lastRow) {
            if (right[y] >= 0) {
                endpoints += PointD(left[y].toDouble(), y.toDouble())
                if (left[y] != right[y]) endpoints += PointD(right[y].toDouble(), y.toDouble())
                left[y] = width; right[y] = -1
            }
        }
        return hull(endpoints)
    }

    private fun hull(points: List<PointD>): List<PointD> {
        val sorted = points.distinct().sortedWith(compareBy<PointD> { it.x }.thenBy { it.y })
        if (sorted.size < 3) return sorted
        fun half(input: List<PointD>): List<PointD> {
            val out = mutableListOf<PointD>()
            for (p in input) {
                while (out.size >= 2 && cross(out[out.size - 2], out.last(), p) <= 0) out.removeAt(out.lastIndex)
                out += p
            }
            return out.dropLast(1)
        }
        return half(sorted) + half(sorted.reversed())
    }
    private fun cross(a: PointD, b: PointD, c: PointD) = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
    private fun area(p: List<PointD>): Double = abs(p.indices.sumOf { i ->
        val a = p[i]; val b = p[(i + 1) % p.size]; a.x * b.y - a.y * b.x
    }) / 2

    /** Normalized least-squares projective seed from all twelve image observations. */
    private fun fitProjective(points: List<Observation>, last: Double): Homography? {
        val scale = max(image.width, image.height).toDouble()
        val normal = Array(8) { DoubleArray(9) }
        for (p in points) {
            val x = p.module.x / last; val y = p.module.y / last
            val u = p.image.x / scale; val v = p.image.y / scale
            for (r in listOf(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u),
                doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v))) {
                for (i in 0..7) for (j in 0..8) normal[i][j] += r[i] * r[j]
            }
        }
        for (col in 0..7) {
            val pivot = (col..7).maxBy { abs(normal[it][col]) }
            if (abs(normal[pivot][col]) < 1e-12) return null
            val row = normal[pivot]; normal[pivot] = normal[col]; normal[col] = row
            val divisor = row[col]; for (j in col..8) row[j] /= divisor
            for (i in 0..7) if (i != col) {
                val factor = normal[i][col]; for (j in col..8) normal[i][j] -= factor * row[j]
            }
        }
        val a = DoubleArray(8) { normal[it][8] }
        return Homography(a[0] * scale / last, a[1] * scale / last, a[2] * scale,
            a[3] * scale / last, a[4] * scale / last, a[5] * scale, a[6] / last, a[7] / last)
    }
}
