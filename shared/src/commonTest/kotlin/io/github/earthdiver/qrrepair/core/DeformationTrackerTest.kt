package io.github.earthdiver.qrrepair.core

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Symbols with random data cells, bent between the Finders where no fixed pattern shows the bending. */
class DeformationTrackerTest {
    private class Scene(val image: LumaImage, val base: GridGeometry, val finders: List<Pair<PointD, PointD>>,
        val position: (Double, Double) -> PointD)

    private fun alignment(version: Int) = when (version) { 1 -> intArrayOf(); in 2..6 -> intArrayOf(6, 4 * version + 10)
        else -> { val count = version / 7 + 2; val step = if (version == 32) 26 else (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2
            (listOf(6) + (count - 2 downTo 0).map { 4 * version + 10 - it * step }).toIntArray() } }

    private fun scene(version: Int, bend: Double, inverted: Boolean = false, pitch: Double = 7.0, damaged: Int = 0, turns: Int = 0,
        flat: (Double, Double) -> Boolean = { _, _ -> false }): Scene {
        val n = 17 + 4 * version; val random = Random(version)
        val template = UniformRegionDetector.fixedPatternTemplate(n, alignment(version))
        val modules = IntArray(n * n) {
            when (template[it]) { UniformRegionDetector.DARK -> 1; UniformRegionDetector.LIGHT -> 0; else -> random.nextInt(2) } }
        // Both axes bend, most in the middle and at the corner without a Finder.
        fun shift(x: Double, y: Double): PointD {
            val u = (x + .5) / n; val v = (y + .5) / n
            return PointD(bend * (.6 * sin(PI * v) + .5 * u * v), bend * (sin(PI * u) - .6 * u * v))
        }
        val margin = 5 + bend; val side = ((n + 2 * margin) * pitch).roundToInt()
        fun position(x: Double, y: Double): PointD {
            var p = PointD((x + .5 + margin + shift(x, y).x) * pitch - .5, (y + .5 + margin + shift(x, y).y) * pitch - .5)
            repeat(turns) { p = PointD(side - 1 - p.y, p.x) }
            return p
        }
        /** Null where the symbol cannot be seen. */
        fun dark(px: Double, py: Double): Boolean? {
            var q = PointD(px, py); repeat((4 - turns) % 4) { q = PointD(side - 1 - q.y, q.x) }
            val tx = (q.x + .5) / pitch - .5 - margin; val ty = (q.y + .5) / pitch - .5 - margin
            var x = tx; var y = ty
            repeat(12) { val s = shift(x, y); x = tx - s.x; y = ty - s.y }
            if (flat(x, y)) return null
            val mx = floor(x + .5).toInt(); val my = floor(y + .5).toInt()
            return mx in 0 until n && my in 0 until n && modules[my * n + mx] == 1
        }
        val noise = Random(7)
        val image = LumaImage(side, side, IntArray(side * side) { i ->
            val count = listOf(-.25, .25).sumOf { dy -> listOf(-.25, .25).count { dx -> dark(i % side + dx, i / side + dy) == true } }
            // The brightness falls across the image.
            val value = (220 - 60 * (i % side) / side - 130 * count / 4 + noise.nextInt(-6, 7)).coerceIn(0, 255)
            val covered = damaged > 0 && i % side / pitch.toInt() % 9 < damaged && i / side / pitch.toInt() % 9 < damaged && i / side > side / 3
            if (covered || dark(i % side + 0.0, i / side + 0.0) == null) 128 else if (inverted) 255 - value else value
        })
        val last = n - 1.0
        val finders = DeformationTracker.finderModules(n).map { it to position(it.x, it.y) }
        val flat = FinderCornerFit.leastSquares(finders.map { it.first }, finders.map { it.second })!!
        val quad = ImageQuad(flat.map(0.0, 0.0), flat.map(last, 0.0), flat.map(last, last), flat.map(0.0, last))
        val base = GridGeometry(version, FinderRole.TOP_LEFT, quad.topLeft.x, quad.topLeft.y, pitch, 0.0, quad, GeometryModel.MANUAL_PROJECTIVE).reanchored()
        return Scene(image, base, finders, ::position)
    }
    private fun track(scene: Scene, inverted: Boolean = false, finders: List<Pair<PointD, PointD>> = scene.finders, start: GridGeometry? = null,
        stopped: () -> Boolean = { false }) =
        DeformationTracker(scene.image, inverted, stopped).track(scene.base, finders, alignment(scene.base.version), start)
    /** Largest distance between [geometry] and the true cell centers, in modules. */
    private fun error(scene: Scene, geometry: GridGeometry, pitch: Double = 7.0): Double {
        val n = scene.base.dimension
        return (0 until n * n).maxOf { val x = it % n + 0.0; val y = it / n + 0.0; geometry.moduleToImage(x, y).distanceTo(scene.position(x, y)) } / pitch
    }

    @Test fun theGridFollowsBendingBetweenTheFinders() {
        for (version in listOf(1, 2, 3, 5, 7, 10, 14)) for (inverted in listOf(false, true)) {
            val label = "version=$version inverted=$inverted"
            val scene = scene(version, .8, inverted)
            assertTrue(error(scene, scene.base) > 1, label)
            val result = assertNotNull(track(scene, inverted), label)
            assertEquals(0.0, result.knownError, label)
            assertTrue(error(scene, result.geometry) < .15, "$label error=${error(scene, result.geometry)}")
            assertEquals(version, result.geometry.version)
            assertTrue(result.geometry.warp!!.landmarks.size in 3..64)
        }
    }

    @Test fun aBentStartReachesStrongerBending() {
        for (version in listOf(1, 3, 5, 7, 10)) {
            val scene = scene(version, 2.5); val last = scene.base.dimension - 1.0
            // Landmarks on a coarse mesh, each off by about .6 modules.
            val start = scene.base.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp((0 until 9).map { i ->
                val x = i % 3 * last / 2; val y = i / 3 * last / 2
                WarpLandmark(PointD(x / last, y / last), scene.position(x, y) + PointD(if (i % 2 == 0) 3.0 else -3.0, 3.0) - scene.base.moduleToImage(x, y), 1e-5) }))
            assertTrue(error(scene, start) > .5, "version=$version")
            val alone = track(scene)
            assertTrue(alone == null || error(scene, alone.geometry) > .5, "version=$version")
            val result = assertNotNull(track(scene, start = start), "version=$version")
            assertTrue(error(scene, result.geometry) < .15, "version=$version error=${error(scene, result.geometry)}")
            assertTrue(DeformationTracker.coincide(result.geometry, result.geometry) && !DeformationTracker.coincide(result.geometry, start))
        }
    }

