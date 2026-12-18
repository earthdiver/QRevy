package io.github.earthdiver.qrrepair.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The per-row boundary histogram counts exactly the pixels that pass all four edge tests. */
class LumaImageBoundaryHistogramTest {
    private fun reference(image: LumaImage, quad: ImageQuad): IntArray {
        val points = quad.asList()
        val hist = IntArray(256)
        val x0 = kotlin.math.ceil(points.minOf { it.x }).coerceAtLeast(0.0).toInt()
        val x1 = kotlin.math.floor(points.maxOf { it.x }).coerceAtMost((image.width - 1).toDouble()).toInt()
        val y0 = kotlin.math.ceil(points.minOf { it.y }).coerceAtLeast(0.0).toInt()
        val y1 = kotlin.math.floor(points.maxOf { it.y }).coerceAtMost((image.height - 1).toDouble()).toInt()
        for (y in y0..y1) for (x in x0..x1) {
            if ((0..3).all { i ->
                    val a = points[i]; val b = points[(i + 1) % 4]
                    (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0.0
                }) hist[image.luma(x, y)]++
        }
        return hist
    }

    @Test fun convexConcaveCrossingAndClippedQuadsMatchThePerPixelTest() {
        val random = Random(7)
        val image = LumaImage(97, 83, IntArray(97 * 83) { random.nextInt(256) })
        repeat(2000) {
            val p = List(4) { PointD(random.nextDouble(-30.0, 127.0), random.nextDouble(-30.0, 113.0)) }
            val quad = ImageQuad(p[0], p[1], p[2], p[3])
            assertContentEquals(reference(image, quad), image.histogramInside(quad), "quad $p")
        }
        // Integer corners place pixels exactly on edges.
        val edge = ImageQuad(PointD(10.0, 10.0), PointD(40.0, 10.0), PointD(40.0, 30.0), PointD(10.0, 30.0))
        assertContentEquals(reference(image, edge), image.histogramInside(edge))
    }

    @Test fun invertedThresholdEqualsTheThresholdOfTheInvertedImage() {
        val random = Random(11)
        val image = LumaImage(64, 64, IntArray(64 * 64) { if (random.nextInt(3) == 0) random.nextInt(60) else 150 + random.nextInt(100) })
        val inverse = LumaImage(64, 64, IntArray(64 * 64) { 255 - image.pixels[it] })
        repeat(300) {
            val p = List(4) { PointD(random.nextDouble(-10.0, 74.0), random.nextDouble(-10.0, 74.0)) }
            val quad = ImageQuad(p[0], p[1], p[2], p[3])
            val histogram = image.histogramInside(quad)!!
            assertEquals(inverse.thresholdInside(quad), image.invertedThresholdOf(histogram), "quad $p")
            assertEquals(image.thresholdInside(quad), image.thresholdOf(histogram))
        }
        val uniform = LumaImage(8, 8, IntArray(64) { 100 })
        assertNull(uniform.thresholdInside(ImageQuad(PointD(0.0, 0.0), PointD(7.0, 0.0), PointD(7.0, 7.0), PointD(0.0, 7.0))))
    }
}
