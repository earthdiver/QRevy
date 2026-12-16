package io.github.earthdiver.qrrepair.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Last boundary-detector pass for uneven lighting or broken Finder rings. Compare neighbouring
 * patches instead of classifying the entire symbol with one black/white threshold. The scores
 * rank hypotheses only. No Finder roles, polarity or payload constraints are inferred here.
 */
internal class PartialFinderSearch(image: LumaImage, private val cancellation: RecoveryCancellation) {
    private val width = image.width
    private val height = image.height
    private val side = min(width, height)
    private val stride = width + 1
    // LocalGridSearch limits the input to 8M pixels, so even an all-white sum fits an Int.
    private val integral = run {
        require(LocalGridSearch.supports(image))
        cancellation.check()
        IntArray(stride * (height + 1))
    }

    init {
        for (y in 0 until height) {
            cancellation.check()
            var sum = 0
            for (x in 0 until width) {
                sum += image.pixels[y * width + x]
                val i = (y + 1) * stride + x + 1
                integral[i] = integral[i - stride] + sum
            }
        }
    }

    private fun mean(x: Double, y: Double, radius: Double): Double {
        val left = max(0, (x + .5 - radius).roundToInt())
        val right = min(width, (x + .5 + radius).roundToInt())
        val top = max(0, (y + .5 - radius).roundToInt())
        val bottom = min(height, (y + .5 + radius).roundToInt())
        if (left >= right || top >= bottom) return Double.NaN
        val sum = integral[bottom * stride + right] - integral[top * stride + right] -
            integral[bottom * stride + left] + integral[top * stride + left]
        return sum.toDouble() / ((bottom - top) * (right - left))
    }

    private fun contrast(white: Double, black: Double): Double {
        val delta = white - black
        return delta / (abs(delta) + 3.0)
    }

    private data class Ring(val center: PointD, val pitch: Double, val angle: Double, val score: Double)
    private data class Proposal(val a: PointD, val b: PointD, val c: PointD, val version: Int,
        val pitch: Double, val timing: Double, val score: Double) {
        val span = 10.0 + 4 * version // Finder center to Finder center, in modules
    }

    /** Twelve radial comparisons. A torn edge can lose a few votes without losing the Finder. */
    private fun ringScore(x: Double, y: Double, pitch: Double, angle: Double): Double {
        var u = cos(angle) * pitch
        var v = sin(angle) * pitch
        val radius = max(.51, pitch * .29)
        var score = 0.0
        repeat(4) {
            for (j in -1..1) {
                val dx = u + j * v * .85
                val dy = v - j * u * .85
                val core = mean(x + dx, y + dy, radius)
                val white = mean(x + 2 * dx, y + 2 * dy, radius)
                val rim = mean(x + 3 * dx, y + 3 * dy, radius)
                score += contrast(white, max(core, rim))
            }
            val old = u
            u = -v
            v = old
        }
        return score / 12
    }

    private fun seed(x: Double, y: Double, pitch: Double, radius: Double): Boolean {
        val core = mean(x, y, radius)
        var white = 0
        var dark = 0
        for (axis in 0..3) {
            val dx = when (axis) { 0 -> pitch; 1 -> -pitch; else -> 0.0 }
            val dy = when (axis) { 2 -> pitch; 3 -> -pitch; else -> 0.0 }
            val ring = mean(x + 2 * dx, y + 2 * dy, radius)
            if (ring > core + 2) white++
            if (ring > mean(x + 3 * dx, y + 3 * dy, radius) + 2) dark++
        }
        return white >= 3 && dark >= 2
    }

    private fun add(rings: MutableList<Ring>, next: Ring) {
        for (i in rings.indices) {
            val existing = rings[i]
            if (existing.center.distanceTo(next.center) < 2 * max(existing.pitch, next.pitch)) {
                if (next.score > existing.score) rings[i] = next
                return
            }
        }
        rings.add(next)
        if (rings.size > 48) {
            rings.sortByDescending { it.score }
            rings.subList(45, rings.size).clear()
        }
    }

    private fun findRings(): List<Ring> {
        val rings = mutableListOf<Ring>()
        val angles = doubleArrayOf(0.0, -.22, .22)
        var pitch = max(1.7, side / 96.0)
        while (pitch <= side / 16.0) {
            val step = max(1, (pitch * .43).toInt())
            val radius = max(.51, pitch * .27)
            val start = (pitch * 3).roundToInt()
            var y = start
            while (y < height - pitch * 3) {
                cancellation.check()
                var x = start
                while (x < width - pitch * 3) {
                    val px = x.toDouble()
                    val py = y.toDouble()
                    if (seed(px, py, pitch, radius)) for (angle in angles) {
                        val score = ringScore(px, py, pitch, angle)
                        if (score > .4) add(rings, Ring(PointD(px, py), pitch, angle, score))
                    }
                    x += step
                }
                y += step
            }
            pitch *= 1.115
        }
        return rings.sortedByDescending { it.score }.take(20).map { refine(it) }
    }

