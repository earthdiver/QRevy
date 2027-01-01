package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Extends a grid cell by cell from the Finders that can be seen. Each cell is predicted from its settled neighbors, and
 * the 5x5 cells around it then move, stretch and shear to where every cell shows one tone. Cells of the fixed patterns
 * and the light margin at the right and bottom must show their known tone, which keeps the grid from slipping by one
 * cell. Only the image decides: neither the payload nor cell edits take part.
 *
 * Unlike [DeformationTracker], no common formula ties distant cells together, so folds and large symbols can be followed.
 */
class CellTracker(private val image: LumaImage, private val inverted: Boolean, private val stopped: () -> Boolean) {
    /**
     * Image positions of the [cells] that were reached outside the Finders, their [share] among all that were tried, and
     * the [finders] that the image shows where the starting grid expects them.
     */
    class Result(val cells: List<Pair<PointD, PointD>>, val share: Double, val finders: Set<FinderRole>)

    /**
     * [start] must fit at the Finders that can be seen. Cells are reached from there only: an area behind a gap has no
     * reliable count of the cells in between, and a hidden Finder shows nothing about its place, so its cells are
     * followed like all others. Null when no Finder can be seen or the cells next to the Finders cannot be followed, and
     * after a stop request. Finders known to be [missing] are neither used nor followed, and do not count as tried.
     */
    fun track(start: GridGeometry, alignment: IntArray, missing: Set<FinderRole> = emptySet()): Result? = Tracking(start, alignment, missing).run()

    /** A cell, moved by ([dx], [dy]) modules from its place in the starting grid. */
    private class Node(val x: Int, val y: Int) {
        var dx = 0.0; var dy = 0.0
        /** Change of (dx, dy) per module: dx along x and y, then dy along x and y. */
        val slopes = DoubleArray(4)
        /** How far the image confirms the slopes, 0 to 1. */
        var slopeTrust = 0.0
        /** Correlation of the neighborhood with cells of one tone each; negative when it cannot be judged. */
        var score = 0.0
        var settled = false; var finder = false
        /** Settled neighbors at the latest measurement, and the number of measurements. */
        var support = 0; var version = 0
    }