    @Test fun aGoodStartStaysInPlaceWhileFewTermsMove() {
        for ((version, bend) in listOf(1 to 3.5, 3 to 2.5, 7 to 2.5)) {
            val scene = scene(version, bend); val last = scene.base.dimension - 1.0
            val start = scene.base.copy(model = GeometryModel.THIN_PLATE_SPLINE, warp = ThinPlateWarp((0 until 49).map { i ->
                val x = i % 7 * last / 6; val y = i / 7 * last / 6
                WarpLandmark(PointD(x / last, y / last), scene.position(x, y) - scene.base.moduleToImage(x, y), 1e-6) }))
            val result = assertNotNull(track(scene, start = start), "version=$version")
            assertTrue(error(scene, result.geometry) < .12, "version=$version error=${error(scene, result.geometry)}")
        }
    }

    @Test fun flatAreasSayNothingAboutTheirCells() {
        // The middle with its alignment pattern shows one tone only.
        for (inverted in listOf(false, true)) {
            val scene = scene(10, .8, inverted) { x, y -> x > 14 && y > 14 && x < 42 && y < 42 }
            val result = assertNotNull(track(scene, inverted), "inverted=$inverted")
            assertEquals(0.0, result.knownError, "inverted=$inverted")
            assertTrue(error(scene, result.geometry) < .3, "inverted=$inverted error=${error(scene, result.geometry)}")
        }
        // Only one Finder remains, so most fixed cells cannot be read.
        assertNull(track(scene(3, .3) { x, y -> x > 8 || y > 8 }))
    }

    @Test fun rotatedAndPartlyCoveredSymbolsAreFollowed() {
        for (turns in 1..3) {
            val scene = scene(3, .6, turns = turns, damaged = 3)
            val result = assertNotNull(track(scene), "turns=$turns")
            assertTrue(error(scene, result.geometry) < .15, "turns=$turns error=${error(scene, result.geometry)}")
        }
    }

    @Test fun largeCellsGiveTheSameGrid() {
        val scene = scene(3, .8, pitch = 26.0)
        assertTrue(error(scene, assertNotNull(track(scene)).geometry, 26.0) < .15)
    }

    @Test fun imagesWithoutTheFixedPatternsGiveNoGrid() {
        val scene = scene(3, 1.0); val size = scene.image.pixels.size; val random = Random(3)
        for (pixels in listOf(IntArray(size) { 128 }, IntArray(size) { random.nextInt(256) },
            IntArray(size) { if (it / scene.image.width / 7 % 2 == 0) 30 else 220 })) {
            val other = Scene(LumaImage(scene.image.width, scene.image.height, pixels), scene.base, scene.finders, scene.position)
            assertNull(track(other))
        }
        // The symbol is read with the wrong polarity or from far away.
        assertNull(track(scene, inverted = true))
        assertNull(track(scene, finders = scene.finders.map { (m, p) -> m to p + PointD(60.0, 45.0) }))
    }

    @Test fun unsupportedInputAndStopsGiveNoGrid() {
        val scene = scene(2, 1.0)
        assertNull(track(scene, finders = scene.finders.take(4)))
        assertNull(track(scene, finders = scene.finders.map { it.first to PointD(5.0, 5.0) }))
        val tiny = Scene(LumaImage(1, 1, intArrayOf(0)), scene.base, scene.finders, scene.position)
        assertNull(track(tiny))
        val curved = assertNotNull(track(scene)).geometry
        assertNull(DeformationTracker(scene.image, false) { false }.track(curved, scene.finders, alignment(2)))
        for (limit in listOf(0, 1, 5, 200)) { var checks = 0; assertNull(track(scene, stopped = { ++checks > limit }), "limit=$limit") }
    }
}
