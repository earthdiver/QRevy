package io.github.earthdiver.qrrepair.core

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Places the bottom-right corner of a curved grid, which no Finder marks. The corner is moved over a coarse
 * and then a fine lattice, and the positions that leave the fewest cells without a clear value win. Cell
 * values themselves, repaired bits and cell edits are not used.
 *
 * A thin-plate spline is linear in its landmark displacements, so every sampling point moves by a fixed
 * multiple of the corner movement and the spline is solved only once.
 */
internal class CurvedCornerSearch(private val image: LumaImage, private val stopped: () -> Boolean) {
    private class Pixels(val left: Int, val top: Int, val step: Int, val width: Int, val height: Int, val values: FloatArray)
    private class Score(val unknown: Int, val movement: Double, val x: Double, val y: Double)

    /**
     * Displacements of the bottom-right module center from [base], best first, or null when it cannot be searched.
     * The search covers [range] modules around the displacement [start]. It only approximates the sampling
     * settings, so the caller must compare the few positions it returns.
     */
    fun displacements(base: GridGeometry, anchors: List<WarpLandmark>, start: PointD = PointD(0.0, 0.0),
        range: Double = MAX_RANGE): List<PointD>? {
        require(range in COARSE_STEP..MAX_RANGE)
        val last = base.dimension - 1.0
        val corner = PointD(1.0, 1.0)
        if (base.imageQuad == null || anchors.any { it.position == corner }) return null
        val origin = base.moduleToImage(last, last)
        val axisX = origin - base.moduleToImage(last - 1, last)
        val axisY = origin - base.moduleToImage(last, last - 1)
        val fixed = ThinPlateWarp(anchors + WarpLandmark(corner, start))
        val unit = ThinPlateWarp(anchors.map { it.copy(displacement = PointD(0.0, 0.0)) } +
            WarpLandmark(corner, PointD(1.0, 0.0)))
        val cells = rankedCells(base.version)
        val count = cells.size * SHIFTS.size
        val px = DoubleArray(count); val py = DoubleArray(count); val weight = DoubleArray(count)
        for ((c, cell) in cells.withIndex()) {
            if (c % 64 == 0 && stopped()) return null
            for ((s, shift) in SHIFTS.withIndex()) {
                val x = cell.x + shift.x; val y = cell.y + shift.y
                val point = base.moduleToImage(x, y) + fixed.offset(x / last, y / last)
                val i = c * SHIFTS.size + s
                px[i] = point.x; py[i] = point.y; weight[i] = unit.offset(x / last, y / last).x
            }
        }
        val pixels = averaged(px, py, base.localModulePitch(last / 2, last / 2)) ?: return null
        val values = DoubleArray(count)
        val histogram = IntArray(256)

        fun score(mx: Double, my: Double): Int {
            val dx = axisX.x * mx + axisY.x * my; val dy = axisX.y * mx + axisY.y * my
            histogram.fill(0)
            for (i in 0 until count) {
                values[i] = sample(pixels, px[i] + weight[i] * dx, py[i] + weight[i] * dy)
                if (i % SHIFTS.size == 0 && values[i] >= 0) histogram[(values[i] + .5).toInt()]++
            }
            val level = image.thresholdOf(histogram) ?: return cells.size
            // Masking balances a symbol. A bright spot can instead leave every cell clearly on one side.
            val dark = (0..level).sumOf { histogram[it] }
            if (dark < cells.size * MIN_SHARE || dark > cells.size * (1 - MIN_SHARE)) return cells.size
            val threshold = level + .5
            var unknown = 0
            for (c in cells.indices) {
                var low = Double.POSITIVE_INFINITY; var high = Double.NEGATIVE_INFINITY
                for (i in c * SHIFTS.size until (c + 1) * SHIFTS.size) { low = min(low, values[i]); high = max(high, values[i]) }
                if (low < 0 || (low <= threshold && high > threshold)) unknown++
            }
            return unknown
        }

        /** Ties go to the smaller movement so that a flat score does not displace the corner. */
        fun around(cx: Double, cy: Double, steps: Int, step: Double): List<Score>? {
            val found = ArrayList<Score>()
            for (iy in -steps..steps) {
                if (stopped()) return null
                for (ix in -steps..steps) {
                    val x = cx + ix * step; val y = cy + iy * step
                    if (x * x + y * y > range * range) continue
                    found += Score(score(x, y), (x - cx) * (x - cx) + (y - cy) * (y - cy), x, y)
                }
            }
            return found.sortedWith(compareBy<Score> { it.unknown }.thenBy { it.movement })
        }

        val coarse = around(0.0, 0.0, (range / COARSE_STEP).toInt(), COARSE_STEP) ?: return null
        val fine = coarse.take(FINE_STARTS).map { around(it.x, it.y, 3, FINE_STEP)?.first() ?: return null }
        return fine.sortedWith(compareBy<Score> { it.unknown }.thenBy { it.x * it.x + it.y * it.y })
            .map { start + axisX * it.x + axisY * it.y }.distinct()
    }