    private inner class Tracking(private val start: GridGeometry, alignment: IntArray, private val missing: Set<FinderRole>) {
        private val n = start.dimension
        private val side = (n + 2 * MARGIN) * SCALE
        private val known = UniformRegionDetector.fixedPatternTemplate(n, alignment)
        /** A symbol of more cells bends less within a neighborhood, so a measured stretch must be clearer there. */
        private val stiffness = (n / 25.0) * (n / 25.0)
        /** Every second to fourth column and row, always with the last one. */
        private val lines = lineStep(n).let { step -> ((n - 1) % step until n step step).toList() }
        private val m = lines.size
        private val nodes = Array(m * m) { Node(lines[it % m], lines[it / m]) }
        /** The image along the starting grid, [SCALE] samples per cell; NaN outside the image. */
        private var flat = FloatArray(0)
        private var leastContrast = MIN_CONTRAST
        /** Blur that remains in [flat], in modules. */
        private var blur = 0.0

        fun run(): Result? {
            if (!straighten() || !sharpen()) return null
            val drawing = finderDrawing(blur)
            val finders = FinderRole.entries.filterTo(mutableSetOf()) { it !in missing && finderShare(it) >= MIN_FINDER_SHARE && finderAgreement(it, drawing) >= MIN_FINDER_AGREEMENT }
            for (node in nodes) {
                val role = finderAt(node.x, node.y) ?: continue
                if (role in finders) { node.settled = true; node.finder = true; node.score = 1.0 } else if (role in missing) node.finder = true
            }
            finderContrast(finders)?.let { leastContrast = max(MIN_CONTRAST, CONTRAST_SHARE * it) }
            if (!grow() || nodes.count { it.settled && !it.finder } < MIN_CELLS || !confirm()) return null
            val cells = nodes.filter { it.settled && !it.finder }
            return Result(cells.map { PointD(it.x.toDouble(), it.y.toDouble()) to start.moduleToImage(it.x + it.dx, it.y + it.dy) },
                cells.size.toDouble() / nodes.count { !it.finder }, finders)
        }

        /** The Finder whose cells, including its separator, contain the cell. */
        private fun finderAt(x: Int, y: Int): FinderRole? = when {
            x <= 7 && y <= 7 -> FinderRole.TOP_LEFT
            x >= n - 8 && y <= 7 -> FinderRole.TOP_RIGHT
            x <= 7 && y >= n - 8 -> FinderRole.BOTTOM_LEFT
            else -> null
        }

        private fun straighten(): Boolean {
            val cells = n + 2 * MARGIN
            fun corners(row: Int): Array<PointD>? = try { Array(cells + 1) { start.moduleToImage(it - MARGIN - .5, row - MARGIN - .5) } }
                catch (_: IllegalArgumentException) { null } // The vanishing line has no image position.
            // Large cells are averaged, so that thin noise between the samples does not matter.
            val block = max(1, (start.localModulePitch() / SCALE).toInt())
            flat = FloatArray(side * side)
            var upper = corners(0) ?: return false
            for (cy in 0 until cells) {
                if (stopped()) return false
                val lower = corners(cy + 1) ?: return false
                for (cx in 0 until cells) for (j in 0 until SCALE) for (i in 0 until SCALE) {
                    val u = (i + .5) / SCALE; val v = (j + .5) / SCALE
                    val a = upper[cx]; val b = upper[cx + 1]; val c = lower[cx]; val d = lower[cx + 1]
                    flat[(cy * SCALE + j) * side + cx * SCALE + i] = brightness((a.x * (1 - u) + b.x * u) * (1 - v) + (c.x * (1 - u) + d.x * u) * v,
                        (a.y * (1 - u) + b.y * u) * (1 - v) + (c.y * (1 - u) + d.y * u) * v, block)
                }
                upper = lower
            }
            return true
        }

        private fun brightness(px: Double, py: Double, block: Int): Float {
            if (!(px >= -1 && py >= -1 && px <= image.width && py <= image.height) || image.width < 2 || image.height < 2) return Float.NaN
            val x = px.coerceIn(0.0, image.width - 1.001); val y = py.coerceIn(0.0, image.height - 1.001)
            val value = if (block > 1) image.sampleMean(x, y, block / 2.0) ?: return Float.NaN else {
                val i = x.toInt(); val j = y.toInt(); val f = x - i; val g = y - j
                (image.luma(i, j) * (1 - f) + image.luma(i + 1, j) * f) * (1 - g) + (image.luma(i, j + 1) * (1 - f) + image.luma(i + 1, j + 1) * f) * g
            }
            return (if (inverted) 255 - value else value).toFloat()
        }

        /**
         * Blur mixes neighboring cells, and the best match then lies beside the true place. The known Finders show its
         * strength, and a few steps of iterative sharpening undo most of it. What covers a Finder says nothing about the
         * blur, so only Finders that match with some blur take part. False when stopped.
         */
        private fun sharpen(): Boolean {
            val agreements = (0..7).map { val drawing = finderDrawing(it * .1); FinderRole.entries.map { role -> finderAgreement(role, drawing) } }
            val shown = FinderRole.entries.indices.filter { FinderRole.entries[it] !in missing }
            val finders = shown.filter { role -> agreements.any { it[role] >= MIN_FINDER_AGREEMENT } }.ifEmpty { shown }
            val sigma = agreements.indices.maxBy { finders.sumOf { role -> agreements[it][role] } } * .1
            if (stopped()) return false
            if (sigma < .25) { blur = sigma; return true }
            val source = flat; flat = source.copyOf(); extend(flat)
            val kernel = kernel(sigma * SCALE); val r = kernel.size / 2
            val rows = FloatArray(side * side); val blurred = FloatArray(side)
            repeat(if (sigma >= .45) 6 else 3) {
                if (stopped()) return false
                blurRows(flat, rows, side, kernel)
                for (y in 0 until side) {
                    blurred.fill(0f)
                    for (d in -r..r) { val from = (y + d).coerceIn(0, side - 1) * side; val w = kernel[d + r]; for (x in 0 until side) blurred[x] += w * rows[from + x] }
                    for (x in 0 until side) { val i = y * side + x; if (!source[i].isNaN()) flat[i] = (flat[i] + source[i] - blurred[x]).coerceIn(-60f, 315f) }
                }
            }
            // Nothing was seen outside the image, so nothing may be concluded from there.
            for (i in flat.indices) if (source[i].isNaN()) flat[i] = Float.NaN
            return true
        }

        /** Continues the image beyond its borders with the closest pixels, which adds no edge there. */
        private fun extend(values: FloatArray) {
            fun fill(first: Int, step: Int) {
                var last = Float.NaN
                for (k in 0 until side) { val i = first + k * step; if (values[i].isNaN()) values[i] = last else last = values[i] }
            }
            for (y in 0 until side) { fill(y * side, 1); fill(y * side + side - 1, -1) }
            for (x in 0 until side) { fill(x, side); fill((side - 1) * side + x, -side) }
        }

        private fun kernel(sigma: Double): FloatArray {
            val r = max(1, ceil(sigma * 3).toInt()); val k = DoubleArray(2 * r + 1) { exp(-(it - r.toDouble()) * (it - r) / (2 * sigma * sigma)) }
            val sum = k.sum(); return FloatArray(k.size) { (k[it] / sum).toFloat() }
        }

        private fun blurRows(from: FloatArray, to: FloatArray, width: Int, kernel: FloatArray) {
            val r = kernel.size / 2
            for (row in from.indices step width) for (x in 0 until width) {
                var v = 0f
                if (x >= r && x < width - r) for (d in kernel.indices) v += kernel[d] * from[row + x - r + d]
                else for (d in kernel.indices) v += kernel[d] * from[row + (x - r + d).coerceIn(0, width - 1)]
                to[row + x] = v
            }
        }

        /** A Finder with its separator and one more light cell, blurred by [sigma] modules. The outermost cells only supply blur. */
        private fun finderDrawing(sigma: Double): FloatArray {
            val width = FINDER_WIDTH
            var drawing = FloatArray(width * width) { val ring = max(abs(it % width / SCALE - 5), abs(it / width / SCALE - 5)); if (ring <= 1 || ring == 3) 0f else 1f }
            if (sigma > 0) {
                val kernel = kernel(sigma * SCALE); val turned = FloatArray(width * width)
                // The drawing is symmetric, so blurring the rows of the transposed drawing blurs its columns.
                repeat(2) { blurRows(drawing, turned, width, kernel); drawing = FloatArray(width * width) { turned[it % width * width + it / width] } }
            }
            return drawing
        }

        /** Index in [flat] of the first sample of a Finder. */
        private fun finderStart(role: FinderRole): Int {
            val x = if (role == FinderRole.TOP_RIGHT) n - 7 else 0; val y = if (role == FinderRole.BOTTOM_LEFT) n - 7 else 0
            return ((y + MARGIN) * side + x + MARGIN) * SCALE
        }

        /** Share of the 7x7 cells of a Finder that lies inside the image. */
        private fun finderShare(role: FinderRole): Double {
            val first = finderStart(role); val width = 7 * SCALE
            return (0 until width * width).count { !flat[first + it / width * side + it % width].isNaN() }.toDouble() / (width * width)
        }

        /** Correlation of the image at a Finder with [drawing], as far as it lies inside the image; 0 without any structure. */
        private fun finderAgreement(role: FinderRole, drawing: FloatArray): Double {
            val width = FINDER_WIDTH; val first = finderStart(role) - 2 * SCALE * (side + 1)
            var s = 0.0; var ss = 0.0; var t = 0.0; var tt = 0.0; var st = 0.0; var count = 0
            for (y in SCALE until width - SCALE) for (x in SCALE until width - SCALE) {
                val value = flat[first + y * side + x].toDouble(); if (value.isNaN()) continue
                val ideal = drawing[y * width + x].toDouble()
                s += value; ss += value * value; t += ideal; tt += ideal * ideal; st += value * ideal; count++
            }
            val variances = (ss / count - s / count * s / count) * (tt / count - t / count * t / count)
            return if (variances > 0) (st / count - s / count * t / count) / sqrt(variances) else 0.0
        }

        /** Median difference between the light and dark tones of the [finders]. */
        private fun finderContrast(finders: Set<FinderRole>): Double? = finders.mapNotNull { role ->
            val center = start.finderModulePoint(role); val cx = center.x.toInt(); val cy = center.y.toInt()
            val tones = (0 until 49).mapNotNull { flat[((cy + it / 7 - 3 + MARGIN) * SCALE + SCALE / 2) * side + (cx + it % 7 - 3 + MARGIN) * SCALE + SCALE / 2].takeIf { v -> !v.isNaN() } }.sorted()
            if (tones.size < 30) null else (tones[tones.size * 85 / 100] - tones[tones.size * 15 / 100]).toDouble()
        }.sorted().let { it.getOrNull(it.size / 2) }

        private val means = DoubleArray(25); private val tones = DoubleArray(25)
        private val offsetU = DoubleArray(9); private val offsetV = DoubleArray(9)

        /**
         * Correlation of the 5x5 cells around [node], moved by ([dx], [dy]) with [slopes], with cells of one tone each.
         * Negative without enough contrast and where a cell of the symbol lies outside the image.
         */
        private fun agreement(node: Node, dx: Double, dy: Double, slopes: DoubleArray): Double {
            // Steps of one module right and down, in samples.
            val uu = (1 + slopes[0]) * SCALE; val uv = slopes[1] * SCALE; val vu = slopes[2] * SCALE; val vv = (1 + slopes[3]) * SCALE
            for (k in 0..8) { val a = (k % 3 - 1) * .33; val b = (k / 3 - 1) * .33; offsetU[k] = uu * a + uv * b; offsetV[k] = vu * a + vv * b }
            val u0 = (node.x + dx + MARGIN + .5) * SCALE - .5; val v0 = (node.y + dy + MARGIN + .5) * SCALE - .5; val end = side - 1.0
            var low = Double.MAX_VALUE; var high = -Double.MAX_VALUE; var cells = 0; var squares = 0.0
            for (b in -2..2) for (a in -2..2) {
                val cell = (b + 2) * 5 + a + 2; val x = node.x + a; val y = node.y + b
                // Beside a Finder the margin is part of its own measurement.
                if (x < -1 || y < -1) { tones[cell] = OUTSIDE; continue }
                tones[cell] = if (x < 0 || y < 0 || x >= n || y >= n) 1.0 else when (known[y * n + x]) {
                    UniformRegionDetector.DARK -> 0.0; UniformRegionDetector.LIGHT -> 1.0; else -> UNKNOWN }
                val cu = u0 + uu * a + uv * b; val cv = v0 + vu * a + vv * b; var sum = 0.0; var cellSquares = 0.0
                // A margin cut off by the image border is no evidence, but it does not hide the cells beside it either.
                val margin = x >= n || y >= n; var seen = true
                for (k in 0..8) {
                    val u = cu + offsetU[k]; val v = cv + offsetV[k]
                    if (!(u >= 0 && v >= 0 && u < end && v < end)) { if (!margin) return -1.0; seen = false; break }
                    val i = u.toInt(); val j = v.toInt(); val f = u - i; val g = v - j; val at = j * side + i
                    val value = (flat[at] * (1 - f) + flat[at + 1] * f) * (1 - g) + (flat[at + side] * (1 - f) + flat[at + side + 1] * f) * g
                    if (value.isNaN()) { if (!margin) return -1.0; seen = false; break }
                    sum += value; cellSquares += value * value
                }
                if (!seen) { tones[cell] = OUTSIDE; continue }
                squares += cellSquares
                means[cell] = sum / 9; low = min(low, means[cell]); high = max(high, means[cell]); cells++
            }
            if (high - low < leastContrast || cells < 12) return -1.0
            val middle = (low + high) / 2; var sum = 0.0; var light = 0.0; var lightSum = 0.0
            for (cell in 0 until 25) {
                if (tones[cell] == OUTSIDE) continue
                sum += means[cell]
                if (if (tones[cell] == UNKNOWN) means[cell] > middle else tones[cell] > .5) { light++; lightSum += means[cell] }
            }
            val mean = sum / cells; val share = light / cells
            val variance = squares / (9 * cells) - mean * mean; val idealVariance = share * (1 - share)
            return if (variance < 30 || idealVariance < .03) -1.0 else (lightSum / cells - mean * share) / sqrt(variance * idealVariance)
        }

        private var expectedX = 0.0; private var expectedY = 0.0
        private val expectedSlopes = DoubleArray(4)

        /** Predicts [node] from the settled nodes within three lines, by a weighted plane. Their number, or 0 when too few. */
        private fun predict(ix: Int, iy: Int): Int {
            val self = nodes[iy * m + ix]; val a = Array(3) { DoubleArray(5) }; var count = 0
            for (jy in max(0, iy - 3)..min(m - 1, iy + 3)) for (jx in max(0, ix - 3)..min(m - 1, ix + 3)) {
                val other = nodes[jy * m + jx]; if (!other.settled || other === self) continue
                val u = (other.x - self.x).toDouble(); val v = (other.y - self.y).toDouble()
                val w = exp(-(u * u + v * v) / 18) * max(.05, other.score - .5); count++
                val b = doubleArrayOf(1.0, u, v)
                for (i in 0..2) { for (j in 0..2) a[i][j] += w * b[i] * b[j]; a[i][3] += w * b[i] * other.dx; a[i][4] += w * b[i] * other.dy }
                // Slopes that a neighbor measured itself count as well.
                val k = w * other.slopeTrust * 6
                for (i in 1..2) { a[i][i] += k; a[i][3] += k * other.slopes[i - 1]; a[i][4] += k * other.slopes[i + 1] }
            }
            if (count < 3) return 0
            a[0][0] += 1e-6; a[1][1] += .1; a[2][2] += .1
            for (c in 0..2) {
                val pivot = (c..2).maxBy { abs(a[it][c]) }; val row = a[pivot]; a[pivot] = a[c]; a[c] = row
                if (abs(row[c]) < 1e-9) return 0
                for (r in 0..2) if (r != c) { val f = a[r][c] / row[c]; for (k in c..4) a[r][k] -= f * row[k] }
            }
            expectedX = a[0][3] / a[0][0]; expectedY = a[0][4] / a[0][0]
            for (i in 1..2) { expectedSlopes[i - 1] = (a[i][3] / a[i][i]).coerceIn(-.35, .35); expectedSlopes[i + 1] = (a[i][4] / a[i][i]).coerceIn(-.35, .35) }
            return count
        }

        /** Measures [node] within about [range] modules of the prediction. */
        private fun measure(node: Node, range: Double) {
            val ex = expectedX; val ey = expectedY; val slopes = expectedSlopes.copyOf()
            var x = ex; var y = ey; var score = agreement(node, ex, ey, slopes)
            node.dx = ex; node.dy = ey; node.score = score; node.slopeTrust = 0.0; slopes.copyInto(node.slopes)
            // Where the prediction shows no contrast, as along light cells at the edge, a move would only find other cells.
            if (score < 0) return
            fun leaving(x: Double, y: Double) = LEAVING * ((x - ex) * (x - ex) + (y - ey) * (y - ey))
            var best = score
            fun attempt(tx: Double, ty: Double) {
                val value = agreement(node, tx, ty, slopes); val cost = value - leaving(tx, ty)
                if (cost > best) { best = cost; score = value; x = tx; y = ty }
            }
            fun descend(step: Double) {
                while (true) {
                    val fx = x; val fy = y
                    attempt(fx - step, fy); attempt(fx + step, fy); attempt(fx, fy - step); attempt(fx, fy + step)
                    if ((x == fx && y == fy) || abs(x - ex) > range || abs(y - ey) > range) return
                }
            }
            descend(.2)
            if (score < .85) {
                val k = (range / .3 + .5).toInt()
                for (j in -k..k) for (i in -k..k) if (i != 0 || j != 0) attempt(ex + i * .3, ey + j * .3)
                descend(.15)
            }
            descend(.1); descend(.05)
            if (score >= .55) {
                // Stretch and shear, together with the position.
                fun cost(): Double {
                    val value = agreement(node, x, y, slopes); if (value < 0) return -9.0
                    var change = 0.0; for (i in 0..3) change += (slopes[i] - expectedSlopes[i]) * (slopes[i] - expectedSlopes[i])
                    return value - .35 * stiffness * change - leaving(x, y)
                }
                var top = cost()
                for (step in doubleArrayOf(.08, .03)) for (round in 0..1) {
                    var moved = false
                    for (i in 0..5) for (sign in -1..1 step 2) {
                        val d = sign * step
                        if (i < 4) { if (abs(slopes[i] + d) > .5) continue; slopes[i] += d } else if (i == 4) x += d else y += d
                        val c = cost()
                        if (c > top + 1e-5) { top = c; moved = true } else if (i < 4) slopes[i] -= d else if (i == 4) x -= d else y -= d
                    }
                    if (!moved) break
                }
                score = agreement(node, x, y, slopes)
                // Uniform cells say nothing about the stretch. Trust it only where another one agrees less.
                var loss = 9.0
                for (i in 0..3) {
                    val own = slopes[i]
                    slopes[i] = own + .15; val more = agreement(node, x, y, slopes)
                    slopes[i] = own - .15; val less = agreement(node, x, y, slopes)
                    slopes[i] = own; loss = min(loss, score - (more + less) / 2)
                }
                node.slopeTrust = (loss / .06).coerceIn(0.0, 1.0) / stiffness; slopes.copyInto(node.slopes)
            }
            node.score = score
            // The same holds for the position along each axis; the prediction stays where no edge crosses it.
            val lossX = score - (agreement(node, x + .3, y, slopes) + agreement(node, x - .3, y, slopes)) / 2
            val lossY = score - (agreement(node, x, y + .3, slopes) + agreement(node, x, y - .3, slopes)) / 2
            node.dx = ex + (x - ex) * (lossX / .08).coerceIn(0.0, 1.0); node.dy = ey + (y - ey) * (lossY / .08).coerceIn(0.0, 1.0)
        }

        /** Settles the clearest neighborhood first, again and again. False when stopped. */
        private fun grow(): Boolean {
            val queue = Queue()
            fun offer(ix: Int, iy: Int) {
                val index = iy * m + ix; val node = nodes[index]; if (node.settled || node.finder) return
                // Another measurement pays off only with clearly more neighbors.
                val support = predict(ix, iy); if (support == 0 || (node.support > 0 && support < node.support + 5)) return
                node.support = support; measure(node, .6); node.version++
                if (node.score >= MIN_AGREEMENT) queue.add(index, node.version, node.score)
            }
            for (iy in 0 until m) { if (stopped()) return false; for (ix in 0 until m) offer(ix, iy) }
            var settled = 0
            while (queue.next()) {
                val node = nodes[queue.index]; if (node.settled || node.version != queue.version) continue
                val ix = queue.index % m; val iy = queue.index / m
                node.settled = true
                if (++settled % 16 == 0 && stopped()) return false
                for (jy in max(0, iy - 2)..min(m - 1, iy + 2)) for (jx in max(0, ix - 2)..min(m - 1, ix + 2)) offer(jx, jy)
            }
            return true
        }

        /** Measures every cell again with its neighbors on all sides, and drops those that do not fit them. False when stopped. */
        private fun confirm(): Boolean {
            for (iy in 0 until m) { if (stopped()) return false
                for (ix in 0 until m) { val node = nodes[iy * m + ix]; if (node.settled && !node.finder && predict(ix, iy) > 0) measure(node, .4) } }
            val apart = nodes.indices.filter { i -> val node = nodes[i]
                node.settled && !node.finder && (node.score < MIN_AGREEMENT || predict(i % m, i / m) == 0 ||
                    abs(expectedX - node.dx) > .35 || abs(expectedY - node.dy) > .35) }
            for (i in apart) nodes[i].settled = false
            return true
        }
    }