    private fun refine(seed: Ring): Ring {
        var best = seed
        for (step in doubleArrayOf(.22, .11, .055)) {
            cancellation.check()
            val start = best
            for (u in -1..1) for (v in -1..1) {
                val x = start.center.x + u * start.pitch * step
                val y = start.center.y + v * start.pitch * step
                for (scale in -1..1) for (rotation in -1..1) {
                    val pitch = start.pitch * (1 + scale * step * .4)
                    val angle = start.angle + rotation * step * .5
                    val score = ringScore(x, y, pitch, angle)
                    if (score > best.score) best = Ring(PointD(x, y), pitch, angle, score)
                }
            }
        }
        return best
    }

    private fun timing(a: PointD, b: PointD, c: PointD, span: Int, pitch: Double): Double {
        val radius = max(.51, pitch * .28)
        fun sample(x: Int, y: Int) = mean(
            a.x + ((b.x - a.x) * (x - 3) + (c.x - a.x) * (y - 3)) / span,
            a.y + ((b.y - a.y) * (x - 3) + (c.y - a.y) * (y - 3)) / span, radius)
        var sum = 0.0
        for (i in 8 until span - 2) {
            val sign = if (i % 2 == 0) 1 else -1
            sum += sign * (contrast(sample(i + 1, 6), sample(i, 6)) +
                contrast(sample(6, i + 1), sample(6, i)))
        }
        return sum / (2 * (span - 10))
    }

    private fun propose(rings: List<Ring>): Proposal? {
        var best: Proposal? = null
        var runnerUp = Double.NEGATIVE_INFINITY
        for (a in rings) for (b in rings) {
            cancellation.check()
            val ab = a.center.distanceTo(b.center)
            if (ab < .32 * side) continue
            for (c in rings) {
                val ac = a.center.distanceTo(c.center)
                val module = (a.pitch + b.pitch + c.pitch) / 3
                if (min(ab, ac) < max(.32 * side, 12 * module) || max(ab, ac) > 1.35 * min(ab, ac) ||
                    maxOf(a.pitch, b.pitch, c.pitch) > 1.4 * minOf(a.pitch, b.pitch, c.pitch)) continue
                val cross = (b.center.x - a.center.x) * (c.center.y - a.center.y) -
                    (b.center.y - a.center.y) * (c.center.x - a.center.x)
                if (cross < .955 * ab * ac) continue
                for (version in 1..40) {
                    val span = 10 + 4 * version
                    val pitch = (ab + ac) / (2 * span)
                    val error = abs(pitch / module - 1)
                    if (error > .18) continue
                    val timing = timing(a.center, b.center, c.center, span, pitch)
                    val score = (a.score + b.score + c.score) / 3 + .75 * timing - error
                    if (!score.isFinite()) continue
                    if (best == null || best.score < score) {
                        runnerUp = best?.score ?: runnerUp
                        best = Proposal(a.center, b.center, c.center, version, pitch, timing, score)
                    } else runnerUp = max(runnerUp, score)
                }
            }
        }
        // Include weaker versions in the ambiguity test. V1 has no independent alignment check.
        return best?.takeIf { it.version > 1 && it.score >= 1.4 && it.timing >= .62 && it.score - runnerUp >= .06 }
    }

    /** Move the inferred fourth Finder center in quarter-module increments. The actual alignment
     * center is three modules inward on both axes. Prefer less distortion at similar contrast. */
    private fun align(p: Proposal): ImageQuad? {
        val span = p.span
        val source = listOf(PointD(3.0, 3.0), PointD(span + 3, 3.0),
            PointD(span + 3, span + 3), PointD(3.0, span + 3))
        val radius = max(.51, p.pitch * .27)
        var best: Homography? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (i in -10..10) {
            cancellation.check()
            for (j in -10..10) {
                val fourth = PointD(p.b.x + p.c.x - p.a.x + i * p.pitch * .25,
                    p.b.y + p.c.y - p.a.y + j * p.pitch * .25)
                val h = Homography.fromCorrespondences(source, listOf(p.a, p.b, fourth, p.c))
                fun sample(x: Int, y: Int): Double {
                    val point = h.map(span + x, span + y)
                    return mean(point.x, point.y, radius)
                }
                val core = sample(0, 0)
                var score = 0.0
                for (x in -1..1) for (y in -1..1) if (x != 0 || y != 0) {
                    score += contrast(sample(x, y), max(core, sample(2 * x, 2 * y)))
                }
                score = score / 8 - .025 * hypot(i.toDouble(), j.toDouble())
                if (score > bestScore) {
                    best = h
                    bestScore = score
                }
            }
        }
        val h = best?.takeIf { bestScore >= .45 } ?: return null
        val last = span + 6
        val quad = ImageQuad(h.map(0.0, 0.0), h.map(last, 0.0), h.map(last, last), h.map(0.0, last))
        return quad.takeIf { it.asList().all { point -> point.x in 0.0..(width - 1.0) && point.y in 0.0..(height - 1.0) } }
    }

    fun estimate(trace: GridEstimationTrace?): InitialGridEstimate? {
        val rings = findRings()
        val fit = propose(rings)
        val quad = fit?.let { align(it) }
        trace?.record("PARTIAL_FINDER_CHECK", "rings=${rings.size} version=${fit?.version} accepted=${quad != null}")
        return if (fit == null || quad == null) null else InitialGridEstimate(fit.version, quad,
            InitialGridSource.PARTIAL_FINDER, validation = GridValidation.UNVERIFIED,
            backend = GridDetectionBackend.INTERNAL)
    }
}