    /** Cells counted by [imageUnknownCountForGeometryRanking], thinned evenly in large versions to bound the work. */
    private fun rankedCells(version: Int): List<Coord> {
        val cells = geometryRankingCells(version)
        if (cells.size <= MAX_CELLS) return cells
        return List(MAX_CELLS) { cells[(it.toLong() * cells.size / MAX_CELLS).toInt()] }
    }

    /** Block means of at most .3 module over the searched area; they stand in for averaging within each cell. */
    private fun averaged(px: DoubleArray, py: DoubleArray, pitch: Double): Pixels? {
        if (!pitch.isFinite() || px.any { !it.isFinite() } || py.any { !it.isFinite() }) return null
        val margin = pitch * (MAX_RANGE + 2)
        val left = floor(px.min() - margin).coerceIn(0.0, image.width - 1.0).toInt()
        val top = floor(py.min() - margin).coerceIn(0.0, image.height - 1.0).toInt()
        val right = (px.max() + margin).coerceIn(left.toDouble(), image.width - 1.0).toInt()
        val bottom = (py.max() + margin).coerceIn(top.toDouble(), image.height - 1.0).toInt()
        val step = (pitch * .3).toInt().coerceAtLeast(1)
        val width = (right - left + 1) / step; val height = (bottom - top + 1) / step
        if (width < 2 || height < 2) return null
        val values = FloatArray(width * height)
        for (y in 0 until height) {
            if (y % 32 == 0 && stopped()) return null
            for (x in 0 until width) {
                var sum = 0
                for (j in 0 until step) {
                    val row = (top + y * step + j) * image.width + left + x * step
                    for (i in 0 until step) sum += image.pixels[row + i]
                }
                values[y * width + x] = sum.toFloat() / (step * step)
            }
        }
        return Pixels(left, top, step, width, height, values)
    }

    /** Bilinear brightness, or -1 outside the image. */
    private fun sample(pixels: Pixels, x: Double, y: Double): Double {
        val offset = (pixels.step - 1) * .5
        val u = (x - pixels.left - offset) / pixels.step; val v = (y - pixels.top - offset) / pixels.step
        if (!(u >= 0 && v >= 0 && u <= pixels.width - 1 && v <= pixels.height - 1)) return -1.0
        val x0 = min(u.toInt(), pixels.width - 2); val y0 = min(v.toInt(), pixels.height - 2)
        val fx = u - x0; val fy = v - y0
        val i = y0 * pixels.width + x0; val j = i + pixels.width
        return (pixels.values[i] * (1 - fx) + pixels.values[i + 1] * fx) * (1 - fy) +
            (pixels.values[j] * (1 - fx) + pixels.values[j + 1] * fx) * fy
    }

    companion object {
        /** A usable warp may not move a cell by more than four pitches. */
        const val MAX_RANGE = 4.0
        private const val COARSE_STEP = .5
        private const val FINE_STEP = .125
        private const val FINE_STARTS = 3
        private const val MAX_CELLS = 1600
        private const val MIN_SHARE = .25
        // The center first, then the extreme sampling shifts that decide whether a cell reads as `?`.
        private val SHIFTS = listOf(PointD(0.0, 0.0), PointD(-.1, -.1), PointD(.1, -.1), PointD(-.1, .1), PointD(.1, .1))
    }
}