    /** Highest score first; equal scores in the order in which they were added. */
    private class Queue {
        private class Entry(val index: Int, val version: Int, val score: Double, val order: Int)
        private val heap = ArrayList<Entry>(); private var added = 0
        var index = 0; private set
        var version = 0; private set

        private fun before(a: Entry, b: Entry) = a.score > b.score || (a.score == b.score && a.order < b.order)
        fun add(index: Int, version: Int, score: Double) {
            val entry = Entry(index, version, score, added++); heap.add(entry); var i = heap.lastIndex
            while (i > 0 && before(entry, heap[(i - 1) / 2])) { heap[i] = heap[(i - 1) / 2]; i = (i - 1) / 2 }
            heap[i] = entry
        }
        /** Takes the first entry into [index] and [version]. */
        fun next(): Boolean {
            if (heap.isEmpty()) return false
            index = heap[0].index; version = heap[0].version
            val last = heap.removeAt(heap.lastIndex); if (heap.isEmpty()) return true
            var i = 0
            while (true) {
                var child = 2 * i + 1; if (child >= heap.size) break
                if (child + 1 < heap.size && before(heap[child + 1], heap[child])) child++
                if (!before(heap[child], last)) break
                heap[i] = heap[child]; i = child
            }
            heap[i] = last
            return true
        }
    }

    companion object {
        /** Three sample arrays of four bytes, the fixed patterns, and the nodes. */
        fun workingBytes(dimension: Int): Long {
            val side = (dimension + 2L * MARGIN) * SCALE; val lines = (dimension - 1L) / lineStep(dimension) + 1
            return side * side * 12 + dimension.toLong() * dimension * 4 + lines * lines * 200 + 65536
        }
        private fun lineStep(dimension: Int) = if (dimension <= 57) 2 else if (dimension <= 97) 3 else 4

        private const val SCALE = 6
        /** Cells around the symbol in the straightened image. */
        private const val MARGIN = 4
        /** Samples along the drawing of a Finder with two more cells on each side. */
        private const val FINDER_WIDTH = 11 * SCALE
        /** Least correlation of a Finder that can be seen, and its least share inside the image. */
        private const val MIN_FINDER_AGREEMENT = .6
        private const val MIN_FINDER_SHARE = .7
        private const val MIN_AGREEMENT = .75
        private const val MIN_CONTRAST = 16.0
        /** Least contrast of a neighborhood as a share of that of the Finders. Below it, noise alone can look like cells. */
        private const val CONTRAST_SHARE = .35
        /** Agreement that a move by one module from the prediction must gain. */
        private const val LEAVING = .3
        private const val MIN_CELLS = 8
        private const val OUTSIDE = -1.0
        private const val UNKNOWN = .5
    }
}
